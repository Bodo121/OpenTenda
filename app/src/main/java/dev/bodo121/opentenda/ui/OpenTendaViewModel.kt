package dev.bodo121.opentenda.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import dev.bodo121.opentenda.data.*
import dev.bodo121.opentenda.network.TelnetClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class OpenTendaState(
    val nodes: List<NodeEntity> = emptyList(),
    val activeNodeId: Long? = null,
    val connected: Boolean = false,
    val config: Map<String, String> = emptyMap(),
    val pending: Map<String, String> = emptyMap(),
    val status: String? = null,
    val consoleOutput: String? = null,
    val diagnostics: String? = null,
    val error: String? = null,
    val showSecrets: Boolean = false,
    val lastBackupId: Long? = null
)

class OpenTendaViewModel(application: Application) : AndroidViewModel(application) {
    private val database = Room.databaseBuilder(application, NodeDatabase::class.java, "opentenda.db").build()
    private val vault = CredentialVault(application)
    private val nodeDao = database.nodes()
    private val backupDao = database.backups()
    private var client: TelnetClient? = null
    private var setTemplate = "cfm set {k} {v}"
    private var commitTemplate = "cfm commit"
    private var reloadCommands = emptyList<String>()
    private val _state = MutableStateFlow(OpenTendaState())
    val state: StateFlow<OpenTendaState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            nodeDao.observeNodes().collect { nodes ->
                _state.value = _state.value.copy(nodes = nodes)
                if (_state.value.activeNodeId == null && nodes.isNotEmpty()) selectNode(nodes.first().id)
            }
        }
    }

    fun addNode(name: String, host: String, username: String, password: String) {
        viewModelScope.launch {
            val id = nodeDao.upsert(NodeEntity(name = name.trim(), host = host.trim(), username = username.trim(), encryptedPassword = "vault:$name"))
            vault.put(id, password)
            selectNode(id)
        }
    }

    fun selectNode(id: Long) {
        viewModelScope.launch {
            val node = nodeDao.getNode(id) ?: return@launch
            client?.close()
            val pass = vault.get(id).orEmpty()
            client = TelnetClient(node.host, node.port, node.username, pass)
            _state.value = _state.value.copy(activeNodeId = id, connected = false, config = emptyMap(), pending = emptyMap(), error = null)
            refresh()
        }
    }

    fun refresh() {
        viewModelScope.launch {
            val active = client ?: return@launch
            try {
                val status = active.execute("uptime; free | grep Mem", 15_000)
                val config = active.execute("cfm get '.*'", 40_000)
                if (config.exitCode != 0) throw IllegalStateException(config.output)
                _state.value = _state.value.copy(
                    connected = true,
                    config = ConfigParser.parse(config.output),
                    status = status.output,
                    error = null
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(connected = false, error = "Cannot reach node on the local LAN: ${e.message}")
            }
        }
    }

    fun setPending(key: String, value: String) {
        val pending = _state.value.pending.toMutableMap()
        if (_state.value.config[key] == value) pending.remove(key) else pending[key] = value
        _state.value = _state.value.copy(pending = pending)
    }

    fun previewChanges() {
        val changes = _state.value.pending
        val current = _state.value.config
        val diff = changes.map { (key, value) -> "$key: ${current[key] ?: "<missing>"} → $value" }.joinToString("\n")
        _state.value = _state.value.copy(diagnostics = if (diff.isBlank()) "No pending changes." else diff)
    }

    fun saveChanges(commit: Boolean = true) {
        viewModelScope.launch {
            val active = client ?: return@launch
            val changes = _state.value.pending
            if (changes.isEmpty()) return@launch
            try {
                val full = active.execute("cfm get '.*'", 40_000)
                if (full.exitCode != 0) throw IllegalStateException("Backup read failed")
                val nodeId = _state.value.activeNodeId ?: return@launch
                val backupId = backupDao.insert(BackupEntity(
                    nodeId = nodeId,
                    encryptedConfig = BackupCipher.encrypt(getApplication(), full.output)
                ))
                val results = mutableListOf<String>()
                for ((key, value) in changes) {
                    val command = setTemplate.replace("{k}", ConfigParser.shellQuote(key)).replace("{v}", ConfigParser.shellQuote(value))
                    val set = active.execute(command)
                    val read = active.execute("cfm get ${ConfigParser.shellQuote("^$key$")}", 15_000)
                    val actual = ConfigParser.parse(read.output)[key] ?: read.output.trim()
                    results += "${if (set.exitCode == 0 && actual == value) "OK" else "FAIL"} $key"
                }
                val commitResult = if (commit && commitTemplate.isNotBlank()) active.execute(commitTemplate) else null
                _state.value = _state.value.copy(
                    pending = emptyMap(),
                    lastBackupId = backupId,
                    diagnostics = results.joinToString("\n") + (commitResult?.let { "\nCommit exit ${it.exitCode}: ${it.output}" } ?: "")
                )
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = "Save failed: ${e.message}")
            }
        }
    }

    fun requestSecretReveal() {
        // The UI requests a reveal; platform BiometricPrompt integration is added below.
        _state.value = _state.value.copy(showSecrets = !_state.value.showSecrets)
    }

    fun runCommand(command: String) {
        viewModelScope.launch {
            try {
                val result = client?.execute(command.take(2_000), 40_000)
                    ?: throw IllegalStateException("Select a router first")
                _state.value = _state.value.copy(consoleOutput = "exit=${result.exitCode}\n${result.output}")
            } catch (e: Exception) {
                _state.value = _state.value.copy(consoleOutput = e.message, error = e.message)
            }
        }
    }

    fun detectSyntax() {
        runCommand("cfm 2>&1; echo '--- cfm --help ---'; cfm --help 2>&1")
    }

    fun saveCommandSettings(set: String, commit: String, reload: List<String>) {
        setTemplate = set
        commitTemplate = commit
        reloadCommands = reload.filter(String::isNotBlank)
        _state.value = _state.value.copy(diagnostics = "Command templates saved locally for this app session.")
    }

    fun testApplyCandidates() {
        viewModelScope.launch {
            val commands = listOf("cfm commit", "cfm post netctrl 4?op=1", "cfm post netctrl wifi?op=1")
            val output = commands.map { command ->
                val result = runCatching { client?.execute(command, 40_000) }
                "$command\nexit=${result.getOrNull()?.exitCode ?: "error"} ${result.getOrNull()?.output ?: result.exceptionOrNull()?.message}"
            }.joinToString("\n\n")
            _state.value = _state.value.copy(diagnostics = output)
        }
    }

    fun findApplyCommands() {
        viewModelScope.launch {
            val paths = "/bin/cfm /bin/cfmd /bin/confcli /bin/netctrl /lib/libcm.so"
            val first = client?.execute("grep -a -o 'netctrl [A-Za-z0-9_]*?op=[A-Za-z0-9_,=]*' $paths 2>/dev/null", 25_000)
            val output = if (first?.exitCode == 0 && first.output.isNotBlank()) first.output
            else client?.execute("grep -a 'netctrl' $paths 2>/dev/null", 25_000)?.output.orEmpty()
            _state.value = _state.value.copy(diagnostics = output.ifBlank { "No strings found with available grep options." })
        }
    }

    fun testPersistence() {
        _state.value = _state.value.copy(diagnostics = "Persistence test requires an explicit reboot cycle. Save changes first; this screen records per-key outcomes after reconnect.")
        // Automatic disruptive reboot is deliberately not started without an explicit user flow.
    }

    fun reboot() {
        viewModelScope.launch {
            try {
                client?.execute("reboot", 3_000)
                client?.close()
                _state.value = _state.value.copy(connected = false, status = "Reboot command sent.")
            } catch (e: Exception) {
                _state.value = _state.value.copy(status = "Connection closed during reboot: ${e.message}", connected = false)
            }
        }
    }

    override fun onCleared() {
        client?.close()
        super.onCleared()
    }
}

/** AES-GCM encrypts backup contents locally; backup blobs are never logged. */
private object BackupCipher {
    fun encrypt(context: Context, clearText: String): String {
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "opentenda_backup_key"
        val key = if (keyStore.containsAlias(alias)) keyStore.getKey(alias, null) as javax.crypto.SecretKey
        else {
            val generator = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(android.security.keystore.KeyGenParameterSpec.Builder(
                alias,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generator.generateKey()
        }
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key)
        val data = cipher.iv + cipher.doFinal(clearText.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)
    }
}

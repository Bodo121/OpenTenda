package dev.bodo121.opentenda.ui

import android.app.Application
import android.content.Context
import android.net.wifi.WifiManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import dev.bodo121.opentenda.data.*
import dev.bodo121.opentenda.network.TelnetClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first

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
    val lastBackupId: Long? = null,
    val bootProfile: List<VolatileCommand> = emptyList(),
    val monitorOutput: String? = null,
    val transactionReport: String? = null,
    val transactionBusy: Boolean = false,
    val discoveredNodes: List<DiscoveredNode> = emptyList(),
    val scanningNodes: Boolean = false,
    val meshConfirmationRequired: Boolean = false,
    val mainNodeCandidates: List<ScoredNode> = emptyList(),
    val detectingMainNode: Boolean = false
)

class OpenTendaViewModel(application: Application) : AndroidViewModel(application) {
    private val database = Room.databaseBuilder(application, NodeDatabase::class.java, "opentenda.db").build()
    private val vault = CredentialVault(application)
    private val nodeDao = database.nodes()
    private val backupDao = database.backups()
    private var client: TelnetClient? = null
    private val profiles = NodeProfileRepository(application)
    private val bootProfiles = BootProfileRepository(application)
    private var monitorJob: Job? = null
    private val schema = SchemaRepository(application)
    private var setTemplate = "cfm set {k} {v}"
    private var commitTemplate = "cfm commit"
    private var reloadCommands = emptyList<String>()
    private var commandTemplatesConfirmed = false
    private var lastChangedForPersistence: Map<String, String> = emptyMap()
    private var rebootExpectedValues: Map<String, String> = emptyMap()
    private var previousUptimeSeconds: Long? = null
    private var rebootExpectedNodeId: Long? = null
    private var pendingMeshConfirmation: String? = null
    private var meshConfirmed = false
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

    fun detectMainNodeCandidates() {
        viewModelScope.launch {
            val nodes = nodeDao.observeNodes().first()
            _state.value = _state.value.copy(detectingMainNode = true, mainNodeCandidates = emptyList())
            try {
                val observations = nodes.mapNotNull { node ->
                    val password = vault.get(node.id) ?: return@mapNotNull null
                    val telnet = TelnetClient(node.host, node.port, node.username, password)
                    try {
                        val configResult = telnet.execute("cfm get '.*'", 35_000)
                        val runtime = telnet.execute(
                            "ps; route -n; ifconfig; brctl showstp br0 2>/dev/null; cat /proc/wlan0/mesh_pathsel_routetable 2>/dev/null",
                            25_000
                        )
                        val config = ConfigParser.parse(configResult.output)
                        val routeLines = runtime.output.lines().filter { it.trim().startsWith("0.0.0.0") }
                        val gateway = routeLines.firstOrNull()?.trim()?.split(Regex("\\s+"))?.getOrNull(1)
                        val bridgePriority = Regex("(?i)priority\\s+(\\d+)").find(runtime.output)?.groupValues?.get(1)?.toIntOrNull()
                        val hops = runtime.output.lines().count { line ->
                            line.contains("mesh", true) && Regex("\\b[1-9]\\d*\\b").containsMatchIn(line)
                        }.takeIf { it > 0 }
                        val wiredPeers = runtime.output.lines().count { it.contains("wired", true) || it.contains("ethernet", true) }
                        val evidence = NodeEvidence(
                            nodeId = node.id,
                            role = config["sys.role"],
                            mode = config["sys.mode"],
                            meshHopCount = hops,
                            wiredPeerCount = wiredPeers.takeIf { it > 0 },
                            bridgePriority = bridgePriority,
                            hasDhcpServer = Regex("(?i)\\b(udhcpd|dnsmasq)\\b").containsMatchIn(runtime.output),
                            hasDhcpClient = Regex("(?i)\\budhcpc\\b").containsMatchIn(runtime.output),
                            hasPann = Regex("(?i)\\bpann\\b").containsMatchIn(runtime.output),
                            wanOnline = config.any { (key, value) -> key.contains("wan", true) && value.contains(Regex("(?i)connected|online|up")) },
                            wanInterfaceUp = Regex("(?i)(eth0|wan0).*\\bUP\\b|\\bUP\\b.*(eth0|wan0)").containsMatchIn(runtime.output)
                        )
                        Triple(node, evidence, gateway)
                    } finally {
                        telnet.close()
                    }
                }
                val gateways = observations.mapNotNull { it.third }.toSet()
                val ranked = MainNodeDetector.rank(observations.map { (node, evidence, _) ->
                    evidence.copy(isDefaultGatewayForOtherNodes = node.host in gateways)
                })
                _state.value = _state.value.copy(
                    detectingMainNode = false,
                    mainNodeCandidates = ranked,
                    diagnostics = if (ranked.isEmpty()) "No nodes could be inspected." else
                        "Heuristic ranking only. Review evidence and manually designate the main node."
                )
            } catch (e: Exception) {
                _state.value = _state.value.copy(detectingMainNode = false, error = "Main-node detection failed: ${e.message}")
            }
        }
    }

    fun markMainNode(id: Long) {
        viewModelScope.launch {
            nodeDao.setMainNode(id)
            _state.value = _state.value.copy(diagnostics = "Main mesh node manually designated.")
        }
    }

    fun scanNodes() {
        viewModelScope.launch {
            val configuredHost = _state.value.nodes.firstOrNull()?.host
            val wifi = getApplication<Application>().applicationContext
                .getSystemService(Context.WIFI_SERVICE) as WifiManager
            val ip = configuredHost ?: run {
                val value = wifi.connectionInfo.ipAddress
                if (value == 0) null else listOf(
                    value and 0xff, (value shr 8) and 0xff, (value shr 16) and 0xff, (value shr 24) and 0xff
                ).joinToString(".")
            }
            if (ip == null) {
                _state.value = _state.value.copy(error = "Connect to the router Wi-Fi before scanning.")
                return@launch
            }
            _state.value = _state.value.copy(scanningNodes = true, discoveredNodes = emptyList())
            try {
                val found = NodeScanner().scan(ip)
                _state.value = _state.value.copy(discoveredNodes = found, scanningNodes = false,
                    diagnostics = "Found ${found.size} device(s) accepting Telnet on TCP/23. Add credentials manually.")
            } catch (e: Exception) {
                _state.value = _state.value.copy(scanningNodes = false, error = "LAN scan failed: ${e.message}")
            }
        }
    }

    fun addNode(name: String, host: String, username: String, password: String) {
        if (name.isBlank() || host.isBlank() || username.isBlank() || password.isEmpty()) {
            _state.value = _state.value.copy(error = "Enter a node name, LAN IP/hostname, Telnet username and password.")
            return
        }
        viewModelScope.launch {
            val id = nodeDao.upsert(NodeEntity(name = name.trim(), host = host.trim(), username = username.trim(), encryptedPassword = "stored-in-keystore-vault"))
            vault.put(id, password)
            selectNode(id)
        }
    }

    fun selectNode(id: Long) {
        viewModelScope.launch {
            val node = nodeDao.getNode(id) ?: return@launch
            client?.close()
            val profile = profiles.get(id)
            setTemplate = profile.setTemplate
            commitTemplate = profile.commitTemplate
            reloadCommands = profile.reloadCommands
            commandTemplatesConfirmed = profile.templatesVerified
            lastChangedForPersistence = emptyMap()
            previousUptimeSeconds = null
            client = TelnetClient(node.host, node.port, node.username, vault.get(id).orEmpty())
            _state.value = _state.value.copy(activeNodeId = id, connected = false, config = emptyMap(), pending = emptyMap(), error = null, showSecrets = false, bootProfile = bootProfiles.get(id))
            startMonitoring()
        }
    }

    fun refresh() {
        viewModelScope.launch { refreshNow() }
    }

    private suspend fun refreshNow() {
        val active = client ?: return
        val selectedNode = _state.value.nodes.firstOrNull { it.id == _state.value.activeNodeId }
        try {
            val status = active.execute("uptime; free | grep Mem", 15_000)
            if (status.timedOut) throw IllegalStateException("TCP and Telnet login succeeded, but the shell did not return a complete command response within 15 seconds. Partial output: ${status.output.takeLast(300)}")
            val activeNodeId = _state.value.activeNodeId
            val savedUptime = activeNodeId?.let { profiles.get(it).lastObservedUptimeSeconds }
            val currentUptime = parseUptimeSeconds(status.output)
            val rebootDetected = currentUptime != null && (
                (previousUptimeSeconds != null && currentUptime < previousUptimeSeconds!!) ||
                    (previousUptimeSeconds == null && savedUptime != null && currentUptime < savedUptime)
                )
            val config = active.execute("cfm get '.*'", 40_000)
            if (config.timedOut) throw IllegalStateException("Telnet shell is responsive, but cfm get timed out. Partial output: ${config.output.takeLast(500)}")
            if (config.exitCode != 0) throw IllegalStateException("cfm get exited with ${config.exitCode}: ${config.output.takeLast(500)}")
            var parsedConfig = ConfigParser.parse(config.output)
            val nodeProfile = activeNodeId?.let(profiles::get)
            val recoveryResults = if (rebootDetected && nodeProfile != null && nodeProfile.templatesVerified) {
                val results = nodeProfile.recoveryValues.map { (key, value) ->
                    if (parsedConfig[key] == value) {
                        "$key: already persisted"
                    } else {
                        val command = nodeProfile.setTemplate.replace("{k}", ConfigParser.shellQuote(key))
                            .replace("{v}", ConfigParser.shellQuote(value))
                        val set = active.execute(command, 20_000)
                        val read = active.execute("cfm get ${ConfigParser.shellQuote("^$key$")}", 15_000)
                        val actual = ConfigParser.parse(read.output)[key] ?: read.output.trim()
                        "$key: ${if (set.exitCode == 0 && actual == value) "reapplied" else "REAPPLY FAILED"}"
                    }
                }
                if (results.any { it.endsWith("reapplied") }) {
                    if (nodeProfile.commitTemplate.isNotBlank()) active.execute(nodeProfile.commitTemplate, 30_000)
                    nodeProfile.reloadCommands.forEach { active.execute(it, 40_000) }
                    val refreshed = active.execute("cfm get '.*'", 40_000)
                    if (refreshed.exitCode == 0) parsedConfig = ConfigParser.parse(refreshed.output)
                }
                results
            } else if (rebootDetected && nodeProfile?.recoveryValues?.isNotEmpty() == true) {
                listOf("Recovery values skipped: command templates are not verified.")
            } else emptyList()
            val rebootCommands = if (rebootDetected && activeNodeId != null) bootProfiles.get(activeNodeId) else emptyList()
            val replayResults = if (rebootCommands.isNotEmpty()) rebootCommands.map { item ->
                val result = active.execute(item.command, 20_000)
                "${item.label}: exit ${result.exitCode}"
            } else emptyList()
            val monitor = active.execute(
                "echo __PROC_NET_DEV__; cat /proc/net/dev; echo __ROUTES__; route -n 2>/dev/null; echo __BRIDGES__; brctl show 2>/dev/null; echo __STATIONS__; for p in /proc/wlan0/sta_info /proc/wlan1/sta_info; do [ -r \$p ] && echo \$p && cat \$p; done",
                20_000
            )
            val interfaceRows = InterfaceMonitorParser.parseProcNetDev(
                monitor.output.substringAfter("__PROC_NET_DEV__").substringBefore("__ROUTES__")
            )
            val formattedInterfaces = interfaceRows.joinToString("\n") { row ->
                "${row.name}: RX ${InterfaceMonitorParser.formatBytes(row.rxBytes)} (${row.rxPackets} packets, ${row.rxErrors} errors) | TX ${InterfaceMonitorParser.formatBytes(row.txBytes)} (${row.txPackets} packets, ${row.txErrors} errors)"
            }
            if (currentUptime != null) {
                previousUptimeSeconds = currentUptime
                activeNodeId?.let { id ->
                    val profile = profiles.get(id)
                    profiles.save(id, profile.copy(lastObservedUptimeSeconds = currentUptime))
                }
            }
            _state.value = _state.value.copy(
                connected = true,
                config = parsedConfig,
                status = status.output + (if (rebootDetected) "\nRouter reboot detected." else "") +
                    recoveryResults.joinToString("\n", prefix = if (recoveryResults.isEmpty()) "" else "\nConfig recovery:\n") +
                    replayResults.joinToString("\n", prefix = if (replayResults.isEmpty()) "" else "\nBoot profile replay:\n"),
                monitorOutput = formattedInterfaces + "\n\n" + monitor.output.substringAfter("__ROUTES__").take(5_000),
                bootProfile = activeNodeId?.let(bootProfiles::get) ?: emptyList(),
                error = null,
                showSecrets = false
            )
        } catch (e: Exception) {
            val endpoint = selectedNode?.let { "${it.name} (${it.host}:${it.port})" } ?: "selected node"
            _state.value = _state.value.copy(connected = false, error = "Connection to $endpoint failed: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun startMonitoring() {
        monitorJob?.cancel()
        monitorJob = viewModelScope.launch {
            while (isActive) {
                refreshNow()
                delay(10_000)
            }
        }
    }

    fun metadataFor(key: String, value: String): KeyMetadata = schema.metadata(key, value)

    fun setPending(key: String, value: String) {
        val pending = _state.value.pending.toMutableMap()
        if (_state.value.config[key] == value) pending.remove(key) else pending[key] = value
        _state.value = _state.value.copy(pending = pending)
    }

    fun previewChanges() {
        val changes = _state.value.pending
        val current = _state.value.config
        val diff = changes.map { (key, value) ->
            val old = if (ConfigParser.secretKeys(mapOf(key to "" )).isNotEmpty()) "••••" else current[key] ?: "<missing>"
            val new = if (ConfigParser.secretKeys(mapOf(key to "" )).isNotEmpty()) "••••" else value
            "$key: $old → $new"
        }.joinToString("\n")
        _state.value = _state.value.copy(diagnostics = if (diff.isBlank()) "No pending changes." else diff)
    }

    fun confirmMeshOperation(typedText: String) {
        val expected = pendingMeshConfirmation
        if (expected != null && typedText == "APPLY MESH CHANGE") {
            meshConfirmed = true
            pendingMeshConfirmation = expected
            _state.value = _state.value.copy(meshConfirmationRequired = false, diagnostics = "Typed confirmation recorded for the next coordinated all-node transaction.", error = null)
        } else {
            _state.value = _state.value.copy(error = "Mesh confirmation did not match.")
        }
    }

    fun saveChanges(commit: Boolean = true) {
        viewModelScope.launch {
            val active = client ?: return@launch
            val requestedChanges = _state.value.pending
            if (requestedChanges.isEmpty()) return@launch
            val changes = schema.expandChanges(requestedChanges, _state.value.config)
            val invalid = ConfigParser.validate(changes)
            if (invalid.isNotEmpty()) {
                _state.value = _state.value.copy(error = "Rejected invalid keys/values: ${invalid.joinToString()}")
                return@launch
            }
            if (!commandTemplatesConfirmed) {
                _state.value = _state.value.copy(error = "Run syntax detection and explicitly save verified set/commit/reload templates for this node in Setup before writing.")
                return@launch
            }
            if (changes.keys.any { it.contains("mesh", true) || it == "sys.role" || it == "sys.mode" }) {
                _state.value = _state.value.copy(error = "Mesh identity and system-role changes require the all-node workflow; sys.role/sys.mode remain read-only.")
                return@launch
            }
            val danger = changes.keys.filter(schema::isDangerous)
            if (danger.isNotEmpty()) {
                _state.value = _state.value.copy(error = "Danger-tier keys are blocked in single-node mode: ${danger.joinToString()}")
                return@launch
            }
            try {
                val before = active.execute("cfm get '.*'", 40_000)
                check(before.exitCode == 0) { "Could not capture pre-change configuration" }
                val beforeValues = ConfigParser.parse(before.output)
                val activeNodeId = _state.value.activeNodeId ?: return@launch
                val backupId = backupDao.insert(BackupEntity(
                    nodeId = activeNodeId,
                    encryptedConfig = BackupCipher.encrypt(before.output),
                    label = "Pre-change automatic backup"
                ))
                val profile = profiles.get(activeNodeId)
                check(profile.templatesVerified) { "Verify and save command templates before restoring a backup." }
                val adapter = object : ConfigNodeClient {
                    override val nodeId: Long = activeNodeId
                    override val isMain = false
                    override suspend fun readAll() = beforeValues
                    override suspend fun write(key: String, value: String): Boolean {
                        val command = profile.setTemplate.replace("{k}", ConfigParser.shellQuote(key))
                            .replace("{v}", ConfigParser.shellQuote(value))
                        return active.execute(command, 20_000).exitCode == 0
                    }
                    override suspend fun readKey(key: String): String? {
                        val result = active.execute("cfm get ${ConfigParser.shellQuote("^$key$")}", 15_000)
                        return ConfigParser.parse(result.output)[key] ?: result.output.trim().takeIf { it.isNotEmpty() && '=' !in it }
                    }
                    override suspend fun commit(): Boolean =
                        !commit || profile.commitTemplate.isBlank() || active.execute(profile.commitTemplate, 30_000).exitCode == 0
                    override suspend fun reload(): Boolean {
                        if (!commit) return true
                        for (command in profile.reloadCommands) {
                            if (command.contains('\n') || command.contains('\r')) return false
                            if (active.execute(command, 40_000).exitCode != 0) return false
                        }
                        return true
                    }
                }
                val result = MultiNodeTransactionCoordinator().apply(listOf(adapter), changes)
                if (result.success) {
                    lastChangedForPersistence = changes
                    profiles.save(activeNodeId, profile.copy(volatileKeys = profile.volatileKeys - changes.keys))
                    _state.value = _state.value.copy(
                        pending = emptyMap(),
                        lastBackupId = backupId,
                        transactionReport = result.message,
                        diagnostics = "Every key was read-back verified. Automatic pre-change backup #$backupId saved."
                    )
                } else {
                    _state.value = _state.value.copy(
                        lastBackupId = backupId,
                        transactionReport = result.message + "\n" + result.results.joinToString("\n") { it.detail },
                        error = if (result.rollbackComplete) "Write failed; original configuration was restored." else "Write failed and rollback was incomplete. Inspect router immediately."
                    )
                }
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = "Save failed before completion: ${e.message}")
            }
        }
    }

    fun applyChangesToAllNodes() {
        viewModelScope.launch {
            val requestedChanges = _state.value.pending
            if (requestedChanges.isEmpty()) return@launch
            val changes = schema.expandChanges(requestedChanges, _state.value.config)
            val invalid = ConfigParser.validate(changes)
            if (invalid.isNotEmpty()) {
                _state.value = _state.value.copy(error = "Rejected invalid keys/values: ${invalid.joinToString()}")
                return@launch
            }
            if (changes.keys.any { it == "sys.role" || it == "sys.mode" }) {
                _state.value = _state.value.copy(error = "sys.role and sys.mode are observation-only and cannot be changed.")
                return@launch
            }
            val meshKeys = changes.keys.filter { it.contains("mesh", true) }
            val requiredMeshConfirmation = meshKeys.sorted().joinToString(",")
            if (meshKeys.isNotEmpty() && (!meshConfirmed || pendingMeshConfirmation != requiredMeshConfirmation)) {
                pendingMeshConfirmation = requiredMeshConfirmation
                meshConfirmed = false
                _state.value = _state.value.copy(meshConfirmationRequired = true, error = "Mesh settings affect shared node identity/radio state. Confirm this exact key set before applying to all nodes.")
                return@launch
            }
            meshConfirmed = false
            pendingMeshConfirmation = null
            _state.value = _state.value.copy(transactionBusy = true, transactionReport = "Connecting to all nodes and taking encrypted backups…")
            val connected = mutableListOf<TelnetClient>()
            try {
                val allNodes = nodeDao.observeNodes().first()
                require(allNodes.size >= 2) { "At least two configured nodes are required." }
                val adapters = allNodes.map { node ->
                    val password = vault.get(node.id) ?: throw IllegalStateException("Missing stored credentials for ${node.name}")
                    val telnet = TelnetClient(node.host, node.port, node.username, password)
                    connected += telnet
                    val profile = profiles.get(node.id)
                    check(profile.templatesVerified) { "Command templates are not verified for ${node.name}. Select that node, verify syntax and save its templates first." }
                    object : ConfigNodeClient {
                        override val nodeId: Long = node.id
                        override val isMain: Boolean = node.isMainOverride == true
                        private var snapshotTaken = false
                        override suspend fun readAll(): Map<String, String> {
                            val result = telnet.execute("cfm get '.*'", 40_000)
                            check(result.exitCode == 0) { "Node ${node.name}: cfm get failed" }
                            val values = ConfigParser.parse(result.output)
                            if (!snapshotTaken) {
                                backupDao.insert(BackupEntity(
                                    nodeId = node.id,
                                    encryptedConfig = BackupCipher.encrypt(result.output),
                                    label = "Pre-transaction automatic backup"
                                ))
                                snapshotTaken = true
                            }
                            return values
                        }
                        override suspend fun write(key: String, value: String): Boolean {
                            val command = profile.setTemplate.replace("{k}", ConfigParser.shellQuote(key))
                                .replace("{v}", ConfigParser.shellQuote(value))
                            return telnet.execute(command, 20_000).exitCode == 0
                        }
                        override suspend fun readKey(key: String): String? {
                            val result = telnet.execute("cfm get ${ConfigParser.shellQuote("^$key$")}", 15_000)
                            return ConfigParser.parse(result.output)[key]
                                ?: result.output.trim().takeIf { it.isNotEmpty() && '=' !in it }
                        }
                        override suspend fun commit(): Boolean =
                            profile.commitTemplate.isBlank() || telnet.execute(profile.commitTemplate, 30_000).exitCode == 0
                        override suspend fun reload(): Boolean {
                            for (command in profile.reloadCommands) {
                                if (command.contains('\n') || command.contains('\r')) return false
                                if (telnet.execute(command, 40_000).exitCode != 0) return false
                            }
                            return true
                        }
                    }
                }
                val forbidden = changes.keys.filter {
                    (schema.isDangerous(it) && !it.contains("mesh", true)) || it == "sys.role" || it == "sys.mode"
                }
                require(forbidden.isEmpty()) { "Danger-tier keys blocked: ${forbidden.joinToString()}" }
                val result = MultiNodeTransactionCoordinator().apply(adapters, changes)
                _state.value = _state.value.copy(
                    transactionBusy = false,
                    transactionReport = result.message + "\n" + result.results.joinToString("\n") {
                        "Node ${it.nodeId}: ${it.detail}"
                    }
                )
                if (result.success) {
                    lastChangedForPersistence = changes
                    allNodes.forEach { node ->
                        val profile = profiles.get(node.id)
                        profiles.save(node.id, profile.copy(volatileKeys = profile.volatileKeys - changes.keys))
                    }
                    _state.value = _state.value.copy(pending = emptyMap())
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(transactionBusy = false, transactionReport = "All-node operation aborted: ${e.message}")
            } finally {
                connected.forEach { runCatching { it.close() } }
                if (_state.value.transactionBusy) _state.value = _state.value.copy(transactionBusy = false)
                refresh()
            }
        }
    }

    fun requestSecretReveal(activity: FragmentActivity) {
        val manager = BiometricManager.from(activity)
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            _state.value = _state.value.copy(error = "Configure device lock or strong biometrics before revealing router credentials.")
            return
        }
        val prompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    _state.value = _state.value.copy(showSecrets = true, error = null)
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    _state.value = _state.value.copy(showSecrets = false, error = "Authentication cancelled: $errString")
                }
                override fun onAuthenticationFailed() {
                    _state.value = _state.value.copy(showSecrets = false, error = "Authentication failed. Secrets remain masked.")
                }
            })
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Reveal router credentials")
            .setSubtitle("Authenticate to view passwords stored on this device")
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }

    fun maskSecrets() {
        _state.value = _state.value.copy(showSecrets = false)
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
        viewModelScope.launch {
            try {
                val usage = client?.execute("cfm 2>&1", 15_000)
                val help = client?.execute("cfm --help 2>&1", 15_000)
                _state.value = _state.value.copy(diagnostics = "cfm exit=${usage?.exitCode}\n${usage?.output}\n\ncfm --help exit=${help?.exitCode}\n${help?.output}")
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = e.message)
            }
        }
    }

    fun saveCommandSettings(set: String, commit: String, reload: List<String>) {
        if (!set.contains("{k}") || !set.contains("{v}")) {
            _state.value = _state.value.copy(error = "Set template must contain {k} and {v}.")
            return
        }
        if (listOf(set, commit).any { it.contains('\n') || it.contains('\r') }) {
            _state.value = _state.value.copy(error = "Command templates must be single-line commands.")
            return
        }
        setTemplate = set
        commitTemplate = commit
        reloadCommands = reload.filter(String::isNotBlank).filterNot { it.contains('\n') || it.contains('\r') }
        commandTemplatesConfirmed = true
        _state.value.activeNodeId?.let { nodeId ->
            profiles.save(nodeId, profiles.get(nodeId).copy(
                setTemplate = setTemplate, commitTemplate = commitTemplate, reloadCommands = reloadCommands,
                templatesVerified = true
            ))
        }
        _state.value = _state.value.copy(diagnostics = "Command templates saved for this node.")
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

    fun restoreLatestBackup() {
        viewModelScope.launch {
            val activeNodeId = _state.value.activeNodeId ?: return@launch
            val active = client ?: return@launch
            try {
                val backup = backupDao.observeBackups(activeNodeId).first().firstOrNull()
                    ?: throw IllegalStateException("No backup exists for this node.")
                val previous = ConfigParser.parse(BackupCipher.decrypt(backup.encryptedConfig))
                val currentResult = active.execute("cfm get '.*'", 40_000)
                check(currentResult.exitCode == 0) { "Could not read current configuration." }
                val current = ConfigParser.parse(currentResult.output)
                backupDao.insert(BackupEntity(
                    nodeId = activeNodeId,
                    encryptedConfig = BackupCipher.encrypt(currentResult.output),
                    label = "Pre-restore automatic backup"
                ))
                val skip = Regex("current_power|stamp|serial|ifname|\\.ssidnum|\\.ssid_max", RegexOption.IGNORE_CASE)
                val restore = previous.filter { (key, value) ->
                    key in current && current[key] != value && !skip.containsMatchIn(key) &&
                        !key.contains("mesh", true) && key != "sys.role" && key != "sys.mode" &&
                        !schema.isDangerous(key)
                }
                check(restore.isNotEmpty()) { "No safe, differing keys were found in the latest backup." }
                val profile = profiles.get(activeNodeId)
                val adapter = object : ConfigNodeClient {
                    override val nodeId: Long = activeNodeId
                    override val isMain = false
                    override suspend fun readAll() = current
                    override suspend fun write(key: String, value: String): Boolean {
                        val command = profile.setTemplate.replace("{k}", ConfigParser.shellQuote(key))
                            .replace("{v}", ConfigParser.shellQuote(value))
                        return active.execute(command, 20_000).exitCode == 0
                    }
                    override suspend fun readKey(key: String): String? {
                        val result = active.execute("cfm get ${ConfigParser.shellQuote("^$key$")}", 15_000)
                        return ConfigParser.parse(result.output)[key] ?: result.output.trim().takeIf { it.isNotEmpty() && '=' !in it }
                    }
                    override suspend fun commit() = profile.commitTemplate.isBlank() ||
                        active.execute(profile.commitTemplate, 30_000).exitCode == 0
                    override suspend fun reload(): Boolean {
                        for (command in profile.reloadCommands) if (active.execute(command, 40_000).exitCode != 0) return false
                        return true
                    }
                }
                val result = MultiNodeTransactionCoordinator().apply(listOf(adapter), restore)
                _state.value = _state.value.copy(
                    transactionReport = "Restore from backup #" + backup.id + ": " + result.message,
                    error = if (result.success) null else if (result.rollbackComplete) "Restore failed; pre-restore configuration was recovered." else "Restore and automatic rollback both need inspection."
                )
                refresh()
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = "Restore failed: ${e.message}")
            }
        }
    }

    fun saveBootProfile(command: String, undoCommand: String, label: String) {
        val nodeId = _state.value.activeNodeId
        if (nodeId == null || command.isBlank() || undoCommand.isBlank()) {
            _state.value = _state.value.copy(error = "Select a node and provide both apply and undo commands.")
            return
        }
        if (listOf(command, undoCommand).any { it.contains('\n') || it.contains('\r') || it.length > 2000 }) {
            _state.value = _state.value.copy(error = "Boot profile commands must be single-line and under 2000 characters.")
            return
        }
        val forbidden = listOf("/dev/mtd", "flash_erase", "mpp_upgrade", "tendaupload", "mkfs", "dd if=", "rm -rf")
        if (listOf(command, undoCommand).any { line -> forbidden.any { line.contains(it, true) } }) {
            _state.value = _state.value.copy(error = "Boot profiles cannot contain flash, firmware-upgrade, filesystem-format or destructive filesystem commands.")
            return
        }
        bootProfiles.add(nodeId, VolatileCommand(command, undoCommand, label.ifBlank { command }))
        _state.value = _state.value.copy(bootProfile = bootProfiles.get(nodeId), diagnostics = "Volatile boot command saved locally for this node.")
    }

    fun runBootProfileUndo(index: Int) {
        viewModelScope.launch {
            val nodeId = _state.value.activeNodeId ?: return@launch
            val item = bootProfiles.get(nodeId).getOrNull(index) ?: return@launch
            runCatching { client?.execute(item.undoCommand, 20_000) }
            bootProfiles.remove(nodeId, index)
            _state.value = _state.value.copy(bootProfile = bootProfiles.get(nodeId), diagnostics = "Undo command sent and boot profile entry removed.")
        }
    }

    fun testPersistence() {
        val expected = lastChangedForPersistence
        val nodeId = _state.value.activeNodeId
        if (expected.isEmpty() || nodeId == null) {
            _state.value = _state.value.copy(error = "Save at least one successfully verified key before starting a persistence test.")
            return
        }
        rebootExpectedValues = expected
        rebootExpectedNodeId = nodeId
        val profile = profiles.get(nodeId)
        profiles.save(nodeId, profile.copy(recoveryValues = profile.recoveryValues + expected))
        _state.value = _state.value.copy(diagnostics = "Persistence verification armed for " + expected.size + " key(s). Recovery values are stored locally and will be reapplied after a detected reboot.")
    }

    fun verifyPersistenceAfterReconnect() {
        viewModelScope.launch {
            val active = client ?: return@launch
            val nodeId = _state.value.activeNodeId ?: return@launch
            val storedRecovery = profiles.get(nodeId).recoveryValues
            val expected = if (rebootExpectedNodeId == nodeId && rebootExpectedValues.isNotEmpty()) rebootExpectedValues else storedRecovery
            if (expected.isEmpty()) {
                _state.value = _state.value.copy(error = "No persistence test or saved recovery values exist for this node.")
                return@launch
            }
            val results = expected.map { (key, value) ->
                val output = active.execute("cfm get ${ConfigParser.shellQuote("^$key$")}", 15_000).output
                val actual = ConfigParser.parse(output)[key] ?: output.trim().takeIf { it.isNotEmpty() && '=' !in it }
                val survived = actual == value
                if (!survived) profiles.markVolatile(nodeId, key)
                "${if (survived) "MATCHED AFTER REBOOT" else "MISMATCH / RECOVERY VALUE RETAINED"} $key"
            }
            _state.value = _state.value.copy(diagnostics = results.joinToString("\\n"))
            lastChangedForPersistence = emptyMap()
            rebootExpectedValues = emptyMap()
            rebootExpectedNodeId = null
        }
    }

    private fun parseUptimeSeconds(output: String): Long? {
        val match = Regex("up\\s+(?:(\\d+) days?,\\s*)?(?:(\\d+):(\\d+)|(?:(\\d+) min))").find(output)
            ?: return null
        return (match.groupValues[1].toLongOrNull() ?: 0L) * 86400 +
            (match.groupValues[2].toLongOrNull() ?: 0L) * 3600 +
            (match.groupValues[3].toLongOrNull() ?: 0L) * 60 +
            (match.groupValues[4].toLongOrNull() ?: 0L) * 60
    }

    fun reboot() {
        viewModelScope.launch {
            val nodeId = _state.value.activeNodeId ?: return@launch
            val node = nodeDao.getNode(nodeId) ?: return@launch
            var beforeUptime = previousUptimeSeconds
            if (beforeUptime == null) {
                beforeUptime = try { client?.execute("uptime", 5_000)?.output?.let(::parseUptimeSeconds) } catch (_: Exception) { null }
            }
            _state.value = _state.value.copy(connected = false, status = "Sending reboot and waiting for the node to return…")
            runCatching { client?.execute("reboot", 3_000) }
            client?.close()
            var recovered: TelnetClient? = null
            var lastError = "No response yet"
            for (attempt in 1..90) {
                delay(2_000)
                val candidate = TelnetClient(node.host, node.port, node.username, vault.get(nodeId).orEmpty(), connectTimeoutMs = 2_500, loginTimeoutMs = 3_000)
                try {
                    val probe = candidate.execute("uptime", 5_000)
                    val probedUptime = parseUptimeSeconds(probe.output)
                    if (probe.exitCode == 0 && (beforeUptime == null || probedUptime == null || probedUptime < beforeUptime)) {
                        val config = candidate.execute("cfm get '.*'", 25_000)
                        check(config.exitCode == 0) { "Router shell returned but cfm is not ready" }
                        recovered = candidate
                        break
                    }
                    lastError = if (beforeUptime != null && probedUptime != null && probedUptime >= beforeUptime) "Router has not restarted yet" else probe.output
                    candidate.close()
                } catch (e: Exception) {
                    lastError = e.message ?: "Connection failed"
                    candidate.close()
                }
                _state.value = _state.value.copy(status = "Waiting for router… attempt $attempt/90")
            }
            val recoveredClient = recovered
            if (recoveredClient == null) {
                _state.value = _state.value.copy(connected = false, error = "Automatic recovery timed out: $lastError")
                return@launch
            }
            client?.close()
            client = recoveredClient
            val config = recoveredClient.execute("cfm get '.*'", 25_000)
            var values = ConfigParser.parse(config.output)
            val nodeProfile = profiles.get(nodeId)
            val recovery = if (nodeProfile.templatesVerified) nodeProfile.recoveryValues.map { (key, value) ->
                if (values[key] == value) "$key: already persisted" else {
                    val command = nodeProfile.setTemplate.replace("{k}", ConfigParser.shellQuote(key))
                        .replace("{v}", ConfigParser.shellQuote(value))
                    val set = recoveredClient.execute(command, 20_000)
                    val read = recoveredClient.execute("cfm get ${ConfigParser.shellQuote("^$key$")}", 15_000)
                    val actual = ConfigParser.parse(read.output)[key] ?: read.output.trim()
                    "$key: ${if (set.exitCode == 0 && actual == value) "reapplied" else "REAPPLY FAILED"}"
                }
            } else emptyList()
            if (recovery.any { it.endsWith("reapplied") }) {
                if (nodeProfile.commitTemplate.isNotBlank()) recoveredClient.execute(nodeProfile.commitTemplate, 30_000)
                nodeProfile.reloadCommands.forEach { recoveredClient.execute(it, 40_000) }
                val refreshed = recoveredClient.execute("cfm get '.*'", 40_000)
                if (refreshed.exitCode == 0) values = ConfigParser.parse(refreshed.output)
            }
            val profile = bootProfiles.get(nodeId)
            val replay = profile.map { item ->
                val result = runCatching { recoveredClient.execute(item.command, 20_000) }
                "${item.label}: ${if (result.getOrNull()?.exitCode == 0) "applied" else "FAILED"}"
            }
            _state.value = _state.value.copy(
                connected = true,
                config = values,
                bootProfile = profile,
                status = "Router recovered automatically.\n" + recovery.joinToString("\n") + replay.joinToString("\n", prefix = if (replay.isEmpty()) "" else "\nBoot profile replay:\n"),
                error = null
            )
            previousUptimeSeconds = null
            profiles.save(nodeId, profiles.get(nodeId).copy(lastObservedUptimeSeconds = null))
            if (rebootExpectedValues.isNotEmpty() || profiles.get(nodeId).recoveryValues.isNotEmpty()) verifyPersistenceAfterReconnect()
            startMonitoring()
        }
    }

    override fun onCleared() {
        client?.close()
        database.close()
        super.onCleared()
    }
}

/** AES-GCM encrypts backup contents locally; backup blobs are never logged. */
private object BackupCipher {
    private fun key(): javax.crypto.SecretKey {
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "opentenda_backup_key"
        return if (keyStore.containsAlias(alias)) keyStore.getKey(alias, null) as javax.crypto.SecretKey
        else {
            val generator = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(android.security.keystore.KeyGenParameterSpec.Builder(
                alias,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
            ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generator.generateKey()
        }
    }

    fun encrypt(clearText: String): String {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(clearText.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): String {
        val data = android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
        require(data.size > 12) { "Backup payload is invalid" }
        val iv = data.copyOfRange(0, 12)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, iv))
        return cipher.doFinal(data.copyOfRange(12, data.size)).toString(Charsets.UTF_8)
    }
}

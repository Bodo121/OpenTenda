package dev.bodo121.opentenda.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dev.bodo121.opentenda.network.CommandResult
import dev.bodo121.opentenda.network.TelnetClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CredentialVault(context: Context) {
    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "opentenda_credentials",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun put(nodeId: Long, password: String) {
        prefs.edit().putString("node_$nodeId", password).apply()
    }

    fun get(nodeId: Long): String? = prefs.getString("node_$nodeId", null)

    fun remove(nodeId: Long) {
        prefs.edit().remove("node_$nodeId").apply()
    }
}

data class WriteResult(val key: String, val expected: String, val actual: String?, val success: Boolean, val output: String)
data class ConfigSnapshot(val values: Map<String, String>, val raw: String, val capturedAt: Long = System.currentTimeMillis())

class RouterRepository(private val telnet: TelnetClient, private val setTemplate: String, private val commitTemplate: String) {
    suspend fun detectSyntax(): Pair<CommandResult, CommandResult> {
        val usage = telnet.execute("cfm", 15_000)
        val help = telnet.execute("cfm --help 2>&1", 15_000)
        return usage to help
    }

    suspend fun readAll(): ConfigSnapshot {
        val result = telnet.execute("cfm get '.*'", 40_000)
        if (result.exitCode != 0) throw IllegalStateException("cfm get failed: ${result.output}")
        return ConfigSnapshot(ConfigParser.parse(result.output), result.output)
    }

    suspend fun readKey(key: String): String? {
        require(key.matches(Regex("^[A-Za-z0-9_.@-]{1,90}$")))
        val result = telnet.execute("cfm get ${ConfigParser.shellQuote("^$key$")}", 15_000)
        val parsed = ConfigParser.parse(result.output)
        return parsed[key] ?: result.output.trim().takeIf { it.isNotEmpty() && '=' !in it }
    }

    suspend fun backup(): ConfigSnapshot = readAll()

    suspend fun write(changes: Map<String, String>, commit: Boolean = true): List<WriteResult> {
        val invalid = ConfigParser.validate(changes)
        require(invalid.isEmpty()) { "Invalid key/value(s): ${invalid.joinToString()}" }
        val results = mutableListOf<WriteResult>()
        for ((key, value) in changes) {
            val command = setTemplate
                .replace("{k}", ConfigParser.shellQuote(key))
                .replace("{v}", ConfigParser.shellQuote(value))
            val setResult = telnet.execute(command)
            val actual = readKey(key)
            results += WriteResult(key, value, actual, actual == value && setResult.exitCode == 0, setResult.output)
        }
        if (commit && commitTemplate.isNotBlank()) telnet.execute(commitTemplate)
        return results
    }

    suspend fun restore(backup: Map<String, String>, current: Map<String, String>): List<WriteResult> {
        val skip = Regex("""current_power|stamp|serial|ifname|\\.ssidnum|\\.ssid_max""", RegexOption.IGNORE_CASE)
        val diff = backup.filter { (key, value) -> current[key] != value && !skip.containsMatchIn(key) }
        return write(diff)
    }

    suspend fun status(): String = telnet.execute(
        "uptime; free | grep Mem; for i in wlan0 wlan0-va0 wlan1; do echo clients \$i $(grep -c addr /proc/\$i/sta_info 2>/dev/null); done",
        20_000
    ).output

    suspend fun reboot() {
        telnet.execute("reboot", 5_000)
    }

    suspend fun runConsole(command: String): CommandResult = withContext(Dispatchers.IO) {
        telnet.execute(command.take(2_000), 40_000)
    }
}

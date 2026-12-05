package dev.bodo121.opentenda.data

import dev.bodo121.opentenda.network.TelnetClient

data class PersistenceResult(val key: String, val expected: String, val actual: String?, val persisted: Boolean)
data class HookCandidate(val name: String, val command: String, val verified: Boolean = false, val enabled: Boolean = false)

/**
 * The persistent partition details are supplied by the device owner, but this manager
 * never writes /dev/mtd*. It only stages scripts in the documented mounted directory.
 */
class PersistenceManager(private val telnet: TelnetClient) {
    suspend fun findApplyCommandStrings(): String {
        val candidates = listOf("/bin/cfm", "/bin/cfmd", "/bin/confcli", "/bin/netctrl", "/lib/libcm.so")
        val paths = candidates.joinToString(" ")
        val preferred = telnet.execute("grep -a -o 'netctrl [A-Za-z0-9_]*?op=[A-Za-z0-9_,=]*' $paths 2>/dev/null", 20_000)
        if (preferred.exitCode == 0 && preferred.output.isNotBlank()) return preferred.output
        return telnet.execute("grep -a 'netctrl' $paths 2>/dev/null", 20_000).output
    }

    suspend fun testRebootPersistence(changed: Map<String, String>, beforeReboot: suspend () -> Unit,
                                      reboot: suspend () -> Unit, reconnect: suspend () -> Unit): List<PersistenceResult> {
        beforeReboot()
        reboot()
        reconnect()
        return changed.map { (key, expected) ->
            val actual = readKey(key)
            PersistenceResult(key, expected, actual, actual == expected)
        }
    }

    private suspend fun readKey(key: String): String? {
        val command = "cfm get ${ConfigParser.shellQuote("^$key$")}"
        val output = telnet.execute(command, 15_000).output
        return ConfigParser.parse(output)[key] ?: output.trim().takeIf { it.isNotEmpty() && '=' !in it }
    }

    suspend fun stageExperimentalBootScript(script: String): String {
        require(script.length <= 8_000)
        require(!script.contains("/dev/mtd") && !script.contains("flash_erase") &&
            !script.contains("mpp_upgrade") && !script.contains("tendaupload") &&
            !Regex("(^|[;&| ])flash([;&| ]|$)").containsMatchIn(script)) {
            "Flash access and firmware upgrade commands are prohibited"
        }
        // Only this LOG/JFFS2 mount path is used; no MTD device is opened or written directly.
        val command = "mkdir -p /tmp/log/crash/opentenda 2>/dev/null; cat > /tmp/log/crash/opentenda/boot-test.sh <<'OTENDASCRIPT'\n$script\nOTENDASCRIPT; chmod 700 /tmp/log/crash/opentenda/boot-test.sh"
        val result = telnet.execute(command, 15_000)
        return "exit=${result.exitCode}\n${result.output}"
    }

    suspend fun checkBootScriptExecution(): String {
        return telnet.execute("ls -l /tmp/log/crash/opentenda; cat /tmp/log/crash/opentenda/boot-test.result 2>/dev/null; ps", 15_000).output
    }

    fun hookCandidates(): List<HookCandidate> = listOf(
        HookCandidate("mdev hotplug rule", "inspect mdev configuration and test a temporary hotplug action"),
        HookCandidate("cfm command-valued key", "search keys and /etc for values that are executed as commands")
    )
}

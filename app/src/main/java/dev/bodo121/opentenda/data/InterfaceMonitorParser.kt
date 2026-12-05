package dev.bodo121.opentenda.data

data class InterfaceCounters(
    val name: String,
    val rxBytes: Long,
    val rxPackets: Long,
    val rxErrors: Long,
    val txBytes: Long,
    val txPackets: Long,
    val txErrors: Long
)

object InterfaceMonitorParser {
    fun parseProcNetDev(text: String): List<InterfaceCounters> {
        return text.lineSequence().drop(2).mapNotNull { line ->
            val colon = line.indexOf(':')
            if (colon <= 0) return@mapNotNull null
            val name = line.substring(0, colon).trim()
            val fields = line.substring(colon + 1).trim().split(Regex("\\s+"))
            if (fields.size < 16) return@mapNotNull null
            val values = fields.take(16).map { it.toLongOrNull() ?: return@mapNotNull null }
            InterfaceCounters(
                name = name,
                rxBytes = values[0], rxPackets = values[1], rxErrors = values[2],
                txBytes = values[8], txPackets = values[9], txErrors = values[10]
            )
        }.toList()
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KiB", "MiB", "GiB", "TiB")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return "%.1f %s".format(java.util.Locale.ROOT, value, units[unit])
    }
}

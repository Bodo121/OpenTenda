package dev.bodo121.opentenda.network

data class ParsedShellOutput(val exitCode: Int, val output: String, val timedOut: Boolean = false)

object ShellMarkerParser {
    fun parse(data: String, startMarker: String, endPrefix: String): ParsedShellOutput? {
        val start = Regex("(?m)^" + Regex.escape(startMarker) + "\\r?$").find(data) ?: return null
        val end = Regex("(?m)^" + Regex.escape(endPrefix) + "(\\d+)\\r?$").find(data, start.range.last + 1)
            ?: return null
        var bodyStart = start.range.last + 1
        if (data.getOrNull(bodyStart) == '\n') bodyStart++
        return ParsedShellOutput(
            end.groupValues[1].toIntOrNull() ?: -1,
            data.substring(bodyStart, end.range.first).trimEnd('\n')
        )
    }

    fun timeout(partialOutput: String): ParsedShellOutput =
        ParsedShellOutput(-1, partialOutput + "\n[timed out]", timedOut = true)
}

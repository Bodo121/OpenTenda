package dev.bodo121.opentenda.network

import org.junit.Assert.*
import org.junit.Test

class CommandMarkerParserTest {
    @Test fun exactMarkerLinesAreExtracted() {
        val token = "abc123"
        val output = "shell echo text\nS$token\nresult\nE${token}0\n# "
        val parsed = requireNotNull(ShellMarkerParser.parse(output, "S$token", "E$token"))
        assertEquals(0, parsed.exitCode)
        assertEquals("result", parsed.output)
        assertFalse(parsed.timedOut)
    }

    @Test fun markerSubstringInsideOtherLineIsNotAccepted() {
        val parsed = ShellMarkerParser.parse("prefix Sx\nE x0\n", "Sx", "Ex")
        assertNull(parsed)
    }

    @Test fun incompleteOutputIsReportedAsTimeout() {
        val parsed = ShellMarkerParser.timeout("partial")
        assertEquals(-1, parsed.exitCode)
        assertTrue(parsed.timedOut)
        assertTrue(parsed.output.contains("partial"))
    }
}

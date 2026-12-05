package dev.bodo121.opentenda.data

import org.junit.Assert.*
import org.junit.Test

class InterfaceMonitorParserTest {
    @Test fun parsesProcNetDevCounters() {
        val raw = """
            Inter-| Receive | Transmit
             face |bytes packets errs drop fifo frame compressed multicast|bytes packets errs drop fifo colls carrier compressed
              lo: 100 2 0 0 0 0 0 0 100 2 0 0 0 0 0 0
            wlan0: 2048 20 1 0 0 0 0 0 4096 30 2 0 0 0 0 0
        """.trimIndent()
        val rows = InterfaceMonitorParser.parseProcNetDev(raw)
        assertEquals(2, rows.size)
        val wifi = rows.first { it.name == "wlan0" }
        assertEquals(2048L, wifi.rxBytes)
        assertEquals(4096L, wifi.txBytes)
        assertEquals(1L, wifi.rxErrors)
        assertEquals(2L, wifi.txErrors)
    }
}

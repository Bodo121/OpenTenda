package dev.bodo121.opentenda.data

import org.junit.Assert.*
import org.junit.Test

class ParserTest {
    @Test fun parsesValuesContainingEquals() {
        assertEquals(mapOf("sys.hostname" to "node=one", "wl2g.ssid0.ssid" to "mesh"),
            ConfigParser.parse("sys.hostname=node=one\nwl2g.ssid0.ssid=mesh\nbad key=x"))
    }

    @Test fun detectsSecretsWithoutReturningValues() {
        val keys = ConfigParser.secretKeys(mapOf("ssid" to "x", "wl2g.ssid0.wpapsk_psk" to "hidden", "wan1.ppoe.password" to "hidden"))
        assertTrue(keys.contains("wl2g.ssid0.wpapsk_psk"))
        assertTrue(keys.contains("wan1.ppoe.password"))
        assertFalse(keys.contains("ssid"))
    }

    @Test fun infersCommonValueTypes() {
        assertEquals(InferredType.TOGGLE, ConfigParser.inferType("1"))
        assertEquals(InferredType.TOGGLE, ConfigParser.inferType("off"))
        assertEquals(InferredType.NUMBER, ConfigParser.inferType("-3"))
        assertEquals(InferredType.STRUCTURED, ConfigParser.inferType("a;b;c"))
        assertEquals(InferredType.TEXT, ConfigParser.inferType("router"))
    }

    @Test fun rejectsControlCharactersAndInvalidNames() {
        assertEquals(listOf("bad key", "safe"), ConfigParser.validate(mapOf("bad key" to "x", "safe" to "x\ny")))
    }

    @Test fun quotesShellValues() {
        assertEquals("'abc'", ConfigParser.shellQuote("abc"))
        assertEquals("'a'\\''b'", ConfigParser.shellQuote("a'b"))
    }

    @Test fun parsesVirtualServerDefensively() {
        val item = VirtualServerRule.parse("1;80;8080;192.168.0.2;tcp;x;Web")
        assertNotNull(item)
        assertEquals("Web", item!!.name)
        assertEquals("1;80;8080;192.168.0.2;tcp;x;Web", item.encode())
        assertNull(VirtualServerRule.parse("not;a;rule"))
    }

    @Test fun parsesStaticDhcpWithTabs() {
        val item = StaticDhcpEntry.parse("1\tAA:BB:CC:DD:EE:FF\t192.168.0.10")
        assertNotNull(item)
        assertEquals("192.168.0.10", item!!.ip)
        assertNull(StaticDhcpEntry.parse("1;AA;192.168.0.10"))
    }

    @Test fun parsesClientRemarkMacPrefix() {
        val item = ClientRemark.parse("aa:bb:cc:dd:ee:ffliving-room")
        assertEquals("LIVING-ROOM", item!!.mac.takeLast(2) + item.name.uppercase().take(0))
        assertEquals("living-room", item.name)
        assertNull(ClientRemark.parse("no-mac-name"))
    }

    @Test fun ranksGatewayAndDhcpEvidenceAboveRoleOnly() {
        val roleOnly = NodeEvidence(nodeId = 1, role = "1")
        val gateway = NodeEvidence(nodeId = 2, hasDhcpServer = true, isDefaultGatewayForOtherNodes = true)
        assertTrue(MainNodeDetector.score(gateway).score > MainNodeDetector.score(roleOnly).score)
        assertEquals(2L, MainNodeDetector.rank(listOf(roleOnly, gateway)).first().evidence.nodeId)
    }
}

package dev.bodo121.opentenda.data

data class NodeEvidence(
    val nodeId: Long,
    val role: String? = null,
    val mode: String? = null,
    val location: String? = null,
    val meshHopCount: Int? = null,
    val wiredPeerCount: Int? = null,
    val bridgePriority: Int? = null,
    val hasDhcpServer: Boolean = false,
    val hasDhcpClient: Boolean = false,
    val hasPann: Boolean = false,
    val isDefaultGatewayForOtherNodes: Boolean = false,
    val wanOnline: Boolean? = null,
    val wanInterfaceUp: Boolean? = null
)

data class ScoredNode(val evidence: NodeEvidence, val score: Int, val reasons: List<String>)

object MainNodeDetector {
    /**
     * Heuristic only. Firmware role values are intentionally not assigned meanings.
     * User confirmation/override must take precedence over this ranking.
     */
    fun score(e: NodeEvidence): ScoredNode {
        var score = 0
        val reasons = mutableListOf<String>()
        if (e.isDefaultGatewayForOtherNodes) { score += 12; reasons += "Default gateway for other configured nodes" }
        if (e.hasDhcpServer) { score += 7; reasons += "DHCP server process detected" }
        if (e.hasDhcpClient) { score -= 2; reasons += "DHCP client process detected" }
        if (e.hasPann) { score += 2; reasons += "PANN process detected" }
        if (e.wanOnline == true) { score += 4; reasons += "WAN reported online" }
        if (e.wanInterfaceUp == true) { score += 2; reasons += "WAN interface is up" }
        e.wiredPeerCount?.let { score += it.coerceAtMost(8); reasons += "$it wired mesh peer(s)" }
        e.bridgePriority?.let { priority ->
            val centrality = ((32768 - priority) / 1024).coerceIn(-4, 8)
            score += centrality
            reasons += "Bridge priority $priority (derived centrality $centrality)"
        }
        e.meshHopCount?.let { hops ->
            val centrality = (4 - hops).coerceIn(-4, 4)
            score += centrality
            reasons += "Mesh route hop count $hops"
        }
        e.role?.let { reasons += "Observed sys.role=$it (mapping unverified)" }
        e.mode?.let { reasons += "Observed sys.mode=$it (mapping unverified)" }
        return ScoredNode(e, score, reasons)
    }

    fun rank(nodes: List<NodeEvidence>): List<ScoredNode> = nodes.map(::score)
        .sortedWith(compareByDescending<ScoredNode> { it.score }.thenBy { it.evidence.nodeId })
}

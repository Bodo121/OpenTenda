package dev.bodo121.opentenda.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class DiscoveredNode(val host: String, val port: Int = 23, val open: Boolean = true)

/**
 * Simple /24 TCP/23 scanner. Android may restrict local-network access on newer
 * target SDKs; callers must show an actionable LAN permission/network message.
 * It only checks reachability and does not attempt login or brute-force credentials.
 */
class NodeScanner(private val timeoutMs: Int = 350) {
    suspend fun scan(ipv4Address: String): List<DiscoveredNode> = withContext(Dispatchers.IO) {
        val bytes = InetAddress.getByName(ipv4Address).address
        require(bytes.size == 4) { "Only IPv4 /24 scanning is supported" }
        val prefix = bytes.take(3).joinToString(".") { (it.toInt() and 0xff).toString() }
        coroutineScope {
            (1..254).map { host ->
                async(Dispatchers.IO) {
                    val address = "$prefix.$host"
                    val socket = Socket()
                    try {
                        socket.connect(InetSocketAddress(address, 23), timeoutMs)
                        DiscoveredNode(address)
                    } catch (_: Exception) {
                        null
                    } finally {
                        runCatching { socket.close() }
                    }
                }
            }.awaitAll().filterNotNull().sortedBy { it.host.substringAfterLast('.').toInt() }
        }
    }
}

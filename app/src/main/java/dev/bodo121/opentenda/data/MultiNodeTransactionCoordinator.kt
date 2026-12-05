package dev.bodo121.opentenda.data

/**
 * Transport abstraction makes the transaction algorithm testable without router hardware.
 * Implementations must serialize commands for each node.
 */
interface ConfigNodeClient {
    val nodeId: Long
    val isMain: Boolean
    suspend fun readAll(): Map<String, String>
    suspend fun write(key: String, value: String): Boolean
    suspend fun readKey(key: String): String?
    suspend fun commit(): Boolean
    suspend fun reload(): Boolean
}

data class NodeTransactionResult(
    val nodeId: Long,
    val staged: Boolean,
    val verified: Boolean,
    val committed: Boolean,
    val rolledBack: Boolean,
    val detail: String
)

data class MultiNodeTransactionResult(
    val success: Boolean,
    val rollbackAttempted: Boolean,
    val rollbackComplete: Boolean,
    val results: List<NodeTransactionResult>,
    val message: String
)

/**
 * Two-phase best-effort configuration transaction:
 * 1. Snapshot every node before any write.
 * 2. Stage values on satellites, then main node.
 * 3. Read back every key on every node.
 * 4. Commit/reload only after all read-backs succeed.
 * 5. On any failure, restore all changed keys from snapshots and verify rollback.
 *
 * Routers do not provide distributed transactions; a power loss can interrupt rollback.
 */
class MultiNodeTransactionCoordinator {
    suspend fun apply(
        clients: List<ConfigNodeClient>,
        changes: Map<String, String>
    ): MultiNodeTransactionResult {
        require(clients.isNotEmpty()) { "No nodes selected" }
        require(changes.isNotEmpty()) { "No changes supplied" }
        require(clients.map { it.nodeId }.distinct().size == clients.size) { "Duplicate node in transaction" }

        val snapshots = linkedMapOf<Long, Map<String, String>>()
        val ordered = clients.sortedBy { if (it.isMain) 1 else 0 }
        try {
            // Complete preflight before writing to any router.
            ordered.forEach { client ->
                val snapshot = client.readAll()
                val missing = changes.keys.filter { it !in snapshot }
                require(missing.isEmpty()) { "Node ${client.nodeId} is missing keys: ${missing.joinToString()}" }
                snapshots[client.nodeId] = snapshot
            }
        } catch (e: Exception) {
            return MultiNodeTransactionResult(false, false, false, emptyList(),
                "Preflight failed; no router was changed: ${e.message}")
        }

        val staged = linkedSetOf<Long>()
        try {
            for (client in ordered) {
                for ((key, value) in changes) {
                    check(client.write(key, value)) { "Node ${client.nodeId}: write rejected for $key" }
                }
                staged += client.nodeId
            }
            for (client in ordered) {
                for ((key, value) in changes) {
                    check(client.readKey(key) == value) { "Node ${client.nodeId}: read-back mismatch for $key" }
                }
            }
            // Commit only after every node has staged and verified every value.
            for (client in ordered) check(client.commit()) { "Node ${client.nodeId}: commit failed" }
            for (client in ordered) check(client.reload()) { "Node ${client.nodeId}: reload failed" }
            return MultiNodeTransactionResult(true, false, false,
                ordered.map { NodeTransactionResult(it.nodeId, true, true, true, false, "Applied and verified") },
                "All nodes applied, verified, committed and reloaded.")
        } catch (failure: Exception) {
            var rollbackComplete = true
            val details = mutableListOf<NodeTransactionResult>()
            for (client in ordered.asReversed()) {
                val snapshot = snapshots[client.nodeId] ?: continue
                var restored = true
                for (key in changes.keys) {
                    val old = snapshot[key] ?: continue
                    val wrote = runCatching { client.write(key, old) }.getOrDefault(false)
                    val readBack = if (wrote) runCatching { client.readKey(key) == old }.getOrDefault(false) else false
                    restored = restored && wrote && readBack
                }
                val committed = runCatching { client.commit() }.getOrDefault(false)
                val reloaded = runCatching { client.reload() }.getOrDefault(false)
                restored = restored && committed && reloaded
                rollbackComplete = rollbackComplete && restored
                details += NodeTransactionResult(client.nodeId, client.nodeId in staged, false,
                    committed && reloaded, restored, if (restored) "Original values restored and verified" else "ROLLBACK INCOMPLETE — inspect this node")
            }
            return MultiNodeTransactionResult(false, true, rollbackComplete, details,
                "Transaction failed: ${failure.message}. " +
                    if (rollbackComplete) "Automatic rollback verified on every node."
                    else "Automatic rollback was incomplete. Keep the network stable and restore from the saved backups.")
        }
    }
}

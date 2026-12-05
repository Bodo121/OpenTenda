package dev.bodo121.opentenda.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MultiNodeTransactionCoordinatorTest {
    private class FakeNode(
        override val nodeId: Long,
        override val isMain: Boolean = false,
        private val failWriteKey: String? = null,
        private val failCommit: Boolean = false
    ) : ConfigNodeClient {
        val values = mutableMapOf("mesh.id" to "old", "wl2g.public.channel" to "6")
        override suspend fun readAll() = values.toMap()
        override suspend fun write(key: String, value: String): Boolean {
            if (key == failWriteKey && value != "old") return false
            values[key] = value
            return true
        }
        override suspend fun readKey(key: String) = values[key]
        override suspend fun commit() = !failCommit
        override suspend fun reload() = true
    }

    @Test fun appliesSatellitesBeforeMainAndVerifiesAllNodes() = runBlocking {
        val satellite = FakeNode(1)
        val main = FakeNode(2, isMain = true)
        val result = MultiNodeTransactionCoordinator().apply(
            listOf(main, satellite), mapOf("mesh.id" to "new")
        )
        assertTrue(result.success)
        assertEquals("new", satellite.values["mesh.id"])
        assertEquals("new", main.values["mesh.id"])
        assertFalse(result.rollbackAttempted)
    }

    @Test fun failedWriteTriggersVerifiedRollbackOnEveryNode() = runBlocking {
        val good = FakeNode(1)
        val failing = FakeNode(2, failWriteKey = "mesh.id")
        val result = MultiNodeTransactionCoordinator().apply(
            listOf(good, failing), mapOf("mesh.id" to "new")
        )
        assertFalse(result.success)
        assertTrue(result.rollbackAttempted)
        assertTrue(result.rollbackComplete)
        assertEquals("old", good.values["mesh.id"])
        assertEquals("old", failing.values["mesh.id"])
    }

    @Test fun failedCommitAlsoRollsBackStagedValues() = runBlocking {
        val good = FakeNode(1)
        val failing = FakeNode(2, failCommit = true)
        val result = MultiNodeTransactionCoordinator().apply(
            listOf(good, failing), mapOf("mesh.id" to "new")
        )
        assertFalse(result.success)
        assertTrue(result.rollbackAttempted)
        assertEquals("old", good.values["mesh.id"])
        assertEquals("old", failing.values["mesh.id"])
    }
}

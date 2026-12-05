package dev.bodo121.opentenda.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class VolatileCommand(val command: String, val undoCommand: String, val label: String)

class BootProfileRepository(context: Context) {
    private val prefs = context.getSharedPreferences("volatile_boot_profiles", Context.MODE_PRIVATE)

    fun get(nodeId: Long): List<VolatileCommand> {
        val raw = prefs.getString("node_$nodeId", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                VolatileCommand(
                    command = item.optString("command"),
                    undoCommand = item.optString("undoCommand"),
                    label = item.optString("label")
                ).takeIf { it.command.isNotBlank() }
            }
        }.getOrDefault(emptyList())
    }

    fun save(nodeId: Long, commands: List<VolatileCommand>) {
        val array = JSONArray()
        commands.forEach { command ->
            array.put(JSONObject()
                .put("command", command.command)
                .put("undoCommand", command.undoCommand)
                .put("label", command.label))
        }
        prefs.edit().putString("node_$nodeId", array.toString()).apply()
    }

    fun add(nodeId: Long, command: VolatileCommand) {
        save(nodeId, get(nodeId) + command)
    }

    fun remove(nodeId: Long, index: Int) {
        save(nodeId, get(nodeId).filterIndexed { i, _ -> i != index })
    }
}

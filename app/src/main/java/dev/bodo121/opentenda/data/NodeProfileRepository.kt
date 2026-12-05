package dev.bodo121.opentenda.data

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject

data class NodeCommandProfile(
    val setTemplate: String = "cfm set {k} {v}",
    val commitTemplate: String = "cfm commit",
    val reloadCommands: List<String> = emptyList(),
    val volatileKeys: Set<String> = emptySet(),
    val mainRoleMapping: Map<String, Boolean> = emptyMap(),
    val templatesVerified: Boolean = false,
    val recoveryValues: Map<String, String> = emptyMap(),
    val lastObservedUptimeSeconds: Long? = null
)

/** Stores only app-local operational preferences. No router secrets are written here. */
class NodeProfileRepository(context: Context) {
    private val masterKey = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
    private val prefs = EncryptedSharedPreferences.create(
        context, "node_profiles_secure_v2", masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun get(nodeId: Long): NodeCommandProfile {
        val raw = prefs.getString("node_$nodeId", null) ?: return NodeCommandProfile()
        return runCatching {
            val obj = JSONObject(raw)
            NodeCommandProfile(
                setTemplate = obj.optString("setTemplate", "cfm set {k} {v}"),
                commitTemplate = obj.optString("commitTemplate", "cfm commit"),
                reloadCommands = obj.optJSONArray("reloadCommands").toStringList(),
                volatileKeys = obj.optJSONArray("volatileKeys").toStringList().toSet(),
                mainRoleMapping = obj.optJSONObject("mainRoleMapping")?.let { roles ->
                    roles.keys().asSequence().associateWith { roles.optBoolean(it) }
                }.orEmpty(),
                templatesVerified = obj.optBoolean("templatesVerified", false),
                recoveryValues = obj.optJSONObject("recoveryValues")?.let { values ->
                    values.keys().asSequence().associateWith { values.optString(it) }
                }.orEmpty(),
                lastObservedUptimeSeconds = if (obj.has("lastObservedUptimeSeconds")) obj.optLong("lastObservedUptimeSeconds") else null
            )
        }.getOrDefault(NodeCommandProfile())
    }

    fun save(nodeId: Long, profile: NodeCommandProfile) {
        val obj = JSONObject()
            .put("setTemplate", profile.setTemplate)
            .put("commitTemplate", profile.commitTemplate)
            .put("reloadCommands", JSONArray(profile.reloadCommands))
            .put("volatileKeys", JSONArray(profile.volatileKeys.toList()))
            .put("templatesVerified", profile.templatesVerified)
        val roles = JSONObject()
        profile.mainRoleMapping.forEach { (role, isMain) -> roles.put(role, isMain) }
        obj.put("mainRoleMapping", roles)
        val recovery = JSONObject()
        profile.recoveryValues.forEach { (key, value) -> recovery.put(key, value) }
        obj.put("recoveryValues", recovery)
        profile.lastObservedUptimeSeconds?.let { obj.put("lastObservedUptimeSeconds", it) }
        prefs.edit().putString("node_$nodeId", obj.toString()).apply()
    }

    fun markVolatile(nodeId: Long, key: String) {
        val profile = get(nodeId)
        save(nodeId, profile.copy(volatileKeys = profile.volatileKeys + key))
    }
}

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    return (0 until length()).map { optString(it) }.filter { it.isNotBlank() }
}

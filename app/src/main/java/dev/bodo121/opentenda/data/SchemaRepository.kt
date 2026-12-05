package dev.bodo121.opentenda.data

import android.content.Context
import org.json.JSONObject

data class KeyMetadata(
    val key: String,
    val label: String,
    val help: String?,
    val type: String,
    val risk: String,
    val minimum: Double?,
    val maximum: Double?,
    val options: List<String>,
    val also: List<String>,
    val maybeInactive: Boolean
)

class SchemaRepository(context: Context) {
    private val schema = context.assets.open("settings_schema.json").bufferedReader().use { it.readText() }
    private val root = JSONObject(schema)
    private val keys = root.optJSONObject("keys") ?: JSONObject()
    private val inactivePrefixes = root.optJSONArray("maybe_inactive_prefixes")
        ?.let { array -> (0 until array.length()).map { array.getString(it) } }.orEmpty()

    fun metadata(key: String, value: String): KeyMetadata {
        val json = keys.optJSONObject(key)
        val inferred = ConfigParser.inferType(value)
        val options = json?.optJSONArray("options")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
        val also = json?.optJSONArray("also")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
        val maybeInactive = inactivePrefixes.any { key.startsWith(it) }
        return KeyMetadata(
            key = key,
            label = json?.optString("label")?.takeIf(String::isNotBlank) ?: key,
            help = json?.optString("help")?.takeIf(String::isNotBlank),
            type = json?.optString("type")?.takeIf(String::isNotBlank) ?: inferred.name.lowercase(),
            risk = json?.optString("risk")?.takeIf(String::isNotBlank) ?: "careful",
            minimum = if (json?.has("min") == true) json.optDouble("min") else null,
            maximum = if (json?.has("max") == true) json.optDouble("max") else null,
            options = options,
            also = also,
            maybeInactive = maybeInactive
        )
    }

    fun expandChanges(changes: Map<String, String>, config: Map<String, String>): Map<String, String> {
        val expanded = changes.toMutableMap()
        changes.keys.forEach { key ->
            val meta = keys.optJSONObject(key) ?: return@forEach
            val also = meta.optJSONArray("also") ?: return@forEach
            for (i in 0 until also.length()) {
                val companion = also.getString(i)
                if (companion in config && companion !in expanded) expanded[companion] = changes.getValue(key)
            }
        }
        return expanded
    }

    fun isDangerous(key: String): Boolean = metadata(key, "").risk == "danger"
    fun isCredential(key: String): Boolean = ConfigParser.secretKeys(mapOf(key to "")).isNotEmpty()
}

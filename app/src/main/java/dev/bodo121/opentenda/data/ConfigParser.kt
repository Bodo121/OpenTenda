package dev.bodo121.opentenda.data

import java.util.Locale

object ConfigParser {
    private val validKey = Regex("^[A-Za-z0-9_.@-]{1,90}$")

    fun parse(text: String): Map<String, String> = buildMap {
        text.lineSequence().forEach { line ->
            val index = line.indexOf('=')
            if (index <= 0) return@forEach
            val key = line.substring(0, index).trim()
            if (validKey.matches(key)) put(key, line.substring(index + 1))
        }
    }

    fun secretKeys(config: Map<String, String>): List<String> {
        val secret = Regex("psk|key|pass|pwd|secret|pin|user|userid|pw|PPW", RegexOption.IGNORE_CASE)
        return config.keys.filter(secret::containsMatchIn).sorted()
    }

    fun inferType(value: String): InferredType = when {
        value.equals("0") || value.equals("1") ||
            value.equals("on", true) || value.equals("off", true) ||
            value.equals("true", true) || value.equals("false", true) -> InferredType.TOGGLE
        value.toLongOrNull() != null -> InferredType.NUMBER
        value.contains(';') || value.contains('\t') -> InferredType.STRUCTURED
        else -> InferredType.TEXT
    }

    fun validate(changes: Map<String, String>): List<String> = buildList {
        changes.forEach { (key, value) ->
            if (!validKey.matches(key) || value.any { it.code < 0x20 || it.code == 0x7f } || value.length > 300) {
                add(key)
            }
        }
    }

    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}

enum class InferredType { TOGGLE, NUMBER, STRUCTURED, TEXT }

data class VirtualServerRule(
    val enabled: String,
    val externalPorts: String,
    val internalPorts: String,
    val address: String,
    val protocol: String,
    val extraFields: List<String>,
    val name: String
) {
    fun encode(): String = (listOf(enabled, externalPorts, internalPorts, address, protocol) + extraFields + name)
        .joinToString(";")

    companion object {
        fun parse(raw: String): VirtualServerRule? {
            val parts = raw.split(';')
            if (parts.size < 6) return null
            return VirtualServerRule(parts[0], parts[1], parts[2], parts[3], parts[4],
                parts.subList(5, parts.size - 1), parts.last())
        }
    }
}

data class StaticDhcpEntry(val enabled: String, val mac: String, val ip: String) {
    fun encode(): String = listOf(enabled, mac, ip).joinToString("\t")

    companion object {
        fun parse(raw: String): StaticDhcpEntry? {
            val parts = raw.split('\t')
            if (parts.size != 3 || parts.any(String::isBlank)) return null
            return StaticDhcpEntry(parts[0], parts[1], parts[2])
        }
    }
}

data class ClientRemark(val mac: String, val name: String) {
    fun encode(): String = mac + name

    companion object {
        private val macPattern = Regex("(?i)^([0-9a-f]{2}(?::[0-9a-f]{2}){5})(.*)$")
        fun parse(raw: String): ClientRemark? {
            val match = macPattern.matchEntire(raw) ?: return null
            return ClientRemark(match.groupValues[1].uppercase(Locale.ROOT), match.groupValues[2])
        }
    }
}

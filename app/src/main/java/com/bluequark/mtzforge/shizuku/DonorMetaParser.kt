package com.bluequark.mtzforge.shizuku

import java.util.Locale

/** Метаданные официальной темы-донора значков из HyperOS Theme Manager (.mrm). */
data class DonorMeta(
    val localId: String,
    val productId: String,
    val title: String,
    val author: String,
    val originalHash: String,
    val size: Long,
    val platform: Int,
)

/** Донор значков, готовый к показу в UI. */
data class DonorTheme(
    val localId: String,
    val productId: String,
    val title: String,
    val author: String,
    val originalHash: String,
    val currentHash: String,
    val currentSize: Long,
    val platform: Int,
    val patched: Boolean,
    val hasBackup: Boolean,
)

/** Результат операции подмены/восстановления через IThemeDonorService. */
sealed class DonorOpResult {
    data class Ok(val bytes: Long, val sha1: String) : DonorOpResult()
    data class Error(val message: String) : DonorOpResult()
}

/**
 * Чистый JVM-разборщик метаданных .mrm и JSON-ответов Shizuku-сервиса.
 * Не зависит от Android SDK, поэтому полностью покрывается быстрыми JVM-тестами.
 */
object DonorMetaParser {

    private val SAFE_ID = Regex("^[a-zA-Z0-9_-]{4,80}$")

    fun isSafeId(id: String?): Boolean = !id.isNullOrBlank() && SAFE_ID.matches(id)

    fun parseMrm(jsonText: String): DonorMeta? {
        val obj = parseJson(jsonText) as? Map<*, *> ?: return null
        val localId = (obj["localId"] as? String)?.trim() ?: return null
        if (!isSafeId(localId)) return null
        val productId = ((obj["productId"] as? String) ?: (obj["assemblyId"] as? String))?.trim() ?: return null
        if (!isSafeId(productId)) return null
        val hash = (obj["hash"] as? String)?.trim().orEmpty()
        val titles = obj["titles"] as? Map<*, *>
        val title = pickLocalized(titles) ?: localId
        val authors = (obj["authors"] as? Map<*, *>) ?: (obj["designers"] as? Map<*, *>)
        val author = pickLocalized(authors) ?: ""
        val size = (obj["size"] as? Number)?.toLong() ?: 0L
        val platform = (obj["platform"] as? Number)?.toInt() ?: 0
        return DonorMeta(
            localId = localId,
            productId = productId,
            title = title,
            author = author,
            originalHash = hash,
            size = size,
            platform = platform,
        )
    }

    fun encodeDonorsResponse(donors: List<DonorTheme>, error: String? = null): String {
        val sb = StringBuilder()
        sb.append("{\"ok\":").append(error == null)
        if (error != null) {
            sb.append(",\"error\":").append(jsonString(error))
        }
        sb.append(",\"donors\":[")
        donors.forEachIndexed { idx, d ->
            if (idx > 0) sb.append(',')
            sb.append('{')
            sb.append("\"localId\":").append(jsonString(d.localId)).append(',')
            sb.append("\"productId\":").append(jsonString(d.productId)).append(',')
            sb.append("\"title\":").append(jsonString(d.title)).append(',')
            sb.append("\"author\":").append(jsonString(d.author)).append(',')
            sb.append("\"originalHash\":").append(jsonString(d.originalHash)).append(',')
            sb.append("\"currentHash\":").append(jsonString(d.currentHash)).append(',')
            sb.append("\"currentSize\":").append(d.currentSize).append(',')
            sb.append("\"platform\":").append(d.platform).append(',')
            sb.append("\"patched\":").append(d.patched).append(',')
            sb.append("\"hasBackup\":").append(d.hasBackup)
            sb.append('}')
        }
        sb.append("]}")
        return sb.toString()
    }

    fun decodeDonorsResponse(jsonText: String): Pair<List<DonorTheme>, String?> {
        val obj = parseJson(jsonText) as? Map<*, *>
            ?: return emptyList<DonorTheme>() to "Некорректный ответ Shizuku-службы"
        val ok = obj["ok"] as? Boolean ?: false
        val err = obj["error"] as? String
        if (!ok) return emptyList<DonorTheme>() to (err ?: "Не удалось прочитать список тем")
        val rawList = obj["donors"] as? List<*> ?: return emptyList<DonorTheme>() to null
        val list = rawList.mapNotNull { entry ->
            val m = entry as? Map<*, *> ?: return@mapNotNull null
            val localId = m["localId"] as? String ?: return@mapNotNull null
            val productId = m["productId"] as? String ?: return@mapNotNull null
            DonorTheme(
                localId = localId,
                productId = productId,
                title = (m["title"] as? String)?.ifBlank { localId } ?: localId,
                author = (m["author"] as? String).orEmpty(),
                originalHash = (m["originalHash"] as? String).orEmpty(),
                currentHash = (m["currentHash"] as? String).orEmpty(),
                currentSize = (m["currentSize"] as? Number)?.toLong() ?: 0L,
                platform = (m["platform"] as? Number)?.toInt() ?: 0,
                patched = m["patched"] as? Boolean ?: false,
                hasBackup = m["hasBackup"] as? Boolean ?: false,
            )
        }
        return list to null
    }

    fun parseOpResponse(raw: String?): DonorOpResult {
        if (raw.isNullOrBlank()) return DonorOpResult.Error("Пустой ответ от Shizuku-службы")
        if (raw.startsWith("OK:")) {
            val parts = raw.removePrefix("OK:").split(':')
            val bytes = parts.getOrNull(0)?.toLongOrNull() ?: 0L
            val sha1 = parts.getOrNull(1).orEmpty()
            return DonorOpResult.Ok(bytes, sha1)
        }
        if (raw.startsWith("ERR:")) {
            return DonorOpResult.Error(raw.removePrefix("ERR:").ifBlank { "Неизвестная ошибка" })
        }
        return DonorOpResult.Error(raw)
    }

    private fun pickLocalized(map: Map<*, *>?): String? {
        if (map == null) return null
        val preferred = listOf("ru_RU", "en_US", "fallback", "zh_CN")
        for (k in preferred) {
            val v = (map[k] as? String)?.trim()
            if (!v.isNullOrEmpty()) return v
        }
        for (v in map.values) {
            val s = (v as? String)?.trim()
            if (!s.isNullOrEmpty()) return s
        }
        return null
    }

    internal fun jsonString(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append(String.format(Locale.US, "\\u%04x", ch.code))
                } else {
                    sb.append(ch)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    // ------------------------------------------------------------------ минимальный RFC-8259 JSON-парсер

    internal fun parseJson(text: String): Any? = try {
        val p = JsonReader(text)
        val v = p.readValue()
        p.skipWs()
        if (p.pos == text.length) v else null
    } catch (_: Exception) {
        null
    }

    private class JsonReader(private val s: String) {
        var pos = 0

        fun skipWs() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun readValue(): Any? {
            skipWs()
            if (pos >= s.length) throw IllegalArgumentException("EOF")
            return when (s[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                '-', in '0'..'9' -> readNumber()
                else -> throw IllegalArgumentException("Unexpected char at $pos")
            }
        }

        private fun readLiteral(lit: String, value: Any?): Any? {
            if (!s.startsWith(lit, pos)) throw IllegalArgumentException("Bad literal at $pos")
            pos += lit.length
            return value
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            val out = LinkedHashMap<String, Any?>()
            skipWs()
            if (pos < s.length && s[pos] == '}') {
                pos++; return out
            }
            while (true) {
                skipWs()
                if (pos >= s.length || s[pos] != '"') throw IllegalArgumentException("Expected key at $pos")
                val k = readString()
                skipWs()
                if (pos >= s.length || s[pos] != ':') throw IllegalArgumentException("Expected ':' at $pos")
                pos++
                out[k] = readValue()
                skipWs()
                when {
                    pos < s.length && s[pos] == ',' -> pos++
                    pos < s.length && s[pos] == '}' -> { pos++; return out }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun readArray(): List<Any?> {
            pos++ // '['
            val out = ArrayList<Any?>()
            skipWs()
            if (pos < s.length && s[pos] == ']') {
                pos++; return out
            }
            while (true) {
                out += readValue()
                skipWs()
                when {
                    pos < s.length && s[pos] == ',' -> pos++
                    pos < s.length && s[pos] == ']' -> { pos++; return out }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < s.length) {
                val c = s[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= s.length) throw IllegalArgumentException("Truncated escape")
                        when (val e = s[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) throw IllegalArgumentException("Bad unicode")
                                val code = s.substring(pos, pos + 4).toInt(16)
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun readNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            while (pos < s.length && s[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < s.length && s[pos] == '.') {
                isFloat = true; pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                isFloat = true; pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            val raw = s.substring(start, pos)
            return if (isFloat) raw.toDouble() else raw.toLong()
        }
    }
}

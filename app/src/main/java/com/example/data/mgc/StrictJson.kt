package com.example.data.mgc

/**
 * Pure-Kotlin strict RFC 8259 JSON parser and serializer.
 * Fails closed on malformed syntax, trailing garbage, raw control characters, and duplicate object keys.
 */
object StrictJson {

    sealed class JsonVal
    data class JsonObj(val map: LinkedHashMap<String, JsonVal>) : JsonVal() {
        fun stringOrNull(key: String): String? = (map[key] as? JsonStr)?.value
        fun intOrNull(key: String): Int? = (map[key] as? JsonNum)?.asIntOrNull()
        fun longOrNull(key: String): Long? = (map[key] as? JsonNum)?.asLongOrNull()
        fun boolOrNull(key: String): Boolean? = (map[key] as? JsonBool)?.value
        fun objOrNull(key: String): JsonObj? = map[key] as? JsonObj
        fun arrOrNull(key: String): JsonArr? = map[key] as? JsonArr
    }

    data class JsonArr(val items: List<JsonVal>) : JsonVal()
    data class JsonStr(val value: String) : JsonVal()
    data class JsonNum(val raw: String) : JsonVal() {
        fun asLongOrNull(): Long? = raw.toLongOrNull()
        fun asIntOrNull(): Int? = raw.toIntOrNull()
    }

    data class JsonBool(val value: Boolean) : JsonVal()
    data object JsonNull : JsonVal()

    class JsonParseException(message: String) : IllegalArgumentException(message)

    fun parseObject(text: String): JsonObj {
        val parser = Parser(text)
        parser.skipWs()
        val root = parser.readValue(depth = 0)
        parser.skipWs()
        if (!parser.isAtEnd()) {
            throw JsonParseException("Unexpected trailing characters in JSON at index ${parser.pos}.")
        }
        return root as? JsonObj
            ?: throw JsonParseException("Root JSON value must be an object.")
    }

    fun stringify(value: JsonVal, pretty: Boolean = true, indentLevel: Int = 0): String {
        val sb = StringBuilder()
        writeJson(sb, value, pretty, indentLevel)
        return sb.toString()
    }

    fun obj(vararg pairs: Pair<String, JsonVal>): JsonObj {
        val map = linkedMapOf<String, JsonVal>()
        for ((k, v) in pairs) {
            map[k] = v
        }
        return JsonObj(map)
    }

    fun str(value: String): JsonStr = JsonStr(value)
    fun num(value: Long): JsonNum = JsonNum(value.toString())
    fun num(value: Int): JsonNum = JsonNum(value.toString())
    fun bool(value: Boolean): JsonBool = JsonBool(value)
    fun arr(items: List<JsonVal>): JsonArr = JsonArr(items)

    private fun writeJson(sb: StringBuilder, value: JsonVal, pretty: Boolean, indent: Int) {
        when (value) {
            is JsonNull -> sb.append("null")
            is JsonBool -> sb.append(if (value.value) "true" else "false")
            is JsonNum -> sb.append(value.raw)
            is JsonStr -> writeEscapedString(sb, value.value)
            is JsonArr -> {
                if (value.items.isEmpty()) {
                    sb.append("[]")
                } else {
                    sb.append('[')
                    value.items.forEachIndexed { i, item ->
                        if (i > 0) sb.append(',')
                        if (pretty) {
                            sb.append('\n').append("  ".repeat(indent + 1))
                        }
                        writeJson(sb, item, pretty, indent + 1)
                    }
                    if (pretty) sb.append('\n').append("  ".repeat(indent))
                    sb.append(']')
                }
            }
            is JsonObj -> {
                if (value.map.isEmpty()) {
                    sb.append("{}")
                } else {
                    sb.append('{')
                    var first = true
                    for ((k, v) in value.map) {
                        if (!first) sb.append(',')
                        first = false
                        if (pretty) {
                            sb.append('\n').append("  ".repeat(indent + 1))
                        }
                        writeEscapedString(sb, k)
                        sb.append(if (pretty) ": " else ":")
                        writeJson(sb, v, pretty, indent + 1)
                    }
                    if (pretty) sb.append('\n').append("  ".repeat(indent))
                    sb.append('}')
                }
            }
        }
    }

    private fun writeEscapedString(sb: StringBuilder, s: String) {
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
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        var pos: Int = 0
        private val maxDepth = 32

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWs() {
            while (pos < src.length) {
                val c = src[pos]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++ else break
            }
        }

        fun readValue(depth: Int): JsonVal {
            if (depth > maxDepth) throw JsonParseException("JSON nesting exceeds maximum depth ($maxDepth).")
            skipWs()
            if (isAtEnd()) throw JsonParseException("Unexpected end of JSON input.")
            return when (val c = src[pos]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> JsonStr(readString())
                't' -> readLiteral("true", JsonBool(true))
                'f' -> readLiteral("false", JsonBool(false))
                'n' -> readLiteral("null", JsonNull)
                '-', in '0'..'9' -> JsonNum(readNumber())
                else -> throw JsonParseException("Unexpected token '$c' at index $pos.")
            }
        }

        private fun readObject(depth: Int): JsonObj {
            pos++ // '{'
            skipWs()
            val map = linkedMapOf<String, JsonVal>()
            if (!isAtEnd() && src[pos] == '}') {
                pos++
                return JsonObj(map)
            }
            while (true) {
                skipWs()
                if (isAtEnd() || src[pos] != '"') {
                    throw JsonParseException("Expected string key in object at index $pos.")
                }
                val key = readString()
                if (map.containsKey(key)) {
                    throw JsonParseException("Duplicate JSON key '$key' is rejected by strict fail-closed parser.")
                }
                skipWs()
                if (isAtEnd() || src[pos] != ':') {
                    throw JsonParseException("Expected ':' after key '$key' at index $pos.")
                }
                pos++
                val value = readValue(depth)
                map[key] = value
                skipWs()
                if (isAtEnd()) throw JsonParseException("Unterminated JSON object.")
                when (src[pos]) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return JsonObj(map)
                    }
                    else -> throw JsonParseException("Expected ',' or '}' in object at index $pos.")
                }
            }
        }

        private fun readArray(depth: Int): JsonArr {
            pos++ // '['
            skipWs()
            val list = mutableListOf<JsonVal>()
            if (!isAtEnd() && src[pos] == ']') {
                pos++
                return JsonArr(list)
            }
            while (true) {
                list.add(readValue(depth))
                skipWs()
                if (isAtEnd()) throw JsonParseException("Unterminated JSON array.")
                when (src[pos]) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return JsonArr(list)
                    }
                    else -> throw JsonParseException("Expected ',' or ']' in array at index $pos.")
                }
            }
        }

        private fun readString(): String {
            pos++ // '"'
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when {
                    c == '"' -> return sb.toString()
                    c.code < 0x20 -> throw JsonParseException("Unescaped control character in JSON string at index ${pos - 1}.")
                    c == '\\' -> {
                        if (pos >= src.length) throw JsonParseException("Unterminated escape in JSON string.")
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) throw JsonParseException("Incomplete unicode escape at index $pos.")
                                val hex = src.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw JsonParseException("Invalid unicode escape '\\u$hex'.")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw JsonParseException("Invalid JSON escape '\\$esc'.")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw JsonParseException("Unterminated JSON string.")
        }

        private fun readLiteral(literal: String, value: JsonVal): JsonVal {
            if (!src.startsWith(literal, pos)) {
                throw JsonParseException("Invalid literal at index $pos.")
            }
            pos += literal.length
            return value
        }

        private fun readNumber(): String {
            val start = pos
            if (src[pos] == '-') pos++
            if (pos >= src.length) throw JsonParseException("Invalid number at index $start.")
            if (src[pos] == '0') {
                pos++
            } else if (src[pos] in '1'..'9') {
                while (pos < src.length && src[pos] in '0'..'9') pos++
            } else {
                throw JsonParseException("Invalid number at index $start.")
            }
            if (pos < src.length && src[pos] == '.') {
                pos++
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw JsonParseException("Invalid fractional number at index $start.")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw JsonParseException("Invalid exponent in number at index $start.")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos++
            }
            return src.substring(start, pos)
        }
    }
}

package com.snipsearch.textsuite

internal object TextSuiteJson {
    fun escape(value: String): String = buildString(value.length + 8) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch.code < 0x20) {
                    append("\\u")
                    append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    append(ch)
                }
            }
        }
        append('"')
    }

    fun obj(block: JsonObjectBuilder.() -> Unit): String {
        val builder = JsonObjectBuilder()
        builder.block()
        return builder.build()
    }

    fun arr(items: Iterable<String>): String = items.joinToString(prefix = "[", postfix = "]", separator = ",")

    fun stringArr(items: Iterable<String>): String = arr(items.map(::escape))

    internal class JsonObjectBuilder {
        private val entries = mutableListOf<String>()

        fun put(key: String, value: String?) {
            entries += "${escape(key)}:${if (value == null) "null" else escape(value)}"
        }

        fun put(key: String, value: Int) {
            entries += "${escape(key)}:$value"
        }

        fun put(key: String, value: Long?) {
            entries += "${escape(key)}:${value?.toString() ?: "null"}"
        }

        fun put(key: String, value: Boolean?) {
            entries += "${escape(key)}:${value?.toString() ?: "null"}"
        }

        fun put(key: String, value: Double?) {
            val formatted = if (value == null || !value.isFinite()) "null" else "%.6f".format(java.util.Locale.US, value)
            entries += "${escape(key)}:$formatted"
        }

        fun putRaw(key: String, rawJson: String) {
            entries += "${escape(key)}:$rawJson"
        }

        fun build(): String = entries.joinToString(prefix = "{", postfix = "}", separator = ",")
    }
}

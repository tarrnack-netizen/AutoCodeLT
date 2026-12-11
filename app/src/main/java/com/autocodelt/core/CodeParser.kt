package com.autocodelt.core

data class ParseResult(
    /** Valid, de-duplicated codes in original order. */
    val valid: List<String>,
    /** Tokens that are not exactly 16 digits (kept as typed, for display). */
    val invalid: List<String>,
    /** Number of repeated codes removed from the input. */
    val duplicates: Int
)

object CodeParser {
    const val CODE_LENGTH = 16

    private val splitter = Regex("[\\r\\n,;\\t]+")
    private val junk = Regex("[\\s\\-_.]")

    fun parse(raw: String): ParseResult {
        val valid = LinkedHashSet<String>()
        val invalid = ArrayList<String>()
        var duplicates = 0

        for (token in raw.split(splitter)) {
            val cleaned = TextUtil.normalize(token).replace(junk, "")
            if (cleaned.isEmpty()) continue
            if (cleaned.length == CODE_LENGTH && cleaned.all { it in '0'..'9' }) {
                if (!valid.add(cleaned)) duplicates++
            } else {
                invalid.add(token.trim())
            }
        }
        return ParseResult(valid.toList(), invalid, duplicates)
    }
}

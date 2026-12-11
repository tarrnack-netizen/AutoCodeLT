package com.autocodelt.core

/** Pure text helpers (no Android dependencies, unit-testable). */
object TextUtil {

    /**
     * Normalizes text for matching:
     * Arabic-Indic / Persian digits -> ASCII, removes tashkeel & tatweel,
     * unifies alef/yaa/taa-marbuta forms, lowercases and collapses whitespace.
     */
    fun normalize(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '٠'..'٩' -> sb.append('0' + (ch - '٠'))
                in '۰'..'۹' -> sb.append('0' + (ch - '۰'))
                in 'ً'..'ٟ', 'ٰ', 'ـ' -> {}
                'أ', 'إ', 'آ' -> sb.append('ا')
                'ى' -> sb.append('ي')
                'ة' -> sb.append('ه')
                ' ', '‎', '‏', '‪', '‫', '‬' -> sb.append(' ')
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    fun digitsOnly(input: String): String = normalize(input).filter { it in '0'..'9' }
}

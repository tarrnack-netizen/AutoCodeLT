package com.autocodelt.core

data class Keywords(
    val success: List<String>,
    val fail: List<String>
) {
    companion object {
        val DEFAULT_SUCCESS = listOf(
            "نجاح", "نجحت", "ناجح", "تم بنجاح", "تمت العملية", "تم الشحن", "تم التنفيذ",
            "success", "successful", "successfully"
        )
        val DEFAULT_FAIL = listOf(
            "فشل", "فشلت", "خطأ", "غير صالح", "غير صحيح", "غير ناجح", "مرفوض",
            "مستخدم مسبقا", "منتهي", "failed", "fail", "error", "invalid", "rejected"
        )

        fun fromCsv(success: String, fail: String): Keywords = Keywords(
            success = split(success).ifEmpty { DEFAULT_SUCCESS.map { TextUtil.normalize(it) } },
            fail = split(fail).ifEmpty { DEFAULT_FAIL.map { TextUtil.normalize(it) } }
        )

        private fun split(s: String): List<String> =
            s.split(',', '،', '\n').map { TextUtil.normalize(it) }.filter { it.isNotEmpty() }
    }
}

sealed class Outcome {
    /** Nothing new appeared on screen yet. */
    object Waiting : Outcome()

    /** Positive evidence of success. [card] is the extracted card number (or raw text). */
    data class Success(val card: String, val raw: String) : Outcome()

    /** Failure message detected. */
    data class Failure(val message: String) : Outcome()

    /** Something new appeared that we cannot classify. */
    data class Unknown(val text: String) : Outcome()
}

object OutcomeClassifier {

    /** Texts that are on screen now but were not there before the code was submitted. */
    fun newTexts(baseline: Set<String>, current: List<String>): List<String> =
        current.map { TextUtil.normalize(it) }
            .filter { it.isNotEmpty() && it !in baseline }
            .distinct()

    /**
     * Success is only reported on positive evidence:
     *  - a success keyword in the NEW texts, or
     *  - a green dialog together with a new card-like number.
     * Failure keywords always win over success keywords.
     */
    fun classify(
        newTexts: List<String>,
        code: String,
        keywords: Keywords,
        greenDominant: Boolean
    ): Outcome {
        if (newTexts.isEmpty()) return Outcome.Waiting
        val joined = newTexts.joinToString(" | ")

        if (keywords.fail.any { joined.contains(it) }) {
            return Outcome.Failure(joined.take(300))
        }

        val card = CardExtractor.extract(newTexts, code)

        if (keywords.success.any { joined.contains(it) }) {
            return Outcome.Success(card ?: joined.take(200), joined.take(300))
        }
        if (greenDominant && card != null) {
            return Outcome.Success(card, joined.take(300))
        }
        return Outcome.Unknown(joined.take(300))
    }
}

object CardExtractor {
    // 8+ digits, optionally separated by single spaces or dashes ("1234 5678 9012")
    private val numberRegex = Regex("\\d(?:[ \\-]?\\d){7,}")

    /** First long number that is not the submitted code itself. */
    fun extract(newTexts: List<String>, code: String): String? {
        for (t in newTexts) {
            for (m in numberRegex.findAll(TextUtil.normalize(t))) {
                val digits = m.value.filter { it in '0'..'9' }
                if (digits != code) return digits
            }
        }
        return null
    }
}

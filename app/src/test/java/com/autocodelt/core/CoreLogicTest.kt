package com.autocodelt.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {

    private val kw = Keywords(Keywords.DEFAULT_SUCCESS.map { TextUtil.normalize(it) },
        Keywords.DEFAULT_FAIL.map { TextUtil.normalize(it) })

    @Test
    fun parser_accepts_16_digits_and_removes_blank_lines_and_spaces() {
        val r = CodeParser.parse("2377260381728583\n\n  2377 2603 8172 8584 \n")
        assertEquals(listOf("2377260381728583", "2377260381728584"), r.valid)
        assertTrue(r.invalid.isEmpty())
    }

    @Test
    fun parser_flags_invalid_and_duplicates() {
        val r = CodeParser.parse("2377260381728583\n123\n2377260381728583\nabc")
        assertEquals(1, r.valid.size)
        assertEquals(2, r.invalid.size)
        assertEquals(1, r.duplicates)
    }

    @Test
    fun parser_handles_arabic_digits() {
        val r = CodeParser.parse("٢٣٧٧٢٦٠٣٨١٧٢٨٥٨٣")
        assertEquals(listOf("2377260381728583"), r.valid)
    }

    @Test
    fun failure_wins_over_success() {
        val o = OutcomeClassifier.classify(listOf(TextUtil.normalize("فشل العملية غير ناجحة")), "1", kw, false)
        assertTrue(o is Outcome.Failure)
    }

    @Test
    fun success_extracts_card_number() {
        val texts = listOf(TextUtil.normalize("تمت العملية بنجاح"), TextUtil.normalize("رقم الكرت: 9876543210"))
        val o = OutcomeClassifier.classify(texts, "2377260381728583", kw, false)
        assertTrue(o is Outcome.Success)
        assertEquals("9876543210", (o as Outcome.Success).card)
    }

    @Test
    fun code_itself_is_not_taken_as_card() {
        val code = "2377260381728583"
        assertEquals(null, CardExtractor.extract(listOf(code), code))
    }

    @Test
    fun unknown_text_is_not_success() {
        val o = OutcomeClassifier.classify(listOf(TextUtil.normalize("جاري المعالجة")), "1", kw, false)
        assertTrue(o is Outcome.Unknown)
    }

    @Test
    fun nothing_new_is_waiting() {
        val base = setOf("a", "b")
        val n = OutcomeClassifier.newTexts(base, listOf("a", "b"))
        assertTrue(OutcomeClassifier.classify(n, "1", kw, false) is Outcome.Waiting)
    }
}

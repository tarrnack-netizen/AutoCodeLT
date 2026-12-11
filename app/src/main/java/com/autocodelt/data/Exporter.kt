package com.autocodelt.data

object Exporter {

    fun statusLabel(status: String): String = when (status) {
        CodeStatus.SUCCESS -> "ناجح"
        CodeStatus.FAILED -> "فشل"
        CodeStatus.UNCERTAIN -> "غير مؤكد"
        CodeStatus.PROCESSING -> "قيد التنفيذ"
        else -> "لم ينفذ (بانتظار التنفيذ)"
    }

    /** Tab-separated text for the clipboard. */
    fun toText(codes: List<CodeEntity>): String =
        codes.joinToString("\n") { "${it.code}\t${statusLabel(it.status)}\t${it.result}" }

    /**
     * CSV with UTF-8 BOM so Excel shows Arabic correctly. Code and result are written as ="..."
     * so Excel keeps all 16 digits instead of turning them into scientific notation.
     */
    fun toCsv(codes: List<CodeEntity>): String {
        val sb = StringBuilder("﻿")
        sb.append("الكود,الحالة,النتيجة\r\n")
        for (c in codes) {
            sb.append(asText(c.code)).append(',')
                .append(quote(statusLabel(c.status))).append(',')
                .append(resultCell(c)).append("\r\n")
        }
        return sb.toString()
    }

    private fun resultCell(c: CodeEntity): String =
        if (c.status == CodeStatus.SUCCESS && c.result.all { it.isDigit() } && c.result.isNotEmpty())
            asText(c.result) else quote(c.result)

    private fun asText(v: String) = "=\"" + v.replace("\"", "\"\"") + "\""
    private fun quote(v: String) = "\"" + v.replace("\"", "\"\"").replace("\n", " ") + "\""
}

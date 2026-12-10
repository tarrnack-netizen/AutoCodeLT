package com.sharjah1.autocodelt

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.graphics.Color
import android.view.Gravity
import android.text.InputType
import android.widget.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private lateinit var codesInput: EditText
    private lateinit var result: TextView
    private val prefs by lazy { getSharedPreferences("autocode_safe", MODE_PRIVATE) }
    private var csvToExport = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 22)
            setBackgroundColor(Color.rgb(20, 22, 28))
        }
        fun text(value: String, size: Float = 16f) = TextView(this).apply {
            this.text = value; textSize = size; setTextColor(Color.WHITE)
        }
        root.addView(text("AUTO CODE LT", 26f))
        root.addView(text("منظّم الأكواد • تحقق وحفظ وتصدير", 16f))
        root.addView(text("أدخل كل كود في سطر مستقل. يجب أن يتكون من 16 رقماً.", 14f))
        codesInput = EditText(this).apply {
            setTextColor(Color.WHITE); setHintTextColor(Color.LTGRAY)
            hint = "أدخل الأكواد هنا..."
            gravity = Gravity.TOP or Gravity.START
            minLines = 8
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setText(prefs.getString("codes", "") ?: "")
            setPadding(12, 12, 12, 12)
            setBackgroundColor(Color.rgb(43, 46, 55))
        }
        root.addView(codesInput, LinearLayout.LayoutParams(-1, 0, 1f))
        result = text("جاهز. لم يتم تنفيذ أي معاملة.", 14f).apply { setPadding(0, 14, 0, 14) }
        root.addView(result)
        root.addView(makeButton("فحص الأكواد") { analyze() })
        root.addView(makeButton("حفظ القائمة على الجهاز") {
            prefs.edit().putString("codes", codesInput.text.toString()).apply()
            val valid = codesInput.text.toString().lines().map { it.trim() }.filter { it.matches(Regex("^[0-9]{16}$")) }.distinct()
            prefs.edit().putString("validated_codes", valid.joinToString("\n")).putInt("next_index", 0).apply()
            analyze()
            Toast.makeText(this, "تم حفظ القائمة محلياً", Toast.LENGTH_SHORT).show()
        })
        root.addView(makeButton("تفعيل النافذة العائمة") { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) })
        root.addView(makeButton("تصفير مؤشر الإدخال") { prefs.edit().putInt("next_index", 0).apply(); Toast.makeText(this, "سيبدأ الإدخال من أول كود", Toast.LENGTH_SHORT).show() })
        root.addView(makeButton("تصدير CSV") { prepareExport() })
        root.addView(makeButton("عرض سجل التطبيق") {
            result.text = prefs.getString("report", "لا يوجد سجل بعد.") ?: "لا يوجد سجل بعد."
        })
        root.addView(text("بعد حفظ الأكواد، فعّل خدمة إمكانية الوصول. أدخل كل كود بزر النافذة العائمة ثم نفّذ يدوياً.", 12f))
        setContentView(root)
    }

    private fun makeButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun parse(): Pair<List<String>, Int> {
        val lines = codesInput.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val valid = lines.filter { it.matches(Regex("^[0-9]{16}$")) }.distinct()
        return valid to (lines.size - valid.size)
    }

    private fun analyze() {
        val (valid, rejected) = parse()
        val duplicates = codesInput.text.toString().lines().map { it.trim() }
            .filter { it.matches(Regex("^[0-9]{16}$")) }.size - valid.size
        val summary = "الأكواد الصحيحة والفريدة: ${valid.size}\nالمرفوضة/المكررة: $rejected (منها مكرر: $duplicates)\nالحالة: محفوظة محلياً فقط؛ لم يتم تفعيل أي كود."
        result.text = summary
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date())
        prefs.edit().putString("report", "$stamp\n$summary").apply()
    }

    private fun prepareExport() {
        val (valid, _) = parse()
        if (valid.isEmpty()) { result.text = "لا توجد أكواد صحيحة للتصدير."; return }
        csvToExport = buildString {
            append("code,status\n")
            valid.forEach { append(it).append(",NOT_PROCESSED\n") }
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "AutoCodeLT_codes.csv")
        }
        @Suppress("DEPRECATION")
        startActivityForResult(intent, 701)
    }

    @Deprecated("Handled for Android document picker compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 701 && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { it.write(csvToExport) }
            result.text = "تم تصدير CSV. الحالة لكل الأكواد: لم يتم تنفيذها."
        }
    }
}
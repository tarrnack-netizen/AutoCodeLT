package com.sharjah1.autocodelt

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.Toast

class LtEntryAccessibilityService : AccessibilityService() {
    private var windowManager: WindowManager? = null
    private var panel: LinearLayout? = null
    private val prefs by lazy { getSharedPreferences("autocode_safe", MODE_PRIVATE) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        showFloatingPanel()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    private fun showFloatingPanel() {
        if (panel != null) return
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(10, 8, 10, 8)
            setBackgroundColor(0xEE20242C.toInt())
        }
        box.addView(Button(this).apply {
            text = "إدخال الكود التالي"
            setOnClickListener { insertNextCode() }
        })
        box.addView(Button(this).apply {
            text = "إخفاء النافذة"
            setOnClickListener { removePanel() }
        })
        val type = if (Build.VERSION.SDK_INT >= 26)
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.END; y = 180 }
        windowManager?.addView(box, params)
        panel = box
    }

    private fun insertNextCode() {
        val codes = prefs.getString("validated_codes", "")!!.lines().filter { it.matches(Regex("^[0-9]{16}$")) }
        val index = prefs.getInt("next_index", 0)
        if (index >= codes.size) {
            Toast.makeText(this, "انتهت قائمة الأكواد", Toast.LENGTH_SHORT).show()
            return
        }
        val root = rootInActiveWindow
        val field = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (field == null || !field.isEditable) {
            Toast.makeText(this, "اضغط أولاً داخل حقل الكود في تطبيق المبيعات", Toast.LENGTH_LONG).show()
            root?.recycle()
            return
        }
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, codes[index])
        }
        val success = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (success) {
            prefs.edit().putInt("next_index", index + 1).apply()
            Toast.makeText(this, "تم إدخال الكود ${index + 1} من ${codes.size}. اضغط سهم التنفيذ يدوياً.", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "تعذر إدخال النص في الحقل المحدد؛ لم يتم تجاوز الكود.", Toast.LENGTH_LONG).show()
        }
        field.recycle()
        root?.recycle()
    }

    private fun removePanel() {
        panel?.let { try { windowManager?.removeView(it) } catch (_: Exception) {} }
        panel = null
    }

    override fun onDestroy() {
        removePanel()
        super.onDestroy()
    }
}
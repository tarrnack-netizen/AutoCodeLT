package com.autocodelt.engine

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import com.autocodelt.core.TextUtil
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max

/** Where to press to submit the code. Either a node or raw screen coordinates. */
data class SubmitTarget(val node: AccessibilityNodeInfo?, val x: Float, val y: Float, val how: String)

/**
 * Low-level access to the screen of the target app: reading texts, finding the input
 * field and the submit arrow, tapping, screenshots and OCR.
 */
class UiDriver(private val service: AccessibilityService) {

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
    private var lastShot = 0L

    val screenWidth: Int get() = service.resources.displayMetrics.widthPixels
    val screenHeight: Int get() = service.resources.displayMetrics.heightPixels

    // ------------------------------------------------------------------ windows / traversal

    /** Root nodes of every window that belongs to [pkg] (the app itself and its dialogs). */
    fun targetRoots(pkg: String): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        try {
            for (w in service.windows) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == pkg) out.add(r)
            }
        } catch (_: Throwable) { /* windows can throw while the screen changes */ }
        if (out.isEmpty()) {
            val r = service.rootInActiveWindow
            if (r != null && r.packageName?.toString() == pkg) out.add(r)
        }
        return out
    }

    private fun walk(node: AccessibilityNodeInfo?, depth: Int, visit: (AccessibilityNodeInfo) -> Unit) {
        if (node == null || depth > 45) return
        visit(node)
        for (i in 0 until node.childCount) {
            walk(node.getChild(i), depth + 1, visit)
        }
    }

    /** All visible text / content descriptions, normalized. */
    fun collectTexts(roots: List<AccessibilityNodeInfo>): List<String> {
        val out = ArrayList<String>()
        for (r in roots) walk(r, 0) { n ->
            if (n.isVisibleToUser) {
                n.text?.toString()?.let { out.add(TextUtil.normalize(it)) }
                n.contentDescription?.toString()?.let { out.add(TextUtil.normalize(it)) }
            }
        }
        return out.filter { it.isNotEmpty() }
    }

    fun findEditable(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        for (r in roots) walk(r, 0) { n ->
            if (found == null && n.isVisibleToUser && n.isEnabled &&
                (n.isEditable || n.className?.toString()?.endsWith("EditText") == true)
            ) found = n
        }
        return found
    }

    // ------------------------------------------------------------------ typing

    /** Puts [value] into [edit] and verifies it. Returns true only if the field really holds it. */
    suspend fun typeInto(edit: AccessibilityNodeInfo, value: String): Boolean {
        edit.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        edit.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        var ok = edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        kotlinx.coroutines.delay(200)
        if (ok && holds(edit, value)) return true

        // Fallback: clipboard paste
        try {
            val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("code", value))
            val sel = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, edit.text?.length ?: 0)
            }
            edit.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
            ok = edit.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            kotlinx.coroutines.delay(250)
            return ok && holds(edit, value)
        } catch (_: Throwable) {
            return false
        }
    }

    private fun holds(edit: AccessibilityNodeInfo, value: String): Boolean {
        edit.refresh()
        return TextUtil.digitsOnly(edit.text?.toString() ?: "") == value
    }

    // ------------------------------------------------------------------ submit arrow

    private val arrowWords = listOf("تنفيذ", "ارسال", "إرسال", "شحن", "send", "submit", "arrow", "next", "سهم", "go")

    /**
     * Finds the arrow: 1) clickable node on the same row as the input with a matching label,
     * 2) the nearest small clickable node on that row, 3) pink pixels near the input (screenshot).
     */
    suspend fun findSubmit(
        roots: List<AccessibilityNodeInfo>,
        edit: AccessibilityNodeInfo,
        allowScreenshot: Boolean
    ): SubmitTarget? {
        val editRect = Rect().also { edit.getBoundsInScreen(it) }
        val rowTolerance = max(editRect.height(), 160)
        val candidates = ArrayList<AccessibilityNodeInfo>()
        for (r in roots) walk(r, 0) { n ->
            if (n != edit && n.isVisibleToUser && n.isEnabled && n.isClickable) {
                val b = Rect().also { n.getBoundsInScreen(it) }
                val sameRow = abs(b.centerY() - editRect.centerY()) <= rowTolerance
                val small = b.width() < screenWidth / 2 && b.height() < screenHeight / 4
                if (sameRow && small && !b.isEmpty) candidates.add(n)
            }
        }

        fun gap(n: AccessibilityNodeInfo): Int {
            val b = Rect().also { n.getBoundsInScreen(it) }
            return when {
                b.right <= editRect.left -> editRect.left - b.right
                b.left >= editRect.right -> b.left - editRect.right
                else -> Int.MAX_VALUE // overlaps the field horizontally: not an adjacent button
            }
        }

        val labelled = candidates.firstOrNull { n ->
            val t = TextUtil.normalize("${n.text ?: ""} ${n.contentDescription ?: ""}")
            t.isNotBlank() && arrowWords.any { t.contains(TextUtil.normalize(it)) }
        }
        if (labelled != null) {
            val b = Rect().also { labelled.getBoundsInScreen(it) }
            return SubmitTarget(labelled, b.exactCenterX(), b.exactCenterY(), "label")
        }

        val nearest = candidates.filter { gap(it) != Int.MAX_VALUE }.minByOrNull { gap(it) }
        if (nearest != null) {
            val b = Rect().also { nearest.getBoundsInScreen(it) }
            return SubmitTarget(nearest, b.exactCenterX(), b.exactCenterY(), "nearest")
        }

        if (allowScreenshot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bmp = screenshot()
            if (bmp != null) {
                val p = findPink(bmp, editRect)
                if (p != null) return SubmitTarget(null, p.first, p.second, "pink")
            }
        }
        return null
    }

    /** Centroid of pink/magenta pixels in the band around the input field. */
    private fun findPink(bmp: Bitmap, editRect: Rect): Pair<Float, Float>? {
        val scaleX = bmp.width.toFloat() / screenWidth
        val scaleY = bmp.height.toFloat() / screenHeight
        val top = ((editRect.top - editRect.height()) * scaleY).toInt().coerceIn(0, bmp.height - 1)
        val bottom = ((editRect.bottom + editRect.height()) * scaleY).toInt().coerceIn(top + 1, bmp.height)
        var sx = 0L; var sy = 0L; var n = 0
        var y = top
        while (y < bottom) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (r > 190 && g in 20..150 && b in 70..210 && r - g > 80 && b - g > 10) {
                    sx += x; sy += y; n++
                }
                x += 3
            }
            y += 3
        }
        if (n < 25) return null
        return Pair(sx.toFloat() / n / scaleX, sy.toFloat() / n / scaleY)
    }

    // ------------------------------------------------------------------ clicking

    /** Presses [t]: node click (or clickable ancestor) first, gesture tap as fallback. */
    suspend fun press(t: SubmitTarget): Boolean {
        var n = t.node
        var hops = 0
        while (n != null && hops < 5) {
            if (n.isClickable && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            n = n.parent
            hops++
        }
        return tap(t.x, t.y)
    }

    suspend fun tap(x: Float, y: Float): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        val dispatched = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(g: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    // ------------------------------------------------------------------ screenshot / OCR / colour

    val canScreenshot: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    suspend fun screenshot(): Bitmap? {
        if (!canScreenshot) return null
        val wait = 1100 - (System.currentTimeMillis() - lastShot)
        if (wait > 0) kotlinx.coroutines.delay(wait)
        lastShot = System.currentTimeMillis()
        return takeShot()
    }

    private suspend fun takeShot(): Bitmap? = suspendCancellableCoroutine { cont ->
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { cont.resume(null); return@suspendCancellableCoroutine }
        try {
            service.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                ContextCompat.getMainExecutor(service),
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        val hb = result.hardwareBuffer
                        val bmp = try {
                            Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                                ?.copy(Bitmap.Config.ARGB_8888, false)
                        } catch (_: Throwable) { null } finally { hb.close() }
                        if (cont.isActive) cont.resume(bmp)
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(null)
                    }
                })
        } catch (_: Throwable) {
            if (cont.isActive) cont.resume(null)
        }
    }

    /** Lines of text found by ML Kit (Latin model: digits and English words). */
    suspend fun ocr(bmp: Bitmap): List<String> = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { res ->
                val lines = res.textBlocks.flatMap { b -> b.lines.map { TextUtil.normalize(it.text) } }
                    .filter { it.isNotEmpty() }
                if (cont.isActive) cont.resume(lines)
            }
            .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
    }

    /** Share of strongly green pixels (sampled). */
    fun greenRatio(bmp: Bitmap): Double {
        var green = 0; var total = 0
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val c = bmp.getPixel(x, y)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                if (g > 110 && g > r + 40 && g > b + 40) green++
                total++
                x += 8
            }
            y += 8
        }
        return if (total == 0) 0.0 else green.toDouble() / total
    }
}

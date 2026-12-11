package com.autocodelt.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings as AndroidSettings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.autocodelt.R
import com.autocodelt.core.CodeParser
import com.autocodelt.data.CodeEntity
import com.autocodelt.data.CodeStatus
import com.autocodelt.data.Exporter
import com.autocodelt.data.Repository
import com.autocodelt.data.Settings
import com.autocodelt.databinding.ActivityMainBinding
import com.autocodelt.engine.EngineBus
import com.autocodelt.engine.EngineStatus
import com.autocodelt.engine.RunState
import com.autocodelt.service.LtAccessibilityService
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

@OptIn(ExperimentalCoroutinesApi::class)
class MainActivity : AppCompatActivity() {

    private enum class Filter { ALL, SUCCESS, FAILED, REMAINING }
    private data class AppInfo(val label: String, val pkg: String)

    companion object {
        private var lastShownSeq = 0L
    }

    private lateinit var b: ActivityMainBinding
    private lateinit var repo: Repository
    private lateinit var settings: Settings
    private val adapter = LogAdapter()

    private val batchId = MutableStateFlow(0L)
    private val filter = MutableStateFlow(Filter.ALL)
    private var allCodes: List<CodeEntity> = emptyList()
    private var shownCodes: List<CodeEntity> = emptyList()

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching { contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText() }.getOrNull()
            }
            if (text == null) toast("تعذّر قراءة الملف") else {
                val cur = b.etCodes.text.toString()
                b.etCodes.setText(if (cur.isBlank()) text else cur.trimEnd() + "\n" + text)
            }
        }
    }

    private var pendingCsv: String = ""
    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { it.write(pendingCsv.toByteArray(Charsets.UTF_8)) }
                }.isSuccess
            }
            toast(if (ok) "تم حفظ التقرير" else "تعذّر حفظ الملف")
        }
    }

    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL

        repo = Repository(this)
        settings = Settings(this)

        b.rvLog.layoutManager = LinearLayoutManager(this)
        b.rvLog.adapter = adapter

        b.btnEnableAccessibility.setOnClickListener {
            startActivity(Intent(AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        b.btnImport.setOnClickListener {
            importLauncher.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel"))
        }
        b.btnStart.setOnClickListener { lifecycleScope.launch { startNewRun() } }
        b.btnPause.setOnClickListener {
            LtAccessibilityService.instance?.pauseRun()
            toast("سيتوقف مؤقتاً بعد إنهاء الكود الحالي")
        }
        b.btnResume.setOnClickListener { lifecycleScope.launch { resumeCurrent() } }
        b.btnStop.setOnClickListener { lifecycleScope.launch { confirmStop() } }
        b.btnCopy.setOnClickListener { copyResults() }
        b.btnExport.setOnClickListener { exportCsv() }
        b.btnHistory.setOnClickListener { lifecycleScope.launch { showHistory() } }
        b.btnSettings.setOnClickListener { showSettings() }

        b.chipGroup.setOnCheckedStateChangeListener { _, ids ->
            filter.value = when (ids.firstOrNull()) {
                R.id.chipSuccess -> Filter.SUCCESS
                R.id.chipFailed -> Filter.FAILED
                R.id.chipRemaining -> Filter.REMAINING
                else -> Filter.ALL
            }
        }

        b.etCodes.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, bf: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = updateValidation()
        })

        lifecycleScope.launch {
            if (batchId.value == 0L) batchId.value = repo.dao.allBatches().firstOrNull()?.id ?: 0L
        }
        lifecycleScope.launch {
            batchId.flatMapLatest { id ->
                if (id == 0L) flowOf(emptyList()) else repo.dao.observeCodes(id)
            }.collect { list ->
                allCodes = list
                render()
            }
        }
        lifecycleScope.launch { filter.collect { render() } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                EngineBus.status.collect { onStatus(it) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    b.permissionCard.visibility =
                        if (LtAccessibilityService.instance == null) View.VISIBLE else View.GONE
                    updateButtons(EngineBus.status.value)
                    delay(1500)
                }
            }
        }
        autoDetectTarget()
        updateValidation()
    }

    // ------------------------------------------------------------------ rendering

    private fun render() {
        val list = when (filter.value) {
            Filter.ALL -> allCodes
            Filter.SUCCESS -> allCodes.filter { it.status == CodeStatus.SUCCESS }
            Filter.FAILED -> allCodes.filter { it.status == CodeStatus.FAILED || it.status == CodeStatus.UNCERTAIN }
            Filter.REMAINING -> allCodes.filter { it.status == CodeStatus.PENDING || it.status == CodeStatus.PROCESSING }
        }
        shownCodes = list
        adapter.submitList(list)

        val total = allCodes.size
        val success = allCodes.count { it.status == CodeStatus.SUCCESS }
        val failed = allCodes.count { it.status == CodeStatus.FAILED || it.status == CodeStatus.UNCERTAIN }
        val remaining = allCodes.count { it.status == CodeStatus.PENDING || it.status == CodeStatus.PROCESSING }
        b.tvTotal.text = "$total"
        b.tvSuccess.text = "$success"
        b.tvFailed.text = "$failed"
        b.tvRemaining.text = "$remaining"
        val pct = if (total == 0) 0 else (total - remaining) * 100 / total
        b.progressBar.progress = pct
        b.tvPercent.text = "$pct%"

        if (filter.value == Filter.ALL && EngineBus.status.value.state == RunState.RUNNING) {
            val idx = allCodes.indexOfFirst { it.status == CodeStatus.PENDING || it.status == CodeStatus.PROCESSING }
            if (idx >= 0) b.rvLog.scrollToPosition(idx)
        }
        updateButtons(EngineBus.status.value)
    }

    private fun updateButtons(s: EngineStatus) {
        val running = s.state == RunState.RUNNING || s.state == RunState.PAUSED
        val resumable = allCodes.any {
            it.status == CodeStatus.PENDING || it.status == CodeStatus.UNCERTAIN || it.status == CodeStatus.PROCESSING
        }
        b.btnStart.isEnabled = !running
        b.btnImport.isEnabled = !running
        b.btnPause.isEnabled = s.state == RunState.RUNNING
        b.btnResume.isEnabled = s.state == RunState.PAUSED || (!running && resumable)
        b.btnStop.isEnabled = running
    }

    private fun onStatus(s: EngineStatus) {
        b.tvStatus.text = when (s.state) {
            RunState.IDLE -> "جاهز"
            RunState.RUNNING -> "جاري التنفيذ… ${s.currentCode}"
            RunState.PAUSED -> "متوقف مؤقتاً"
            RunState.COMPLETED -> "✔ اكتملت جميع الأكواد"
            else -> "■ ${s.message.lineSequence().firstOrNull().orEmpty()}"
        }
        val color = when (s.state) {
            RunState.COMPLETED -> R.color.ok
            RunState.STOPPED_FAILED, RunState.STOPPED_ERROR -> R.color.fail
            RunState.STOPPED_UNKNOWN, RunState.PAUSED -> R.color.warn
            else -> R.color.text
        }
        b.tvStatus.setTextColor(ContextCompat.getColor(this, color))
        updateButtons(s)

        if (s.isTerminal && s.seq > lastShownSeq) {
            lastShownSeq = s.seq
            if (s.batchId != 0L) batchId.value = s.batchId
            if (s.state != RunState.STOPPED_USER) showReport(s)
        }
    }

    private fun showReport(s: EngineStatus) {
        lifecycleScope.launch {
            val codes = withContext(Dispatchers.IO) { repo.dao.codes(s.batchId) }
            val ok = codes.count { it.status == CodeStatus.SUCCESS }
            val bad = codes.count { it.status == CodeStatus.FAILED || it.status == CodeStatus.UNCERTAIN }
            val left = codes.count { it.status == CodeStatus.PENDING || it.status == CodeStatus.PROCESSING }
            val title = when (s.state) {
                RunState.COMPLETED -> "اكتمل التنفيذ"
                RunState.STOPPED_FAILED -> "فشل — تم إيقاف التنفيذ"
                RunState.STOPPED_UNKNOWN -> "رسالة غير معروفة — تم الإيقاف"
                else -> "توقف التنفيذ"
            }
            AlertDialog.Builder(this@MainActivity)
                .setTitle(title)
                .setMessage("${s.message}\n\nالناجحة: $ok\nالفاشلة/غير المؤكدة: $bad\nالمتبقية: $left")
                .setPositiveButton("حسناً", null)
                .setNeutralButton("نسخ التقرير") { _, _ -> copyToClipboard(Exporter.toText(codes)) }
                .showRtl()
        }
    }

    private fun updateValidation() {
        val r = CodeParser.parse(b.etCodes.text.toString())
        if (r.valid.isEmpty() && r.invalid.isEmpty()) {
            b.tvValidation.text = ""
            return
        }
        b.tvValidation.text = "صحيحة: ${r.valid.size}   |   غير صحيحة: ${r.invalid.size}   |   مكررة: ${r.duplicates}"
        b.tvValidation.setTextColor(
            ContextCompat.getColor(this, if (r.invalid.isEmpty()) R.color.ok else R.color.fail)
        )
    }

    // ------------------------------------------------------------------ actions

    private suspend fun startNewRun() {
        if (!ensureReadyToRun()) return

        val parsed = CodeParser.parse(b.etCodes.text.toString())
        if (parsed.valid.isEmpty()) {
            when {
                parsed.invalid.isNotEmpty() -> toast("لا توجد أكواد صحيحة (يجب أن يكون الكود 16 رقماً)")
                allCodes.any { it.status == CodeStatus.PENDING || it.status == CodeStatus.UNCERTAIN } -> resumeCurrent()
                else -> toast("الصق الأكواد أولاً")
            }
            return
        }
        if (parsed.invalid.isNotEmpty() &&
            !confirm("أكواد غير صحيحة", "يوجد ${parsed.invalid.size} سطر غير صحيح وسيتم تجاهله.\nالأكواد الصحيحة: ${parsed.valid.size}\n\nمتابعة؟")
        ) return

        val prep = repo.prepare(parsed.valid)
        if (prep.alreadySucceeded.isNotEmpty() || prep.alreadyUncertain.isNotEmpty()) {
            val msg = buildString {
                if (prep.alreadySucceeded.isNotEmpty()) append("• ${prep.alreadySucceeded.size} كود نُفّذ بنجاح سابقاً — سيتم تخطيه.\n")
                if (prep.alreadyUncertain.isNotEmpty()) append("• ${prep.alreadyUncertain.size} كود حالته غير مؤكدة في عملية سابقة — سيتم تخطيه (راجع السجل).\n")
                append("\nالأكواد التي ستُنفّذ: ${prep.toRun.size}")
            }
            if (!confirm("أكواد سبق التعامل معها", msg)) return
        }
        if (prep.toRun.isEmpty()) { toast("لا توجد أكواد جديدة للتنفيذ"); return }

        val hasOpen = allCodes.any { it.status == CodeStatus.PENDING || it.status == CodeStatus.UNCERTAIN }
        if (hasOpen && !confirm("توجد عملية غير مكتملة",
                "البدء بعملية جديدة؟ العملية السابقة تبقى محفوظة في «السجل السابق» ويمكنك استكمالها لاحقاً.")
        ) return

        val id = repo.createBatch(prep.toRun)
        batchId.value = id
        b.etCodes.setText("")
        LtAccessibilityService.instance?.startBatch(id)
    }

    private suspend fun confirmStop() {
        if (confirm("إيقاف نهائي", "سيتم إنهاء الكود الحالي وحفظ نتيجته ثم الإيقاف. يمكنك الاستكمال لاحقاً. متابعة؟", "إيقاف")) {
            LtAccessibilityService.instance?.stopRun()
        }
    }

    private suspend fun ensureReadyToRun(): Boolean {
        val svc = LtAccessibilityService.instance
        if (svc == null) {
            toast("فعّل خدمة إمكانية الوصول أولاً")
            b.permissionCard.visibility = View.VISIBLE
            return false
        }
        if (svc.engine.isRunning) { toast("هناك تنفيذ قيد العمل"); return false }
        if (settings.targetPackage.isBlank()) {
            toast("اختر تطبيق مبيعات LT أولاً")
            showSettings()
            return false
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        return true
    }

    /** Resume a paused run, or continue the current batch from the first unexecuted code. */
    private suspend fun resumeCurrent() {
        val svc = LtAccessibilityService.instance ?: run { toast("فعّل خدمة إمكانية الوصول أولاً"); return }
        if (svc.engine.isRunning) {
            svc.resumeRun()
            return
        }
        if (!ensureReadyToRun()) return
        val id = batchId.value
        if (id == 0L) { toast("لا توجد عملية للاستكمال"); return }

        withContext(Dispatchers.IO) {
            repo.dao.markProcessingAsUncertain(id, "انقطع التنفيذ قبل تأكيد النتيجة", System.currentTimeMillis())
        }
        for (item in withContext(Dispatchers.IO) { repo.dao.unresolved(id) }) {
            val pick = choose(
                "كود غير مؤكد",
                "الكود ${item.code}\nلم يُعرف مصيره (قد يكون نُفّذ فعلاً).\n${item.result}\n\nتحقق من تطبيق مبيعات LT ثم اختر:",
                listOf("إعادة تنفيذه", "اعتباره ناجحاً (تأكيد يدوي)", "اعتباره فاشلاً")
            )
            val now = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                when (pick) {
                    0 -> repo.dao.setStatus(item.id, CodeStatus.PENDING, "", "", now)
                    1 -> repo.dao.setStatus(item.id, CodeStatus.SUCCESS, "تأكيد يدوي", "", now)
                    2 -> repo.dao.setStatus(item.id, CodeStatus.FAILED, "تأكيد يدوي", "", now)
                    else -> {}
                }
            }
            if (pick < 0) return
        }
        val left = withContext(Dispatchers.IO) { repo.dao.pendingCount(id) }
        if (left == 0) { toast("لا توجد أكواد متبقية للتنفيذ"); return }
        svc.startBatch(id)
    }

    // ------------------------------------------------------------------ copy / export / history

    private fun copyResults() {
        if (shownCodes.isEmpty()) { toast("لا توجد نتائج"); return }
        copyToClipboard(Exporter.toText(shownCodes))
        toast("تم نسخ ${shownCodes.size} سطر")
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Auto Code LT", text))
    }

    private fun exportCsv() {
        if (allCodes.isEmpty()) { toast("لا توجد نتائج للتصدير"); return }
        pendingCsv = Exporter.toCsv(allCodes)
        val name = "AutoCodeLT_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".csv"
        exportLauncher.launch(name)
    }

    private suspend fun showHistory() {
        val batches = withContext(Dispatchers.IO) { repo.dao.allBatches() }
        if (batches.isEmpty()) { toast("لا يوجد سجل سابق"); return }
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val labels = withContext(Dispatchers.IO) {
            batches.map { bt ->
                val codes = repo.dao.codes(bt.id)
                val ok = codes.count { it.status == CodeStatus.SUCCESS }
                val bad = codes.count { it.status == CodeStatus.FAILED || it.status == CodeStatus.UNCERTAIN }
                "${fmt.format(Date(bt.createdAt))}\nالإجمالي ${codes.size} • ناجحة $ok • فاشلة $bad • متبقية ${codes.size - ok - bad}"
            }
        }
        val pick = choose("السجل السابق", "اختر عملية لعرضها أو استكمالها:", labels)
        if (pick < 0) return
        val action = choose("العملية", labels[pick], listOf("عرض / استكمال", "حذف من السجل"))
        when (action) {
            0 -> batchId.value = batches[pick].id
            1 -> if (confirm("حذف", "سيتم حذف هذه العملية ونتائجها نهائياً. متابعة؟", "حذف")) {
                withContext(Dispatchers.IO) { repo.dao.deleteBatch(batches[pick].id) }
                if (batchId.value == batches[pick].id) {
                    batchId.value = withContext(Dispatchers.IO) { repo.dao.allBatches().firstOrNull()?.id ?: 0L }
                }
            }
        }
    }

    // ------------------------------------------------------------------ settings

    private fun launcherApps(): List<AppInfo> {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(i, 0)
            .map { AppInfo(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private fun autoDetectTarget() {
        if (settings.targetPackage.isNotBlank()) return
        val guess = launcherApps().filter {
            it.label.contains("مبيعات") || it.label.contains("LT", ignoreCase = true)
        }
        if (guess.size == 1) {
            settings.targetPackage = guess[0].pkg
            toast("تم اختيار «${guess[0].label}» كتطبيق مبيعات LT")
        }
    }

    private fun showSettings() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        fun label(t: String) = box.addView(TextView(this).apply {
            text = t; textSize = 13f; setPadding(0, pad / 2, 0, 0)
            setTextColor(ContextCompat.getColor(context, R.color.muted))
        })

        fun field(t: String, value: String, numeric: Boolean, multiline: Boolean = false, hint: String = ""): EditText {
            label(t)
            val e = EditText(this).apply {
                setText(value)
                this.hint = hint
                inputType = when {
                    numeric -> InputType.TYPE_CLASS_NUMBER
                    multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                    else -> InputType.TYPE_CLASS_TEXT
                }
                textSize = 14f
            }
            box.addView(e)
            return e
        }

        val pkg = field("حزمة تطبيق مبيعات LT (Package name)", settings.targetPackage, false)
        val pick = Button(this).apply {
            text = "اختيار من التطبيقات المثبّتة"
            setOnClickListener {
                val apps = launcherApps()
                val sorted = apps.sortedByDescending {
                    it.label.contains("مبيعات") || it.label.contains("LT", ignoreCase = true)
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("اختر تطبيق مبيعات LT")
                    .setItems(sorted.map { "${it.label}\n${it.pkg}" }.toTypedArray()) { _, i -> pkg.setText(sorted[i].pkg) }
                    .showRtl()
            }
        }
        box.addView(pick)

        val resultT = field("أقصى انتظار لنتيجة العملية (ثوانٍ)", (settings.resultTimeoutMs / 1000).toString(), true)
        val closeT = field("أقصى انتظار لإغلاق نافذة النجاح (ثوانٍ)", (settings.closeTimeoutMs / 1000).toString(), true)
        val unknownT = field("رسالة غير معروفة ثابتة لمدة (ثوانٍ) = إيقاف", (settings.unknownStableMs / 1000).toString(), true)
        val betweenT = field("الانتظار بين الأكواد (مللي ثانية)", settings.betweenCodesMs.toString(), true)
        val tapY = field("موضع الضغط لإغلاق النافذة: % من ارتفاع الشاشة من الأعلى", settings.closeTapYPercent.toString(), true)

        val ocr = CheckBox(this).apply {
            text = "استخدام OCR وتحليل اللون عند عدم ظهور نص في الواجهة (أندرويد 11+)"
            isChecked = settings.useOcr
        }
        box.addView(ocr)

        val okW = field("كلمات النجاح (مفصولة بفاصلة — فارغ = الافتراضي)", settings.successWords, false, true,
            "نجاح, تمت العملية, success")
        val failW = field("كلمات الفشل (مفصولة بفاصلة — فارغ = الافتراضي)", settings.failWords, false, true,
            "فشل, خطأ, failed")

        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this)
            .setTitle("الإعدادات")
            .setView(scroll)
            .setPositiveButton("حفظ") { _, _ ->
                settings.targetPackage = pkg.text.toString()
                resultT.text.toString().toLongOrNull()?.let { settings.resultTimeoutMs = it * 1000 }
                closeT.text.toString().toLongOrNull()?.let { settings.closeTimeoutMs = it * 1000 }
                unknownT.text.toString().toLongOrNull()?.let { settings.unknownStableMs = it * 1000 }
                betweenT.text.toString().toLongOrNull()?.let { settings.betweenCodesMs = it }
                tapY.text.toString().toIntOrNull()?.let { settings.closeTapYPercent = it }
                settings.useOcr = ocr.isChecked
                settings.successWords = okW.text.toString()
                settings.failWords = failW.text.toString()
                toast("تم حفظ الإعدادات")
            }
            .setNegativeButton("إلغاء", null)
            .showRtl()
    }

    // ------------------------------------------------------------------ small helpers

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun AlertDialog.Builder.showRtl(): AlertDialog = create().also {
        it.window?.decorView?.layoutDirection = View.LAYOUT_DIRECTION_RTL
        it.show()
    }

    private suspend fun confirm(title: String, msg: String, ok: String = "متابعة"): Boolean =
        suspendCancellableCoroutine { c ->
            AlertDialog.Builder(this)
                .setTitle(title).setMessage(msg)
                .setPositiveButton(ok) { _, _ -> if (c.isActive) c.resume(true) }
                .setNegativeButton("إلغاء") { _, _ -> if (c.isActive) c.resume(false) }
                .setOnCancelListener { if (c.isActive) c.resume(false) }
                .showRtl()
        }

    /** Returns the chosen index, or -1 if cancelled. */
    private suspend fun choose(title: String, msg: String, options: List<String>): Int =
        suspendCancellableCoroutine { c ->
            // setMessage() would hide the list, so title + message go into a custom title view.
            val pad = (16 * resources.displayMetrics.density).toInt()
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(pad, pad, pad, pad / 2)
                addView(TextView(context).apply { text = title; textSize = 18f; setTypeface(typeface, android.graphics.Typeface.BOLD) })
                if (msg.isNotBlank()) addView(TextView(context).apply { text = msg; textSize = 14f; setPadding(0, pad / 2, 0, 0) })
            }
            AlertDialog.Builder(this)
                .setCustomTitle(header)
                .setItems(options.toTypedArray()) { _, i -> if (c.isActive) c.resume(i) }
                .setNegativeButton("إلغاء") { _, _ -> if (c.isActive) c.resume(-1) }
                .setOnCancelListener { if (c.isActive) c.resume(-1) }
                .showRtl()
        }
}

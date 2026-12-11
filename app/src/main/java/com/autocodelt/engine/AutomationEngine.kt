package com.autocodelt.engine

import android.content.Intent
import android.os.Build
import com.autocodelt.core.CardExtractor
import com.autocodelt.core.Keywords
import com.autocodelt.core.Outcome
import com.autocodelt.core.OutcomeClassifier
import com.autocodelt.core.TextUtil
import com.autocodelt.data.BatchStatus
import com.autocodelt.data.CodeEntity
import com.autocodelt.data.CodeStatus
import com.autocodelt.data.Repository
import com.autocodelt.data.Settings
import com.autocodelt.service.LtAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runs one batch, strictly one code at a time:
 *   type code -> press arrow -> wait for window -> classify -> save -> close window -> next.
 *
 * Safety rules:
 *  - a code is marked PROCESSING (persisted) right before the arrow is pressed; if the app dies
 *    after that it is recovered as UNCERTAIN and is never re-run automatically;
 *  - success needs positive evidence; failure and anything unrecognised stop the run;
 *  - nothing is tapped blindly: no input field / no arrow => stop.
 */
class AutomationEngine(
    private val service: LtAccessibilityService,
    private val repo: Repository,
    private val settings: Settings
) {
    @Volatile private var pauseRequested = false
    @Volatile private var stopRequested = false
    private var job: Job? = null
    private val dao get() = repo.dao
    private val ui get() = service.ui

    private sealed class Step {
        object Continue : Step()
        data class Halt(val state: RunState, val message: String) : Step()
    }

    private data class Observed(val outcome: Outcome, val fresh: List<String>, val ocrMode: Boolean)

    val isRunning: Boolean get() = job?.isActive == true

    fun start(scope: CoroutineScope, batchId: Long) {
        if (isRunning) return
        pauseRequested = false
        stopRequested = false
        job = scope.launch(Dispatchers.Default) {
            try {
                runBatch(batchId)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                finish(batchId, RunState.STOPPED_ERROR, "خطأ غير متوقع: ${t.javaClass.simpleName} ${t.message ?: ""}")
            }
        }
    }

    fun pause() { pauseRequested = true }
    fun resume() { pauseRequested = false }

    /** Graceful: the code that is being processed is finished and saved first. */
    fun stop() { stopRequested = true; pauseRequested = false }

    // ------------------------------------------------------------------ main loop

    private suspend fun runBatch(batchId: Long) {
        if (settings.targetPackage.isBlank()) {
            return finish(batchId, RunState.STOPPED_ERROR, "لم يتم اختيار تطبيق مبيعات LT. افتح «الإعدادات» واختره أولاً.")
        }
        dao.markProcessingAsUncertain(batchId, "انقطع التنفيذ قبل تأكيد النتيجة", System.currentTimeMillis())
        dao.unresolved(batchId).firstOrNull()?.let {
            return finish(batchId, RunState.STOPPED_UNKNOWN,
                "الكود ${it.code} حالته غير مؤكدة. حدّد مصيره (إعادة/فشل/نجاح) ثم استكمل.", it.code)
        }

        val keywords = settings.keywords()
        EngineBus.publish(RunState.RUNNING, batchId, "بدء التنفيذ")

        while (true) {
            if (stopRequested) return finish(batchId, RunState.STOPPED_USER, "تم الإيقاف بواسطة المستخدم")

            if (pauseRequested) {
                EngineBus.publish(RunState.PAUSED, batchId, "متوقف مؤقتاً")
                while (pauseRequested && !stopRequested) delay(250)
                if (stopRequested) return finish(batchId, RunState.STOPPED_USER, "تم الإيقاف بواسطة المستخدم")
            }

            val item = dao.nextPending(batchId)
            if (item == null) {
                dao.updateBatch(batchId, BatchStatus.COMPLETED, "اكتملت جميع الأكواد")
                return finish(batchId, RunState.COMPLETED, "اكتملت جميع الأكواد")
            }

            EngineBus.publish(RunState.RUNNING, batchId, "جاري تنفيذ الكود", item.code)
            when (val step = processOne(batchId, item, keywords)) {
                Step.Continue -> delay(settings.betweenCodesMs)
                is Step.Halt -> return finish(batchId, step.state, step.message, item.code)
            }
        }
    }

    private suspend fun finish(batchId: Long, state: RunState, message: String, code: String = "") {
        runCatching { dao.updateBatch(batchId, if (state == RunState.COMPLETED) BatchStatus.COMPLETED else BatchStatus.OPEN, message) }
        EngineBus.publish(state, batchId, message, code)
        if (state != RunState.STOPPED_USER) service.bringAppToFront()
    }

    // ------------------------------------------------------------------ one code

    private suspend fun processOne(batchId: Long, item: CodeEntity, kw: Keywords): Step {
        val pkg = settings.targetPackage

        ensureTargetReady(pkg)?.let { return Step.Halt(RunState.STOPPED_ERROR, it) }

        // 1) type the code and verify it is really in the field
        var typed = false
        for (attempt in 1..3) {
            val edit = ui.findEditable(ui.targetRoots(pkg)) ?: break
            if (ui.typeInto(edit, item.code)) { typed = true; break }
            delay(400)
        }
        if (!typed) return Step.Halt(RunState.STOPPED_ERROR, "تعذّر إدخال الكود في الحقل أو التحقق منه. لم يتم تنفيذ أي شيء.")

        // 2) baseline of the screen before submitting (used to recognise the NEW result window)
        val roots = ui.targetRoots(pkg)
        val edit = ui.findEditable(roots)
            ?: return Step.Halt(RunState.STOPPED_ERROR, "اختفى حقل الإدخال بعد كتابة الكود.")
        var baselineTexts = ui.collectTexts(roots)
        val ocrMode = baselineTexts.size < 3 && settings.useOcr && ui.canScreenshot
        var baseGreen = 0.0
        var baseline: Set<String>
        if (ocrMode) {
            val shot = ui.screenshot()
            baseGreen = shot?.let { ui.greenRatio(it) } ?: 0.0
            baseline = shot?.let { ui.ocr(it) }.orEmpty().toSet()
        } else {
            baseline = baselineTexts.toSet()
        }

        // 3) locate the arrow BEFORE marking the code as submitted
        val target = ui.findSubmit(roots, edit, allowScreenshot = true)
            ?: return Step.Halt(RunState.STOPPED_ERROR, "لم يتم العثور على السهم الوردي. لم يتم تنفيذ الكود ${item.code}.")

        // 4) persist "submitted" first, then press
        dao.setStatus(item.id, CodeStatus.PROCESSING, "", "", System.currentTimeMillis())
        if (!ui.press(target)) {
            dao.setStatus(item.id, CodeStatus.PENDING, "", "", System.currentTimeMillis())
            return Step.Halt(RunState.STOPPED_ERROR, "فشل الضغط على السهم. لم يتم تنفيذ الكود ${item.code}.")
        }

        // 5) wait for the result window
        val seen = waitForOutcome(pkg, item.code, baseline, baseGreen, kw, ocrMode)
        val now = System.currentTimeMillis()
        return when (val o = seen.outcome) {
            is Outcome.Success -> {
                dao.setStatus(item.id, CodeStatus.SUCCESS, o.card, o.raw, now)
                if (closeResultWindow(pkg, seen.fresh, ocrMode)) Step.Continue
                else Step.Halt(RunState.STOPPED_UNKNOWN,
                    "تم حفظ نتيجة الكود ${item.code} (${o.card}) لكن نافذة النجاح لم تُغلق. أغلقها يدوياً ثم استكمل.")
            }
            is Outcome.Failure -> {
                dao.setStatus(item.id, CodeStatus.FAILED, o.message, o.message, now)
                Step.Halt(RunState.STOPPED_FAILED, "فشل الكود ${item.code}: ${o.message}")
            }
            is Outcome.Unknown -> {
                dao.setStatus(item.id, CodeStatus.UNCERTAIN, o.text, o.text, now)
                Step.Halt(RunState.STOPPED_UNKNOWN, "ظهرت رسالة غير معروفة بعد الكود ${item.code}:\n${o.text}")
            }
            Outcome.Waiting -> {
                dao.setStatus(item.id, CodeStatus.UNCERTAIN, "لم تظهر نتيجة", "", now)
                Step.Halt(RunState.STOPPED_UNKNOWN, "لم تظهر أي نتيجة للكود ${item.code} خلال المهلة.")
            }
        }
    }

    /** Returns an error message, or null when LT is in front and its input field is visible. */
    private suspend fun ensureTargetReady(pkg: String): String? {
        if (ui.targetRoots(pkg).isEmpty()) {
            val intent = service.packageManager.getLaunchIntentForPackage(pkg)
                ?: return "تطبيق مبيعات LT غير مثبّت أو الحزمة المحددة غير صحيحة ($pkg)."
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            service.startActivity(intent)
            var waited = 0L
            while (ui.targetRoots(pkg).isEmpty() && waited < 12_000) { delay(400); waited += 400 }
            if (ui.targetRoots(pkg).isEmpty()) return "تعذّر فتح تطبيق مبيعات LT."
        }
        var waited = 0L
        while (ui.findEditable(ui.targetRoots(pkg)) == null && waited < 6_000) { delay(400); waited += 400 }
        if (ui.findEditable(ui.targetRoots(pkg)) == null) {
            return "لم يتم العثور على حقل إدخال الكود. افتح شاشة إدخال الكود في مبيعات LT ثم استكمل."
        }
        return null
    }

    // ------------------------------------------------------------------ waiting for the result

    private suspend fun waitForOutcome(
        pkg: String, code: String, baseline: Set<String>, baseGreen: Double,
        kw: Keywords, ocrMode: Boolean
    ): Observed {
        val start = System.currentTimeMillis()
        val timeout = settings.resultTimeoutMs
        var lastFresh: List<String> = emptyList()
        var lastChange = start
        var missingSince = 0L

        while (System.currentTimeMillis() - start < timeout) {
            delay(400)
            val roots = ui.targetRoots(pkg)
            if (roots.isEmpty()) {
                if (missingSince == 0L) missingSince = System.currentTimeMillis()
                if (System.currentTimeMillis() - missingSince > 6_000) {
                    return Observed(Outcome.Unknown("خرج تطبيق مبيعات LT من الشاشة أثناء انتظار النتيجة (ربما توقف)."), emptyList(), ocrMode)
                }
                continue
            }
            missingSince = 0L

            var green = false
            val texts: List<String> = if (ocrMode) {
                val shot = ui.screenshot()
                if (shot != null) {
                    green = ui.greenRatio(shot) - baseGreen > 0.03
                    ui.ocr(shot)
                } else emptyList()
            } else ui.collectTexts(roots)

            val fresh = OutcomeClassifier.newTexts(baseline, texts)
            var outcome = OutcomeClassifier.classify(fresh, code, kw, green)

            // A number + green window without keywords: confirm colour with a screenshot.
            if (outcome is Outcome.Unknown && !ocrMode && ui.canScreenshot &&
                CardExtractor.extract(fresh, code) != null
            ) {
                ui.screenshot()?.let { shot ->
                    outcome = OutcomeClassifier.classify(fresh, code, kw, ui.greenRatio(shot) > 0.05)
                }
            }

            when (val o = outcome) {
                Outcome.Waiting -> {}
                is Outcome.Failure -> return Observed(o, fresh, ocrMode)
                is Outcome.Success -> {
                    // let the window finish rendering so the card number is complete
                    delay(600)
                    val roots2 = ui.targetRoots(pkg)
                    val texts2 = if (ocrMode) ui.screenshot()?.let { ui.ocr(it) }.orEmpty() else ui.collectTexts(roots2)
                    val fresh2 = OutcomeClassifier.newTexts(baseline, texts2)
                    val again = OutcomeClassifier.classify(fresh2, code, kw, green)
                    return if (again is Outcome.Success) Observed(again, fresh2, ocrMode) else Observed(o, fresh, ocrMode)
                }
                is Outcome.Unknown -> {
                    if (fresh != lastFresh) {
                        lastFresh = fresh
                        lastChange = System.currentTimeMillis()
                    } else if (System.currentTimeMillis() - lastChange >= settings.unknownStableMs) {
                        return Observed(o, fresh, ocrMode)
                    }
                }
            }
        }
        return if (lastFresh.isNotEmpty())
            Observed(Outcome.Unknown(lastFresh.joinToString(" | ").take(300)), lastFresh, ocrMode)
        else Observed(Outcome.Waiting, emptyList(), ocrMode)
    }

    // ------------------------------------------------------------------ closing the success window

    /**
     * Taps in the top area (outside the dialog) and waits until the result window is gone
     * and the input screen is back. Never taps anywhere else.
     */
    private suspend fun closeResultWindow(pkg: String, resultTexts: List<String>, ocrMode: Boolean): Boolean {
        val x = ui.screenWidth / 2f
        val y = ui.screenHeight * settings.closeTapYPercent / 100f
        val perAttempt = (settings.closeTimeoutMs / 3).coerceAtLeast(1_500)

        repeat(3) {
            ui.tap(x, y)
            val until = System.currentTimeMillis() + perAttempt
            var goneStreak = 0
            while (System.currentTimeMillis() < until) {
                delay(350)
                val roots = ui.targetRoots(pkg)
                if (roots.isEmpty()) { goneStreak = 0; continue }
                val current: Set<String> = if (ocrMode) ui.screenshot()?.let { ui.ocr(it) }.orEmpty().toSet()
                else ui.collectTexts(roots).toSet()
                val remaining = resultTexts.count { it in current }
                val gone = resultTexts.isEmpty() || remaining == 0 ||
                        remaining.toDouble() / resultTexts.size <= 0.2
                val backToInput = ui.findEditable(roots) != null
                if (gone && backToInput) {
                    goneStreak++
                    if (goneStreak >= 2) return true   // stable for two checks
                } else goneStreak = 0
            }
        }
        return false
    }
}

package com.autocodelt.data

import android.content.Context
import com.autocodelt.core.Keywords

/** User-adjustable settings, persisted in SharedPreferences. */
class Settings(context: Context) {
    private val p = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Package name of "مبيعات LT". Empty = not chosen yet. */
    var targetPackage: String
        get() = p.getString("targetPackage", "") ?: ""
        set(v) = p.edit().putString("targetPackage", v.trim()).apply()

    /** Max wait for a result window after pressing the arrow. */
    var resultTimeoutMs: Long
        get() = p.getLong("resultTimeoutMs", 20_000)
        set(v) = p.edit().putLong("resultTimeoutMs", v.coerceIn(3_000, 120_000)).apply()

    /** Max wait for the result window to disappear after closing it. */
    var closeTimeoutMs: Long
        get() = p.getLong("closeTimeoutMs", 8_000)
        set(v) = p.edit().putLong("closeTimeoutMs", v.coerceIn(2_000, 60_000)).apply()

    /** Pause between finishing one code and starting the next. */
    var betweenCodesMs: Long
        get() = p.getLong("betweenCodesMs", 700)
        set(v) = p.edit().putLong("betweenCodesMs", v.coerceIn(200, 10_000)).apply()

    /** Unrecognised text that stays unchanged this long => stop as "unknown". */
    var unknownStableMs: Long
        get() = p.getLong("unknownStableMs", 4_000)
        set(v) = p.edit().putLong("unknownStableMs", v.coerceIn(1_500, 30_000)).apply()

    /** Where to tap to close the result window, as % of screen height (top area). */
    var closeTapYPercent: Int
        get() = p.getInt("closeTapYPercent", 6)
        set(v) = p.edit().putInt("closeTapYPercent", v.coerceIn(1, 40)).apply()

    var useOcr: Boolean
        get() = p.getBoolean("useOcr", true)
        set(v) = p.edit().putBoolean("useOcr", v).apply()

    var successWords: String
        get() = p.getString("successWords", "") ?: ""
        set(v) = p.edit().putString("successWords", v).apply()

    var failWords: String
        get() = p.getString("failWords", "") ?: ""
        set(v) = p.edit().putString("failWords", v).apply()

    fun keywords(): Keywords = Keywords.fromCsv(successWords, failWords)
}

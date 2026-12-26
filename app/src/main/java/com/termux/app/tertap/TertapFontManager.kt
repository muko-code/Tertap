package com.termux.app.tertap

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.widget.TextView
import com.tertap.core.document.RunStyle
import com.tertap.core.editor.TertapHzEngine
import com.tertap.core.text.TurkishTextRules
import com.tertap.core.typography.FontAxes
import com.tertap.core.typography.FontMode
import com.tertap.core.typography.FontState
import com.tertap.core.typography.TertapTypography
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Thread-safe Android-side variable font manager for Layers 1, 5, and 6.
 *
 * Loads the bundled Google Fonts `Roboto Serif` variable TTFs (Roman and true
 * Italic) on API 26+ via [Typeface.Builder] and `fontVariationSettings`
 * (`GRAD`, `opsz`, `wdth`, `wght`), backed by a thread-safe [ConcurrentHashMap]
 * lazy 13-step `wdth` pool (`97.0, 97.5, ..., 103.0`) keyed on base typography
 * settings (`GRAD`, `opsz`, `style`) so UI drawing and background typesetting
 * threads can share pooled immutable [Typeface] instances concurrently without races.
 *
 * Never uses artificial `Paint.textScaleX` scaling.
 */
class TertapFontManager(context: Context) {
    private val assets: AssetManager = context.applicationContext.assets

    private val cachedDarkTheme = AtomicReference<Boolean?>(null)
    private val themeClearLock = Any()

    private val cache = ConcurrentHashMap<CacheKey, Typeface>(64)

    @Volatile
    private var cachedHasBookFonts: Boolean? = null

    /** Returns `true` when both Roboto Serif variable font assets are readable. */
    fun hasBookFonts(): Boolean {
        cachedHasBookFonts?.let { return it }
        val present = assetExists(TertapTypography.ASSET_ROMAN) && assetExists(TertapTypography.ASSET_ITALIC)
        cachedHasBookFonts = present
        return present
    }

    /** Returns `true` when the device supports OpenType variable fonts (`wdth` axis on API 26+). */
    fun supportsVariableWidth(): Boolean =
        Build.VERSION.SDK_INT >= 26 && hasBookFonts()

    /** Current number of lazily cached `Typeface` instances in the pool. */
    val poolSize: Int
        get() = cache.size

    /** Clears all cached `Typeface` instances (e.g. when typography preferences change). */
    fun clearPool() {
        synchronized(themeClearLock) {
            cache.clear()
            cachedDarkTheme.set(null)
        }
    }

    /**
     * Resolves a pooled, thread-safe [Typeface] for [state], [style] and rendered [sizeSp].
     *
     * In [FontMode.BOOK], `opsz` is matched to [sizeSp], `GRAD` uses the AMOLED
     * dark-theme default (`-50`), `wght` reflects [RunStyle.bold], `wdth` is snapped
     * to the 13-step `97.0..103.0` (`0.5`) pool when micro-flexing, and true italic
     * uses the separate Italic variable TTF.
     * In [FontMode.TERMINAL], returns the system monospace face.
     */
    @JvmOverloads
    fun typeface(
        state: FontState,
        style: RunStyle = RunStyle.NORMAL,
        sizeSp: Float = state.sizeSp,
    ): Typeface {
        if (state.mode == FontMode.TERMINAL) {
            return Typeface.create(Typeface.MONOSPACE, androidStyle(style))
        }
        val effectiveWdth = if (state.wdth == TertapTypography.DEFAULT_WDTH) {
            TertapTypography.DEFAULT_WDTH
        } else {
            TertapHzEngine.snapWdth(state.wdth)
        }
        val effectiveState = if (effectiveWdth == state.wdth) state else state.copy(wdth = effectiveWdth)
        val axes = effectiveState.axes(style, sizeSp)
        val variation = axes.toVariationSettings()
        val key = CacheKey(effectiveState.mode, style, variation)

        val prevTheme = cachedDarkTheme.get()
        if (prevTheme != effectiveState.darkTheme) {
            synchronized(themeClearLock) {
                val current = cachedDarkTheme.get()
                if (current != null && current != effectiveState.darkTheme) {
                    cache.clear()
                }
                cachedDarkTheme.set(effectiveState.darkTheme)
            }
        }

        cache[key]?.let { return it }

        val built = buildBookTypeface(style, axes, variation)
        if (cache.size >= MAX_CACHE_ENTRIES) {
            // Bounded pool safety: evict a single entry if at capacity before inserting.
            val iter = cache.keys.iterator()
            if (iter.hasNext()) {
                cache.remove(iter.next())
            }
        }
        return cache.putIfAbsent(key, built) ?: built
    }

    /** Convenience pooled lookup for a specific quantized `wdth` step (`97.0..103.0`, step `0.5`). */
    @JvmOverloads
    fun typefaceForWdth(
        state: FontState,
        wdth: Float,
        style: RunStyle = RunStyle.NORMAL,
        sizeSp: Float = state.sizeSp,
    ): Typeface {
        val snapped = TertapHzEngine.snapWdth(wdth)
        return typeface(state.copy(wdth = snapped), style, sizeSp)
    }

    /** Applies typeface, merged variation settings (API 26+) and `tr-TR` locale to a [Paint]. */
    @JvmOverloads
    fun applyToPaint(
        paint: Paint,
        state: FontState,
        style: RunStyle = RunStyle.NORMAL,
        sizeSp: Float = state.sizeSp,
    ) {
        val effectiveWdth = if (state.mode == FontMode.BOOK && state.wdth != TertapTypography.DEFAULT_WDTH) {
            TertapHzEngine.snapWdth(state.wdth)
        } else {
            TertapTypography.DEFAULT_WDTH
        }
        val effectiveState = if (effectiveWdth == state.wdth) state else state.copy(wdth = effectiveWdth)
        paint.typeface = typeface(effectiveState, style, sizeSp)
        paint.textLocale = TurkishTextRules.TR_LOCALE
        paint.textScaleX = 1.0f
        if (Build.VERSION.SDK_INT >= 26) {
            paint.fontVariationSettings = effectiveState.variationSettings(style, sizeSp)
        }
    }

    /** Applies typeface, variation settings (API 26+) and `tr-TR` locale to a [TextView]. */
    @JvmOverloads
    fun applyToTextView(
        view: TextView,
        state: FontState,
        style: RunStyle = RunStyle.NORMAL,
        sizeSp: Float = state.sizeSp,
    ) {
        view.typeface = typeface(state, style, sizeSp)
        view.textLocale = TurkishTextRules.TR_LOCALE
        if (Build.VERSION.SDK_INT >= 26) {
            view.fontVariationSettings = state.variationSettings(style, sizeSp)
        }
    }

    private fun buildBookTypeface(style: RunStyle, axes: FontAxes, variation: String): Typeface {
        val assetPath = TertapTypography.assetPath(style)
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                val built = Typeface.Builder(assets, assetPath)
                    .setFontVariationSettings(variation)
                    .setWeight(axes.wght.toInt())
                    .setItalic(style.italic)
                    .build()
                if (built != null) return built
            } catch (_: Exception) {
                // Fall through to legacy/system fallback below.
            }
        }
        try {
            val base = Typeface.createFromAsset(assets, assetPath)
            if (base != null) {
                return if (style.bold) Typeface.create(base, Typeface.BOLD) else base
            }
        } catch (_: Exception) {
            // Fall through to system serif fallback.
        }
        return Typeface.create(Typeface.SERIF, androidStyle(style))
    }

    private fun assetExists(path: String): Boolean = try {
        assets.open(path).use { true }
    } catch (_: Exception) {
        false
    }

    private fun androidStyle(style: RunStyle): Int = when (style) {
        RunStyle.NORMAL -> Typeface.NORMAL
        RunStyle.ITALIC -> Typeface.ITALIC
        RunStyle.BOLD -> Typeface.BOLD
        RunStyle.BOLD_ITALIC -> Typeface.BOLD_ITALIC
    }

    private data class CacheKey(val mode: FontMode, val style: RunStyle, val variation: String)

    companion object {
        // Holds 13 wdth steps x 4 styles x active sizes comfortably without per-frame rebuilds.
        private const val MAX_CACHE_ENTRIES = 128
    }
}

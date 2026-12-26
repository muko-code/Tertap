package com.tertap.core.editor

import kotlin.math.abs
import kotlin.math.round

/**
 * Layer 5 co-balanced micro-typography engine (`TertapHzEngine`).
 *
 * Distributes a justified line's expansion or compression need jointly between
 * Roboto Serif's real OpenType `wdth` axis (`97.0..103.0`, quantized to 13 `0.5`-unit pool steps)
 * and inter-word spacing (`0.92x–1.15x` normal target, `0.90x–1.20x` hard band),
 * then re-measures with the real quantized `wdth` typeface and distributes the exact
 * remaining pixel difference across inter-word spaces for crisp right-edge alignment.
 *
 * Never uses artificial horizontal scaling (`Paint.textScaleX`).
 */
object TertapHzEngine {

    /** Neutral `wdth` axis value (`100.0`). */
    const val DEFAULT_WDTH: Float = 100.0f

    /** Quantization step for the 13-entry `Typeface` pool (`97.0, 97.5, ..., 103.0`). */
    const val WDTH_STEP: Float = 0.5f

    /** Soft/normal target `wdth` range (`98.0..102.0`). */
    const val NORMAL_MIN_WDTH: Float = 98.0f
    const val NORMAL_MAX_WDTH: Float = 102.0f

    /** Hard ceiling `wdth` range (`97.0..103.0`); NEVER exceeded even on extreme lines. */
    const val HARD_MIN_WDTH: Float = 97.0f
    const val HARD_MAX_WDTH: Float = 103.0f

    /** Normal target inter-word space multiplier band (`0.92x..1.15x`). */
    const val NORMAL_MIN_SPACE_SCALE: Float = 0.92f
    const val NORMAL_MAX_SPACE_SCALE: Float = 1.15f

    /** Hard ceiling inter-word space multiplier band (`0.90x..1.20x`). */
    const val HARD_MIN_SPACE_SCALE: Float = 0.90f
    const val HARD_MAX_SPACE_SCALE: Float = 1.20f

    /** Effective ±2.5% micro-elasticity budget exposed to Knuth–Plass DP at `wdth = 100`. */
    const val DP_ELASTICITY_FRACTION: Float = 0.025f

    /** All 13 quantized `wdth` steps in the lazy `Typeface` pool (`97.0` to `103.0` by `0.5`). */
    @JvmField
    val POOL_STEPS: FloatArray = FloatArray(13) { i -> HARD_MIN_WDTH + i * WDTH_STEP }

    /** Clamps [rawWdth] into `[97.0, 103.0]` and snaps to the nearest `0.5` pool step. */
    @JvmStatic
    fun snapWdth(rawWdth: Float): Float {
        if (!rawWdth.isFinite()) return DEFAULT_WDTH
        val clamped = rawWdth.coerceIn(HARD_MIN_WDTH, HARD_MAX_WDTH)
        return round(clamped * 2f) / 2f
    }

    /** Result of co-balanced two-phase line justification. */
    data class LineBalanceResult(
        /** Final snapped `wdth` in `[97.0, 103.0]` (step `0.5`). */
        val wdth: Float,
        /** Exact measured glyph width (words + virtual hyphen, excluding spaces) at [wdth]. */
        val measuredTextWidth: Float,
        /** Exact inter-word space multiplier distributing the remaining pixel delta. */
        val spaceScale: Float,
    )

    /**
     * Two-phase co-balanced justification solver for a single justified line:
     * 1. Computes an initial co-balanced split between `wdth` and word-spacing so neither side
     *    absorbs the whole line delta alone.
     * 2. Snaps `wdth` to the nearest `0.5` pool step and calls [measureTextAtWdth] with that
     *    real `wdth` typeface.
     * 3. Distributes the exact remaining pixel difference across the inter-word spaces.
     * 4. If `spaceScale` lands outside the target band and `wdth` still has headroom within
     *    `97.0..103.0`, steps `wdth` by `0.5` and re-measures until balanced or ceiling hit.
     * 5. Safety valve: `wdth` NEVER exceeds `[97.0, 103.0]`; impossible lines absorb residual
     *    slack into word spacing without overflowing or clipping the right edge.
     */
    fun solveLine(
        targetWidth: Float,
        naturalTextWidthAt100: Float,
        totalGlueWidth: Float,
        measureTextAtWdth: (wdth: Float) -> Float,
    ): LineBalanceResult {
        if (naturalTextWidthAt100 <= 0f || totalGlueWidth <= 0f) {
            return LineBalanceResult(
                wdth = DEFAULT_WDTH,
                measuredTextWidth = naturalTextWidthAt100,
                spaceScale = 1.0f,
            )
        }

        val delta = targetWidth - (naturalTextWidthAt100 + totalGlueWidth)
        if (abs(delta) <= 0.05f) {
            return LineBalanceResult(
                wdth = DEFAULT_WDTH,
                measuredTextWidth = naturalTextWidthAt100,
                spaceScale = 1.0f,
            )
        }

        // Phase 1: Co-balanced initial share between wdth and word-spacing.
        val rawTargetWdth = if (delta > 0f) {
            val softSpaceCap = totalGlueWidth * (NORMAL_MAX_SPACE_SCALE - 1.0f) // +15%
            val softGlyphCap = naturalTextWidthAt100 * ((NORMAL_MAX_WDTH - DEFAULT_WDTH) / 100f) // +2%
            val denom = (softSpaceCap + softGlyphCap).coerceAtLeast(0.001f)
            val glyphShare = delta * (softGlyphCap / denom)
            DEFAULT_WDTH + (glyphShare / naturalTextWidthAt100) * 100f
        } else {
            val softSpaceCap = totalGlueWidth * (1.0f - NORMAL_MIN_SPACE_SCALE) // -8%
            val softGlyphCap = naturalTextWidthAt100 * ((DEFAULT_WDTH - NORMAL_MIN_WDTH) / 100f) // -2%
            val denom = (softSpaceCap + softGlyphCap).coerceAtLeast(0.001f)
            val glyphShare = delta * (softGlyphCap / denom)
            DEFAULT_WDTH + (glyphShare / naturalTextWidthAt100) * 100f
        }

        var wdth = snapWdth(rawTargetWdth)
        var measuredTextW = if (wdth == DEFAULT_WDTH) naturalTextWidthAt100 else measureTextAtWdth(wdth)
        var spaceScale = computeSpaceScale(targetWidth, measuredTextW, totalGlueWidth)

        // Phase 2: Step refinement with real typeface measurements.
        // First try bringing spaceScale into the normal band while staying inside normal wdth (98..102),
        // then if still outside hard space band (0.90..1.20), step up to hard wdth ceiling (97..103).
        var guard = 0
        while (guard < 14) {
            guard++
            val needWider = (spaceScale > NORMAL_MAX_SPACE_SCALE && wdth < NORMAL_MAX_WDTH) ||
                (spaceScale > HARD_MAX_SPACE_SCALE && wdth < HARD_MAX_WDTH)
            val needNarrower = (spaceScale < NORMAL_MIN_SPACE_SCALE && wdth > NORMAL_MIN_WDTH) ||
                (spaceScale < HARD_MIN_SPACE_SCALE && wdth > HARD_MIN_WDTH)

            if (needWider) {
                val nextW = snapWdth(wdth + WDTH_STEP)
                if (nextW == wdth) break
                val nextTextW = if (nextW == DEFAULT_WDTH) naturalTextWidthAt100 else measureTextAtWdth(nextW)
                val nextScale = computeSpaceScale(targetWidth, nextTextW, totalGlueWidth)
                // Accept step only if wider glyphs actually reduce spaceScale without overshooting below normal min.
                if (nextScale < spaceScale - 0.0005f &&
                    (nextScale >= NORMAL_MIN_SPACE_SCALE || abs(nextScale - 1f) < abs(spaceScale - 1f))
                ) {
                    wdth = nextW
                    measuredTextW = nextTextW
                    spaceScale = nextScale
                } else {
                    break
                }
            } else if (needNarrower) {
                val nextW = snapWdth(wdth - WDTH_STEP)
                if (nextW == wdth) break
                val nextTextW = if (nextW == DEFAULT_WDTH) naturalTextWidthAt100 else measureTextAtWdth(nextW)
                val nextScale = computeSpaceScale(targetWidth, nextTextW, totalGlueWidth)
                // Accept step only if narrower glyphs actually increase spaceScale without overshooting above normal max.
                if (nextScale > spaceScale + 0.0005f &&
                    (nextScale <= NORMAL_MAX_SPACE_SCALE || abs(nextScale - 1f) < abs(spaceScale - 1f))
                ) {
                    wdth = nextW
                    measuredTextW = nextTextW
                    spaceScale = nextScale
                } else {
                    break
                }
            } else {
                break
            }
        }

        return LineBalanceResult(
            wdth = wdth,
            measuredTextWidth = measuredTextW,
            spaceScale = spaceScale,
        )
    }

    private fun computeSpaceScale(targetWidth: Float, measuredTextWidth: Float, totalGlueWidth: Float): Float {
        val remDelta = targetWidth - measuredTextWidth - totalGlueWidth
        return ((totalGlueWidth + remDelta) / totalGlueWidth).coerceAtLeast(0.5f)
    }
}

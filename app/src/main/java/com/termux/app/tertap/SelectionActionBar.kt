package com.termux.app.tertap

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Minimalist `0dp` sharp-cornered TUI selection action bar (`Kopyala`, `Kes`, `Yapıştır`, `Tümünü Seç`)
 * rendered in place of Android's floating system `ActionMode` menu.
 *
 * - Pure AMOLED dark surface (`#080808`) with `1dp` `#2A2A2A` border (`0dp` radius, zero elevation).
 * - Non-focusable [PopupWindow] so showing or tapping it never steals soft-keyboard focus.
 * - Never creates a Magnifier or zoom bubble.
 */
internal class SelectionActionBar(
    context: Context,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onCopy()
        fun onCut()
        fun onPaste()
        fun onSelectAll()
    }

    private val density: Float = context.resources.displayMetrics.density.coerceAtLeast(1f)
    private val container: LinearLayout
    val copyButton: TextView
    val cutButton: TextView
    val pasteButton: TextView
    val selectAllButton: TextView
    private val cutDivider: View
    private val pasteDivider: View
    private val popup: PopupWindow

    /** Tracks logical visibility even in headless/test windows without an attached window token. */
    var isVisible: Boolean = false
        private set

    init {
        container = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(COLOR_BG)
                cornerRadius = 0f
                setStroke(dp(1), COLOR_BORDER)
            }
        }

        copyButton = makeActionButton(context, "Kopyala") { callbacks.onCopy() }
        cutDivider = makeHairline(context)
        cutButton = makeActionButton(context, "Kes") { callbacks.onCut() }
        pasteDivider = makeHairline(context)
        pasteButton = makeActionButton(context, "Yapıştır") { callbacks.onPaste() }
        val selectAllDivider = makeHairline(context)
        selectAllButton = makeActionButton(context, "Tümünü Seç") { callbacks.onSelectAll() }

        val btnHeight = dp(38)
        container.addView(copyButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btnHeight))
        container.addView(cutDivider, LinearLayout.LayoutParams(dp(1), dp(22)))
        container.addView(cutButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btnHeight))
        container.addView(pasteDivider, LinearLayout.LayoutParams(dp(1), dp(22)))
        container.addView(pasteButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btnHeight))
        container.addView(selectAllDivider, LinearLayout.LayoutParams(dp(1), dp(22)))
        container.addView(selectAllButton, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btnHeight))

        popup = PopupWindow(
            container,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false,
        ).apply {
            isFocusable = false
            isTouchable = true
            isOutsideTouchable = false
            isClippingEnabled = true
            elevation = 0f
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
    }

    /** Shows or repositions the `0dp` TUI bar cleanly above (or below) the selection rect. */
    fun show(
        anchor: View,
        selectionCenterXInView: Float,
        selectionTopYInView: Float,
        selectionBottomYInView: Float,
        readOnly: Boolean,
    ) {
        val editVisibility = if (readOnly) View.GONE else View.VISIBLE
        cutButton.visibility = editVisibility
        cutDivider.visibility = editVisibility
        pasteButton.visibility = editVisibility
        pasteDivider.visibility = editVisibility

        isVisible = true
        if (anchor.windowToken == null || anchor.width <= 0 || anchor.height <= 0) {
            return
        }

        container.measure(
            View.MeasureSpec.makeMeasureSpec(anchor.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(anchor.height, View.MeasureSpec.AT_MOST),
        )
        val barW = container.measuredWidth.coerceAtLeast(dp(120))
        val barH = container.measuredHeight.coerceAtLeast(dp(38))
        val margin = dp(8)

        val loc = IntArray(2)
        anchor.getLocationInWindow(loc)

        val desiredX = loc[0] + (selectionCenterXInView - barW * 0.5f).roundToInt()
        val minX = loc[0] + margin
        val maxX = (loc[0] + anchor.width - barW - margin).coerceAtLeast(minX)
        val finalX = desiredX.coerceIn(minX, maxX)

        val aboveY = loc[1] + selectionTopYInView.roundToInt() - barH - dp(10)
        val belowY = loc[1] + selectionBottomYInView.roundToInt() + dp(20)
        val minY = loc[1] + margin
        val maxY = (loc[1] + anchor.height - barH - margin).coerceAtLeast(minY)
        val finalY = (if (aboveY >= minY) aboveY else belowY).coerceIn(minY, maxY)

        if (popup.isShowing) {
            popup.update(finalX, finalY, barW, barH)
        } else {
            try {
                popup.showAtLocation(anchor, Gravity.NO_GRAVITY, finalX, finalY)
            } catch (_: Exception) {
                // Ignore window-detach races cleanly.
            }
        }
    }

    fun dismiss() {
        isVisible = false
        if (popup.isShowing) {
            try {
                popup.dismiss()
            } catch (_: Exception) {
                // Safe teardown.
            }
        }
    }

    private fun makeActionButton(context: Context, label: String, onClick: () -> Unit): TextView =
        TextView(context).apply {
            text = label
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(COLOR_INK)
            gravity = Gravity.CENTER
            isSingleLine = true
            isFocusable = false
            isFocusableInTouchMode = false
            setPadding(dp(11), 0, dp(11), 0)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(COLOR_PRESSED))
                addState(intArrayOf(), ColorDrawable(Color.TRANSPARENT))
            }
            setOnClickListener { onClick() }
        }

    private fun makeHairline(context: Context): View =
        View(context).apply { setBackgroundColor(COLOR_HAIRLINE) }

    private fun dp(value: Int): Int = (value * density).roundToInt().coerceAtLeast(1)

    companion object {
        const val COLOR_BG: Int = 0xFF080808.toInt()
        const val COLOR_BORDER: Int = 0xFF2A2A2A.toInt()
        const val COLOR_HAIRLINE: Int = 0xFF1F1F1D.toInt()
        const val COLOR_PRESSED: Int = 0xFF161614.toInt()
        const val COLOR_INK: Int = 0xFFE5E2DC.toInt()
    }
}

package com.tertap.core.typography

import com.tertap.core.document.RunStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class TertapTypographyTest {

    @Test
    fun fontModeTransitionsAndCommandParsing() {
        val initial = FontState()
        assertEquals(FontMode.BOOK, initial.mode)
        assertEquals(0xFFE8E8E8.toInt(), initial.textColor(heading = false))
        assertEquals(
            "'GRAD' -50, 'opsz' 15, 'wdth' 100, 'wght' 400",
            initial.variationSettings(),
        )

        val terminal = initial.applyCommand("terminal")!!
        assertEquals(FontMode.TERMINAL, terminal.mode)
        assertEquals(TertapTypography.TERMINAL_TEXT_COLOR_ARGB, terminal.textColor(heading = false))
        assertNull(terminal.variationSettings())

        // Turkish uppercase 'KİTAP' / 'TERMİNAL' parses cleanly via tr-TR rules.
        assertEquals(FontMode.BOOK, FontMode.fromId("KİTAP"))
        assertEquals(FontMode.TERMINAL, FontMode.fromId("TERMİNAL"))
        assertNull(initial.applyCommand("bilinmeyen"))

        val backToBook = terminal.applyCommand("kitap")!!
        assertEquals(FontMode.BOOK, backToBook.mode)
        assertEquals(
            "'GRAD' -50, 'opsz' 15, 'wdth' 100, 'wght' 400",
            backToBook.variationSettings(),
        )
    }

    @Test
    fun variationSettingsSupportAllFourAxesAndIgnoreDecimalCommaLocale() {
        val saved = Locale.getDefault()
        try {
            // Turkish locale formats decimals with ',', which Android fontVariationSettings rejects.
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))

            val regular = TertapTypography.axesFor(sizeSp = 15.5f, style = RunStyle.NORMAL, darkTheme = true)
            assertEquals("'GRAD' -50, 'opsz' 15.5, 'wdth' 100, 'wght' 400", regular.toVariationSettings())

            val boldCondensed = TertapTypography.axesFor(
                sizeSp = 24f,
                style = RunStyle.BOLD,
                darkTheme = true,
                wdth = 97.5f,
            )
            assertEquals("'GRAD' -50, 'opsz' 24, 'wdth' 97.5, 'wght' 700", boldCondensed.toVariationSettings())

            val light = TertapTypography.axesFor(sizeSp = 12f, style = RunStyle.ITALIC, darkTheme = false)
            assertEquals("'GRAD' 0, 'opsz' 12, 'wdth' 100, 'wght' 400", light.toVariationSettings())

            // Out-of-range coordinates clamp to Roboto Serif's declared fvar limits.
            val clamped = FontAxes(grad = -200f, opsz = 2f, wdth = 300f, wght = 1200f)
            assertEquals("'GRAD' -50, 'opsz' 8, 'wdth' 150, 'wght' 900", clamped.toVariationSettings())
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test
    fun italicUsesSeparateTrueItalicAsset() {
        assertEquals(TertapTypography.ASSET_ROMAN, TertapTypography.assetPath(RunStyle.NORMAL))
        assertEquals(TertapTypography.ASSET_ROMAN, TertapTypography.assetPath(RunStyle.BOLD))
        assertEquals(TertapTypography.ASSET_ITALIC, TertapTypography.assetPath(RunStyle.ITALIC))
        assertEquals(TertapTypography.ASSET_ITALIC, TertapTypography.assetPath(RunStyle.BOLD_ITALIC))
    }
}

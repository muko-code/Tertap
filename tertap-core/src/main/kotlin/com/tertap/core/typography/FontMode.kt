package com.tertap.core.typography

import com.tertap.core.text.TurkishTextRules

/** The two writing faces selectable with `font kitap` and `font terminal`. */
enum class FontMode(
    /** Command argument and persisted value. */
    val id: String,
    /** Human readable face name. */
    val label: String,
) {
    /** Roboto Serif variable font (roman + true italic) tuned for AMOLED. */
    BOOK("kitap", "Roboto Serif"),

    /** The original monospace terminal look. */
    TERMINAL("terminal", "Monospace");

    companion object {
        /** Mode used when nothing was chosen yet: Roboto Serif book mode (`font kitap`). */
        @JvmField
        val DEFAULT = BOOK

        /** Parses a command argument or persisted id (Turkish case rules, NFC); `null` if unknown. */
        @JvmStatic
        fun fromId(raw: String?): FontMode? {
            if (raw == null) return null
            val key = TurkishTextRules.lower(TurkishTextRules.nfc(raw.trim()))
            return values().firstOrNull { it.id == key }
        }
    }
}

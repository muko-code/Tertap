package com.tertap.core.storage

import com.tertap.core.document.RunStyle
import com.tertap.core.document.StyledParagraph
import com.tertap.core.document.StyledRun
import com.tertap.core.document.TertapDocument
import com.tertap.core.text.TurkishTextRules
import com.tertap.core.typography.FontMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Locale

class TertapSerializerTest {

    @Test
    fun roundTripPreservesTurkishLettersInvisibleTypographyMixedRunsAndSettings() {
        val savedLocale = Locale.getDefault()
        try {
            // Ensure serialization/deserialization is safe even under tr-TR default locale.
            Locale.setDefault(TurkishTextRules.TR_LOCALE)

            val doc = TertapDocument(
                listOf(
                    StyledParagraph.plain("# ğüşiöçĞÜŞİÖÇ Bölüm Başlığı"),
                    StyledParagraph.of(
                        listOf(
                            StyledRun("Tertap", RunStyle.ITALIC),
                            StyledRun("'tan", RunStyle.NORMAL),
                            StyledRun("\u00A0", RunStyle.NORMAL), // NBSP
                            StyledRun("kır\u00ADk\u2011beş", RunStyle.BOLD), // soft hyphen + non-breaking hyphen
                            StyledRun(" ", RunStyle.NORMAL),
                            StyledRun("vurgulu", RunStyle.BOLD_ITALIC),
                        ),
                    ),
                ),
            )

            val original = TertapFile(
                schemaVersion = 1,
                documentId = "doc-turkish-01",
                title = "İstanbul'da Yağmur",
                createdAt = 1_700_000_000_000L,
                updatedAt = 1_700_000_123_456L,
                deviceId = "device-uuid-1234",
                settings = TertapSettings(fontMode = FontMode.BOOK),
                document = doc,
            )

            val bytes = TertapSerializer.serialize(original)
            val restored = TertapSerializer.deserialize(bytes)

            assertEquals(1, restored.schemaVersion)
            assertEquals("doc-turkish-01", restored.documentId)
            assertEquals("İstanbul'da Yağmur", restored.title)
            assertEquals(1_700_000_000_000L, restored.createdAt)
            assertEquals(1_700_000_123_456L, restored.updatedAt)
            assertEquals("device-uuid-1234", restored.deviceId)
            assertEquals(FontMode.BOOK, restored.settings.fontMode)
            assertEquals(2, restored.document.paragraphCount)
            assertEquals("# ğüşiöçĞÜŞİÖÇ Bölüm Başlığı", restored.document.paragraph(0).text)
            assertEquals(
                listOf(
                    StyledRun("Tertap", RunStyle.ITALIC),
                    StyledRun("'tan\u00A0", RunStyle.NORMAL),
                    StyledRun("kır\u00ADk\u2011beş", RunStyle.BOLD),
                    StyledRun(" ", RunStyle.NORMAL),
                    StyledRun("vurgulu", RunStyle.BOLD_ITALIC),
                ),
                restored.document.paragraph(1).runs,
            )

            // Verify invisible typography characters are preserved verbatim.
            val p1Text = restored.document.paragraph(1).text
            assertTrue("NBSP must be preserved", p1Text.contains('\u00A0'))
            assertTrue("Soft hyphen must be preserved", p1Text.contains('\u00AD'))
            assertTrue("Non-breaking hyphen must be preserved", p1Text.contains('\u2011'))
            assertTrue("Document text must be NFC", TurkishTextRules.isNfc(restored.document.text()))
        } finally {
            Locale.setDefault(savedLocale)
        }
    }

    @Test
    fun readingNfdInputNormalizesToNfcWithoutAlteringSpecialTypographyChars() {
        val nfdText = Normalizer.normalize("İstanbul", Normalizer.Form.NFD) + "\u00A0a\u00ADb\u2011c"
        val json = """
            {
              "schemaVersion": 1,
              "documentId": "doc-nfd-test",
              "title": "",
              "createdAt": 100,
              "updatedAt": 200,
              "contentHash": "",
              "deviceId": "dev-1",
              "settings": { "fontMode": "terminal" },
              "paragraphs": [
                { "runs": [ { "text": "# İlk Başlık", "style": "NORMAL" } ] },
                { "runs": [ { "text": "$nfdText", "style": "NORMAL" } ] }
              ]
            }
        """.trimIndent()

        val parsed = TertapSerializer.deserialize(json.toByteArray(StandardCharsets.UTF_8))
        // Empty title derives from first '#' heading.
        assertEquals("İlk Başlık", parsed.title)
        val line = parsed.document.paragraph(1).text
        assertEquals("İstanbul\u00A0a\u00ADb\u2011c", line)
        assertTrue(TurkishTextRules.isNfc(line))
    }

    @Test
    fun forwardCompatibilityPreservesUnknownFieldsAtRootSettingsAndParagraphLevels() {
        val futureJson = """
            {
              "schemaVersion": 2,
              "documentId": "future-doc-99",
              "title": "Gelecek Sürüm",
              "createdAt": 1000,
              "updatedAt": 2000,
              "contentHash": "ignored-and-recomputed",
              "deviceId": "dev-future",
              "cloudSyncCursor": "rev-42",
              "tags": ["roman", "taslak"],
              "settings": {
                "fontMode": "kitap",
                "pageMode": "paginated",
                "marginMm": 18.5,
                "hzExpansion": { "min": 98, "max": 102 }
              },
              "paragraphs": [
                {
                  "runs": [
                    { "text": "Tertap", "style": "ITALIC" },
                    { "text": "'tan", "style": "NORMAL" }
                  ],
                  "pageBreakBefore": true,
                  "lineHeightRatio": 1.45,
                  "comments": ["c1", "c2"]
                }
              ]
            }
        """.trimIndent()

        val parsed = TertapSerializer.deserializeFromString(futureJson)
        val reserialized = TertapSerializer.serializeToString(parsed)
        val reparsed = TertapSerializer.deserializeFromString(reserialized)

        // Root unknown fields survived.
        assertEquals(JsonValue.Str("rev-42"), reparsed.extraFields["cloudSyncCursor"])
        assertEquals(
            JsonValue.Arr(listOf(JsonValue.Str("roman"), JsonValue.Str("taslak"))),
            reparsed.extraFields["tags"],
        )

        // Settings unknown fields survived.
        assertEquals(FontMode.BOOK, reparsed.settings.fontMode)
        assertEquals(JsonValue.Str("paginated"), reparsed.settings.extraFields["pageMode"])
        assertEquals(JsonValue.Num("18.5"), reparsed.settings.extraFields["marginMm"])
        assertTrue(reparsed.settings.extraFields["hzExpansion"] is JsonValue.Obj)

        // Paragraph unknown fields survived.
        val p0Extras = reparsed.paragraphExtra(0)
        assertEquals(JsonValue.Bool(true), p0Extras["pageBreakBefore"])
        assertEquals(JsonValue.Num("1.45"), p0Extras["lineHeightRatio"])
        assertEquals(
            JsonValue.Arr(listOf(JsonValue.Str("c1"), JsonValue.Str("c2"))),
            p0Extras["comments"],
        )
    }

    @Test
    fun canonicalContentHashIgnoresUpdatedAtAndDeviceIdButDetectsContentOrStyleChanges() {
        val doc = TertapDocument.fromText("Tertap'tan")
        doc.applyStyle(0, 6, RunStyle.ITALIC, true)

        val base = TertapFile(
            documentId = "doc-hash-1",
            title = "Deneme",
            createdAt = 1000L,
            updatedAt = 2000L,
            deviceId = "device-A",
            settings = TertapSettings(fontMode = FontMode.BOOK),
            document = doc,
        )
        val hashBase = TertapSerializer.computeContentHash(base)
        assertEquals(64, hashBase.length)

        // Volatile metadata changes MUST NOT alter contentHash.
        val differentMeta = base.copy(
            documentId = "doc-hash-other",
            createdAt = 9999L,
            updatedAt = 99999999L,
            deviceId = "device-B",
        )
        assertEquals(hashBase, TertapSerializer.computeContentHash(differentMeta))

        // Single character change MUST change contentHash.
        val editedTextDoc = TertapDocument.fromText("Tertap'taN")
        editedTextDoc.applyStyle(0, 6, RunStyle.ITALIC, true)
        assertNotEquals(hashBase, TertapSerializer.computeContentHash(base.copy(document = editedTextDoc)))

        // Single style change MUST change contentHash.
        val editedStyleDoc = TertapDocument.fromText("Tertap'tan")
        editedStyleDoc.applyStyle(0, 6, RunStyle.BOLD, true)
        assertNotEquals(hashBase, TertapSerializer.computeContentHash(base.copy(document = editedStyleDoc)))

        // Title or settings change MUST change contentHash.
        assertNotEquals(hashBase, TertapSerializer.computeContentHash(base.copy(title = "Başka")))
        assertNotEquals(
            hashBase,
            TertapSerializer.computeContentHash(base.copy(settings = TertapSettings(fontMode = FontMode.TERMINAL))),
        )
    }

    @Test
    fun safeShareFileNameSanitizesTurkishTitlesAndFallsBackWhenBlank() {
        assertEquals("Kitap_Adi.tertap", TertapFileFormat.safeShareFileName("Kitap Adı"))
        assertEquals("Tertap_Belge.tertap", TertapFileFormat.safeShareFileName(""))
        assertEquals("Tertap_Belge.tertap", TertapFileFormat.safeShareFileName("   "))
        assertEquals("Tertap_Belge.tertap", TertapFileFormat.safeShareFileName("///:::"))
        assertEquals(
            "Istanbul_da_Yagmur_Bolum_1.tertap",
            TertapFileFormat.safeShareFileName("İstanbul'da Yağmur: Bölüm 1"),
        )
    }
}

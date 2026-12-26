package com.termux.app.tertap;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import com.termux.R;
import com.termux.app.TertapActivity;
import com.tertap.core.document.RunStyle;
import com.tertap.core.document.TertapDocument;
import com.tertap.core.editor.CursorGeometry;
import com.tertap.core.editor.FontLineMetrics;
import com.tertap.core.editor.ParagraphLayout;
import com.tertap.core.editor.PositionedRun;
import com.tertap.core.editor.TertapHzEngine;
import com.tertap.core.editor.TextMeasurer;
import com.tertap.core.editor.VisualLine;
import com.tertap.core.typography.FontMode;
import com.tertap.core.typography.FontState;
import com.tertap.core.typography.TertapTypography;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowToast;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class LayerFiveMicroTypographyTest {

    private static final String LONG_TURKISH_TEXT =
        "Bir kış sabahı erken saatte yola çıkıp eski taş sokaklarda uzun bir yürüyüş yaptım. " +
            "Hava serin ama gökyüzü tertemizdi; fırından yükselen sıcak ekmek kokusu her yana yayılıyordu. " +
            "Çantamdan defterimi çıkarıp küçük kahvenin cam kenarına oturdum ve yeni satırları yazmaya başladım. " +
            "Uzakta vapurun sesi duyulurken İstanbul'a yaptığımız o güzel sonbahar yolculuğunu ve " +
            "elektrik direklerinin altından geçip bileti kontrol ettiğimiz o sakin günü hatırladım.";

    /** Deterministic wdth-proportional measurer for Robolectric (where ShadowPaint ignores fontVariationSettings). */
    private static final class WdthProportionalTestMeasurer implements TextMeasurer {
        @Override
        public float measureText(
            CharSequence text, int start, int end, RunStyle style, float fontSizePt, float wdth, float letterSpacingEm
        ) {
            if (start >= end) return 0f;
            float wdthScale = wdth / 100f;
            float styleMult = style.getBold() ? 1.08f : 1.0f;
            float total = 0f;
            for (int i = start; i < end; i++) {
                char c = text.charAt(i);
                if (c == '\u00AD') {
                    total += 0f;
                } else if (c == ' ' || c == '\t' || c == '\u00A0') {
                    total += fontSizePt * 0.34f;
                } else if (c == '.' || c == ',' || c == ';' || c == ':' || c == '\'' || c == '’'
                    || c == 'i' || c == 'ı' || c == 'l') {
                    total += fontSizePt * 0.44f * 0.65f * styleMult * wdthScale;
                } else if (c == '-') {
                    total += fontSizePt * 0.44f * 0.60f * styleMult * wdthScale;
                } else {
                    total += fontSizePt * 0.44f * styleMult * wdthScale;
                }
            }
            return total;
        }

        @Override
        public FontLineMetrics lineMetrics(RunStyle style, float fontSizePt) {
            return new FontLineMetrics(fontSizePt * 0.8f, fontSizePt * 0.2f);
        }
    }

    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;

    @Before
    public void setup() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().clear().putBoolean("guideSeen", true).commit();
        ShadowToast.reset();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        activity.command("yeni Katman Bes Testi");
        ShadowToast.reset();
    }

    @After
    public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test
    public void typefacePoolCaches13WdthStepsPreservesGradAndOpszAndNeverUsesTextScaleX() {
        TertapFontManager manager = new TertapFontManager(RuntimeEnvironment.getApplication());
        assertTrue("API 28 with bundled Roboto Serif must support variable width", manager.supportsVariableWidth());
        assertEquals(0, manager.getPoolSize());

        FontState bookState = new FontState(FontMode.BOOK, 15f, true, TertapTypography.DEFAULT_WDTH);
        final String[] capturedVariation = new String[1];
        Paint paint = new Paint() {
            @Override
            public boolean setFontVariationSettings(String fontVariationSettings) {
                capturedVariation[0] = fontVariationSettings;
                return super.setFontVariationSettings(fontVariationSettings);
            }
        };
        paint.setTextScaleX(1.35f); // pre-pollute to prove applyToPaint strictly resets to 1.0f

        Typeface[] cached = new Typeface[TertapHzEngine.POOL_STEPS.length];
        for (int i = 0; i < TertapHzEngine.POOL_STEPS.length; i++) {
            float step = TertapHzEngine.POOL_STEPS[i];
            cached[i] = manager.typefaceForWdth(bookState, step, RunStyle.NORMAL, 15f);
            assertNotNull(cached[i]);

            // Apply to Paint and verify merged GRAD + opsz + wdth + wght and textScaleX == 1.0f.
            capturedVariation[0] = null;
            manager.applyToPaint(paint, bookState.copy(FontMode.BOOK, 15f, true, step), RunStyle.NORMAL, 15f);
            assertEquals("Paint.textScaleX must stay 1.0f", 1.0f, paint.getTextScaleX(), 0.0001f);
            String settings = capturedVariation[0];
            assertNotNull("applyToPaint must pass fontVariationSettings on API 26+", settings);
            assertTrue("Must preserve GRAD -50: " + settings, settings.contains("'GRAD' -50"));
            assertTrue("Must preserve opsz 15: " + settings, settings.contains("'opsz' 15"));
            assertTrue("Must include wdth step: " + settings, settings.contains("'wdth'"));
            assertTrue("Must include wght: " + settings, settings.contains("'wght' 400"));
        }

        // Lazy pool now holds all 13 quantized steps; re-querying hits the cache (same instance, same pool size).
        assertEquals(13, manager.getPoolSize());
        for (int i = 0; i < TertapHzEngine.POOL_STEPS.length; i++) {
            float step = TertapHzEngine.POOL_STEPS[i];
            assertSame(cached[i], manager.typefaceForWdth(bookState, step, RunStyle.NORMAL, 15f));
        }
        assertEquals(13, manager.getPoolSize());

        // Switching darkTheme (GRAD change) automatically invalidates the stale pool.
        FontState lightState = new FontState(FontMode.BOOK, 15f, false, 101.0f);
        capturedVariation[0] = null;
        manager.applyToPaint(paint, lightState, RunStyle.NORMAL, 15f);
        assertEquals(1, manager.getPoolSize());
        assertNotNull(capturedVariation[0]);
        assertTrue(capturedVariation[0].contains("'GRAD' 0"));
        assertTrue(capturedVariation[0].contains("'wdth' 101"));
        assertEquals(1.0f, paint.getTextScaleX(), 0.0001f);

        manager.clearPool();
        assertEquals(0, manager.getPoolSize());
    }

    @Test
    @Config(sdk = 24)
    public void apiBelow26DisablesVariableWidthSafelyAndKeepsWdth100() {
        TertapFontManager manager = new TertapFontManager(RuntimeEnvironment.getApplication());
        assertFalse("API 24 must report supportsVariableWidth=false", manager.supportsVariableWidth());

        TertapEditorView editor = activity.editorView;
        assertFalse(editor.getLayoutConfig().getMicroTypographyEnabled());
    }

    @Test
    public void esneklikCommandsPersistPreferenceEmitZeroToastsAndImmediatelyResetWdthTo100() {
        TertapEditorView editor = activity.editorView;
        layoutEditorAtWidth(editor, 900, 1200);
        editor.setTextMeasurerForTest(new WdthProportionalTestMeasurer());
        editor.bindDocument(TertapDocument.fromText(LONG_TURKISH_TEXT), 0, 0f, java.util.Collections.singletonList(new com.tertap.core.editor.ParagraphFormat(com.tertap.core.editor.ParagraphAlign.JUSTIFY, false)));

        // Default ON in BOOK mode -> at least one justified line flexes wdth != 100.0
        assertTrue("Default letterFlex must be true", activity.letterFlex);
        assertTrue(editor.getMicroTypographyEnabled());
        assertTrue(editor.getLayoutConfig().getMicroTypographyEnabled());
        assertTrue("Expected flexed lines when esneklik is ON", hasAnyFlexedLine(editor));

        // Verify caret <-> hit-test round-trip on a flexed line inside TertapEditorView.
        VisualLine flexed = findFirstFlexedLine(editor);
        assertNotNull(flexed);
        CursorGeometry geom = new CursorGeometry();
        float probeY = flexed.getTopYPt() + flexed.getHeightPt() * 0.5f;
        int endVisible = flexed.getDocStart();
        for (PositionedRun r : flexed.getRuns()) {
            if (r.getWidthPt() > 0f) endVisible = Math.max(endVisible, r.getDocEnd());
        }
        for (int off = flexed.getDocStart(); off <= endVisible; off++) {
            editor.getDocumentLayout().computeCursorGeometry(editor.getDocument(), off, editor.getActiveMeasurer$app_debug(), geom);
            int hit = editor.getDocumentLayout().hitTest(editor.getDocument(), geom.getXPt(), probeY, editor.getActiveMeasurer$app_debug());
            assertEquals("Flexed line hit-test mismatch at offset " + off, off, hit);
        }

        // Draw pass (including virtual hyphens with lineWdth) must complete cleanly without error.
        editor.draw(new Canvas());

        // Turn OFF via `esneklik kapat` -> ZERO Toasts, persisted, and EVERY line immediately returns to wdth = 100.0!
        activity.command("esneklik kapat");
        assertEquals("esneklik command must NOT show any Toast", 0, ShadowToast.shownToastCount());
        assertFalse(activity.letterFlex);
        assertFalse(editor.getMicroTypographyEnabled());
        assertFalse(editor.getLayoutConfig().getMicroTypographyEnabled());
        assertFalse("All lines must immediately revert to wdth=100.0", hasAnyFlexedLine(editor));

        SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0);
        assertFalse(prefs.getBoolean(WriterActivity.PREF_LETTER_FLEX, true));

        // Turn back ON via ASCII `ESNEKLİK AC` (case/diacritic insensitive) -> ZERO Toasts, flexed again!
        activity.command("ESNEKLİK AC");
        assertEquals(0, ShadowToast.shownToastCount());
        assertTrue(activity.letterFlex);
        assertTrue(prefs.getBoolean(WriterActivity.PREF_LETTER_FLEX, false));
        assertTrue("Lines should flex again after esneklik ac", hasAnyFlexedLine(editor));

        // Switching to `yazı sade` (terminal) forces wdth = 100.0 even while letterFlex = true.
        activity.command("yazı sade");
        assertFalse(editor.getLayoutConfig().getMicroTypographyEnabled());
        assertFalse("Terminal mode must keep all lines at wdth=100.0", hasAnyFlexedLine(editor));

        // Switching back to `yazı kitap` re-activates micro-typography automatically.
        activity.command("yazı kitap");
        assertTrue(editor.getLayoutConfig().getMicroTypographyEnabled());
        assertTrue(hasAnyFlexedLine(editor));

        // Persistence across Activity restart when disabled.
        activity.command("esneklik kapat");
        controller.pause().stop().destroy();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        assertFalse("Persisted letterFlex=false must survive restart", activity.letterFlex);
        assertFalse(activity.editorView.getMicroTypographyEnabled());
    }

    @Test
    public void settingsDialogHasHarfEsnekligiToggleSyncedWithSinglePreferenceSource() {
        TertapEditorView editor = activity.editorView;
        layoutEditorAtWidth(editor, 900, 1200);
        editor.setTextMeasurerForTest(new WdthProportionalTestMeasurer());
        editor.bindDocument(TertapDocument.fromText(LONG_TURKISH_TEXT), 0, 0f, java.util.Collections.singletonList(new com.tertap.core.editor.ParagraphFormat(com.tertap.core.editor.ParagraphAlign.JUSTIFY, false)));
        assertTrue(hasAnyFlexedLine(editor));

        // Open Settings dialog from top bar button.
        activity.findViewById(R.id.settings_button).performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull("Expected settings dialog", dialog);

        CheckBox flexBox = findCheckBoxByText(dialog.getWindow().getDecorView(), "Harf esnekliği");
        assertNotNull("Settings dialog must contain 'Harf esnekliği' checkbox", flexBox);
        assertTrue("Checkbox must start checked (default ON)", flexBox.isChecked());

        // Toggle OFF and confirm with "Tamam".
        flexBox.setChecked(false);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();

        assertFalse(activity.letterFlex);
        assertFalse(editor.getMicroTypographyEnabled());
        assertFalse("Toggling checkbox OFF must immediately reset all lines to wdth=100.0", hasAnyFlexedLine(editor));
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test
    public void commandGuideDrawerListsEsneklikUnderGorunumAndPrefillsKomutBar() {
        activity.command("rehber");
        CommandGuideSheet sheet = activity.activeGuideSheet;
        assertNotNull(sheet);

        // Expand section 2 ("Görünüm") and verify `esneklik aç | kapat` row exists.
        sheet.sectionHeaderView(2).performClick();
        View row = sheet.commandRowView("esneklik aç | kapat");
        assertNotNull("~/rehber Görünüm section must contain 'esneklik aç | kapat'", row);

        row.performClick();
        assertFalse(sheet.isShowing());
        assertEquals(1, activity.bar.pager.getCurrentItem());
        assertEquals("esneklik ", activity.bar.input.getText().toString());
        assertEquals(9, activity.bar.input.getSelectionEnd());
    }

    // --------------------------------------------------- helpers

    private static void layoutEditorAtWidth(TertapEditorView editor, int widthPx, int heightPx) {
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, widthPx, heightPx);
    }

    private static VisualLine findFirstFlexedLine(TertapEditorView editor) {
        int paraCount = editor.getDocumentLayout().getParagraphCount();
        for (int p = 0; p < paraCount; p++) {
            ParagraphLayout pl = editor.getDocumentLayout().paragraphLayout(p);
            for (VisualLine line : pl.getLines()) {
                if (line.getLineWdth() != TertapTypography.DEFAULT_WDTH) {
                    return line;
                }
            }
        }
        return null;
    }

    private static boolean hasAnyFlexedLine(TertapEditorView editor) {
        return findFirstFlexedLine(editor) != null;
    }

    private static CheckBox findCheckBoxByText(View root, String text) {
        List<CheckBox> boxes = new ArrayList<>();
        collectCheckBoxes(root, boxes);
        for (CheckBox cb : boxes) {
            if (text.equals(String.valueOf(cb.getText()))) {
                return cb;
            }
        }
        return null;
    }

    private static void collectCheckBoxes(View view, List<CheckBox> out) {
        if (view instanceof CheckBox) {
            out.add((CheckBox) view);
        } else if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectCheckBoxes(vg.getChildAt(i), out);
            }
        }
    }
}

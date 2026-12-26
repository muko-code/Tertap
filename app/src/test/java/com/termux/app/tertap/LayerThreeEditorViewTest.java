package com.termux.app.tertap;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Parcelable;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.TextView;
import com.tertap.core.document.RunStyle;
import com.tertap.core.document.TertapDocument;
import com.tertap.core.editor.CursorGeometry;
import com.tertap.core.editor.VisualLine;
import com.tertap.core.typography.FontMode;
import com.tertap.core.typography.TertapTypography;
import com.termux.R;
import com.termux.app.TertapActivity;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class LayerThreeEditorViewTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;
    private TertapEditorView editor;

    @Before public void setup() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().putBoolean("guideSeen", true).commit();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        activity.open(new Book("Katman 3"), -1, 0, false);
        editor = activity.editorView;
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 1080, 1920);
    }

    @After public void teardown() {
        controller.pause().stop().destroy();
    }

    @Test public void editorViewIsCustomViewWithPrintQualityPaintAndTermuxViewport() {
        assertTrue(editor.onCheckIsTextEditor());
        assertEquals(View.class, TertapEditorView.class.getSuperclass());
        // A5PageMetrics stays preserved in :tertap-core for Layer 7 export.
        assertEquals(419.5f, editor.getPageMetrics().getPageWidthPt(), 0.001f);
        assertEquals(595.3f, editor.getPageMetrics().getPageHeightPt(), 0.001f);
        // Live writing screen uses actual viewport width in px (no A5 optical scaling).
        assertEquals(1080f, editor.getLayoutConfig().getViewportWidth(), 0.01f);
        assertEquals(15f, editor.getFontSizePt(), 0.01f);

        float bodyPx = editor.getLayoutConfig().getBodyFontSize();
        Paint paint = editor.getTextMeasurer().paintFor(RunStyle.NORMAL, bodyPx);
        assertTrue((paint.getFlags() & Paint.ANTI_ALIAS_FLAG) != 0);
        assertTrue((paint.getFlags() & Paint.SUBPIXEL_TEXT_FLAG) != 0);
        assertEquals(Paint.HINTING_OFF, paint.getHinting());
        assertEquals("tr", paint.getTextLocale().getLanguage());

        activity.command("font kitap");
        assertEquals(FontMode.BOOK, editor.getFontState().getMode());
        Paint bookPaint = editor.getTextMeasurer().paintFor(RunStyle.NORMAL, bodyPx);
        assertEquals(TertapTypography.BOOK_TEXT_COLOR_ARGB, bookPaint.getColor());
    }

    @Test public void inputConnectionConfiguresEditorInfoAndHandlesTurkishImeAndEmojiDelete() {
        EditorInfo info = new EditorInfo();
        InputConnection ic = editor.onCreateInputConnection(info);
        assertTrue(ic instanceof TertapInputConnection);
        assertEquals(
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES,
            info.inputType
        );
        assertTrue((info.imeOptions & EditorInfo.IME_FLAG_NO_EXTRACT_UI) != 0);

        // Samsung Keyboard composing + commit without bloating Undo stack.
        ic.beginBatchEdit();
        ic.setComposingText("I\u0307st", 1);
        ic.setComposingText("I\u0307stanbul", 1);
        ic.endBatchEdit();
        assertEquals("İstanbul", editor.getDocument().text());
        assertEquals(0, editor.getDocument().getUndoDepth());

        ic.commitText("İstanbul \uD83D\uDCDA", 1);
        assertEquals("İstanbul \uD83D\uDCDA", editor.getDocument().text());
        assertEquals(1, editor.getDocument().getUndoDepth());

        // Grapheme-safe deleteSurroundingText(1, 0) deletes full emoji surrogate pair!
        ic.deleteSurroundingText(1, 0);
        assertEquals("İstanbul ", editor.getDocument().text());

        // Raw KEYCODE_DEL deletes cleanly too.
        editor.onKeyDown(KeyEvent.KEYCODE_DEL, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        assertEquals("İstanbul", editor.getDocument().text());
    }

    @Test public void typingWithAdjustResizeAndImeInsetsNeverScrollsShortTextOffScreen() {
        // Simulate real device where adjustResize + root padding ALREADY shrunk editor height to 900px,
        // while WindowInsets still reports imeBottom = 950px on a 2400px tall window!
        View root = activity.findViewById(R.id.activity_termux_root_view);
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY)
        );
        root.layout(0, 0, 1080, 2400);
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 1080, 900);
        editor.setImeBottomInsetPx(950, 2400);
        editor.requestFocus();

        // Regression guard: visibleViewportHeightPx MUST NOT collapse to 1px!
        float visibleH = editor.visibleViewportHeightPx();
        assertEquals("No double-IME subtraction under adjustResize", 900f, visibleH, 1f);

        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());
        ic.setComposingText("Merh", 1);
        ic.setComposingText("Merhaba", 1);
        ic.commitText("Merhaba dünya", 1);
        ic.commitText("\n", 1);
        ic.commitText("İkinci satır", 1);

        // Short text fits comfortably in 900px -> scrollY MUST stay strictly 0!
        assertEquals(0f, editor.getScrollYPx(), 0.001f);

        // Active line MUST be inside the O(log N) visible paragraph range and on screen.
        int firstVis = editor.getDocumentLayout().firstVisibleParagraph(editor.getScrollYPx());
        int lastVis = editor.getDocumentLayout().lastVisibleParagraph(editor.getScrollYPx() + visibleH);
        assertEquals(0, firstVis);
        assertTrue(lastVis >= 1);

        // Now type 50 lines (long document) -> scrollY follows cursor without hiding it!
        for (int i = 0; i < 50; i++) {
            ic.commitText("\nSatır " + i + " uzun roman paragrafı metni.", 1);
        }
        assertTrue("Long text should scroll down to follow cursor", editor.getScrollYPx() > 0f);
        assertTrue(editor.getScrollYPx() <= editor.maxScrollYPx() + 0.01f);

        CursorGeometry geom = new CursorGeometry();
        editor.getDocumentLayout().computeCursorGeometry(
            editor.getDocument(), editor.getCursorOffset(), editor.getTextMeasurer(), geom
        );
        assertTrue("Active caret top must be >= scrollY", geom.getTopYPt() >= editor.getScrollYPx() - 1f);
        assertTrue(
            "Active caret bottom must be <= scrollY + visibleH",
            geom.getBottomYPt() <= editor.getScrollYPx() + visibleH + 1f
        );
    }

    @Test public void pinchZoomReflowsAndDynamicallyHyphenatesTurkishWithoutMutatingDocument() {
        // Robolectric ShadowPaint.measureText ignores textSize (always 1px/char), so install a
        // font-size-proportional TextMeasurer while exercising the real hyph-tr.pat.txt asset,
        // TurkishHyphenator, live reflow, WriterActivity status bar, and onDraw(Canvas).
        editor.setTextMeasurerForTest(new com.tertap.core.editor.TextMeasurer() {
            @Override public float measureText(
                CharSequence text, int start, int end, RunStyle style,
                float fontSizePt, float wdth, float letterSpacingEm
            ) {
                return (end - start) * fontSizePt * 0.55f;
            }
            @Override public com.tertap.core.editor.FontLineMetrics lineMetrics(RunStyle style, float fontSizePt) {
                return new com.tertap.core.editor.FontLineMetrics(fontSizePt * 0.8f, fontSizePt * 0.2f);
            }
        });

        String raw = "İstasyonun karşısındaki küçük kırtasiyenin kepenkleri henüz açılmamıştı. "
            + "Çantamdan çıkardığım defterin arasına sıkıştırdığım bileti görünce düşündüm.";
        editor.bindDocument(TertapDocument.fromText(raw), 0, 0f);
        editor.setHyphenationEnabled(true);

        // Narrower viewport width (360px) makes reflow & Turkish hyphenation unmistakable.
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 360, 1200);

        // Font size in px is strictly independent of Android fontScale (uses density, not scaledDensity).
        float density = Math.max(1f, editor.getResources().getDisplayMetrics().density);
        editor.applyLiveFontSize(12f, -1f, true);
        assertEquals(12f * density, editor.getLayoutConfig().getBodyFontSize(), 0.01f);
        int linesAt12 = editor.getDocumentLayout().paragraphLayout(0).getLines().size();

        editor.applyLiveFontSize(26f, -1f, true);
        assertEquals(26f * density, editor.getLayoutConfig().getBodyFontSize(), 0.01f);
        int linesAt26 = editor.getDocumentLayout().paragraphLayout(0).getLines().size();
        assertTrue("Growing font 12pt -> 26pt must increase wrapped lines (" + linesAt12 + " -> " + linesAt26 + ")",
            linesAt26 > linesAt12);

        // Status bar & Activity size stay synced with pinch-to-zoom.
        assertEquals(26f, activity.size, 0.01f);
        TextView strip = activity.findViewById(R.id.writer_status);
        assertTrue("Status bar should show 26pt", strip.getText().toString().contains("26pt"));

        // Verify virtual Turkish hyphenation is active and raw document has ZERO injected '-'.
        boolean anyVirtualHyphen = false;
        for (VisualLine line : editor.getDocumentLayout().paragraphLayout(0).getLines()) {
            if (line.getEndsWithHyphen()) anyVirtualHyphen = true;
        }
        assertTrue("Expected dynamic Turkish virtual hyphenation at 26pt", anyVirtualHyphen);
        assertEquals("Document raw text must never be mutated by virtual hyphens", raw, editor.getDocument().text());
        assertFalse(editor.getDocument().text().contains("-"));

        // Shrink back to 14pt -> lines reflow cleanly down again.
        editor.applyLiveFontSize(14f, -1f, true);
        int linesAt14 = editor.getDocumentLayout().paragraphLayout(0).getLines().size();
        assertTrue(linesAt14 < linesAt26);
        assertEquals(14f, activity.size, 0.01f);

        // Verify two-finger pinch gesture suppresses single-finger tap cursor jump until ACTION_UP.
        int cursorBeforePinch = editor.getCursorOffset();
        long t = 1000L;
        MotionEvent down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 100f, 200f, 0);
        editor.onTouchEvent(down);
        down.recycle();
        MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[2];
        props[0] = new MotionEvent.PointerProperties();
        props[0].id = 0;
        props[1] = new MotionEvent.PointerProperties();
        props[1].id = 1;
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[2];
        coords[0] = new MotionEvent.PointerCoords();
        coords[0].x = 100f;
        coords[0].y = 200f;
        coords[1] = new MotionEvent.PointerCoords();
        coords[1].x = 260f;
        coords[1].y = 200f;
        MotionEvent ptrDown = MotionEvent.obtain(
            t, t + 10, MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            2, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0
        );
        editor.onTouchEvent(ptrDown);
        ptrDown.recycle();
        MotionEvent up = MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, 100f, 200f, 0);
        editor.onTouchEvent(up);
        up.recycle();
        assertEquals("Two-finger gesture must not spuriously move caret", cursorBeforePinch, editor.getCursorOffset());

        // Draw to verify virtual hyphen drawing path runs with zero errors.
        editor.draw(new Canvas());
    }

    @Test public void drawMixedStyleAndComposingWithoutErrorAndHandoffFocusToCommandBar() {
        TertapDocument doc = TertapDocument.fromText("# Bölüm Bir\nTertap'tan selam.");
        doc.applyStyle(12, 18, RunStyle.ITALIC, true);
        editor.bindDocument(doc, doc.getLength(), 0f);
        editor.requestFocus();

        InputConnection ic = editor.onCreateInputConnection(new EditorInfo());
        ic.setComposingText(" deneme", 1);
        assertTrue(editor.getImeController().getHasComposing());

        // Exercise zero-allocation onDraw path (headings, mixed italic/normal runs, composing underline, cursor).
        editor.draw(new Canvas());

        // Swiping to command bar hands focus to bar.input and finishes composing on TertapEditorView.
        activity.bar.pager.setCurrentItem(1, false);
        assertNotNull(activity.bar.input);
        activity.bar.input.requestFocus();
        assertFalse(editor.getImeController().getHasComposing());
        assertFalse(editor.isFocused());
        assertTrue(activity.bar.input.isFocused());
        assertEquals("# Bölüm Bir\nTertap'tan selam. deneme", editor.getDocument().text());

        // Returning to page 0 hands focus cleanly back to TertapEditorView.
        activity.bar.pager.setCurrentItem(0, false);
        assertTrue(editor.isFocused());
    }

    @Test public void saveAndRestoreInstanceStatePreservesCursorAndScrollSafely() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 80; i++) {
            if (i > 0) sb.append('\n');
            sb.append("Paragraf ").append(i).append(" — uzun roman satırı denemesi.");
        }
        editor.bindDocument(TertapDocument.fromText(sb.toString()), 250, 0f);
        editor.setScrollYPx(180.5f);
        assertEquals(250, editor.getCursorOffset());
        assertEquals(180.5f, editor.getScrollYPx(), 0.01f);

        Parcelable saved = editor.onSaveInstanceState();

        // Restore into a fresh editor with the same document -> exact cursor + scrollYPx restored.
        TertapEditorView restored = new TertapEditorView(activity);
        restored.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        );
        restored.layout(0, 0, 1080, 1920);
        restored.bindDocument(TertapDocument.fromText(sb.toString()), 0, 0f);
        restored.onRestoreInstanceState(saved);
        assertEquals(250, restored.getCursorOffset());
        assertEquals(180.5f, restored.getScrollYPx(), 0.01f);

        // Restore into a much shorter document -> safely clamped without throwing!
        TertapEditorView shortened = new TertapEditorView(activity);
        shortened.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        );
        shortened.layout(0, 0, 1080, 1920);
        shortened.bindDocument(TertapDocument.fromText("kısa"), 0, 0f);
        shortened.onRestoreInstanceState(saved);
        assertEquals(4, shortened.getCursorOffset());
        assertEquals(0f, shortened.getScrollYPx(), 0.01f);
    }

    @Test public void knuthPlassLayoutProviderIsActiveAndSwitchesBetweenBookJustifyAndTerminalMonospace() {
        assertTrue(editor.getDocumentLayout().getLayoutProvider() instanceof com.tertap.core.editor.KnuthPlassLayoutProvider);
        assertTrue(editor.getDocumentLayout().getHyphenator() instanceof com.tertap.core.editor.TurkishHyphenationEngine);

        editor.setTextMeasurerForTest(new com.tertap.core.editor.TextMeasurer() {
            @Override public float measureText(
                CharSequence text, int start, int end, RunStyle style,
                float fontSizePt, float wdth, float letterSpacingEm
            ) {
                float total = 0f;
                for (int i = start; i < end; i++) {
                    char c = text.charAt(i);
                    if (c == '\u00AD') continue;
                    total += (c == ' ' ? fontSizePt * 0.34f : fontSizePt * 0.44f);
                }
                return total;
            }
            @Override public com.tertap.core.editor.FontLineMetrics lineMetrics(RunStyle style, float fontSizePt) {
                return new com.tertap.core.editor.FontLineMetrics(fontSizePt * 0.8f, fontSizePt * 0.2f);
            }
        });
        editor.applyLiveFontSize(12f, -1f, false);

        String para = "Bir kış sabahı erken saatte yola çıkıp eski taş sokaklarda uzun bir yürüyüş yaptım. "
            + "Hava serin ama gökyüzü tertemizdi; fırından yükselen sıcak ekmek kokusu her yana yayılıyordu. "
            + "Çantamdan defterimi çıkarıp küçük kahvenin cam kenarına oturdum ve yeni satırları yazmaya başladım. "
            + "Uzakta vapurun sesi duyulurken İstanbul'a yaptığımız o güzel sonbahar yolculuğunu hatırladım.";
        editor.bindDocument(TertapDocument.fromText(para), 0, 0f);

        // 1) In 'font terminal' (monospace) mode: natural 1.0x spacing on every line!
        activity.command("font terminal");
        assertTrue(editor.getLayoutConfig().getMonospaceMode());
        for (VisualLine line : editor.getDocumentLayout().paragraphLayout(0).getLines()) {
            assertEquals(1.0f, line.getActualSpaceScale(), 0.001f);
        }

        // 2) In 'font kitap' mode: Knuth-Plass justification inside [0.78x, 1.20x] & last line 1.0x!
        activity.command("font kitap");
        assertFalse(editor.getLayoutConfig().getMonospaceMode());
        java.util.List<VisualLine> bookLines = editor.getDocumentLayout().paragraphLayout(0).getLines();
        assertTrue(bookLines.size() >= 3);
        for (int i = 0; i < bookLines.size() - 1; i++) {
            float scale = bookLines.get(i).getActualSpaceScale();
            assertTrue("Book justified line " + i + " scale " + scale + " must be in [0.78, 1.20]",
                scale >= 0.779f && scale <= 1.201f);
        }
        assertEquals(1.0f, bookLines.get(bookLines.size() - 1).getActualSpaceScale(), 0.001f);
        assertEquals(para, editor.getDocument().text());
        editor.draw(new Canvas());
    }
}

package com.termux.app.tertap;

import android.graphics.Canvas;
import android.graphics.Typeface;
import android.view.View;
import com.termux.app.TertapActivity;
import com.tertap.core.document.RunStyle;
import com.tertap.core.document.TertapDocument;
import com.tertap.core.editor.CursorGeometry;
import com.tertap.core.editor.FontLineMetrics;
import com.tertap.core.editor.ParagraphAlign;
import com.tertap.core.editor.ParagraphFormat;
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
import org.robolectric.shadows.ShadowToast;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class LayerSixOpticalAndPipelineTest {

    private static final String OPTICAL_TURKISH_PARAGRAPH =
        "“Sabahın erken saatinde yola çıkıp eski taş sokaklarda uzun bir yürüyüş yaptık, " +
            "rüzgâr serin ama gökyüzü tertemizdi; fırından yükselen sıcak ekmek kokusu her yana yayılıyordu. " +
            "Uzakta vapurun sesi duyulurken İstanbul'a yaptığımız sonbahar yolculuğunu hatırladık.”";

    private static final class DeterministicOpticalMeasurer implements TextMeasurer {
        @Override
        public float measureText(
            CharSequence text, int start, int end, RunStyle style, float fontSizePt, float wdth, float letterSpacingEm
        ) {
            if (start >= end) return 0f;
            float wdthScale = wdth / 100f;
            float sum = 0f;
            for (int i = start; i < end; i++) {
                char c = text.charAt(i);
                if (c == '\u00AD') continue;
                if (c == ' ' || c == '\t' || c == '\u00A0') {
                    sum += fontSizePt * 0.34f;
                } else {
                    sum += fontSizePt * 0.44f * wdthScale;
                }
            }
            return sum;
        }

        @Override
        public FontLineMetrics lineMetrics(RunStyle style, float fontSizePt) {
            return new FontLineMetrics(fontSizePt * 0.8f, fontSizePt * 0.2f);
        }
    }

    /** Controllable manual queue executor for deterministic latest-wins / stale-drop tests. */
    private static final class ManualQueueExecutor implements java.util.concurrent.Executor {
        final Queue<Runnable> pending = new ArrayDeque<>();

        @Override
        public void execute(Runnable command) {
            pending.add(command);
        }

        boolean runNext() {
            Runnable r = pending.poll();
            if (r == null) return false;
            r.run();
            return true;
        }

        void runAll() {
            while (runNext()) {
                // drain
            }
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
        activity.command("yeni Katman Alti Testi");
        ShadowToast.reset();
    }

    @After
    public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test
    public void opticalMarginAlignsRunsVirtualHyphensCaretAndHitTestWithoutClipping() {
        TertapEditorView editor = activity.editorView;
        int viewW = 780;
        layoutEditorAtWidth(editor, viewW, 1200);
        editor.setTextMeasurerForTest(new DeterministicOpticalMeasurer());
        editor.bindDocument(
            TertapDocument.fromText(OPTICAL_TURKISH_PARAGRAPH),
            0,
            0f,
            Collections.singletonList(new ParagraphFormat(ParagraphAlign.JUSTIFY, false))
        );

        assertTrue("Book mode must enable optical margin alignment", editor.getLayoutConfig().getOpticalMarginEnabled());
        ParagraphLayout pl = editor.getDocumentLayout().paragraphLayout(0);
        assertTrue(pl.getLines().size() >= 3);

        // Line 0 begins with '“' -> protrudes into left padding without clipping past x = 0!
        VisualLine first = pl.getLines().get(0);
        assertTrue("Expected left protrusion for opening quote", first.getLeftProtrusionPx() > 0f);
        assertTrue("Overhanging quote must stay safely inside view bounds (>= 0)", first.getLineLeftX() >= 0f);
        assertEquals(
            editor.getLayoutConfig().getPaddingLeft() - first.getLeftProtrusionPx(),
            first.getLineLeftX(),
            0.05f
        );

        // Check every line: no clipping past [0, viewW], and caret <-> hitTest round-trip matches 1-to-1!
        CursorGeometry geom = new CursorGeometry();
        boolean sawRightProtrusion = false;
        for (VisualLine line : pl.getLines()) {
            assertTrue("Line left edge must never clip (< 0)", line.getLineLeftX() >= 0f);
            assertTrue(
                "Line right edge (including protrusion) must never clip (> viewW)",
                line.getLineLeftX() + line.getWidthPt() <= viewW + 0.5f
            );
            if (line.getRightProtrusionPx() > 0f) sawRightProtrusion = true;

            float probeY = line.getTopYPt() + line.getHeightPt() * 0.5f;
            int endVisible = line.getDocStart();
            for (PositionedRun r : line.getRuns()) {
                if (r.getWidthPt() > 0f) endVisible = Math.max(endVisible, r.getDocEnd());
            }
            for (int off = line.getDocStart(); off <= endVisible; off++) {
                editor.getDocumentLayout().computeCursorGeometry(
                    editor.getDocument(), off, editor.getActiveMeasurer$app_debug(), geom
                );
                int hit = editor.getDocumentLayout().hitTest(
                    editor.getDocument(), geom.getXPt(), probeY, editor.getActiveMeasurer$app_debug()
                );
                assertEquals("Caret/hitTest mismatch on optical-margin line at offset " + off, off, hit);
            }
        }
        assertTrue("Expected at least one right-edge hanging punctuation or virtual hyphen", sawRightProtrusion);

        // Drawing canvas must render protruding glyphs & virtual hyphens without error.
        editor.draw(new Canvas());
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test
    public void backgroundPipelineDropsStaleRevisionsPreservesScrollYAndSurvivesDetach() {
        TertapEditorView editor = activity.editorView;
        layoutEditorAtWidth(editor, 780, 600);
        editor.setTextMeasurerForTest(new DeterministicOpticalMeasurer());

        // Build a tall multi-paragraph document so scrollYPx > 0 is valid.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            if (i > 0) sb.append('\n');
            sb.append("Paragraf ").append(i).append(": ").append(OPTICAL_TURKISH_PARAGRAPH);
        }
        TertapDocument bigDoc = TertapDocument.fromText(sb.toString());
        editor.bindDocument(bigDoc, 0, 0f);
        editor.setScrollYPx(420f);
        assertEquals(420f, editor.getScrollYPx(), 0.5f);

        // Inject controllable background executor (inline main-thread poster for deterministic ordering).
        ManualQueueExecutor workerQueue = new ManualQueueExecutor();
        editor.setBackgroundTypesetExecutorForTest(
            workerQueue,
            runnable -> { runnable.run(); return kotlin.Unit.INSTANCE; },
            1,
            1
        );

        // 1) Back-to-back background config changes: rev A (18pt) then rev B (14pt).
        //    When rev A runs first, rev B has already bumped revision -> rev A MUST be dropped as stale!
        editor.setFontState(new FontState(FontMode.BOOK, 18f, true, TertapTypography.DEFAULT_WDTH));
        editor.setFontState(new FontState(FontMode.BOOK, 14f, true, TertapTypography.DEFAULT_WDTH));
        assertEquals(2, workerQueue.pending.size());

        // Run stale rev A first -> dropped!
        workerQueue.runNext();
        assertEquals(1, editor.getTypesetPipeline().getDroppedStaleCount());
        assertEquals(0, editor.getTypesetPipeline().getAppliedCount());

        // Run latest rev B -> applied, layout now at 14pt, and scrollYPx preserved (NOT reset to 0)!
        workerQueue.runNext();
        assertEquals(1, editor.getTypesetPipeline().getAppliedCount());
        assertEquals(14f, editor.getDocumentLayout().getConfig().getLogicalFontSizePt(), 0.01f);
        assertTrue("scrollYPx must be preserved across background relayout", editor.getScrollYPx() > 100f);

        // 2) Background job interrupted by a fast-path synchronous typing edit -> background job MUST be dropped!
        editor.setFontState(new FontState(FontMode.BOOK, 16f, true, TertapTypography.DEFAULT_WDTH));
        assertEquals(1, workerQueue.pending.size());
        long appliedBeforeEdit = editor.getTypesetPipeline().getAppliedCount();
        long droppedBeforeEdit = editor.getTypesetPipeline().getDroppedStaleCount();

        // Fast-path sync edit bumps shared revision and updates doc immediately.
        editor.insertProgrammatically("Hızlı yazım ");
        assertTrue(editor.getDocument().text().startsWith("Hızlı yazım "));

        // Now late background job completes -> MUST be dropped and MUST NOT overwrite the typed text!
        workerQueue.runAll();
        assertEquals(appliedBeforeEdit, editor.getTypesetPipeline().getAppliedCount());
        assertEquals(droppedBeforeEdit + 1, editor.getTypesetPipeline().getDroppedStaleCount());
        assertTrue(editor.getDocument().text().startsWith("Hızlı yazım "));

        // 3) Detaching window shuts down pipeline; any already-queued late task runs safely without crashing or applying!
        editor.setFontState(new FontState(FontMode.BOOK, 20f, true, TertapTypography.DEFAULT_WDTH));
        assertEquals(1, workerQueue.pending.size());
        long appliedBeforeDetach = editor.getTypesetPipeline().getAppliedCount();

        ((android.view.ViewGroup) editor.getParent()).removeView(editor);
        assertTrue("Pipeline must shut down onDetachedFromWindow", editor.getTypesetPipeline().isShutDown());

        // Run the late queued worker runnable after detach -> zero crash, zero apply!
        workerQueue.runAll();
        assertEquals(appliedBeforeDetach, editor.getTypesetPipeline().getAppliedCount());
    }

    @Test
    public void fontManagerPoolIsThreadSafeUnderConcurrentAccess() throws Exception {
        final TertapFontManager manager = new TertapFontManager(RuntimeEnvironment.getApplication());
        final FontState bookDark = new FontState(FontMode.BOOK, 15f, true, TertapTypography.DEFAULT_WDTH);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Callable<Boolean>> tasks = new ArrayList<>();
            for (int t = 0; t < 12; t++) {
                final int threadIdx = t;
                tasks.add(() -> {
                    for (int round = 0; round < 10; round++) {
                        float step = TertapHzEngine.POOL_STEPS[(threadIdx + round) % TertapHzEngine.POOL_STEPS.length];
                        RunStyle style = RunStyle.values()[(threadIdx + round) % RunStyle.values().length];
                        Typeface tf = manager.typefaceForWdth(bookDark, step, style, 15f);
                        if (tf == null) return false;
                    }
                    return true;
                });
            }
            List<Future<Boolean>> results = pool.invokeAll(tasks);
            for (Future<Boolean> f : results) {
                assertTrue("Concurrent typeface pool lookup failed", f.get());
            }
            assertTrue("Pool should contain cached entries", manager.getPoolSize() > 0);
        } finally {
            pool.shutdownNow();
        }
    }

    private static void layoutEditorAtWidth(TertapEditorView editor, int widthPx, int heightPx) {
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, widthPx, heightPx);
    }
}

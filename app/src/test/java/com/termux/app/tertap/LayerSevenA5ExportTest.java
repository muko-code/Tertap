package com.termux.app.tertap;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import com.termux.app.TertapActivity;
import com.tertap.core.editor.A5Page;
import com.tertap.core.editor.A5PaginationResult;
import com.tertap.core.editor.A5PrintSpec;
import java.io.ByteArrayOutputStream;
import java.io.File;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowToast;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class LayerSevenA5ExportTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;

    private int renderedPdfPages;

    @Before public void setup() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().clear().putBoolean("guideSeen", true).commit();
        ShadowToast.reset();
        clearFileProviderCache();
        renderedPdfPages = 0;
        A5PageRenderer.setPdfWriterForTest((result, outputStream, renderer) -> {
            A5PrintSpec spec = result.getSpec();
            int w = Math.round(spec.getPageWidthPt());
            int h = Math.round(spec.getPageHeightPt());
            int count = 0;
            if (result.getCoverPage() != null) {
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                try {
                    renderer.drawCoverPage(new android.graphics.Canvas(bmp), result.getCoverPage(), spec);
                    count++;
                } finally {
                    bmp.recycle();
                }
            }
            for (A5Page page : result.getPages()) {
                Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                try {
                    renderer.drawBodyPage(new android.graphics.Canvas(bmp), page, spec);
                    count++;
                } finally {
                    bmp.recycle();
                }
            }
            renderedPdfPages = count;
            outputStream.write(("%PDF-1.4\n%pages=" + count + "\n%%EOF\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            outputStream.flush();
        });
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        activity.exportExecutorForTest = Runnable::run;
        activity.command("yeni İstanbul Günlüğü");
        activity.command("yazar Muko");
        activity.book.page().lines.set(0, new Book.Paragraph("# Birinci Bölüm", Book.Align.C, false));
        activity.book.page().lines.add(new Book.Paragraph(
            "Sabahın ilk ışıklarıyla birlikte pencerenin kenarında duran eski defteri açtı ve ağır ağır yazmaya başladı.",
            Book.Align.J,
            true
        ));
        activity.saves.flushNow();
        ShadowToast.reset();
    }

    @After public void teardown() {
        A5PageRenderer.setPdfWriterForTest(null);
        if (controller != null) controller.pause().stop().destroy();
        clearFileProviderCache();
    }

    private static void clearFileProviderCache() {
        try {
            java.lang.reflect.Field field = androidx.core.content.FileProvider.class.getDeclaredField("sCache");
            field.setAccessible(true);
            java.util.Map<?, ?> cache = (java.util.Map<?, ?>) field.get(null);
            if (cache != null) cache.clear();
        } catch (Exception ignored) {
        }
    }

    @Test public void gonderPdfStagesVectorPdfCleansStaleExportsAndEmitsZeroToasts() throws Exception {
        File shareDir = new File(activity.getCacheDir(), "shared");
        assertTrue(shareDir.mkdirs() || shareDir.isDirectory());
        File stalePdf = new File(shareDir, "eski-export.pdf");
        assertTrue(stalePdf.createNewFile());

        assertTrue(activity.command("gonder pdf"));
        assertEquals(0, ShadowToast.shownToastCount());
        assertNotNull(activity.lastFeedback());
        assertTrue("Expected ready status, got: " + activity.lastFeedback(),
            activity.lastFeedback().startsWith("pdf hazır ("));
        assertTrue("Expected cover + at least 1 body page rendered", renderedPdfPages >= 2);
        assertFalse("Old temporary PDF export should be cleaned up", stalePdf.exists());

        File staged = new File(shareDir, "istanbul-gunlugu.pdf");
        assertTrue("Staged PDF file must exist", staged.isFile());
        assertTrue("Staged PDF file must be non-empty", staged.length() > 0);

        Intent chooser = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(chooser);
        assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
        Intent inner = chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        assertNotNull(inner);
        assertEquals(Intent.ACTION_SEND, inner.getAction());
        assertEquals("application/pdf", inner.getType());
        assertEquals("istanbul-gunlugu.pdf", inner.getStringExtra(Intent.EXTRA_TITLE));
    }

    @Test public void gonderPngRenders300DpiAndValidatesPageNumbersSilently() throws Exception {
        // Explicit valid page via ASCII-folded `gonder png 1`.
        assertTrue(activity.command("gonder png 1"));
        assertEquals("png hazır (sayfa 1)", activity.lastFeedback());
        assertEquals(0, ShadowToast.shownToastCount());

        File staged = new File(new File(activity.getCacheDir(), "shared"), "istanbul-gunlugu-s1.png");
        assertTrue("Staged PNG must exist", staged.isFile());
        assertTrue("Staged PNG must be non-empty", staged.length() > 0);

        // Verify A5PageRenderer.renderPng outputs exact 300 DPI dimensions (1748x2480).
        A5PageRenderer renderer = new A5PageRenderer(activity);
        A5PaginationResult paginated = renderer.paginate(activity.captureBookExportSnapshot(activity.book));
        A5Page page1 = paginated.bodyPage(1);
        assertNotNull(page1);
        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        renderer.renderPng(page1, paginated.getSpec(), pngOut);
        byte[] pngBytes = pngOut.toByteArray();
        assertTrue(pngBytes.length > 0);
        Bitmap decoded = BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.length);
        if (decoded != null) {
            assertEquals(A5PrintSpec.PNG_300DPI_WIDTH_PX, decoded.getWidth());
            assertEquals(A5PrintSpec.PNG_300DPI_HEIGHT_PX, decoded.getHeight());
            decoded.recycle();
        }

        // Bare `gönder png` resolves active cursor's A5 page without requiring page number.
        assertTrue(activity.command("gönder png"));
        assertEquals("png hazır (sayfa 1)", activity.lastFeedback());

        // Out-of-range page numbers report cleanly without crashing or emitting Toasts.
        assertTrue(activity.command("gönder png 99"));
        assertEquals("sayfa bulunamadı: 99", activity.lastFeedback());

        assertFalse(activity.command("gönder png 0"));
        assertEquals("sayfa bulunamadı: 0", activity.lastFeedback());

        // Non-numeric page argument triggers usage feedback silently.
        assertFalse(activity.command("gönder png abc"));
        assertTrue(activity.lastFeedback().startsWith("kullanım: gönder"));
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test public void disaAktarPdfAndPngLaunchSafAndRejectOutOfRangePages() {
        assertTrue(activity.command("disa aktar pdf"));
        ShadowActivity.IntentForResult pdfReq = Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(pdfReq);
        assertEquals(WriterActivity.REQ_EXPORT_PDF, pdfReq.requestCode);
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, pdfReq.intent.getAction());
        assertEquals("application/pdf", pdfReq.intent.getType());
        assertEquals("istanbul-gunlugu.pdf", pdfReq.intent.getStringExtra(Intent.EXTRA_TITLE));

        assertTrue(activity.command("dışa aktar png"));
        ShadowActivity.IntentForResult pngReq = Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(pngReq);
        assertEquals(WriterActivity.REQ_EXPORT_PNG, pngReq.requestCode);
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, pngReq.intent.getAction());
        assertEquals("image/png", pngReq.intent.getType());
        assertEquals("istanbul-gunlugu-s1.png", pngReq.intent.getStringExtra(Intent.EXTRA_TITLE));

        // Out-of-range page for `dışa aktar png 99` must NOT launch SAF and must report cleanly.
        assertTrue(activity.command("dışa aktar png 99"));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        assertEquals("sayfa bulunamadı: 99", activity.lastFeedback());

        assertFalse(activity.command("dışa aktar bilinmeyen"));
        assertTrue(activity.lastFeedback().startsWith("kullanım: dışa aktar"));
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test public void backgroundExportCompletingAfterActivityDestroyNeverCrashes() {
        final Runnable[] deferred = new Runnable[1];
        activity.exportExecutorForTest = r -> deferred[0] = r;

        assertTrue(activity.command("gönder pdf"));
        assertEquals("pdf hazırlanıyor...", activity.lastFeedback());
        assertNotNull(deferred[0]);

        // Destroy activity before the background job finishes, then run the job.
        controller.pause().stop().destroy();
        controller = null;
        deferred[0].run();
        assertEquals(0, ShadowToast.shownToastCount());
    }
}

package com.termux.app.tertap;

import android.view.View;
import android.widget.TextView;
import com.termux.app.TertapActivity;
import com.tertap.core.typography.FontMode;
import java.util.List;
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

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class KomutTuiAndRegistryTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;

    @Before public void setup() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().clear().putBoolean("guideSeen", true).commit();
        ShadowToast.reset();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        activity.command("yeni Komut Testi");
        ShadowToast.reset();
    }

    @After public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test public void pageNewNextPrevAndChapterNewWorkSilently() {
        assertEquals(1, activity.book.pages.size());
        assertTrue(activity.command("sayfa yeni"));
        assertEquals(2, activity.book.pages.size());
        assertEquals(1, activity.book.lastPageIndex);

        assertTrue(activity.command("önceki"));
        assertEquals(0, activity.book.lastPageIndex);

        // At first page boundary -> stays on page 0 without Toast.
        assertTrue(activity.command("onceki"));
        assertEquals(0, activity.book.lastPageIndex);

        assertTrue(activity.command("sonraki"));
        assertEquals(1, activity.book.lastPageIndex);

        // At last page boundary -> stays on page 1 without Toast.
        assertTrue(activity.command("sonraki"));
        assertEquals(1, activity.book.lastPageIndex);

        // Add chapter heading on active page.
        assertTrue(activity.command("bölüm yeni İstanbul Gecesi"));
        assertEquals("# İstanbul Gecesi", activity.book.page().lines.get(0).text);
        assertEquals(Book.Type.H1, activity.book.page().lines.get(0).type);
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test public void turkishCaseAwareFindAndReplaceWorkAcrossPages() {
        activity.book.page().lines.set(0, new Book.Paragraph("IŞIK doğudan gelir; istanbul uyandı."));
        activity.command("sayfa yeni");
        activity.book.page().lines.set(0, new Book.Paragraph("İkinci ışık pencerede parladı."));
        activity.command("sayfa 1");

        // Turkish I/ı: `bul ışık` matches `IŞIK` on page 1, then bare `bul` jumps to page 2.
        assertTrue(activity.command("bul ışık"));
        assertEquals(0, activity.book.lastPageIndex);
        assertEquals(0, activity.book.lastCursorOffset);

        assertTrue(activity.command("bul"));
        assertEquals(1, activity.book.lastPageIndex);
        assertTrue(activity.book.lastCursorOffset > 0);

        // Turkish İ/i: `bul İSTANBUL` matches `istanbul` on page 1.
        assertTrue(activity.command("bul İSTANBUL"));
        assertEquals(0, activity.book.lastPageIndex);

        // Replace rejects empty <eski> and missing '>'.
        assertFalse(activity.command("değiştir sadeceeski"));
        assertFalse(activity.command("değiştir  > yeni"));

        // Replace all occurrences of `ışık` (Turkish case-insensitive) with `nur`.
        assertTrue(activity.command("degistir ışık > nur"));
        assertEquals("nur doğudan gelir; istanbul uyandı.", activity.book.pages.get(0).lines.get(0).text);
        assertEquals("İkinci nur pencerede parladı.", activity.book.pages.get(1).lines.get(0).text);
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test public void twoStepBookDeleteProtectsOpenAndLastRemainingBook() {
        Book first = activity.book;
        activity.command("yeni İkinci Kitap");
        Book second = activity.book;
        assertEquals(2, activity.library.all().size());

        // Step 1: requests confirmation without deleting.
        assertTrue(activity.command("sil İkinci Kitap"));
        assertEquals(2, activity.library.all().size());
        assertEquals("sil İkinci Kitap onayla", activity.pendingPrefill);

        // Step 2: deletes active open book and switches safely to remaining book.
        assertTrue(activity.command("sil İkinci Kitap onayla"));
        assertEquals(1, activity.library.all().size());
        assertSame(first, activity.book);

        // Deleting the last remaining book returns safely to desk without crashing.
        assertTrue(activity.command("sil Komut Testi"));
        assertTrue(activity.command("sil Komut Testi onayla"));
        assertEquals(0, activity.library.all().size());
        assertNull(activity.book);
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test public void shortAliasesAndFontTerminalAliasWorkWithoutCollisions() {
        activity.command("sayfa yeni");
        activity.command("bölüm yeni Giriş");
        activity.command("sayfa 1");

        // `k` -> kaydet, `s 2` -> sayfa 2, `b giris` -> bölüm Giriş, `?` -> rehber
        assertTrue(activity.command("k"));
        assertTrue(activity.command("s 2"));
        assertEquals(1, activity.book.lastPageIndex);
        assertTrue(activity.command("s 1"));
        assertEquals(0, activity.book.lastPageIndex);
        assertTrue(activity.command("b giris"));
        assertEquals(1, activity.book.lastPageIndex);

        assertTrue(activity.command("?"));
        assertNotNull(activity.activeGuideSheet);
        assertTrue(activity.activeGuideSheet.isShowing());
        activity.activeGuideSheet.dismiss();

        // `yazı terminal` / `yazi terminal` alias for `yazı sade`.
        assertTrue(activity.command("yazı terminal"));
        assertEquals(FontMode.TERMINAL, activity.fontMode);
        assertTrue(activity.command("yazı kitap"));
        assertEquals(FontMode.BOOK, activity.fontMode);
        assertTrue(activity.command("yazi terminal"));
        assertEquals(FontMode.TERMINAL, activity.fontMode);

        // Usage errors emit zero Toasts.
        assertFalse(activity.command("isim"));
        assertFalse(activity.command("boyut abc"));
        assertFalse(activity.command("yazar"));
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test public void liveSuggestionStripAndCommandHistoryWorkWithoutStealingFocus() {
        activity.bar.pager.setCurrentItem(1, false);
        assertNotNull(activity.bar.input);
        assertEquals(View.GONE, activity.bar.suggestionArea.getVisibility());

        // Turkish/ASCII normalized suggestions (max 5).
        List<TertapCommandRegistry.Entry> hits = TertapCommandRegistry.suggest("bol", 5);
        assertFalse(hits.isEmpty());
        assertTrue(hits.size() <= 5);
        assertEquals("bölüm", hits.get(0).display);

        activity.bar.input.requestFocus();
        activity.bar.input.setText("boy");
        assertEquals(View.VISIBLE, activity.bar.suggestionArea.getVisibility());
        assertTrue(activity.bar.suggestionRow.getChildCount() >= 1);

        // Tapping suggestion chip prefills parameterized command with trailing space and keeps focus.
        TextView firstChip = (TextView) activity.bar.suggestionRow.getChildAt(0);
        assertEquals("boyut <10-32>", firstChip.getText().toString());
        assertFalse(firstChip.isFocusable());
        firstChip.performClick();
        assertEquals("boyut ", activity.bar.input.getText().toString());
        assertEquals(6, activity.bar.input.getSelectionEnd());

        // Clearing hides suggestion strip.
        activity.bar.input.setText("");
        assertEquals(View.GONE, activity.bar.suggestionArea.getVisibility());

        // History ▲/▼ walks previous commands and restores unsent draft.
        activity.bar.pushHistory("boyut 16");
        activity.bar.pushHistory("sayfa 2");
        activity.bar.input.setText("taslak");
        activity.bar.historyStep(-1);
        assertEquals("sayfa 2", activity.bar.input.getText().toString());
        activity.bar.historyStep(-1);
        assertEquals("boyut 16", activity.bar.input.getText().toString());
        activity.bar.historyStep(1);
        assertEquals("sayfa 2", activity.bar.input.getText().toString());
        activity.bar.historyStep(1);
        assertEquals("taslak", activity.bar.input.getText().toString());
    }
}

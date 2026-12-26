package com.termux.app.tertap;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import com.tertap.core.typography.FontMode;
import com.termux.app.TertapActivity;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowToast;

import java.io.File;

import static com.termux.app.tertap.Book.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class CommandEngineAndDefaultsTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;

    @Before public void setup() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().clear().putBoolean("guideSeen", true).commit();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        ShadowToast.reset();
    }

    @After public void teardown() {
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

    @Test public void defaultsToFontKitapAndJustifyAndPreservesSavedTerminalPreference() {
        // Fresh install defaults to font kitap (Roboto Serif AMOLED).
        assertEquals(FontMode.BOOK, activity.fontMode);

        // New book, new page (+SYF), and Enter-created body paragraph all default to JUSTIFY.
        activity.command("yeni Deneme Romanı");
        assertNotNull(activity.book);
        assertEquals(Align.J, activity.book.page().lines.get(0).align);

        InputConnection ic = activity.editorView.onCreateInputConnection(new EditorInfo());
        ic.commitText("Birinci paragraf\nİkinci paragraf", 1);
        assertEquals(Align.J, activity.book.page().lines.get(0).align);
        assertEquals(Align.J, activity.book.page().lines.get(1).align);

        // +SYF creates a new JUSTIFY page.
        activity.key(2);
        assertEquals(2, activity.book.pages.size());
        assertEquals(Align.J, activity.book.page().lines.get(0).align);

        // Switching to font terminal still allows selecting JUSTIFY with the ≡ key.
        activity.command("font terminal");
        assertEquals(FontMode.TERMINAL, activity.fontMode);
        activity.key(12); // J -> L
        assertEquals(Align.L, activity.book.page().lines.get(0).align);
        activity.key(12); // L -> C
        activity.key(12); // C -> R
        activity.key(12); // R -> J
        assertEquals(Align.J, activity.book.page().lines.get(0).align);

        // Restarting preserves user's saved font terminal preference!
        controller.pause().stop().destroy();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        assertEquals(FontMode.TERMINAL, activity.fontMode);
    }

    @Test public void pageNavigationAndRoutineCommandsEmitZeroToasts() {
        activity.command("yeni Sessiz Kitap");
        activity.key(2); // +SYF (page 2)
        activity.key(2); // +SYF (page 3)
        ShadowToast.reset();

        activity.key(0); // < ÖNC -> page 2
        activity.key(0); // < ÖNC -> page 1
        activity.key(0); // < ÖNC at boundary -> stays page 1 silently!
        activity.key(1); // SONR > -> page 2
        activity.key(1); // SONR > -> page 3
        activity.key(1); // SONR > at boundary -> stays page 3 silently!
        activity.command("sayfa 2");
        activity.command("git 99");
        activity.command("sayfa 0");
        activity.command("boyut 18");
        activity.command("yazı sade");
        activity.command("yazı kitap");
        activity.command("tireleme");
        activity.command("kaydet");

        assertEquals("Page navigation and routine commands must emit ZERO Toasts", 0, ShadowToast.shownToastCount());
    }

    @Test public void commandBarShowsKomutPrefixAndNovelStyleHintThatHidesOnTyping() {
        activity.bar.pager.setCurrentItem(1, false);
        assertNotNull(activity.bar.promptPrefix);
        assertNotNull(activity.bar.hintOverlay);
        assertNotNull(activity.bar.input);

        assertEquals("~$ ", activity.bar.promptPrefix.getText().toString());
        assertEquals("“Rehber için rehber yaz enter ↵”", activity.bar.hintOverlay.getText().toString());
        assertEquals(View.VISIBLE, activity.bar.hintOverlay.getVisibility());

        android.text.Spanned spanned = (android.text.Spanned) activity.bar.hintOverlay.getText();
        WriterBar.PillSpan[] pills = spanned.getSpans(0, spanned.length(), WriterBar.PillSpan.class);
        assertEquals(2, pills.length);
        for (WriterBar.PillSpan pill : pills) {
            assertEquals("Hint pill corners must be sharp 0dp", 0f, pill.radiusDp, 0.001f);
        }

        // Hint hides immediately as soon as user starts typing.
        activity.bar.input.setText("r");
        assertEquals(View.GONE, activity.bar.hintOverlay.getVisibility());

        // Clearing input brings the hint back.
        activity.bar.input.setText("");
        assertEquals(View.VISIBLE, activity.bar.hintOverlay.getVisibility());
    }

    @Test public void quoteStrippingAndTurkishDiacriticFlexibilityWorkAcrossCommands() {
        assertEquals("rehber", WriterActivity.stripWrappingQuotes("\"rehber\""));
        assertEquals("kaydet", WriterActivity.stripWrappingQuotes("'kaydet'"));
        assertEquals("sayfa 23", WriterActivity.stripWrappingQuotes("“sayfa 23”"));
        assertEquals("yazı kitap", WriterActivity.stripWrappingQuotes("«yazı kitap»"));

        activity.command("\"yeni İstanbul Günlüğü\"");
        assertNotNull(activity.book);
        assertEquals("İstanbul Günlüğü", activity.book.title);

        // 'yazı sade' / 'yazi kitap' / 'boyut 21' / 'hizala sag' / 'hizala yasli'
        activity.command("'yazi sade'");
        assertEquals(FontMode.TERMINAL, activity.fontMode);
        activity.command("“yazı kitap”");
        assertEquals(FontMode.BOOK, activity.fontMode);
        activity.command("\"boyut 21\"");
        assertEquals(21f, activity.size, 0.01f);

        activity.command("hizala sag");
        assertEquals(Align.R, activity.book.page().lines.get(0).align);
        activity.command("hizala sol");
        assertEquals(Align.L, activity.book.page().lines.get(0).align);
        activity.command("hizala orta");
        assertEquals(Align.C, activity.book.page().lines.get(0).align);
        activity.command("hizala yasli");
        assertEquals(Align.J, activity.book.page().lines.get(0).align);

        // Tireleme toggle (no arg flips state) + explicit ac/kapat
        boolean initialHyphens = activity.hyphens;
        activity.command("tireleme");
        assertEquals(!initialHyphens, activity.hyphens);
        activity.command("tireleme kapat");
        assertFalse(activity.hyphens);
        activity.command("tireleme ac");
        assertTrue(activity.hyphens);

        // 'rehber' and 'yardim' open the new ~/rehber CommandGuideSheet drawer (not tutorial book).
        activity.command("\"rehber\"");
        CommandGuideSheet guideSheet = activity.activeGuideSheet;
        assertNotNull(guideSheet);
        assertTrue(guideSheet.isShowing());
        guideSheet.dismiss();

        activity.command("yardim");
        CommandGuideSheet helpSheet = activity.activeGuideSheet;
        assertNotNull(helpSheet);
        assertTrue(helpSheet.isShowing());
        helpSheet.dismiss();
    }

    @Test public void booksPagesChaptersAndTxtShareWorkWithRealTertapStorage() {
        // 'yeni' creates real .tertap files on disk.
        activity.command("yeni İkinci Kitap");
        Book second = activity.book;
        assertNotNull(second);
        File tertapFile = activity.store.storage().primaryFile(second.id);
        assertTrue("Expected real .tertap file on disk", tertapFile.isFile());

        activity.command("yeni Üçüncü Kitap");
        Book third = activity.book;
        assertNotNull(third);
        assertEquals("Üçüncü Kitap", third.title);

        // 'isim' renames open book.
        activity.command("isim Güncel Roman");
        assertEquals("Güncel Roman", third.title);

        // 'ac' / 'aç' opens saved book with tr-TR case-insensitive match.
        activity.command("ac ikinci kitap");
        assertSame(second, activity.book);

        // 'kitaplar' opens book list dialog.
        activity.command("kitaplar");
        AlertDialog booksDialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(booksDialog);
        assertTrue(booksDialog.isShowing());
        booksDialog.dismiss();

        // Pages + clamping: 'sayfa 23' clamps to last page, 'sayfa 0' clamps to page 1, 'git 2' goes to page 2.
        activity.addPage("Başlangıç");
        activity.addPage("İstanbul Yolculuğu");
        assertEquals(3, second.pages.size());

        activity.command("sayfa 23");
        assertEquals(2, second.lastPageIndex);
        activity.command("sayfa 0");
        assertEquals(0, second.lastPageIndex);
        activity.command("git 2");
        assertEquals(1, second.lastPageIndex);

        // 'sayfa' (no arg) opens page list dialog.
        activity.command("sayfa");
        AlertDialog pagesDialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(pagesDialog);
        assertTrue(pagesDialog.isShowing());
        pagesDialog.dismiss();

        // 'bölüm' (no arg) opens chapter list dialog; 'bölüm <ad>' / 'bolum <ad>' jumps to matching chapter.
        activity.command("bolum");
        AlertDialog chaptersDialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(chaptersDialog);
        assertTrue(chaptersDialog.isShowing());
        chaptersDialog.dismiss();

        activity.command("bolum istanbul");
        assertEquals(2, second.lastPageIndex);
        activity.command("bölüm BAŞLANGIÇ");
        assertEquals(1, second.lastPageIndex);

        // 'gonder txt' stages a .txt file via FileProvider and fires ACTION_SEND text/plain chooser.
        activity.command("gonder txt");
        Intent chooser = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull("Expected Android share chooser for gönder txt", chooser);
        assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
        Intent inner = chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        assertNotNull(inner);
        assertEquals(Intent.ACTION_SEND, inner.getAction());
        assertEquals("text/plain", inner.getType());
        Uri stream = inner.getParcelableExtra(Intent.EXTRA_STREAM);
        assertNotNull(stream);
        assertTrue("Shared txt URI must end with .txt: " + stream, stream.toString().endsWith(".txt"));
    }
}

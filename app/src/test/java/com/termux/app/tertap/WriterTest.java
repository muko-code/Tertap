package com.termux.app.tertap;

import android.view.View;
import android.view.inputmethod.*;
import android.view.KeyEvent;
import com.tertap.core.document.RunStyle;
import com.termux.app.TertapActivity;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import static org.junit.Assert.*;
import static com.termux.app.tertap.Book.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class WriterTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;
    private Book b;

    @Before public void create() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0).edit().putBoolean("guideSeen", true).commit();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        b = new Book("İlk kitap");
        activity.open(b, -1, 0, false);
    }

    @After public void close() {
        controller.pause().stop().destroy();
    }

    private InputConnection ic() {
        return activity.editorView.onCreateInputConnection(new EditorInfo());
    }

    @Test public void splitJoinUndo() {
        InputConnection input = ic();
        input.commitText("abcç", 1);
        activity.key(12);
        activity.key(12);
        activity.key(7);
        input.setSelection(2, 2);
        input.commitText("\n", 1);
        assertEquals(2, b.page().lines.size());
        assertEquals(Align.C, b.page().lines.get(0).align);
        assertTrue(b.page().lines.get(0).indent);
        assertEquals(Align.J, b.page().lines.get(1).align);
        assertEquals(3, activity.editorView.getCursorOffset());
        assertTrue(input.deleteSurroundingText(1, 0));
        assertEquals("abcç", activity.editorView.getDocument().text());
        assertEquals(2, activity.editorView.getCursorOffset());
        activity.key(5);
        assertEquals(2, b.page().lines.size());
        activity.editorView.onKeyDown(KeyEvent.KEYCODE_DEL, new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL));
        assertEquals(1, b.page().lines.size());
    }

    @Test public void pasteStylesAndJson() throws Exception {
        ic().commitText("# Başlık\r\n## İki\n---\nÇok güzel", 1);
        assertEquals(4, b.page().lines.size());
        assertEquals(Type.H1, b.page().lines.get(0).type);
        assertEquals(Type.H2, b.page().lines.get(1).type);
        assertEquals(Type.DIVIDER, b.page().lines.get(2).type);
        assertEquals("Çok güzel", b.page().lines.get(3).text);
        activity.command("PUNTO 22");
        activity.command("TİRELEME KAPAT");
        assertFalse(activity.hyphens);
        assertFalse(BookStore.encode(b).has("size"));
        Book restored = BookStore.decode(BookStore.encode(b));
        assertEquals(b.lastCursorOffset, restored.lastCursorOffset);
        assertEquals(3, restored.lastCursorParagraphIndex);
        assertEquals("Çok güzel", restored.page().lines.get(3).text);
    }

    @Test public void chapterAndCommands() {
        activity.addPage("İlk Gün");
        assertEquals(2, b.pages.size());
        assertEquals("# İlk Gün", b.page().lines.get(0).text);
        assertEquals(Align.C, b.page().lines.get(0).align);
        assertEquals(Align.J, b.page().lines.get(1).align);
        activity.command("sayfa 1");
        assertEquals(0, b.lastPageIndex);
        activity.command("BÖLÜM ilk gün");
        assertEquals(1, b.lastPageIndex);
        activity.command("bitir");
        assertSame(b, activity.book);
        org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            .getButton(android.app.AlertDialog.BUTTON_POSITIVE).performClick();
        assertNull(activity.book);
        assertEquals(Status.COMPLETED, b.status);
        activity.open(b, -1, 0, false);
        activity.command("devam");
        assertEquals(Status.ACTIVE, b.status);
    }

    @Test public void composingTextSurvivesFormattingAndZoom() {
        InputConnection input = ic();
        input.setComposingText("İstanbul", 1);
        activity.key(7);
        activity.key(12);
        activity.command("punto 27");
        assertTrue(activity.editorView.getImeController().getHasComposing());
        assertEquals(0, activity.editorView.getImeController().getComposingStart());
        assertEquals(8, activity.editorView.getImeController().getComposingEnd());
        input.finishComposingText();
        input.setSelection(0, 8);
        activity.key(9);
        assertEquals("\"İstanbul\"", activity.editorView.getDocument().text());
        activity.key(8);
        assertEquals("\"İstanbul\"— ", activity.editorView.getDocument().text());
    }

    @Test public void unrelatedRowsRemainAndHistoryIsPageLocal() {
        InputConnection input = ic();
        input.commitText("bir\niki", 1);
        input.commitText("\nüç", 1);
        assertEquals("üç", b.page().lines.get(2).text);
        assertEquals(3, activity.words());
        activity.key(2);
        ic().commitText("dört", 1);
        activity.key(0);
        activity.key(5);
        // After switching pages and binding page 0 again, page 0 still has its paragraphs cleanly.
        assertEquals(3, b.page().lines.size());
        activity.key(1);
        assertEquals("dört", activity.editorView.getDocument().text());
    }

    @Test public void atomicStorageAndCursor() throws Exception {
        InputConnection input = ic();
        input.commitText("Gün\ngece", 1);
        input.setSelection(6, 6); // paragraph 1 ("gece"), local offset 2
        activity.command("duraklat");
        assertNull(activity.book);
        BookStore store = new BookStore(activity.getFilesDir());
        java.util.List<String> errors = new java.util.ArrayList<>();
        java.util.List<Book> books = store.load(errors);
        assertTrue(errors.isEmpty());
        assertEquals(1, books.size());
        Book restored = books.get(0);
        assertEquals(1, restored.lastCursorParagraphIndex);
        assertEquals(2, restored.lastCursorOffset);
        assertEquals("gece", restored.page().lines.get(1).text);
        restored.title = "Yeni ad";
        store.write(restored);
        assertEquals("Yeni ad", store.load(errors).get(0).title);
    }

    @Test @Config(sdk = {21, 33})
    public void platformSettings() {
        float bodyPx = activity.editorView.getLayoutConfig().getBodyFontSize();
        assertEquals("tr", activity.editorView.getTextMeasurer().paintFor(RunStyle.NORMAL, bodyPx).getTextLocale().getLanguage());
        ic().commitText("Deneme", 1);
        activity.key(7);
        assertTrue(b.page().lines.get(0).indent);
    }

    @Test public void keyHistoryAndDivider() {
        ic().commitText("Göl", 1);
        activity.key(4);
        assertEquals("## Göl", b.page().lines.get(0).text);
        activity.key(4);
        assertEquals("Göl", b.page().lines.get(0).text);
        activity.key(10);
        activity.key(11);
        assertEquals("Göl'…", b.page().lines.get(0).text);
        activity.key(5);
        assertEquals("Göl'", b.page().lines.get(0).text);
        activity.key(6);
        activity.key(13);
        assertEquals(3, b.page().lines.size());
        assertEquals(Type.DIVIDER, b.page().lines.get(1).type);
        assertEquals(2, b.lastCursorParagraphIndex);
        activity.key(13);
        assertEquals(4, b.page().lines.size());
        assertEquals(Type.DIVIDER, b.page().lines.get(2).type);
        activity.key(5);
        assertEquals(3, b.page().lines.size());
    }

    @Test public void lockedNavigationAndCommands() {
        activity.key(2);
        b.status = Status.COMPLETED;
        activity.open(b, 0, 0, false);
        assertTrue(activity.editorView.getReadOnly());
        for (int i = 2; i < 14; i++) activity.key(i);
        activity.command("bölüm Yeni");
        activity.command("sayfa sil");
        assertEquals(2, b.pages.size());
        assertEquals(1, b.page().lines.size());
        assertEquals("", b.page().lines.get(0).text);
        assertEquals(Align.J, b.page().lines.get(0).align);
        activity.key(1);
        assertEquals(1, b.lastPageIndex);
        activity.bar.lastKey(TertapKeyAction.COMMAND);
        activity.key(13);
        assertEquals(1, activity.bar.pager.getCurrentItem());
        activity.command("devam");
        assertFalse(activity.editorView.getReadOnly());
        activity.command("yazar Deniz");
        assertEquals("Deniz", activity.prefs.getString("defaultAuthor", ""));
        assertEquals("Deniz", b.snapshot().author);
    }

    @Test public void guideAndDrawer() {
        activity.prefs.edit().remove("guideSeen").commit();
        Book guide = activity.library.firstGuide();
        assertNotNull(guide);
        assertNull(activity.library.firstGuide());
        activity.command("kılavuz");
        assertSame(guide, activity.book);
        assertEquals(3, guide.pages.size());
        assertEquals("Tertap", guide.author);
        android.widget.ListView list = activity.findViewById(com.termux.R.id.terminal_sessions_list);
        activity.library.refresh();
        assertEquals(1, list.getCount());
        android.view.ViewGroup row = (android.view.ViewGroup) list.getAdapter().getView(0, null, list);
        row.getChildAt(1).performClick();
        assertEquals(4, list.getCount());
        assertTrue(list.performItemClick(row, 2, 2));
        assertEquals(1, guide.lastPageIndex);
        activity.command("kilavuz");
        assertSame(guide, activity.book);
    }

    @Test public void passiveRowsAndRawHistory() throws Exception {
        String text = "Bir kırtasiyenin karşısındaki ağaç";
        ic().commitText(text + "\n" + text, 1);
        activity.editorView.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY)
        );
        activity.editorView.layout(0, 0, 1080, 1920);
        activity.zoom(32, true);
        activity.editorView.draw(new android.graphics.Canvas());
        activity.key(4);
        assertEquals("## " + text, b.page().lines.get(1).text);
        activity.key(5);
        activity.key(7);
        activity.key(12);
        assertEquals(Align.L, b.page().lines.get(1).align);
        assertTrue(b.page().lines.get(1).indent);
        activity.key(13);
        assertEquals(Type.DIVIDER, b.page().lines.get(2).type);
        Book copy = BookStore.decode(BookStore.encode(b));
        assertEquals(text, copy.page().lines.get(0).text);
        assertEquals(text, copy.page().lines.get(1).text);
    }
}

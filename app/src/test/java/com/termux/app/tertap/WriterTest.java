package com.termux.app.tertap;

import android.view.inputmethod.*;
import android.view.KeyEvent;
import android.text.*;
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
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        b = new Book("İlk kitap");
        activity.open(b, -1, 0, false);
    }

    @After public void close() {
        controller.pause().stop().destroy();
    }

    @Test public void splitJoinUndo() {
        TertapParagraphEditText edit = activity.editor.current();
        edit.append("abcç");
        activity.key(11);
        activity.key(7);
        edit.setSelection(2);
        edit.getText().insert(2, "\n");
        assertEquals(2, b.page().lines.size());
        assertEquals(Align.C, b.page().lines.get(0).align);
        assertTrue(b.page().lines.get(0).indent);
        assertEquals(Align.J, b.page().lines.get(1).align);
        assertEquals(0, activity.editor.current().getSelectionStart());
        InputConnection ic = activity.editor.current().onCreateInputConnection(new EditorInfo());
        assertTrue(ic.deleteSurroundingText(1, 0));
        assertEquals("abcç", activity.editor.current().getText().toString());
        assertEquals(2, activity.editor.current().getSelectionStart());
        activity.key(5);
        assertEquals(2, b.page().lines.size());
        activity.editor.current().onKeyDown(KeyEvent.KEYCODE_DEL, new KeyEvent(0, KeyEvent.KEYCODE_DEL));
        assertEquals(1, b.page().lines.size());
    }

    @Test public void pasteStylesAndJson() throws Exception {
        activity.editor.current().append("# Başlık\r\n## İki\n---\nÇok\u00ad güzel");
        assertEquals(4, b.page().lines.size());
        assertEquals(Type.H1, b.page().lines.get(0).type);
        assertEquals(Type.H2, b.page().lines.get(1).type);
        assertEquals(Type.DIVIDER, b.page().lines.get(2).type);
        assertEquals("Çok güzel", b.page().lines.get(3).text);
        activity.command("PUNTO 22");
        activity.command("TİRELEME KAPAT");
        assertEquals(Layout.HYPHENATION_FREQUENCY_NONE, activity.editor.current().getHyphenationFrequency());
        assertFalse(BookStore.encode(b).has("size"));
        Book restored = BookStore.decode(BookStore.encode(b));
        assertEquals(b.lastCursorOffset, restored.lastCursorOffset);
        assertEquals(3, restored.lastCursorParagraphIndex);
        assertEquals("Çok güzel", restored.page().lines.get(3).text);
    }

    @Test public void chapterAndCommands() {
        activity.command("BÖLÜM İlk Gün");
        assertEquals(2, b.pages.size());
        assertEquals("# İlk Gün", b.page().lines.get(0).text);
        assertEquals(Align.C, b.page().lines.get(0).align);
        assertEquals(Align.J, b.page().lines.get(1).align);
        activity.command("sayfa 1");
        assertEquals(0, b.lastPageIndex);
        activity.command("bitir");
        assertNull(activity.book);
        assertEquals(Status.COMPLETED, b.status);
        activity.open(b, -1, 0, false);
        activity.command("devam");
        assertEquals(Status.ACTIVE, b.status);
    }

    @Test public void composingTextSurvivesFormattingAndZoom() {
        TertapParagraphEditText edit = activity.editor.current();
        InputConnection ic = edit.onCreateInputConnection(new EditorInfo());
        ic.setComposingText("İstanbul", 1);
        Editable value = edit.getText();
        activity.key(7);
        activity.key(12);
        activity.command("punto 27");
        assertSame(value, edit.getText());
        assertEquals(0, BaseInputConnection.getComposingSpanStart(value));
        assertEquals(8, BaseInputConnection.getComposingSpanEnd(value));
        ic.finishComposingText();
        edit.setSelection(0, 8);
        activity.key(9);
        assertEquals("\"İstanbul\"", edit.getText().toString());
        activity.key(8);
        assertEquals("\"İstanbul\"— ", edit.getText().toString());
    }

    @Test public void unrelatedRowsRemainAndHistoryIsPageLocal() {
        activity.editor.current().append("bir\niki");
        TertapParagraphEditText second = activity.editor.current();
        second.append("\nüç");
        assertEquals("üç", activity.editor.current().getText().toString());
        assertEquals(3, activity.editor.words());
        activity.key(2);
        activity.editor.current().append("dört");
        activity.key(0);
        activity.key(5);
        assertEquals(2, b.page().lines.size());
        activity.key(6);
        assertEquals(3, b.page().lines.size());
        activity.key(1);
        assertEquals("dört", activity.editor.current().getText().toString());
    }

    @Test public void atomicStorageAndCursor() throws Exception {
        activity.editor.current().append("Gün\ngece");
        activity.editor.current().setSelection(2);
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
        TertapParagraphEditText edit = activity.editor.current();
        assertEquals("tr", edit.getTextLocale().getLanguage());
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            assertEquals(Layout.BREAK_STRATEGY_HIGH_QUALITY, edit.getBreakStrategy());
            assertEquals(Layout.HYPHENATION_FREQUENCY_FULL, edit.getHyphenationFrequency());
        }
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            assertEquals(Layout.JUSTIFICATION_MODE_INTER_WORD, edit.getJustificationMode());
            activity.key(10);
            assertEquals(Layout.JUSTIFICATION_MODE_NONE, edit.getJustificationMode());
        }
        edit.append("Deneme");
        activity.key(7);
        assertTrue(b.page().lines.get(0).indent);
    }
}

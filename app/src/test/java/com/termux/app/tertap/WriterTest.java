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
}

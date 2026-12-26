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
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0).edit().putBoolean("guideSeen", true).commit();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        b = new Book("İlk kitap");
        activity.open(b, -1, 0, false);
        assertNull(activity.editor.current());
        activity.editor.activate();
    }

    @After public void close() {
        controller.pause().stop().destroy();
    }

    @Test public void splitJoinUndo() {
        TertapParagraphEditText edit = activity.editor.current();
        edit.append("abcç");
        activity.key(12);
        activity.key(12);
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
        assertNull(activity.editor.current());
        assertEquals("dört", activity.editor.activate().getText().toString());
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
            assertEquals(Layout.BREAK_STRATEGY_SIMPLE, edit.getBreakStrategy());
            assertEquals(Layout.HYPHENATION_FREQUENCY_NONE, edit.getHyphenationFrequency());
        }
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            assertEquals(Layout.JUSTIFICATION_MODE_INTER_WORD, edit.getJustificationMode());
            activity.key(12);
            assertEquals(Layout.JUSTIFICATION_MODE_NONE, edit.getJustificationMode());
        }
        edit.append("Deneme");
        activity.key(7);
        assertTrue(b.page().lines.get(0).indent);
    }

    @Test public void keyHistoryAndDivider() {
        activity.editor.current().append("Göl");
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
        assertEquals(Align.C, b.page().lines.get(1).align);
        assertEquals(2, b.lastCursorParagraphIndex);
        activity.key(13);
        assertEquals(4, b.page().lines.size());
        assertEquals(Type.DIVIDER, b.page().lines.get(2).type);
        assertEquals(Align.J, b.page().lines.get(3).align);
        activity.key(5);
        assertEquals(3, b.page().lines.size());
    }

    @Test public void lockedNavigationAndCommands() {
        activity.key(2);
        b.status = Status.COMPLETED;
        activity.open(b, 0, 0, false);
        assertNull(activity.editor.current());
        assertNull(activity.editor.activate());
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
        assertNotNull(activity.editor.current().getKeyListener());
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

    @Test @Config(sdk = 28, qualifiers = "w411dp-h891dp-xxhdpi")
    public void guideSheetAccordionAndPrefill() {
        activity.command("rehber");
        assertNotNull(activity.activeGuideSheet);
        assertTrue(activity.activeGuideSheet.dialog.isShowing());

        GuideBottomSheet sheet = activity.activeGuideSheet;
        assertEquals(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, sheet.root.getLayoutParams().height);
        assertEquals(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, sheet.scrollView.getLayoutParams().height);
        assertFalse(sheet.scrollView.isFillViewport());

        android.view.View designSheet = sheet.dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        assertNotNull(designSheet);
        assertEquals(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, designSheet.getLayoutParams().height);
        com.google.android.material.bottomsheet.BottomSheetBehavior<android.view.View> behavior =
            com.google.android.material.bottomsheet.BottomSheetBehavior.from(designSheet);
        assertTrue(behavior.isFitToContents());
        assertTrue(behavior.getSkipCollapsed());

        // All 5 categories start collapsed.
        for (CommandRegistry.Category cat : CommandRegistry.Category.values()) {
            android.view.View items = sheet.listContainer.findViewWithTag("items:" + cat.name());
            assertNotNull(items);
            assertEquals(android.view.View.GONE, items.getVisibility());
        }

        // Measure collapsed vs expanded height to ensure no dead space and maxHeight cap.
        int widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY);
        int unspecified = android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED);
        sheet.scrollView.measure(widthSpec, unspecified);
        int collapsedHeight = sheet.scrollView.getMeasuredHeight();
        sheet.scrollView.layout(0, 0, 1080, collapsedHeight);

        android.view.View fileHeader = sheet.listContainer.findViewWithTag("category:FILE_SESSION");
        android.view.View fileItems = sheet.listContainer.findViewWithTag("items:FILE_SESSION");
        fileHeader.performClick();
        assertEquals(android.view.View.VISIBLE, fileItems.getVisibility());
        sheet.scrollView.measure(widthSpec, unspecified);
        int expandedHeight = sheet.scrollView.getMeasuredHeight();
        sheet.scrollView.layout(0, 0, 1080, expandedHeight);
        assertTrue("expanded=" + expandedHeight + " collapsed=" + collapsedHeight + " max=" + sheet.scrollView.maxHeight,
            expandedHeight > collapsedHeight);
        assertTrue(expandedHeight <= sheet.scrollView.maxHeight);

        fileHeader.performClick();
        assertEquals(android.view.View.GONE, fileItems.getVisibility());
        sheet.scrollView.measure(widthSpec, unspecified);
        assertEquals(collapsedHeight, sheet.scrollView.getMeasuredHeight());

        // Tapping a parameterized command closes the sheet and prefills only the real prefix.
        android.view.View pageHeader = sheet.listContainer.findViewWithTag("category:PAGE_CHAPTER");
        pageHeader.performClick();
        android.view.View sayfaNoRow = sheet.listContainer.findViewWithTag("cmd:sayfa <no>");
        assertNotNull(sayfaNoRow);
        sayfaNoRow.performClick();
        assertFalse(sheet.dialog.isShowing());
        assertEquals(1, activity.bar.pager.getCurrentItem());
        assertNotNull(activity.bar.input);
        assertEquals("sayfa ", activity.bar.input.getText().toString());
        assertEquals(android.view.View.GONE, activity.bar.hintContainer.getVisibility());

        activity.bar.input.setText("");
        assertEquals(android.view.View.VISIBLE, activity.bar.hintContainer.getVisibility());

        // Aliases yardim / ? also open ~/rehber.
        activity.command("yardim");
        assertTrue(activity.activeGuideSheet.dialog.isShowing());
        activity.activeGuideSheet.dialog.dismiss();
        activity.command("?");
        assertTrue(activity.activeGuideSheet.dialog.isShowing());
        activity.activeGuideSheet.dialog.dismiss();
    }

    @Test public void centralizedCommandsAndTransfer() throws Exception {
        activity.command("boyut 20");
        assertEquals(20f, activity.size, 0.01f);
        activity.command("punto 18");
        assertEquals(18f, activity.size, 0.01f);

        activity.command("yazı kitap");
        assertTrue(activity.bookFont);
        assertTrue(HyphenatedParagraphView.bookFont);
        activity.command("yazı terminal");
        assertFalse(activity.bookFont);
        assertFalse(HyphenatedParagraphView.bookFont);
        activity.command("yazi kitap");
        assertTrue(activity.bookFont);
        activity.command("yazi sade");
        assertFalse(activity.bookFont);

        activity.command("esneklik kapat");
        assertFalse(activity.flexibility);
        activity.command("esneklik ac");
        assertTrue(activity.flexibility);

        activity.command("hizala sol");
        assertEquals(Align.L, b.page().lines.get(0).align);
        activity.command("hizala orta");
        assertEquals(Align.C, b.page().lines.get(0).align);
        activity.command("hizala sag");
        assertEquals(Align.R, b.page().lines.get(0).align);
        activity.command("hizala yasli");
        assertEquals(Align.J, b.page().lines.get(0).align);

        activity.library.addBook(b);
        activity.command("bölüm");
        assertEquals(2, b.pages.size());
        activity.command("isim Güncel Ad");
        assertEquals("Güncel Ad", b.title);
        activity.command("kaydet");

        activity.command("yeni İkinci Kitap");
        assertEquals("İkinci Kitap", activity.book.title);
        activity.command("ac guncel");
        assertEquals("Güncel Ad", activity.book.title);

        String json = BookTransfer.toTertapJson(b);
        Book importedJson = BookTransfer.fromContent(json, "Yedek");
        assertEquals("Güncel Ad", importedJson.title);
        assertNotEquals(b.id, importedJson.id);

        String plain = BookTransfer.toPlainText(b);
        assertTrue(plain.contains("Güncel Ad"));
        Book importedTxt = BookTransfer.fromContent("Birinci satır\nİkinci satır", "Notlar");
        assertEquals("Notlar", importedTxt.title);
        assertEquals(2, importedTxt.page().lines.size());
    }

    @Test public void passiveRowsAndRawHistory() throws Exception {
        String text = "Bir kırtasiyenin karşısındaki ağaç";
        activity.editor.current().append(text + "\n" + text);
        android.view.ViewGroup rows = (android.view.ViewGroup) activity.editor.scroll.getChildAt(0);
        assertTrue(rows.getChildAt(0) instanceof HyphenatedParagraphView);
        assertTrue(rows.getChildAt(1) instanceof TertapParagraphEditText);
        activity.editor.deactivate();
        assertTrue(rows.getChildAt(1) instanceof HyphenatedParagraphView);
        activity.zoom(32, true);
        android.view.View view = rows.getChildAt(0);
        view.measure(android.view.View.MeasureSpec.makeMeasureSpec(180, android.view.View.MeasureSpec.EXACTLY), 0);
        view.layout(0, 0, 180, view.getMeasuredHeight());
        view.draw(new android.graphics.Canvas());
        activity.key(4);
        assertNull(activity.editor.current());
        assertEquals("## " + text, b.page().lines.get(1).text);
        activity.key(5);
        activity.key(7);
        activity.key(12);
        assertEquals(Align.L, b.page().lines.get(1).align);
        assertTrue(b.page().lines.get(1).indent);
        activity.key(13);
        assertEquals(Type.DIVIDER, b.page().lines.get(2).type);
        assertNull(activity.editor.current());
        Book copy = BookStore.decode(BookStore.encode(b));
        assertEquals(text, copy.page().lines.get(0).text);
        assertEquals(text, copy.page().lines.get(1).text);
        rows.getChildAt(0).performClick();
        assertEquals(0, b.lastCursorParagraphIndex);
        assertEquals(text, activity.editor.current().getText().toString());
        rows.getChildAt(1).performClick();
        assertTrue(rows.getChildAt(0) instanceof HyphenatedParagraphView);
        assertEquals(1, b.lastCursorParagraphIndex);
    }
}

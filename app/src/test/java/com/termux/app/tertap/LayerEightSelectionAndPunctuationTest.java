package com.termux.app.tertap;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import com.termux.app.TertapActivity;
import com.tertap.core.document.StyledParagraph;
import com.tertap.core.document.TertapDocument;
import java.util.Collections;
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
public class LayerEightSelectionAndPunctuationTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;

    @Before public void setup() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().clear().putBoolean("guideSeen", true).commit();
        ShadowToast.reset();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        activity.command("yeni Katman Sekiz");
        ShadowToast.reset();
    }

    @After public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test public void noktalamaCommandTogglesPersistsAndAppearsInRehberWithZeroToasts() {
        // Default ON.
        assertTrue(activity.smartPunctuation);
        assertTrue(activity.editorView.getSmartPunctuationEnabled());

        // Turn OFF via `noktalama kapat`.
        assertTrue(activity.command("noktalama kapat"));
        assertFalse(activity.smartPunctuation);
        assertFalse(activity.editorView.getSmartPunctuationEnabled());
        assertFalse(activity.prefs.getBoolean(WriterActivity.PREF_SMART_PUNCTUATION, true));

        // Live typing produces raw ASCII when disabled.
        InputConnection ic = activity.editorView.onCreateInputConnection(new EditorInfo());
        ic.commitText("\"", 1);
        assertEquals("\"", activity.editorView.getDocument().text());

        // Turn ON via ASCII-folded `noktalama ac`.
        assertTrue(activity.command("noktalama ac"));
        assertTrue(activity.smartPunctuation);
        assertTrue(activity.editorView.getSmartPunctuationEnabled());
        assertTrue(activity.prefs.getBoolean(WriterActivity.PREF_SMART_PUNCTUATION, false));

        // Turn OFF via bare toggle, then ON via `noktalama aç`.
        assertTrue(activity.command("noktalama"));
        assertFalse(activity.smartPunctuation);
        assertTrue(activity.command("noktalama aç"));
        assertTrue(activity.smartPunctuation);

        // Listed in ~/rehber under Görünüm with '/' separator and prefills "noktalama ".
        activity.command("rehber");
        CommandGuideSheet sheet = activity.activeGuideSheet;
        assertNotNull(sheet);
        sheet.sectionHeaderView(2).performClick();
        View row = sheet.commandRowView("noktalama aç/kapat");
        assertNotNull("~/rehber must list 'noktalama aç/kapat'", row);
        row.performClick();
        assertFalse(sheet.isShowing());
        assertEquals("noktalama ", activity.bar.input.getText().toString());

        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test public void komutHintUsesOnlySupportedStandardCharsAndLabelsUseSlashSeparator() {
        activity.bar.pager.setCurrentItem(1, false);
        String hint = activity.bar.hintOverlay.getText().toString();
        assertEquals("Rehber için rehber yaz...", hint);
        // Every character must be standard ASCII or Turkish Latin letter (zero tofu symbols/curly quotes/arrows).
        for (int i = 0; i < hint.length(); i++) {
            char c = hint.charAt(i);
            boolean standard = (c >= 0x20 && c <= 0x7E) || "çğıöşüÇĞİÖŞÜ".indexOf(c) >= 0;
            assertTrue("Unsupported/non-standard glyph in Komut~$ hint: U+" + Integer.toHexString(c), standard);
        }

        // Right-side ▲ ▼ ↵ controls remain present.
        assertNotNull(activity.findViewById(com.termux.R.id.command_history_up));
        assertNotNull(activity.findViewById(com.termux.R.id.command_history_down));
        assertNotNull(activity.findViewById(com.termux.R.id.command_run));

        // No suggestable command entry uses '|' internally so suggestion separators '│' never collide.
        for (TertapCommandRegistry.Entry e : TertapCommandRegistry.entries()) {
            assertFalse("Command label must use '/' instead of '|': " + e.display, e.display.contains("|"));
        }

        // Komut~$ input is immune to smart punctuation.
        activity.bar.input.setText("\"rehber\"");
        assertEquals("\"rehber\"", activity.bar.input.getText().toString());
    }

    @Test public void customSelectionSuppressesSystemActionModeSwapsHandlesAndHandlesEmptySafely() {
        TertapEditorView editor = activity.editorView;
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, 1080, 1600);

        // System ActionMode is completely suppressed.
        ActionMode.Callback dummyCallback = new ActionMode.Callback() {
            @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) { return true; }
            @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) { return false; }
            @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) { return false; }
            @Override public void onDestroyActionMode(ActionMode mode) {}
        };
        assertNull(editor.startActionMode(dummyCallback));
        assertNull(editor.startActionMode(dummyCallback, ActionMode.TYPE_FLOATING));

        // Empty document boundary: long-press word select, copy, cut, paste, selectAll NEVER crash.
        editor.bindDocument(new TertapDocument(), 0, 0f);
        assertFalse(editor.selectWordAtOffset(0));
        assertFalse(editor.getHasSelection());
        editor.performSelectAll();
        editor.performSelectionCopy();
        editor.performSelectionCut();
        editor.performSelectionPaste();

        // Bind Turkish sentence and select a Turkish word.
        String text = "Çağdaş İstanbul öyküsü başladı.";
        editor.bindDocument(new TertapDocument(Collections.singletonList(StyledParagraph.plain(text))), 0, 0f);
        assertTrue(editor.selectWordAtOffset(9)); // inside "İstanbul"
        assertTrue(editor.getHasSelection());
        assertEquals("İstanbul", editor.getImeController().getFullSelectedText());
        assertTrue(editor.isSelectionActionBarShowing());

        // Drag START handle past END handle -> seamlessly swaps to END handle within 0..length!
        int origEnd = editor.getSelectionEnd();
        editor.beginHandleDragForTest(TertapEditorView.DragHandle.START);
        editor.updateSelectionHandleDrag(text.length() + 50); // clamped to text.length()
        assertEquals(TertapEditorView.DragHandle.END, editor.getActiveDragHandle());
        assertEquals(origEnd, editor.getSelectionStart());
        assertEquals(text.length(), editor.getSelectionEnd());

        // Drag END handle back before START handle -> seamlessly swaps back to START handle!
        editor.updateSelectionHandleDrag(-10); // clamped to 0
        assertEquals(TertapEditorView.DragHandle.START, editor.getActiveDragHandle());
        assertEquals(0, editor.getSelectionStart());
        assertEquals(origEnd, editor.getSelectionEnd());
    }

    @Test public void selectionBarCopyCutPasteSelectAllWorkWithClipboardAndBypassSmartPunctuation() {
        TertapEditorView editor = activity.editorView;
        String raw = "Merhaba \"dünya\" -- test";
        editor.bindDocument(new TertapDocument(Collections.singletonList(StyledParagraph.plain(raw))), 0, 0f);

        // Select All + Copy
        editor.performSelectAll();
        assertEquals(0, editor.getSelectionStart());
        assertEquals(raw.length(), editor.getSelectionEnd());
        editor.performSelectionCopy();
        assertFalse(editor.getHasSelection());
        assertFalse(editor.isSelectionActionBarShowing());

        ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        assertNotNull(cm);
        assertNotNull(cm.getPrimaryClip());
        assertEquals(raw, cm.getPrimaryClip().getItemAt(0).getText().toString());

        // Select first word "Merhaba" and Cut
        assertTrue(editor.selectWordAtOffset(2));
        editor.performSelectionCut();
        assertEquals(" \"dünya\" -- test", editor.getDocument().text());
        assertEquals("Merhaba", cm.getPrimaryClip().getItemAt(0).getText().toString());

        // Paste raw ASCII punctuation from clipboard -> must stay raw ASCII (smart punctuation bypassed!).
        cm.setPrimaryClip(ClipData.newPlainText("Tertap", "\"Ham\"--..."));
        editor.performSelectionPaste();
        assertTrue(editor.getDocument().text().startsWith("\"Ham\"--..."));
        assertEquals(0, ShadowToast.shownToastCount());
    }
}

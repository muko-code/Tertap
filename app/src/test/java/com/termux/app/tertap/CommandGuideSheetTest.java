package com.termux.app.tertap;

import android.app.AlertDialog;
import android.view.View;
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
import org.robolectric.shadows.ShadowAlertDialog;

import static com.termux.app.tertap.Book.Status;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class CommandGuideSheetTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;

    @Before public void setup() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().clear().putBoolean("guideSeen", true).commit();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        activity.command("yeni Rehber Testi");
    }

    @After public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test public void rehberYardimCommandsOpenGuideSheetWithHeaderFilterAndCloseButton() {
        for (String trigger : new String[]{"rehber", "yardım", "yardim", "\"rehber\"", "?"}) {
            activity.command(trigger);
            CommandGuideSheet sheet = activity.activeGuideSheet;
            assertNotNull("Expected ~/rehber sheet for: " + trigger, sheet);
            assertTrue(sheet.isShowing());
            assertEquals("~/rehber", sheet.titleView().getText().toString());
            assertEquals("[ESC]", sheet.closeButton().getText().toString());
            assertEquals("filtre...", sheet.filterInput().getHint().toString());

            // Flat 0dp panel, WRAP_CONTENT height, 1dp #2A2A2A top border, MaxHeightNestedScrollView (no fillViewport / weight).
            assertTrue(sheet.panelView().getBackground() instanceof android.graphics.drawable.ColorDrawable);
            assertEquals(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, sheet.panelView().getLayoutParams().height);
            assertFalse(sheet.scrollView().isFillViewport());
            assertEquals(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, sheet.scrollView().getLayoutParams().height);
            assertEquals(0f, ((android.widget.LinearLayout.LayoutParams) sheet.scrollView().getLayoutParams()).weight, 0.001f);
            assertEquals(CommandGuideSheet.COLOR_TOP_BORDER,
                ((android.graphics.drawable.ColorDrawable) sheet.topBorderView().getBackground()).getColor());

            // Tapping [ESC] dismisses cleanly.
            sheet.closeButton().performClick();
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
            assertFalse(sheet.isShowing());
            assertNull(activity.activeGuideSheet);
        }
    }

    @Test public void accordionSectionsExpandCollapseIndependentlyAndTipsAreNonClickable() {
        activity.command("rehber");
        CommandGuideSheet sheet = activity.activeGuideSheet;
        assertNotNull(sheet);
        assertEquals(5, sheet.sectionCount());

        // Initially: Kitaplar (0) is open, sections 1..4 are closed.
        assertTrue(sheet.isSectionExpanded(0));
        assertEquals(View.VISIBLE, sheet.sectionBodyView(0).getVisibility());
        assertEquals("▾ ", sheet.sectionChevronView(0).getText().toString());
        for (int i = 1; i < 5; i++) {
            assertFalse("Section " + i + " should start collapsed", sheet.isSectionExpanded(i));
            assertEquals(View.GONE, sheet.sectionBodyView(i).getVisibility());
            assertEquals("▸ ", sheet.sectionChevronView(i).getText().toString());
        }

        // Open section 1 (Sayfa & Bölüm) -> section 0 stays open too (multi-open supported).
        sheet.sectionHeaderView(1).performClick();
        assertTrue(sheet.isSectionExpanded(0));
        assertTrue(sheet.isSectionExpanded(1));
        assertEquals(View.VISIBLE, sheet.sectionBodyView(1).getVisibility());
        assertEquals("▾ ", sheet.sectionChevronView(1).getText().toString());

        // Collapse section 0 (Kitaplar).
        sheet.sectionHeaderView(0).performClick();
        assertFalse(sheet.isSectionExpanded(0));
        assertEquals(View.GONE, sheet.sectionBodyView(0).getVisibility());
        assertEquals("▸ ", sheet.sectionChevronView(0).getText().toString());

        // Open section 4 (Kısayollar) and verify tips are non-clickable info rows.
        sheet.sectionHeaderView(4).performClick();
        assertTrue(sheet.isSectionExpanded(4));
        assertEquals(3, sheet.tipRowViews().size());
        for (View tip : sheet.tipRowViews()) {
            assertFalse("Tip row must be non-clickable", tip.isClickable());
        }
        sheet.dismiss();
    }

    @Test public void liveFilterNarrowsCommandsWithTurkishAsciiFoldingAndRestoresAccordion() {
        activity.command("rehber");
        CommandGuideSheet sheet = activity.activeGuideSheet;
        assertNotNull(sheet);

        sheet.filterInput().setText("bolum");
        assertEquals(View.VISIBLE, sheet.sectionBodyView(1).getVisibility());
        assertEquals(View.VISIBLE, sheet.commandRowView("bölüm").getVisibility());
        assertEquals(View.VISIBLE, sheet.commandRowView("bölüm <ad>").getVisibility());
        assertEquals(View.VISIBLE, sheet.commandRowView("bölüm yeni <ad>").getVisibility());
        assertEquals(View.GONE, sheet.sectionHeaderView(0).getVisibility());
        assertEquals(View.GONE, sheet.emptyView().getVisibility());

        sheet.filterInput().setText("olmayan_komut_xyz");
        assertEquals(0, sheet.visibleRowCount());
        assertEquals(View.VISIBLE, sheet.emptyView().getVisibility());

        // Clearing filter restores initial accordion state (section 0 open, section 1 closed).
        sheet.filterInput().setText("");
        assertEquals(View.GONE, sheet.emptyView().getVisibility());
        assertEquals(View.VISIBLE, sheet.sectionBodyView(0).getVisibility());
        assertEquals(View.GONE, sheet.sectionBodyView(1).getVisibility());
        sheet.dismiss();
    }

    @Test public void tappingArgumentAndFixedCommandsPrefillsKomutBarWithCaretAtEnd() {
        // 1) Argument-taking command: 'yeni <ad>' -> fills "yeni " (with trailing space).
        activity.command("rehber");
        CommandGuideSheet sheet = activity.activeGuideSheet;
        View yeniRow = sheet.commandRowView("yeni <ad>");
        assertNotNull(yeniRow);
        yeniRow.performClick();

        assertFalse(sheet.isShowing());
        assertEquals(1, activity.bar.pager.getCurrentItem());
        assertNotNull(activity.bar.input);
        assertEquals("yeni ", activity.bar.input.getText().toString());
        assertEquals(5, activity.bar.input.getSelectionStart());
        assertEquals(5, activity.bar.input.getSelectionEnd());
        assertEquals(View.GONE, activity.bar.hintOverlay.getVisibility());

        // 2) Argument-taking command in another section: 'sayfa <no>' -> fills "sayfa ".
        activity.command("rehber");
        sheet = activity.activeGuideSheet;
        sheet.sectionHeaderView(1).performClick();
        sheet.commandRowView("sayfa <no>").performClick();
        assertFalse(sheet.isShowing());
        assertEquals("sayfa ", activity.bar.input.getText().toString());
        assertEquals(6, activity.bar.input.getSelectionEnd());

        // 3) Argument-taking command: 'boyut <10-32>' -> fills "boyut ".
        activity.command("rehber");
        sheet = activity.activeGuideSheet;
        sheet.sectionHeaderView(2).performClick();
        sheet.commandRowView("boyut <10-32>").performClick();
        assertFalse(sheet.isShowing());
        assertEquals("boyut ", activity.bar.input.getText().toString());
        assertEquals(6, activity.bar.input.getSelectionEnd());

        // 4) Fixed command: 'gönder txt' -> fills "gönder txt" (no trailing space, no auto-run).
        activity.command("rehber");
        sheet = activity.activeGuideSheet;
        sheet.sectionHeaderView(3).performClick();
        sheet.commandRowView("gönder txt").performClick();
        assertFalse(sheet.isShowing());
        assertEquals("gönder txt", activity.bar.input.getText().toString());
        assertEquals(10, activity.bar.input.getSelectionEnd());

        // 5) Layer 7 print export commands in DOSYA & OTURUM prefill cleanly without auto-running.
        String[][] printRows = new String[][]{
            {"gönder pdf", "gönder pdf"},
            {"gönder png [no]", "gönder png"},
            {"dışa aktar pdf", "dışa aktar pdf"},
            {"dışa aktar png [no]", "dışa aktar png"},
        };
        for (String[] pair : printRows) {
            activity.command("rehber");
            sheet = activity.activeGuideSheet;
            sheet.sectionHeaderView(3).performClick();
            View row = sheet.commandRowView(pair[0]);
            assertNotNull("~/rehber must list " + pair[0], row);
            row.performClick();
            assertFalse(sheet.isShowing());
            assertEquals(pair[1], activity.bar.input.getText().toString());
            assertEquals(pair[1].length(), activity.bar.input.getSelectionEnd());
        }
    }

    @Test public void riskyCommandsNeverAutoExecuteOnTap() {
        Book openBook = activity.book;
        activity.key(2); // add page 2 so book has 2 pages
        assertEquals(2, openBook.pages.size());

        // Tap 'sayfa sil': MUST only prefill "sayfa sil", NEVER open delete dialog or delete page!
        activity.command("rehber");
        CommandGuideSheet sheet = activity.activeGuideSheet;
        sheet.sectionHeaderView(1).performClick();
        View deletePageRow = sheet.commandRowView("sayfa sil");
        assertNotNull(deletePageRow);
        deletePageRow.performClick();

        assertFalse(sheet.isShowing());
        assertEquals("sayfa sil", activity.bar.input.getText().toString());
        assertEquals(2, openBook.pages.size());
        AlertDialog latestAlert = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue("sayfa sil must NOT auto-execute on tap", latestAlert == null || !latestAlert.isShowing());

        // Tap 'duraklat': MUST only prefill "duraklat", book MUST remain open!
        activity.command("rehber");
        sheet = activity.activeGuideSheet;
        sheet.sectionHeaderView(3).performClick();
        sheet.commandRowView("duraklat").performClick();
        assertEquals("duraklat", activity.bar.input.getText().toString());
        assertSame("duraklat must NOT auto-execute on tap", openBook, activity.book);

        // Tap 'bitir': MUST only prefill "bitir", book MUST stay ACTIVE!
        activity.command("rehber");
        sheet = activity.activeGuideSheet;
        sheet.sectionHeaderView(3).performClick();
        sheet.commandRowView("bitir").performClick();
        assertEquals("bitir", activity.bar.input.getText().toString());
        assertEquals(Status.ACTIVE, openBook.status);
    }
}

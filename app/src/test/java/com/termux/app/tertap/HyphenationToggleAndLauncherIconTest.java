package com.termux.app.tertap;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import com.termux.R;
import com.termux.app.TertapActivity;
import com.tertap.core.document.RunStyle;
import com.tertap.core.document.TertapDocument;
import com.tertap.core.editor.FontLineMetrics;
import com.tertap.core.editor.ParagraphAlign;
import com.tertap.core.editor.ParagraphFormat;
import com.tertap.core.editor.ParagraphLayout;
import com.tertap.core.editor.TextMeasurer;
import com.tertap.core.editor.VisualLine;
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
import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class HyphenationToggleAndLauncherIconTest {

    private static final String LONG_TURKISH_WITH_MANUAL_HYPHENS =
        "Güneşin doğuşuyla birlikte siyah-beyaz fotoğrafların arasındaki olağanüstü " +
            "karşılaştırmaları ve sorumluluklarımızı düşünerek elektrik direklerinin " +
            "altından geçip Türk-İslam tarihindeki olağanüstü elyazmalarını inceledik. " +
            "Cumhurbaşkanlığı kütüphanesindeki düzenlemeler ve değerlendirmelerimiz " +
            "olağanüstü derecede etkileyiciydi.";

    private static final class DeterministicMeasurer implements TextMeasurer {
        @Override
        public float measureText(
            CharSequence text, int start, int end, RunStyle style, float fontSizePt, float wdth, float letterSpacingEm
        ) {
            if (start >= end) return 0f;
            float wdthScale = wdth / 100f;
            float total = 0f;
            for (int i = start; i < end; i++) {
                char c = text.charAt(i);
                if (c == '\u00AD') continue;
                if (c == ' ' || c == '\t' || c == '\u00A0') {
                    total += fontSizePt * 0.34f;
                } else {
                    total += fontSizePt * 0.46f * wdthScale;
                }
            }
            return total;
        }

        @Override
        public FontLineMetrics lineMetrics(RunStyle style, float fontSizePt) {
            return new FontLineMetrics(fontSizePt * 0.8f, fontSizePt * 0.2f);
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
        activity.command("yeni Tireleme Testi");
        ShadowToast.reset();
    }

    @After
    public void teardown() {
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test
    public void hyphenationToggleWorksAcrossAllAlignmentsFontModesAndLetterFlexStates() {
        TertapEditorView editor = activity.editorView;
        layoutEditorAtWidth(editor, 780, 1200);
        editor.setTextMeasurerForTest(new DeterministicMeasurer());

        // Test both letterFlex = true (default) and letterFlex = false!
        for (boolean flex : new boolean[]{true, false}) {
            activity.setLetterFlex(flex);
            for (String fontCmd : new String[]{"yazı kitap", "yazı sade"}) {
                activity.command(fontCmd);
                for (ParagraphAlign align : ParagraphAlign.values()) {
                    activity.command("tireleme aç");
                    editor.bindDocument(
                        TertapDocument.fromText(LONG_TURKISH_WITH_MANUAL_HYPHENS),
                        0,
                        0f,
                        Collections.singletonList(new ParagraphFormat(align, false))
                    );
                    assertTrue(
                        "Expected hyphenation ON to produce virtual hyphens (flex=" + flex + ", " + fontCmd + ", " + align + ")",
                        countVirtualHyphens(editor) > 0
                    );

                    // Turn OFF via command -> immediately relayouts with ZERO virtual hyphens!
                    activity.command("tireleme kapat");
                    assertEquals(
                        "Expected ZERO virtual hyphens when OFF (flex=" + flex + ", " + fontCmd + ", " + align + ")",
                        0,
                        countVirtualHyphens(editor)
                    );
                    // User-typed real hyphens ('siyah-beyaz', 'Türk-İslam') are NEVER touched!
                    String docText = editor.getDocument().text();
                    assertTrue(docText.contains("siyah-beyaz"));
                    assertTrue(docText.contains("Türk-İslam"));
                }
            }
        }
        assertEquals("tireleme commands must not emit Toasts", 0, ShadowToast.shownToastCount());
    }

    @Test
    public void hyphenationSettingStaysSyncedBetweenCommandAndDialogAndPersistsAcrossPagesAndRestart() {
        TertapEditorView editor = activity.editorView;
        layoutEditorAtWidth(editor, 780, 1200);
        editor.setTextMeasurerForTest(new DeterministicMeasurer());
        editor.bindDocument(
            TertapDocument.fromText(LONG_TURKISH_WITH_MANUAL_HYPHENS),
            0,
            0f,
            Collections.singletonList(new ParagraphFormat(ParagraphAlign.JUSTIFY, false))
        );
        assertTrue(activity.hyphens);
        assertTrue(countVirtualHyphens(editor) > 0);

        // 1) Turn OFF via ASCII uppercase command -> persisted IMMEDIATELY (no 250ms wait!).
        activity.command("TİRELEME KAPAT");
        assertFalse(activity.hyphens);
        assertFalse(editor.getHyphenationEnabled());
        assertEquals(0, countVirtualHyphens(editor));
        SharedPreferences prefs = RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0);
        assertFalse("PREF_HYPHENS must persist immediately", prefs.getBoolean(WriterActivity.PREF_HYPHENS, true));

        // 2) Settings dialog reflects OFF, toggling it ON updates command/editor/prefs cleanly.
        activity.findViewById(R.id.settings_button).performClick();
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(dialog);
        CheckBox hyphenBox = findCheckBoxByText(dialog.getWindow().getDecorView(), "Türkçe tireleme");
        assertNotNull(hyphenBox);
        assertFalse("Settings dialog must reflect OFF state set by command", hyphenBox.isChecked());

        hyphenBox.setChecked(true);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertTrue(activity.hyphens);
        assertTrue(editor.getHyphenationEnabled());
        assertTrue(prefs.getBoolean(WriterActivity.PREF_HYPHENS, false));
        assertTrue(countVirtualHyphens(editor) > 0);

        // 3) Turn OFF via `tireleme` toggle, switch page & book, and restart Activity -> stays OFF!
        activity.command("tireleme");
        assertFalse(activity.hyphens);
        activity.addPage(null);
        assertFalse("Switching pages must not reset hyphens", activity.editorView.getHyphenationEnabled());
        activity.command("yeni Ikinci Kitap");
        assertFalse("Opening another book must not reset hyphens", activity.editorView.getHyphenationEnabled());

        controller.pause().stop().destroy();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        assertFalse("Persisted hyphens=false must survive restart", activity.hyphens);
        assertFalse(activity.editorView.getHyphenationEnabled());
        assertEquals(0, ShadowToast.shownToastCount());
    }

    @Test
    public void launcherIconsAreValidTertapPngsAndManifestAndAdaptiveXmlHaveNoTermuxRemnants() throws Exception {
        File appDir = findAppModuleDir();
        assertTrue("app module directory must exist", appDir.isDirectory());

        // 1) Old Termux foreground vector must be removed.
        File oldForeground = new File(appDir, "src/main/res/drawable/ic_foreground.xml");
        assertFalse("Old Termux ic_foreground.xml must be deleted", oldForeground.exists());

        // 2) All density mipmap PNGs must exist, have valid PNG signatures, and match expected dimensions.
        Object[][] specs = new Object[][]{
            {"mipmap-mdpi", 48, 108},
            {"mipmap-hdpi", 72, 162},
            {"mipmap-xhdpi", 96, 216},
            {"mipmap-xxhdpi", 144, 324},
            {"mipmap-xxxhdpi", 192, 432},
        };
        for (Object[] spec : specs) {
            String dirName = (String) spec[0];
            int legacyPx = (Integer) spec[1];
            int fgPx = (Integer) spec[2];
            File dir = new File(appDir, "src/main/res/" + dirName);
            verifyPng(new File(dir, "ic_launcher.png"), legacyPx, legacyPx);
            verifyPng(new File(dir, "ic_launcher_round.png"), legacyPx, legacyPx);
            verifyPng(new File(dir, "ic_launcher_foreground.png"), fgPx, fgPx);
        }

        // 3) Adaptive icon XMLs must reference @mipmap/ic_launcher_foreground & black background (no @drawable/ic_foreground).
        for (String xmlName : new String[]{"ic_launcher.xml", "ic_launcher_round.xml"}) {
            File xmlFile = new File(appDir, "src/main/res/mipmap-anydpi-v26/" + xmlName);
            assertTrue("Missing " + xmlFile, xmlFile.isFile());
            String content = new String(Files.readAllBytes(xmlFile.toPath()), StandardCharsets.UTF_8);
            assertTrue(content.contains("@mipmap/ic_launcher_foreground"));
            assertTrue(content.contains("@android:color/black"));
            assertFalse("Must not reference old Termux @drawable/ic_foreground", content.contains("ic_foreground"));
        }

        // 4) AndroidManifest.xml must use @mipmap/ic_launcher & @mipmap/ic_launcher_round with no Termux activity-alias.
        File manifest = new File(appDir, "src/main/AndroidManifest.xml");
        String manifestXml = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
        assertTrue(manifestXml.contains("android:icon=\"@mipmap/ic_launcher\""));
        assertTrue(manifestXml.contains("android:roundIcon=\"@mipmap/ic_launcher_round\""));
        assertFalse(manifestXml.contains("activity-alias"));
        assertFalse(manifestXml.contains("ic_foreground"));
    }

    // --------------------------------------------------- helpers

    private static void layoutEditorAtWidth(TertapEditorView editor, int widthPx, int heightPx) {
        editor.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY)
        );
        editor.layout(0, 0, widthPx, heightPx);
    }

    private static int countVirtualHyphens(TertapEditorView editor) {
        int count = 0;
        int paraCount = editor.getDocumentLayout().getParagraphCount();
        for (int p = 0; p < paraCount; p++) {
            ParagraphLayout pl = editor.getDocumentLayout().paragraphLayout(p);
            for (VisualLine line : pl.getLines()) {
                if (line.getEndsWithHyphen()) count++;
            }
        }
        return count;
    }

    private static CheckBox findCheckBoxByText(View root, String text) {
        List<CheckBox> boxes = new ArrayList<>();
        collectCheckBoxes(root, boxes);
        for (CheckBox cb : boxes) {
            if (text.equals(String.valueOf(cb.getText()))) return cb;
        }
        return null;
    }

    private static void collectCheckBoxes(View view, List<CheckBox> out) {
        if (view instanceof CheckBox) {
            out.add((CheckBox) view);
        } else if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectCheckBoxes(vg.getChildAt(i), out);
            }
        }
    }

    private static File findAppModuleDir() {
        File direct = new File("src/main/AndroidManifest.xml");
        if (direct.isFile()) return new File(".");
        return new File("app");
    }

    private static void verifyPng(File file, int expectedW, int expectedH) throws Exception {
        assertTrue("Missing PNG: " + file.getPath(), file.isFile());
        assertTrue("PNG too small/empty: " + file.getPath(), file.length() > 100);
        byte[] header = new byte[24];
        try (FileInputStream in = new FileInputStream(file)) {
            assertEquals(24, in.read(header));
        }
        // PNG magic: 89 50 4E 47 0D 0A 1A 0A
        assertEquals((byte) 0x89, header[0]);
        assertEquals((byte) 'P', header[1]);
        assertEquals((byte) 'N', header[2]);
        assertEquals((byte) 'G', header[3]);
        ByteBuffer buf = ByteBuffer.wrap(header, 16, 8).order(ByteOrder.BIG_ENDIAN);
        assertEquals("Unexpected width for " + file.getPath(), expectedW, buf.getInt());
        assertEquals("Unexpected height for " + file.getPath(), expectedH, buf.getInt());
    }
}

package com.termux.app.tertap;

import android.content.res.AssetManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import com.tertap.core.document.RunStyle;
import com.tertap.core.typography.FontMode;
import com.tertap.core.typography.TertapTypography;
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

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Set;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class LayerOneAppTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;

    @Before public void setup() {
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().putBoolean("guideSeen", true).commit();
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
        activity.open(new Book("Katman 1"), -1, 0, false);
    }

    @After public void teardown() {
        controller.pause().stop().destroy();
    }

    @Test public void bundledRobotoSerifFontsAreRealVariableTtfsWithExpectedAxes() throws Exception {
        AssetManager assets = activity.getAssets();
        assertTrue(activity.fonts.hasBookFonts());
        verifyVariableFont(assets, TertapTypography.ASSET_ROMAN);
        verifyVariableFont(assets, TertapTypography.ASSET_ITALIC);

        byte[] license = readAll(assets.open(TertapTypography.ASSET_LICENSE));
        String ofl = new String(license, StandardCharsets.UTF_8);
        assertTrue("Expected SIL OFL license", ofl.contains("SIL OPEN FONT LICENSE"));
    }

    @Test public void fontCommandSwitchesBookAndTerminalModesLive() {
        float bodyPx = activity.editorView.getLayoutConfig().getBodyFontSize();
        assertEquals(FontMode.BOOK, activity.fontMode);
        assertEquals(
            TertapTypography.BOOK_TEXT_COLOR_ARGB,
            activity.editorView.getTextMeasurer().paintFor(RunStyle.NORMAL, bodyPx).getColor()
        );
        assertNotNull(activity.editorView.getTextMeasurer().paintFor(RunStyle.NORMAL, bodyPx).getTypeface());
        assertEquals(
            "'GRAD' -50, 'opsz' 15, 'wdth' 100, 'wght' 400",
            activity.fontState().variationSettings()
        );

        // Changing point size updates opsz in fontVariationSettings.
        activity.command("punto 20");
        assertEquals(
            "'GRAD' -50, 'opsz' 20, 'wdth' 100, 'wght' 400",
            activity.fontState().variationSettings()
        );

        activity.command("FONT TERMİNAL");
        assertEquals(FontMode.TERMINAL, activity.fontMode);
        assertEquals("terminal", activity.prefs.getString("fontMode", ""));
        assertEquals(
            TertapTypography.TERMINAL_TEXT_COLOR_ARGB,
            activity.editorView.getTextMeasurer().paintFor(RunStyle.NORMAL, activity.editorView.getLayoutConfig().getBodyFontSize()).getColor()
        );
        assertNull(activity.fontState().variationSettings());

        activity.command("font kitap");
        assertEquals(FontMode.BOOK, activity.fontMode);
        assertEquals("kitap", activity.prefs.getString("fontMode", ""));
        assertEquals(
            TertapTypography.BOOK_TEXT_COLOR_ARGB,
            activity.editorView.getTextMeasurer().paintFor(RunStyle.NORMAL, activity.editorView.getLayoutConfig().getBodyFontSize()).getColor()
        );
    }

    @Test public void editorNormalizesNfdInputToNfc() {
        String nfd = Normalizer.normalize("İstanbul yağmuru", Normalizer.Form.NFD);
        assertFalse(Normalizer.isNormalized(nfd, Normalizer.Form.NFC));
        InputConnection ic = activity.editorView.onCreateInputConnection(new EditorInfo());
        ic.commitText(nfd, 1);
        String stored = activity.book.page().lines.get(0).text;
        assertEquals("İstanbul yağmuru", stored);
        assertTrue(Normalizer.isNormalized(stored, Normalizer.Form.NFC));
    }

    private static void verifyVariableFont(AssetManager assets, String path) throws Exception {
        byte[] data = readAll(assets.open(path));
        assertTrue("Font file too small: " + path, data.length > 100_000);
        ByteBuffer buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN);
        int sfntVersion = buf.getInt(0);
        assertEquals("Not a TrueType sfnt header: " + path, 0x00010000, sfntVersion);
        int numTables = buf.getShort(4) & 0xFFFF;
        int fvarOffset = -1;
        for (int i = 0; i < numTables; i++) {
            int entry = 12 + i * 16;
            String tag = new String(data, entry, 4, StandardCharsets.US_ASCII);
            if ("fvar".equals(tag)) {
                fvarOffset = buf.getInt(entry + 8);
                break;
            }
        }
        assertTrue("Missing fvar table (not a variable font): " + path, fvarOffset > 0);
        int axesOffset = fvarOffset + (buf.getShort(fvarOffset + 4) & 0xFFFF);
        int axisCount = buf.getShort(fvarOffset + 8) & 0xFFFF;
        int axisSize = buf.getShort(fvarOffset + 10) & 0xFFFF;
        Set<String> tags = new HashSet<>();
        for (int i = 0; i < axisCount; i++) {
            tags.add(new String(data, axesOffset + i * axisSize, 4, StandardCharsets.US_ASCII));
        }
        assertTrue(tags.contains("GRAD"));
        assertTrue(tags.contains("opsz"));
        assertTrue(tags.contains("wdth"));
        assertTrue(tags.contains("wght"));
    }

    private static byte[] readAll(InputStream in) throws Exception {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = s.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }
}

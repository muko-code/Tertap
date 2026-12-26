package com.termux.app.tertap;

import android.content.Intent;
import android.net.Uri;
import com.tertap.core.document.TertapDocument;
import com.tertap.core.storage.TertapFile;
import com.tertap.core.storage.TertapSerializer;
import com.tertap.core.storage.TertapSettings;
import com.tertap.core.storage.TertapStorage;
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

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28)
public class LayerTwoAppTest {
    private ActivityController<TertapActivity> controller;
    private WriterActivity activity;

    @Before public void setup() {
        clearFileProviderCache();
        RuntimeEnvironment.getApplication().getSharedPreferences("writer", 0)
            .edit().putBoolean("guideSeen", true).commit();
    }

    @After public void teardown() {
        if (controller != null) {
            controller.pause().stop().destroy();
            controller = null;
        }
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

    private void launch() {
        controller = Robolectric.buildActivity(TertapActivity.class).setup();
        activity = controller.get();
    }

    @Test public void legacyBooksMigrateOnceToTertapWithoutDataLoss() throws Exception {
        File filesDir = RuntimeEnvironment.getApplication().getFilesDir();
        Book legacy = new Book("legacy-id-1", "Eski Roman");
        legacy.author = "Muko";
        legacy.pages.add(new Book.Page("p1", java.util.Collections.singletonList(
            new Book.Paragraph("İstanbul'da sabah.")
        )));
        legacy.position(0, 0, 5);

        File legacyDir = new File(new File(filesDir, "books"), legacy.id);
        assertTrue(legacyDir.mkdirs() || legacyDir.isDirectory());
        File legacyJson = new File(legacyDir, "book.json");
        try (FileOutputStream out = new FileOutputStream(legacyJson)) {
            out.write(BookStore.encode(legacy).toString().getBytes(StandardCharsets.UTF_8));
        }

        BookStore store = new BookStore(filesDir);
        List<String> errors = new ArrayList<>();
        List<Book> loaded = store.load(errors);
        assertTrue(errors.isEmpty());
        assertEquals(1, loaded.size());
        assertEquals("Eski Roman", loaded.get(0).title);
        assertEquals("Muko", loaded.get(0).author);
        assertEquals("İstanbul'da sabah.", loaded.get(0).page().lines.get(0).text);
        assertEquals(5, loaded.get(0).lastCursorOffset);

        // Migrated to documents/{id}.tertap and legacy file marked migrated.
        assertTrue(store.storage().primaryFile("legacy-id-1").isFile());
        assertFalse(legacyJson.exists());
        assertTrue(new File(legacyDir, "book.json.migrated").isFile());
    }

    @Test public void onStopFlushesPendingChangesAndRestartRestoresLastDocument() {
        launch();
        Book book = new Book("Gece Treni");
        activity.open(book, -1, 0, false);
        activity.editorView.onCreateInputConnection(new android.view.inputmethod.EditorInfo())
            .commitText("Bilet cebimdeydi.", 1);
        // Do NOT wait for debounce; simulate backgrounding via onStop().
        controller.pause().stop().destroy();
        controller = null;

        // Relaunch activity and verify lastDocumentId + content restored from .tertap.
        launch();
        assertNotNull(activity.book);
        assertEquals(book.id, activity.book.id);
        assertEquals("Gece Treni", activity.book.title);
        assertEquals("Bilet cebimdeydi.", activity.book.page().lines.get(0).text);
    }

    @Test public void gonderTertapBuildsFileProviderShareIntentWithReadableFilename() {
        launch();
        Book book = new Book("Kitap Adı");
        activity.open(book, -1, 0, false);
        activity.editorView.onCreateInputConnection(new android.view.inputmethod.EditorInfo())
            .commitText("Paylaşılacak metin.", 1);

        activity.command("gönder tertap");
        Intent chooser = Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull("Expected share chooser intent", chooser);
        assertEquals(Intent.ACTION_CHOOSER, chooser.getAction());
        Intent inner = chooser.getParcelableExtra(Intent.EXTRA_INTENT);
        assertNotNull(inner);
        assertEquals(Intent.ACTION_SEND, inner.getAction());
        assertEquals("Kitap_Adi.tertap", inner.getStringExtra(Intent.EXTRA_TITLE));
        assertTrue((inner.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);

        Uri streamUri = inner.getParcelableExtra(Intent.EXTRA_STREAM);
        assertNotNull(streamUri);
        assertTrue("URI should use FileProvider authority",
            streamUri.toString().contains("com.tertap.app.fileprovider"));
        assertTrue("Shared file should use readable filename",
            streamUri.toString().endsWith("Kitap_Adi.tertap"));

        File staged = new File(new File(activity.getCacheDir(), "shared"), "Kitap_Adi.tertap");
        assertTrue(staged.isFile());
    }

    @Test public void actionViewImportsValidTertapAndProtectsAgainstConflicts() throws Exception {
        launch();
        TertapFile external = new TertapFile(
            1,
            "ext-doc-1",
            "Dış Belge",
            1000L,
            2000L,
            "sender-phone",
            new TertapSettings(FontMode.BOOK),
            TertapDocument.fromText("Telegram'dan gelen bölüm.")
        );
        File incoming = new File(activity.getCacheDir(), "gelen.tertap");
        try (FileOutputStream out = new FileOutputStream(incoming)) {
            out.write(TertapSerializer.serialize(external));
        }

        Intent viewIntent = new Intent(Intent.ACTION_VIEW, Uri.fromFile(incoming));
        assertTrue(activity.handleViewIntent(viewIntent));
        assertNotNull(activity.book);
        assertEquals("ext-doc-1", activity.book.id);
        assertEquals("Telegram'dan gelen bölüm.", activity.book.page().lines.get(0).text);

        // Now send a conflicting file with the SAME documentId and DIFFERENT content -> must import as copy!
        TertapFile conflicting = new TertapFile(
            1,
            "ext-doc-1",
            "Çakışan Belge",
            1000L,
            3000L,
            "sender-phone-2",
            new TertapSettings(FontMode.BOOK),
            TertapDocument.fromText("Farklı içerik!")
        );
        File incoming2 = new File(activity.getCacheDir(), "cakisan.tertap");
        try (FileOutputStream out = new FileOutputStream(incoming2)) {
            out.write(TertapSerializer.serialize(conflicting));
        }
        assertTrue(activity.handleViewIntent(new Intent(Intent.ACTION_VIEW, Uri.fromFile(incoming2))));
        assertNotEquals("ext-doc-1", activity.book.id);
        assertEquals("Farklı içerik!", activity.book.page().lines.get(0).text);
        // Original book is still intact in library.
        Book original = activity.library.find("ext-doc-1");
        assertNotNull(original);
        assertEquals("Telegram'dan gelen bölüm.", original.page().lines.get(0).text);

        // Corrupt file must be rejected cleanly without crashing.
        File corrupt = new File(activity.getCacheDir(), "bozuk.tertap");
        try (FileOutputStream out = new FileOutputStream(corrupt)) {
            out.write("{broken".getBytes(StandardCharsets.UTF_8));
        }
        assertFalse(activity.handleViewIntent(new Intent(Intent.ACTION_VIEW, Uri.fromFile(corrupt))));
    }

    @Test public void backupRecoveryRestoresDamagedPrimaryOnAppLaunch() throws Exception {
        File filesDir = RuntimeEnvironment.getApplication().getFilesDir();
        TertapStorage storage = new TertapStorage(filesDir);
        TertapFile v1 = new TertapFile(
            1,
            "recover-doc",
            "Kurtarılacak Kitap",
            1000L,
            1000L,
            "dev-1",
            new TertapSettings(FontMode.BOOK),
            TertapDocument.fromText("Sağlam yedek metni.")
        );
        storage.save(v1);
        storage.save(new TertapFile(
            1,
            "recover-doc",
            "Kurtarılacak Kitap",
            1000L,
            2000L,
            "dev-1",
            new TertapSettings(FontMode.BOOK),
            TertapDocument.fromText("İkinci kayıt.")
        ));
        // Corrupt primary .tertap file.
        try (FileOutputStream out = new FileOutputStream(storage.primaryFile("recover-doc"))) {
            out.write("TRUNCATED".getBytes(StandardCharsets.UTF_8));
        }
        storage.getSessionStore().setLastDocumentId("recover-doc");

        launch();
        assertNotNull(activity.book);
        assertEquals("Kurtarılacak Kitap", activity.book.title);
        assertEquals("Sağlam yedek metni.", activity.book.page().lines.get(0).text);
    }
}

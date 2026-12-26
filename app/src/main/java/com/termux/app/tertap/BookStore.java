package com.termux.app.tertap;

import com.tertap.core.document.StyledParagraph;
import com.tertap.core.document.TertapDocument;
import com.tertap.core.storage.DocumentSession;
import com.tertap.core.storage.LoadResult;
import com.tertap.core.storage.TertapFile;
import com.tertap.core.storage.TertapSessionStore;
import com.tertap.core.storage.TertapStorage;
import com.tertap.core.typography.FontMode;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.nio.charset.StandardCharsets;
import static com.termux.app.tertap.Book.*;

final class BookStore {
    private final File legacyRoot;
    private final TertapStorage storage;
    private final Map<String, TertapFile> preservedFiles = new ConcurrentHashMap<>();

    BookStore(File files) {
        legacyRoot = new File(files, "books");
        storage = new TertapStorage(files);
    }

    TertapStorage storage() { return storage; }
    TertapSessionStore sessions() { return storage.getSessionStore(); }

    static JSONObject encode(Book b) throws JSONException {
        JSONArray pages = new JSONArray();
        for (Page page : b.pages) {
            JSONArray lines = new JSONArray();
            for (Paragraph p : page.lines) {
                lines.put(new JSONObject().put("text", p.text).put("type", p.type.name())
                    .put("align", p.align.name()).put("indent", p.indent));
            }
            pages.put(new JSONObject().put("id", page.id).put("paragraphs", lines));
        }
        return new JSONObject().put("id", b.id).put("title", b.title).put("author", b.author).put("status", b.status.name())
            .put("lastPageIndex", b.lastPageIndex).put("lastCursorParagraphIndex", b.lastCursorParagraphIndex)
            .put("lastCursorOffset", b.lastCursorOffset).put("createdAt", b.createdAt)
            .put("updatedAt", b.updatedAt).put("pages", pages);
    }

    static Book decode(JSONObject json) throws JSONException {
        Book b = new Book(json.getString("id"), json.getString("title"));
        b.author = json.optString("author", "");
        b.status = Status.valueOf(json.getString("status"));
        b.createdAt = json.getLong("createdAt");
        b.updatedAt = json.getLong("updatedAt");
        JSONArray pages = json.getJSONArray("pages");
        for (int i = 0; i < pages.length(); i++) {
            JSONObject page = pages.getJSONObject(i);
            JSONArray lines = page.getJSONArray("paragraphs");
            List<Paragraph> result = new ArrayList<>();
            for (int j = 0; j < lines.length(); j++) {
                JSONObject p = lines.getJSONObject(j);
                Paragraph line = new Paragraph(p.getString("text"), Align.valueOf(p.getString("align")),
                    p.getBoolean("indent"));
                if (line.type != Type.valueOf(p.getString("type"))) throw new JSONException("Invalid paragraph type");
                result.add(line);
            }
            b.pages.add(new Page(page.getString("id"), result));
        }
        if (b.pages.isEmpty()) b.pages.add(new Page());
        b.position(json.getInt("lastPageIndex"), json.getInt("lastCursorParagraphIndex"), json.getInt("lastCursorOffset"));
        return b;
    }

    /**
     * One-time safe migration from legacy `books/{id}/book.json` files to
     * Layer 2 `documents/{documentId}.tertap` + separate session state.
     * Legacy files are renamed to `book.json.migrated` only after atomic `.tertap` save succeeds.
     */
    int migrateLegacyBooksIfNeeded() {
        File[] dirs = legacyRoot.listFiles();
        if (dirs == null) return 0;
        int migrated = 0;
        for (File dir : dirs) {
            File file = new File(dir, "book.json");
            if (!file.isFile()) continue;
            try (Reader in = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
                StringBuilder source = new StringBuilder();
                char[] buffer = new char[8192];
                int n;
                while ((n = in.read(buffer)) != -1) source.append(buffer, 0, n);
                Book legacy = decode(new JSONObject(source.toString()));
                if (!legacy.id.equals(dir.getName())) continue;
                if (!storage.exists(legacy.id)) {
                    write(legacy, FontMode.DEFAULT, 0f);
                }
                file.renameTo(new File(dir, "book.json.migrated"));
                migrated++;
            } catch (Exception ex) {
                android.util.Log.w("Tertap", "Legacy book migration skipped: " + dir.getName(), ex);
            }
        }
        return migrated;
    }

    List<Book> load(List<String> errors) {
        return load(errors, null);
    }

    List<Book> load(List<String> errors, List<String> recoveredFromBackup) {
        migrateLegacyBooksIfNeeded();
        List<Book> books = new ArrayList<>();
        for (LoadResult result : storage.loadAll()) {
            if (result instanceof LoadResult.Loaded) {
                TertapFile file = ((LoadResult.Loaded) result).getFile();
                preservedFiles.put(file.getDocumentId(), file);
                books.add(TertapAndroidBridge.tertapFileToBook(file, sessions().sessionFor(file.getDocumentId())));
            } else if (result instanceof LoadResult.LoadedFromBackup) {
                TertapFile file = ((LoadResult.LoadedFromBackup) result).getFile();
                preservedFiles.put(file.getDocumentId(), file);
                if (recoveredFromBackup != null) recoveredFromBackup.add(file.getTitle());
                books.add(TertapAndroidBridge.tertapFileToBook(file, sessions().sessionFor(file.getDocumentId())));
            } else if (result instanceof LoadResult.Failed) {
                errors.add(((LoadResult.Failed) result).getDocumentId());
            }
        }
        return books;
    }

    /**
     * Builds a live Layer 1 [TertapDocument] for [book]'s [pageIndex], preserving any
     * intra-word styled runs (`ITALIC`/`BOLD`/`BOLD_ITALIC`) loaded from `.tertap`.
     */
    TertapDocument documentForPage(Book book, int pageIndex) {
        int startGlobal = 0;
        for (int i = 0; i < pageIndex; i++) startGlobal += book.pages.get(i).lines.size();
        Page page = book.pages.get(pageIndex);
        TertapFile preserved = preservedFiles.get(book.id);
        List<StyledParagraph> list = new ArrayList<>(page.lines.size());
        for (int j = 0; j < page.lines.size(); j++) {
            Paragraph p = page.lines.get(j);
            int gIdx = startGlobal + j;
            StyledParagraph sp = null;
            if (preserved != null && gIdx < preserved.getDocument().getParagraphCount()) {
                StyledParagraph candidate = preserved.getDocument().paragraph(gIdx);
                if (candidate.getText().equals(p.text)) sp = candidate;
            }
            list.add(sp != null ? sp : StyledParagraph.plain(p.text));
        }
        return new TertapDocument(list);
    }

    Book trackImported(TertapFile file) {
        preservedFiles.put(file.getDocumentId(), file);
        return TertapAndroidBridge.tertapFileToBook(file, sessions().sessionFor(file.getDocumentId()));
    }

    TertapFile toTertapFile(Book b, FontMode fontMode) {
        return TertapAndroidBridge.bookToTertapFile(
            b,
            fontMode,
            sessions().deviceId(),
            preservedFiles.get(b.id)
        );
    }

    void write(Book b) throws Exception {
        TertapFile existing = preservedFiles.get(b.id);
        FontMode mode = existing != null ? existing.getSettings().getFontMode() : FontMode.DEFAULT;
        write(b, mode, 0f);
    }

    TertapFile write(Book b, FontMode fontMode, float scrollYPt) throws Exception {
        TertapFile file = toTertapFile(b, fontMode);
        TertapFile saved = storage.save(file);
        preservedFiles.put(saved.getDocumentId(), saved);
        writeSession(b, scrollYPt);
        return saved;
    }

    void writeSession(Book b, float scrollYPt) {
        if (b == null) return;
        float safePt = Float.isFinite(scrollYPt) && scrollYPt >= 0f ? scrollYPt : 0f;
        sessions().saveSession(
            b.id,
            new DocumentSession(b.lastPageIndex, b.lastCursorParagraphIndex, b.lastCursorOffset, Math.round(safePt), safePt)
        );
    }

    boolean delete(Book book) {
        preservedFiles.remove(book.id);
        boolean ok = storage.delete(book.id);
        File dir = new File(legacyRoot, book.id);
        if (dir.isDirectory()) {
            new File(dir, "book.json").delete();
            new File(dir, "book.json.migrated").delete();
            new File(dir, "book.tmp").delete();
            dir.delete();
        }
        return ok;
    }
}

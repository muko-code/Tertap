package com.termux.app.tertap;

import org.json.*;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import static com.termux.app.tertap.Book.*;

final class BookStore {
    private final File root;
    BookStore(File files) { root = new File(files, "books"); }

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

    List<Book> load(List<String> errors) {
        List<Book> books = new ArrayList<>();
        File[] dirs = root.listFiles();
        if (dirs == null) return books;
        for (File dir : dirs) {
            File file = new File(dir, "book.json");
            if (!file.isFile()) continue;
            try (Reader in = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
                StringBuilder source = new StringBuilder();
                char[] buffer = new char[8192];
                int n;
                while ((n = in.read(buffer)) != -1) source.append(buffer, 0, n);
                Book book = decode(new JSONObject(source.toString()));
                if (!book.id.equals(dir.getName())) throw new IOException("id");
                books.add(book);
            } catch (Exception ex) {
                errors.add(dir.getName());
            }
        }
        return books;
    }

    void write(Book b) throws Exception {
        File dir = new File(root, b.id);
        if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("books");
        File temp = new File(dir, "book.tmp");
        try (FileOutputStream out = new FileOutputStream(temp)) {
            out.write(encode(b).toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        // Same-directory rename replaces the previous version atomically on Android.
        if (!temp.renameTo(new File(dir, "book.json"))) throw new IOException("book.json rename");
    }

    boolean delete(Book book) {
        File dir = new File(root, book.id);
        File file = new File(dir, "book.json");
        if (file.exists() && !file.delete()) return false;
        new File(dir, "book.tmp").delete();
        dir.delete();
        return true;
    }
}

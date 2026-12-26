package com.termux.app.tertap;

import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static com.termux.app.tertap.Book.*;

/** Handles sharing, exporting and importing books without requiring storage permissions. */
final class BookTransfer {
    private BookTransfer() {}

    static String toTertapJson(Book book) throws Exception {
        return BookStore.encode(book).toString(2);
    }

    static String toPlainText(Book book) {
        StringBuilder out = new StringBuilder();
        out.append(book.title);
        if (!book.author.isEmpty()) out.append("\n").append(book.author);
        out.append("\n\n");
        for (int i = 0; i < book.pages.size(); i++) {
            if (i > 0) out.append("\n\n");
            List<Paragraph> lines = book.pages.get(i).lines;
            for (int j = 0; j < lines.size(); j++) {
                if (j > 0) out.append('\n');
                out.append(lines.get(j).text);
            }
        }
        return out.toString();
    }

    static Book fromContent(String raw, String fallbackTitle) {
        String trimmed = raw == null ? "" : raw.trim();
        if (trimmed.startsWith("{")) {
            try {
                Book decoded = BookStore.decode(new JSONObject(trimmed));
                Book imported = new Book(UUID.randomUUID().toString(), decoded.title);
                imported.author = decoded.author;
                imported.status = decoded.status;
                for (Page page : decoded.pages) {
                    imported.pages.add(new Page(UUID.randomUUID().toString(), page.lines));
                }
                if (imported.pages.isEmpty()) imported.pages.add(new Page());
                imported.position(decoded.lastPageIndex, decoded.lastCursorParagraphIndex, decoded.lastCursorOffset);
                return imported;
            } catch (Exception ignored) {
                // Fall back to plain-text import below.
            }
        }
        String title = fallbackTitle == null || fallbackTitle.trim().isEmpty()
            ? "İçe Aktarılan Kitap" : fallbackTitle.trim();
        Book book = new Book(title);
        book.pages.clear();
        String normalized = (raw == null ? "" : raw)
            .replace("\r\n", "\n")
            .replace('\r', '\n');
        String[] split = normalized.split("\n", -1);
        List<Paragraph> paragraphs = new ArrayList<>();
        for (String line : split) {
            paragraphs.add(new Paragraph(line));
        }
        if (paragraphs.isEmpty()) paragraphs.add(new Paragraph(""));
        book.pages.add(new Page(UUID.randomUUID().toString(), paragraphs));
        return book;
    }

    static String safeFileName(String title, String ext) {
        String base = CommandRegistry.normalize(title == null ? "" : title)
            .replaceAll("[^a-z0-9]+", "-")
            .replaceAll("^-+|-+$", "");
        if (base.isEmpty()) base = "tertap-kitap";
        return base + ext;
    }

    static void shareTertap(WriterActivity owner, Book book) {
        try {
            shareText(owner, book.title + " (.tertap)", toTertapJson(book));
        } catch (Exception e) {
            owner.note("Paylaşım hazırlanamadı");
        }
    }

    static void shareTxt(WriterActivity owner, Book book) {
        shareText(owner, book.title, toPlainText(book));
    }

    private static void shareText(WriterActivity owner, String subject, String body) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, subject);
        send.putExtra(Intent.EXTRA_TEXT, body);
        owner.startActivity(Intent.createChooser(send, subject));
    }

    static boolean exportToUri(WriterActivity owner, Book book, Uri uri, boolean asTxt) {
        try (OutputStream out = owner.getContentResolver().openOutputStream(uri)) {
            if (out == null) return false;
            String content = asTxt ? toPlainText(book) : toTertapJson(book);
            out.write(content.getBytes(StandardCharsets.UTF_8));
            out.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static Book importFromUri(WriterActivity owner, Uri uri) {
        try (InputStream in = owner.getContentResolver().openInputStream(uri)) {
            if (in == null) return null;
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) != -1) buffer.write(chunk, 0, n);
            String text = new String(buffer.toByteArray(), StandardCharsets.UTF_8);
            String name = displayName(owner, uri);
            if (name != null) {
                int dot = name.lastIndexOf('.');
                if (dot > 0) name = name.substring(0, dot);
            }
            return fromContent(text, name);
        } catch (Exception e) {
            return null;
        }
    }

    private static String displayName(WriterActivity owner, Uri uri) {
        try (Cursor c = owner.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {}
        return null;
    }
}

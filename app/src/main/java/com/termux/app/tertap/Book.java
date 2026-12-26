package com.termux.app.tertap;

import java.util.*;
import java.util.regex.Pattern;

final class Book {
    enum Status { ACTIVE, COMPLETED }
    enum Type { BODY, H1, H2, DIVIDER }
    enum Align { J, L, C, R }

    final String id;
    String title;
    String author = "";
    Status status = Status.ACTIVE;
    int lastPageIndex, lastCursorParagraphIndex, lastCursorOffset;
    long createdAt = System.currentTimeMillis(), updatedAt = createdAt;
    final List<Page> pages = new ArrayList<>();

    Book(String title) {
        this(UUID.randomUUID().toString(), title);
        pages.add(new Page());
    }

    Book(String id, String title) {
        this.id = id;
        this.title = title;
    }

    Page page() { return pages.get(lastPageIndex); }

    void position(int page, int row, int offset) {
        lastPageIndex = Math.max(0, Math.min(page, pages.size() - 1));
        lastCursorParagraphIndex = Math.max(0, Math.min(row, page().lines.size() - 1));
        lastCursorOffset = Math.max(0, Math.min(offset, page().lines.get(lastCursorParagraphIndex).text.length()));
    }

    Book snapshot() {
        Book copy = new Book(id, title);
        copy.status = status;
        copy.author = author;
        copy.createdAt = createdAt;
        copy.updatedAt = updatedAt;
        for (Page p : pages) copy.pages.add(new Page(p.id, p.lines));
        copy.position(lastPageIndex, lastCursorParagraphIndex, lastCursorOffset);
        return copy;
    }

    static final class Page {
        final String id;
        final List<Paragraph> lines;
        Page() { this(UUID.randomUUID().toString(), Collections.singletonList(new Paragraph(""))); }
        Page(String id, List<Paragraph> lines) {
            this.id = id;
            this.lines = new ArrayList<>(lines);
            if (this.lines.isEmpty()) this.lines.add(new Paragraph(""));
        }
    }

    // Immutable so that undo and queued writes can share unchanged paragraphs.
    static final class Paragraph {
        private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)*");
        final String text;
        final Type type;
        final Align align;
        final boolean indent;
        final int words;

        Paragraph(String text) { this(text, Align.J, false); }

        Paragraph(String text, Align align, boolean indent) {
            this.text = com.tertap.core.text.TurkishTextRules.nfc(text);
            type = this.text.startsWith("## ") ? Type.H2 : this.text.startsWith("# ") ? Type.H1 :
                this.text.equals("---") ? Type.DIVIDER : Type.BODY;
            this.align = align;
            this.indent = indent;
            int count = 0;
            java.util.regex.Matcher matcher = WORD.matcher(this.text);
            while (matcher.find()) count++;
            words = count;
        }
    }
}

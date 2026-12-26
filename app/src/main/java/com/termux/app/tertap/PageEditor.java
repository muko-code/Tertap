package com.termux.app.tertap;

import android.graphics.Rect;
import android.os.SystemClock;
import android.text.Layout;
import android.view.View;
import android.widget.LinearLayout;
import androidx.core.view.OneShotPreDrawListener;
import com.tertap.core.typography.FontState;
import java.util.*;
import static com.termux.app.tertap.Book.*;

final class PageEditor implements TertapParagraphEditText.Host {
    final PageScroll scroll;
    private final LinearLayout rows;
    private final WriterActivity owner;
    private final Map<String, History> histories = new LinkedHashMap<String, History>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, History> entry) {
            return size() > 8;
        }
    };
    private Book book;
    private History history;
    private boolean binding, keyEdit;
    private int words;

    PageEditor(WriterActivity owner) {
        this.owner = owner;
        scroll = new PageScroll(owner, factor -> owner.zoom(owner.size * factor, owner.hyphens));
        rows = new LinearLayout(owner);
        rows.setOrientation(LinearLayout.VERTICAL);
        int pad = owner.dp(12);
        rows.setPadding(pad, pad, pad, pad);
        scroll.addView(rows, -1, -2);
        rows.setOnClickListener(v -> {
            if (book == null || book.status == Status.COMPLETED) return;
            int row = lines().size() - 1;
            activate(row, lines().get(row).text.length());
            owner.dirty();
            owner.keyboard(current());
        });
        scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (b != ob) reveal();
        });
    }

    private TertapParagraphEditText active;
    TertapParagraphEditText current() { return active; }
    private List<Paragraph> lines() { return book.page().lines; }
    int words() { return words; }

    private HyphenatedParagraphView passive(Paragraph p) {
        return new HyphenatedParagraphView(owner, p, owner.size, owner.hyphens,
            owner.fontState(), owner.fonts, book.status == Status.ACTIVE ? this::tap : null);
    }

    private void tap(HyphenatedParagraphView view, int offset) {
        int row = rows.indexOfChild(view);
        if (row < 0 || book == null || book.status != Status.ACTIVE) return;
        int screenY = view.getTop() + view.lineTop(offset) - scroll.getScrollY();
        activate(row, offset);
        TertapParagraphEditText edit = active;
        // Both layouts share metrics, but a hyphen can change the number of lines
        // preceding the tap. Anchor the same raw offset in the new layout.
        OneShotPreDrawListener.add(edit, () -> {
            if (edit != active || edit.getLayout() == null) return;
            int top = edit.getTop() + editLineTop(edit, offset);
            int bottom = Math.max(0, scroll.getHeight() - edit.getLineHeight() - owner.dp(5));
            scroll.scrollTo(0, top - Math.max(0, Math.min(screenY, bottom)));
        });
        owner.keyboard(active);
        owner.dirty();
    }

    TertapParagraphEditText activate() {
        if (book == null || book.status != Status.ACTIVE) return null;
        if (active == null) activate(book.lastCursorParagraphIndex, book.lastCursorOffset);
        return active;
    }

    private void activate(int row, int offset) {
        binding = true;
        book.position(book.lastPageIndex, row, offset);
        if (rows.getChildAt(row) != active) {
            int previous = rows.indexOfChild(active);
            TertapParagraphEditText next = new TertapParagraphEditText(
                owner, lines().get(row), owner.size, owner.fontState(), owner.fonts, this);
            rows.addView(next, row, new LinearLayout.LayoutParams(-1, -2));
            active = next;
            focus(row, book.lastCursorOffset);
            rows.removeViewAt(row + 1);
            if (previous >= 0) makePassive(previous);
        } else focus(row, book.lastCursorOffset);
        binding = false;
    }

    private int editLineTop(TertapParagraphEditText edit, int offset) {
        Layout layout = edit.getLayout();
        int line = layout.getLineForOffset(Math.min(offset, edit.length()));
        return edit.getTotalPaddingTop() + layout.getLineTop(line);
    }

    private void makePassive(int row) {
        rows.removeViewAt(row);
        rows.addView(passive(lines().get(row)), row, new LinearLayout.LayoutParams(-1, -2));
    }

    void deactivate() {
        if (active == null || binding) return;
        int row = rows.indexOfChild(active);
        binding = true;
        int offset = book.lastCursorOffset;
        boolean laidOut = active.getLayout() != null && active.isLaidOut();
        int screenY = laidOut ? active.getTop() + editLineTop(active, offset) - scroll.getScrollY() : 0;
        active = null;
        if (row >= 0) {
            makePassive(row);
            HyphenatedParagraphView view = (HyphenatedParagraphView) rows.getChildAt(row);
            if (laidOut) OneShotPreDrawListener.add(view, () -> {
                if (active == null && view.getParent() == rows)
                    scroll.scrollTo(0, view.getTop() + view.lineTop(offset) - screenY);
            });
        }
        binding = false;
    }

    void bind(Book target) {
        binding = true;
        if (target != book) histories.clear();
        book = target;
        active = null;
        rows.removeAllViews();
        words = 0;
        if (book != null) {
            history = histories.get(book.page().id);
            if (history == null) histories.put(book.page().id, history = new History());
            for (Page page : book.pages) for (Paragraph p : page.lines) words += p.words;
            for (Paragraph p : lines()) rows.addView(passive(p), -1, -2);
            scroll.scrollTo(0, 0);
            View targetRow = rows.getChildAt(book.lastCursorParagraphIndex);
            if (book.lastCursorParagraphIndex > 0) targetRow.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
                @Override public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                    v.removeOnLayoutChangeListener(this);
                    scroll.scrollTo(0, t);
                }
            });
        }
        binding = false;
    }

    // Transfer focus before detaching the old input connection. Unchanged
    // paragraphs keep their layouts, selection handles and scroll position.
    private void replaceRows(int start, int removed, int inserted, int offset) {
        binding = true;
        for (int i = 0; i < inserted; i++) {
            Paragraph p = lines().get(start + i);
            words += p.words;
            View child;
            if (i == inserted - 1) {
                active = new TertapParagraphEditText(owner, p, owner.size, owner.fontState(), owner.fonts, this);
                child = active;
            } else child = passive(p);
            rows.addView(child, start + i, new LinearLayout.LayoutParams(-1, -2));
        }
        focus(start + inserted - 1, offset);
        if (removed > 0) rows.removeViews(start + inserted, removed);
        binding = false;
    }

    private void focus(int row, int offset) {
        book.position(book.lastPageIndex, row, offset);
        TertapParagraphEditText edit = current();
        edit.requestFocus();
        edit.setSelection(book.lastCursorOffset);
        reveal();
    }

    private final Runnable revealCursor = this::showCursor;
    private void reveal() {
        scroll.removeCallbacks(revealCursor);
        scroll.post(revealCursor);
    }

    private void showCursor() {
        TertapParagraphEditText edit = current();
        if (edit == null || !edit.hasFocus() || edit.getLayout() == null) return;
        Layout layout = edit.getLayout();
        int line = layout.getLineForOffset(Math.max(0, edit.getSelectionStart()));
        int top = edit.getTotalPaddingTop();
        edit.requestRectangleOnScreen(new Rect(0, top + layout.getLineTop(line),
            edit.getWidth(), top + layout.getLineBottom(line) + owner.dp(5)), true);
    }

    @Override public void cursor(TertapParagraphEditText edit) {
        int row = rows.indexOfChild(edit);
        if (binding || book == null || edit != active || row < 0) return;
        int offset = Math.max(0, edit.getSelectionStart());
        if (book.lastCursorParagraphIndex != row || book.lastCursorOffset != offset) {
            book.position(book.lastPageIndex, row, offset);
            owner.dirty();
        }
        reveal();
    }

    private void record(boolean typing) { history.record(book, typing, SystemClock.uptimeMillis()); }

    @Override public void changed(TertapParagraphEditText edit, String value, int before, int after) {
        int row = rows.indexOfChild(edit);
        if (binding || book == null || edit != active || row < 0) return;
        if (book.status == Status.COMPLETED) return;
        Paragraph old = lines().get(row);
        book.position(book.lastPageIndex, row, before);
        boolean split = value.indexOf('\n') >= 0;
        record(!split && !keyEdit);
        if (split) {
            String[] parts = value.split("\n", -1);
            lines().set(row, new Paragraph(parts[0], old.align, old.indent));
            int pos = row;
            for (int i = 1; i < parts.length; i++) lines().add(++pos, new Paragraph(parts[i]));
            words -= old.words;
            replaceRows(row, 1, parts.length, after - value.lastIndexOf('\n') - 1);
        } else {
            Paragraph p = new Paragraph(value, old.align, old.indent);
            lines().set(row, p);
            words += p.words - old.words;
            book.position(book.lastPageIndex, row, after);
            if (p.type != old.type || p.type != Type.BODY) edit.style(p, owner.size, owner.fontState(), owner.fonts);
        }
        owner.dirty();
        reveal();
    }

    @Override public boolean join(TertapParagraphEditText field) {
        int row = rows.indexOfChild(field);
        if (binding || field != active || row <= 0 || book == null || book.status == Status.COMPLETED) return false;
        record(false);
        Paragraph first = lines().get(row - 1);
        Paragraph second = lines().remove(row);
        lines().set(row - 1, new Paragraph(first.text + second.text, first.align, first.indent));
        words -= first.words + second.words;
        replaceRows(row - 1, 2, 1, first.text.length());
        owner.dirty();
        return true;
    }

    void restyle() {
        if (book == null) return;
        FontState fontState = owner.fontState();
        for (int i = 0; i < lines().size(); i++) {
            View child = rows.getChildAt(i);
            if (child == active) active.style(lines().get(i), owner.size, fontState, owner.fonts);
            else ((HyphenatedParagraphView) child).style(lines().get(i), owner.size, owner.hyphens, fontState, owner.fonts);
        }
        reveal();
    }

    void format(Align align) {
        int row = book.lastCursorParagraphIndex;
        Paragraph p = lines().get(row);
        record(false);
        Paragraph next = align == null ? new Paragraph(p.text, p.align, !p.indent) :
            new Paragraph(p.text, align, p.indent);
        lines().set(row, next);
        current().style(next, owner.size, owner.fontState(), owner.fonts);
        owner.dirty();
        reveal();
    }

    void divider() {
        record(false);
        int row = book.lastCursorParagraphIndex;
        boolean empty = lines().get(row).text.trim().isEmpty();
        int start = empty ? row : row + 1;
        if (empty) lines().remove(row);
        else deactivate();
        lines().add(start, new Paragraph("---", Align.C, false));
        lines().add(start + 1, new Paragraph(""));
        replaceRows(start, empty ? 1 : 0, 2, 0);
        owner.dirty();
    }

    void subheading() {
        TertapParagraphEditText edit = current();
        String old = edit.getText().toString();
        String next = TertapKeyAction.toggleHeading(old);
        int offset = edit.getSelectionStart() + next.length() - old.length();
        int prefix = old.startsWith("## ") ? 3 : old.startsWith("# ") ? 2 : 0;
        replace(0, prefix, next.substring(0, next.length() - old.length() + prefix), Math.max(0, offset));
    }

    void insert(String value) {
        TertapParagraphEditText e = current();
        int a = Math.max(0, Math.min(e.getSelectionStart(), e.getSelectionEnd()));
        int b = Math.max(a, Math.max(e.getSelectionStart(), e.getSelectionEnd()));
        if (value.equals("\"") && a != b) value = value + e.getText().subSequence(a,b) + value;
        replace(a, b, value, a + value.length());
    }

    private void replace(int start, int end, String value, int cursor) {
        TertapParagraphEditText edit = current();
        keyEdit = true;
        try {
            edit.getText().replace(start, end, value);
            edit.setSelection(Math.min(cursor, edit.length()));
        } finally {
            keyEdit = false;
        }
    }

    void undo(boolean redo) {
        if (history.move(book, redo)) {
            boolean editing = active != null;
            bind(book);
            if (editing) activate();
            owner.dirty();
        }
    }
}

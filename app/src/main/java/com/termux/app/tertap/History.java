package com.termux.app.tertap;

import java.util.*;
import static com.termux.app.tertap.Book.*;

final class History {
    private static final class State {
        final List<Paragraph> lines;
        final int row, offset;
        State(Book book) {
            lines = new ArrayList<>(book.page().lines);
            row = book.lastCursorParagraphIndex;
            offset = book.lastCursorOffset;
        }
    }

    private final Deque<State> past = new ArrayDeque<>(), future = new ArrayDeque<>();
    private long last;
    private int row = -1;

    void record(Book book, boolean typing, long now) {
        if (!typing || row != book.lastCursorParagraphIndex || now - last > 650) {
            past.push(new State(book));
            if (past.size() > 50) past.removeLast();
        }
        future.clear();
        row = typing ? book.lastCursorParagraphIndex : -1;
        last = now;
    }

    boolean move(Book book, boolean redo) {
        Deque<State> from = redo ? future : past;
        if (from.isEmpty()) return false;
        (redo ? past : future).push(new State(book));
        State state = from.pop();
        book.page().lines.clear();
        book.page().lines.addAll(state.lines);
        book.position(book.lastPageIndex, state.row, state.offset);
        row = -1;
        return true;
    }
}

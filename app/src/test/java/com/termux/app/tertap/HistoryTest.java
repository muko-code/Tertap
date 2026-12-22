package com.termux.app.tertap;

import org.junit.Test;
import static org.junit.Assert.*;

public class HistoryTest {
    @Test public void groupingAndLimit() {
        Book book = new Book("Deneme");
        History history = new History();
        history.record(book, true, 100);
        book.page().lines.set(0, new Book.Paragraph("a"));
        history.record(book, true, 300);
        book.page().lines.set(0, new Book.Paragraph("ab"));
        assertTrue(history.move(book, false));
        assertEquals("", book.page().lines.get(0).text);
        assertFalse(history.move(book, false));
        assertTrue(history.move(book, true));
        assertEquals("ab", book.page().lines.get(0).text);
        for (int n = 0; n < 60; n++) history.record(book, false, n);
        for (int n = 0; n < 50; n++) assertTrue(history.move(book, false));
        assertFalse(history.move(book, false));
    }
}

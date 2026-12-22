package com.termux.app.tertap;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;
import static com.termux.app.tertap.TertapKeyAction.*;
import static com.termux.app.tertap.Book.Align.*;

public class LayerThreeTest {
    @Test public void alignmentCycle() {
        assertEquals(L, next(J));
        assertEquals(C, next(L));
        assertEquals(R, next(C));
        assertEquals(J, next(R));
    }

    @Test public void registry() {
        assertArrayEquals(new TertapKeyAction[]{PREVIOUS,NEXT,PAGE,CHAPTER,SUBHEADING,UNDO,REDO,
            INDENT,DASH,QUOTE,APOSTROPHE,ELLIPSIS,ALIGN,DIVIDER}, slots("unknown"));
        for (TertapKeyAction item : CHOICES) assertSame(item, slots(item.name())[13]);
        assertFalse(COMMAND.edits);
        assertFalse(JUMP.edits);
    }

    @Test public void headingToggle() {
        assertEquals("## Gece", toggleHeading("Gece"));
        assertEquals("Gece", toggleHeading("## Gece"));
        assertEquals("## Gece", toggleHeading("# Gece"));
        assertEquals("", toggleHeading(toggleHeading("")));
    }

    @Test public void legacyJson() throws Exception {
        JSONObject json = BookStore.encode(new Book("Deniz"));
        json.remove("author");
        Book old = BookStore.decode(new JSONObject(json.toString()));
        assertEquals("", old.author);
        assertEquals("Deniz", old.title);
        old.author = "Aslı";
        assertEquals("Aslı", BookStore.decode(BookStore.encode(old.snapshot())).author);
    }
}

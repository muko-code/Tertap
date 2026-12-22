package com.termux.app.tertap;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import static com.termux.app.tertap.Book.Align;

enum TertapKeyAction {
    PREVIOUS("‹ ÖNC", false, w -> w.go(w.book.lastPageIndex - 1)),
    NEXT("SONR ›", false, w -> w.go(w.book.lastPageIndex + 1)),
    PAGE("+SYF", true, w -> w.addPage(null)),
    CHAPTER("# BLM", true, w -> w.addPage("")),
    SUBHEADING("##", true, w -> w.editor.subheading()),
    UNDO("GERİ", true, w -> w.editor.undo(false)),
    REDO("İLERİ", true, w -> w.editor.undo(true)),
    INDENT("TAB", true, w -> w.editor.format(null)),
    DASH("—", true, w -> w.editor.insert("— ")),
    QUOTE("\"", true, w -> w.editor.insert("\"")),
    APOSTROPHE("'", true, w -> w.editor.insert("'")),
    ELLIPSIS("…", true, w -> w.editor.insert("…")),
    ALIGN("", true, w -> w.editor.format(next(w.book.page().lines.get(w.book.lastCursorParagraphIndex).align))),
    DIVIDER("---", true, w -> w.editor.divider()),
    JUMP("GİT", false, w -> w.jump()),
    COMMAND(">_", false, w -> w.bar.commands());

    interface Action { void run(WriterActivity owner); }
    final String label;
    final boolean edits;
    final Action action;

    TertapKeyAction(String label, boolean edits, Action action) {
        this.label = label;
        this.edits = edits;
        this.action = action;
    }

    static final List<TertapKeyAction> CHOICES =
        Collections.unmodifiableList(Arrays.asList(DIVIDER, JUMP, COMMAND));

    static TertapKeyAction[] slots(String choice) {
        TertapKeyAction last = DIVIDER;
        for (TertapKeyAction item : CHOICES) if (item.name().equals(choice)) last = item;
        return new TertapKeyAction[]{PREVIOUS, NEXT, PAGE, CHAPTER, SUBHEADING, UNDO, REDO,
            INDENT, DASH, QUOTE, APOSTROPHE, ELLIPSIS, ALIGN, last};
    }

    static Align next(Align align) {
        switch (align) {
            case J: return Align.L;
            case L: return Align.C;
            case C: return Align.R;
            default: return Align.J;
        }
    }

    static String toggleHeading(String text) {
        if (text.startsWith("## ")) return text.substring(3);
        return "## " + (text.startsWith("# ") ? text.substring(2) : text);
    }
}

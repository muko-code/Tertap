package com.termux.app.tertap;

import android.app.AlertDialog;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import com.termux.R;
import static com.termux.app.tertap.Book.*;

final class Library {
    private final WriterActivity owner;
    final LinearLayout desk;
    private final ListView recent, drawer;
    private final List<Book> books;
    private final BookStore store;

    Library(WriterActivity owner, BookStore store) {
        this.owner = owner;
        this.store = store;
        List<String> errors = new ArrayList<>();
        books = store.load(errors);
        if (!errors.isEmpty()) owner.note(errors.size() + " kitap okunamadı. Dosyalar korundu.");
        drawer = owner.findViewById(R.id.terminal_sessions_list);
        desk = new LinearLayout(owner);
        desk.setOrientation(LinearLayout.VERTICAL);
        int pad = owner.dp(16);
        desk.setPadding(pad, pad, pad, 0);
        desk.addView(label("~/tertap · Kitaplık", 18));
        TextView create = label("+ YENİ KİTAP", 16);
        create.setTextColor(0xff80deea);
        create.setOnClickListener(v -> name(null));
        desk.addView(create, -1, -2);
        recent = new ListView(owner);
        desk.addView(recent, -1, -1);
        owner.findViewById(R.id.new_session_button).setOnClickListener(v -> name(null));
        refresh();
    }

    Book find(String id) {
        for (Book book : books) if (book.id.equals(id)) return book;
        return null;
    }

    Book latestCompleted() {
        for (Book b : books) if (b.status == Status.COMPLETED) return b;
        return null;
    }

    TextView label(String text, int size) {
        TextView view = new TextView(owner);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextSize(size);
        view.setTextColor(Color.WHITE);
        view.setText(text);
        int d = owner.dp(12);
        view.setPadding(d, d, d, d);
        view.setMinHeight(owner.dp(46));
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private static final class Entry {
        final Book book;
        final String label;
        final int page, row;
        Entry(Book book, String label, int page, int row) {
            this.book = book;
            this.label = label;
            this.page = page;
            this.row = row;
        }
    }

    void refresh() {
        Collections.sort(books, (a,b) -> Long.compare(b.updatedAt, a.updatedAt));
        List<Entry> titles = new ArrayList<>(), tree = new ArrayList<>();
        for (Book b : books) {
            Entry title = new Entry(b, (b.status == Status.COMPLETED ? "✓ " : "▼ ") +
                b.title + " (" + b.pages.size() + " syf)", -1, 0);
            titles.add(title);
            tree.add(title);
            for (int i = 0; i < b.pages.size(); i++) {
                List<Paragraph> lines = b.pages.get(i).lines;
                for (int j = 0; j < lines.size(); j++) {
                    Paragraph p = lines.get(j);
                    if (p.type == Type.H1)
                        tree.add(new Entry(b, " ├─ " + p.text + "  s." + (i + 1), i, j));
                }
            }
        }
        populate(drawer, tree);
        populate(recent, titles);
    }

    private void populate(ListView list, List<Entry> data) {
        if (data.isEmpty()) data.add(new Entry(null, "İlk kitabınızı oluşturun.", -1, 0));
        list.setAdapter(new ArrayAdapter<Entry>(owner, android.R.layout.simple_list_item_1, data) {
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                Entry entry = data.get(i);
                TextView view = recycled instanceof TextView ? (TextView) recycled : label("", 14);
                view.setText(entry.label);
                view.setTextColor(entry.page < 0 ? Color.WHITE : 0xffaab9be);
                return view;
            }
        });
        list.setOnItemClickListener((parent, view, i, id) -> {
            Entry e = data.get(i);
            if (e.book != null) owner.open(e.book, e.page, e.row, false);
        });
        list.setOnItemLongClickListener((parent, view, i, id) -> {
            Book book = data.get(i).book;
            if (book == null) return false;
            boolean done = book.status == Status.COMPLETED;
            owner.dialog(book.title).setItems(new String[]{"Ad değiştir", done ? "Devam" : "Bitir", "Sil"},
                (d, choice) -> {
                    if (choice == 0) name(book);
                    else if (choice == 1) {
                        if (done) owner.resume(book);
                        else owner.complete(book);
                    } else owner.confirm(book.title + " silinsin mi?", () -> {
                        if (!owner.saves.flush()) return;
                        if (!store.delete(book)) { owner.note("Silinemedi"); return; }
                        books.remove(book);
                        if (owner.book == book) owner.desk();
                        refresh();
                    });
                }).show();
            return true;
        });
    }

    void name(Book book) {
        owner.drawer.closeDrawers();
        EditText field = new EditText(owner);
        field.setSingleLine();
        field.setTypeface(Typeface.MONOSPACE);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(Color.GRAY);
        field.setHint("Kitap adı");
        if (book != null) field.append(book.title);
        field.selectAll();
        AlertDialog dialog = owner.dialog(book == null ? "YENİ KİTAP" : "Ad değiştir")
            .setView(field).setPositiveButton("Tamam", null).setNegativeButton("İptal", null).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        field.requestFocus();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String title = field.getText().toString().trim();
            if (title.isEmpty()) { field.setError("Kitap adı gerekli"); return; }
            if (book == null) {
                if (!owner.saves.flush()) return;
                Book created = new Book(title);
                if (!owner.saves.save(created)) return;
                books.add(created);
                dialog.dismiss();
                owner.open(created, -1, 0, true);
            } else {
                rename(book, title);
                dialog.dismiss();
            }
        });
        field.setOnEditorActionListener((v, action, event) -> {
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
    }

    void rename(Book book, String title) {
        String previous = book.title;
        book.title = title;
        if (!owner.saves.save(book)) book.title = previous;
        else owner.note("Ad değiştirildi");
        refresh();
        owner.status();
    }
}

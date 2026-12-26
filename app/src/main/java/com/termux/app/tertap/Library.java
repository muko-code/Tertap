package com.termux.app.tertap;

import android.app.AlertDialog;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import com.tertap.core.storage.TertapFile;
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
        List<String> recovered = new ArrayList<>();
        books = store.load(errors, recovered);
        if (!recovered.isEmpty()) owner.note(recovered.size() + " kitap yedekten (.bak) kurtarıldı.");
        if (!errors.isEmpty()) owner.note(errors.size() + " kitap okunamadı. Dosyalar korundu.");
        drawer = owner.findViewById(R.id.terminal_sessions_list);
        desk = new LinearLayout(owner);
        desk.setOrientation(LinearLayout.VERTICAL);
        int pad = owner.dp(16);
        desk.setPadding(pad, pad, pad, 0);
        desk.addView(label("~/tertap · Kitaplık", 18));
        TextView create = label("+ YENİ KİTAP", 16);
        create.setTextColor(Color.WHITE);
        create.setOnClickListener(v -> metadata(null, false));
        desk.addView(create, -1, -2);
        TextView importBtn = label("+ İÇE AKTAR (.tertap)", 14);
        importBtn.setTextColor(0xffcccccc);
        importBtn.setOnClickListener(v -> owner.requestImportDocument());
        desk.addView(importBtn, -1, -2);
        recent = new ListView(owner);
        desk.addView(recent, -1, -1);
        owner.findViewById(R.id.new_session_button).setOnClickListener(v -> metadata(null, false));
        refresh();
    }

    Book find(String id) {
        for (Book book : books) if (book.id.equals(id)) return book;
        return null;
    }

    List<Book> all() {
        refresh();
        return Collections.unmodifiableList(books);
    }

    /** Finds a saved book by title using tr-TR case-insensitive + diacritic-tolerant matching. */
    Book findByTitle(String rawQuery) {
        if (rawQuery == null) return null;
        String qTr = com.tertap.core.text.TurkishTextRules.lower(com.tertap.core.text.TurkishTextRules.nfc(rawQuery.trim()));
        if (qTr.isEmpty()) return null;
        String qFold = WriterActivity.normalize(rawQuery.trim());
        Book prefixMatch = null;
        Book containsMatch = null;
        for (Book b : books) {
            String tTr = com.tertap.core.text.TurkishTextRules.lower(com.tertap.core.text.TurkishTextRules.nfc(b.title));
            String tFold = WriterActivity.normalize(b.title);
            if (tTr.equals(qTr) || tFold.equals(qFold)) return b;
            if (prefixMatch == null && (tTr.startsWith(qTr) || tFold.startsWith(qFold))) prefixMatch = b;
            if (containsMatch == null && (tTr.contains(qTr) || tFold.contains(qFold))) containsMatch = b;
        }
        return prefixMatch != null ? prefixMatch : containsMatch;
    }

    /** Creates and persists a new real `.tertap` book with default author and JUSTIFY alignment. */
    Book createBook(String rawTitle) {
        String name = com.tertap.core.text.TurkishTextRules.nfc(rawTitle.trim());
        if (name.isEmpty()) return null;
        if (!owner.saves.flush()) return null;
        Book created = new Book(name);
        created.author = owner.prefs.getString("defaultAuthor", "");
        if (!owner.saves.save(created)) return null;
        books.add(created);
        refresh();
        return created;
    }

    Book addOrReplaceImported(TertapFile file) {
        Book existing = find(file.getDocumentId());
        if (existing != null) return existing;
        Book imported = store.trackImported(file);
        books.add(imported);
        refresh();
        return imported;
    }

    Book latestCompleted() {
        for (Book b : books) if (b.status == Status.COMPLETED) return b;
        return null;
    }

    /** Removes [target] from disk and from the list (no dialog; caller handles the open-book case). */
    boolean deleteBook(Book target) {
        if (target == null || !store.delete(target)) return false;
        books.remove(target);
        expanded.remove(target.id);
        refresh();
        return true;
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

    private final Set<String> expanded = new HashSet<>();

    Book firstGuide() {
        if (owner.prefs.getBoolean("guideSeen", false)) return null;
        if (books.isEmpty()) return guide();
        owner.prefs.edit().putBoolean("guideSeen", true).apply();
        return null;
    }

    Book guide() {
        for (Book book : books) if (Guide.TITLE.equals(book.title)) return book;
        Book book = Guide.create();
        if (!owner.saves.save(book)) return null;
        books.add(book);
        owner.prefs.edit().putBoolean("guideSeen", true).apply();
        refresh();
        return book;
    }

    private static final class Entry {
        final Book book;
        final String label;
        final int page, row;
        int chapters;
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
            Entry title = new Entry(b, "[" + (titles.size() + 1) + "] " +
                (b.status == Status.COMPLETED ? "✓ " : "") + b.title, -1, 0);
            titles.add(title);
            tree.add(title);
            boolean show = expanded.contains(b.id);
            for (int i = 0; i < b.pages.size(); i++) {
                List<Paragraph> lines = b.pages.get(i).lines;
                for (int j = 0; j < lines.size(); j++) {
                    Paragraph p = lines.get(j);
                    if (p.type != Type.H1) continue;
                    title.chapters++;
                    if (show) tree.add(new Entry(b, "├─ " + p.text + "  s." + (i + 1), i, j));
                }
            }
        }
        populate(drawer, tree);
        populate(recent, titles);
    }

    private void populate(ListView list, List<Entry> data) {
        if (data.isEmpty()) data.add(new Entry(null, "İlk kitabınızı oluşturun.", -1, 0));
        int first = list.getFirstVisiblePosition();
        int top = list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
        list.setAdapter(new ArrayAdapter<Entry>(owner, R.layout.item_terminal_sessions_list, data) {
            @Override public View getView(int i, View recycled, ViewGroup parent) {
                Entry entry = data.get(i);
                boolean chapter = entry.page >= 0;
                LinearLayout row = recycled instanceof LinearLayout ? (LinearLayout) recycled : newRow();
                TextView text = (TextView) row.getChildAt(0);
                TextView toggle = (TextView) row.getChildAt(1);
                text.setText(entry.label);
                text.setTypeface(Typeface.MONOSPACE, chapter ? Typeface.NORMAL : Typeface.BOLD);
                text.setTextSize(chapter ? 12 : 14);
                text.setEllipsize(chapter ? android.text.TextUtils.TruncateAt.MIDDLE : android.text.TextUtils.TruncateAt.END);
                text.setMaxLines(chapter ? 1 : 2);
                text.getLayoutParams().height = chapter ? owner.dp(38) : (int) text.getTag();
                row.setBackgroundColor(!chapter && entry.book != null && entry.book == owner.book ?
                    0xff262626 : Color.TRANSPARENT);
                boolean visible = list == drawer && entry.chapters > 0;
                toggle.setVisibility(visible ? View.VISIBLE : View.GONE);
                if (visible) {
                    boolean open = expanded.contains(entry.book.id);
                    toggle.setText((open ? "▾ " : "▸ ") + entry.chapters);
                    toggle.setContentDescription(entry.chapters + (open ? " bölümü kapat" : " bölümü göster"));
                    toggle.setOnClickListener(v -> {
                        if (open) expanded.remove(entry.book.id);
                        else expanded.add(entry.book.id);
                        refresh();
                    });
                }
                return row;
            }
        });
        list.setSelectionFromTop(Math.min(first, data.size() - 1), top);
        list.setOnItemClickListener((parent, view, i, id) -> {
            Entry e = data.get(i);
            if (e.book != null) owner.open(e.book, e.page, e.row, false);
        });
        list.setOnItemLongClickListener((parent, view, i, id) -> {
            Book book = data.get(i).book;
            if (book == null) return false;
            boolean done = book.status == Status.COMPLETED;
            String[] options = {"Künye düzenle (Ad/Yazar)", done ? "Devam et" : "Bitir",
                "Paylaş (.tertap)", "Dışa aktar (.tertap)", "Sil"};
            owner.dialog(book.title).setAdapter(new ArrayAdapter<String>(owner, android.R.layout.simple_list_item_1, options) {
                @Override public View getView(int index, View old, ViewGroup parent) {
                    return label(options[index], 14);
                }
            }, (d, choice) -> {
                if (choice == 0) metadata(book, false);
                else if (choice == 1) {
                    if (done) owner.resume(book);
                    else metadata(book, true);
                } else if (choice == 2) {
                    owner.shareTertap(book);
                } else if (choice == 3) {
                    owner.requestExportDocument(book);
                } else owner.confirm(book.title + " silinsin mi?", () -> {
                    if (!owner.saves.flush()) return;
                    if (!store.delete(book)) { owner.note("Silinemedi"); return; }
                    books.remove(book);
                    expanded.remove(book.id);
                    if (owner.book == book) owner.desk();
                    refresh();
                });
            }).show();
            return true;
        });
    }

    private LinearLayout newRow() {
        LinearLayout row = new LinearLayout(owner);
        row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        TextView title = (TextView) owner.getLayoutInflater().inflate(R.layout.item_terminal_sessions_list, row, false);
        title.setTag(title.getLayoutParams().height);
        title.setBackground(null);
        title.setTextColor(Color.WHITE);
        row.addView(title, new LinearLayout.LayoutParams(0, title.getLayoutParams().height, 1f));
        TextView toggle = label("", 14);
        toggle.setFocusable(false);
        toggle.setGravity(Gravity.CENTER);
        toggle.setMinWidth(owner.dp(52));
        row.addView(toggle, -2, -1);
        return row;
    }

    void metadata(Book book, boolean finish) {
        owner.drawer.closeDrawers();
        boolean create = book == null;
        LinearLayout form = owner.form();
        EditText title = owner.field(form, "Kitap Adı", create ? "" : book.title);
        EditText author = owner.field(form, "Yazar Adı", create ?
            owner.prefs.getString("defaultAuthor", "") : book.author);
        title.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        author.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        AlertDialog dialog = owner.dialog(create ? "YENİ KİTAP" : finish ? "Kitabı Bitir (Künye)" : "Künye düzenle")
            .setView(owner.scroll(form)).setPositiveButton(finish ? "Bitir" : "Kaydet", null)
            .setNegativeButton("İptal", null).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE |
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        title.requestFocus();
        title.selectAll();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = title.getText().toString().trim();
            if (name.isEmpty()) { title.setError("Kitap adı gerekli"); return; }
            if (!owner.saves.flush()) return;
            Book target = create ? new Book(name) : book;
            if (!update(target, name, author.getText().toString().trim(), finish)) return;
            dialog.dismiss();
            if (create) {
                books.add(target);
                owner.open(target, -1, 0, true);
            } else if (finish && owner.book == target) owner.desk();
            refresh();
        });
        author.setOnEditorActionListener((v, action, event) -> {
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
    }

    boolean update(Book book, String title, String author, boolean finish) {
        String oldTitle = book.title, oldAuthor = book.author;
        Status oldStatus = book.status;
        book.title = title;
        book.author = author;
        if (finish) book.status = Status.COMPLETED;
        if (!owner.saves.save(book)) {
            book.title = oldTitle;
            book.author = oldAuthor;
            book.status = oldStatus;
            owner.status();
            return false;
        }
        owner.prefs.edit().putString("defaultAuthor", author).apply();
        return true;
    }
}

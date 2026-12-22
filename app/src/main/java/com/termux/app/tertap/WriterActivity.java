package com.termux.app.tertap;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.*;
import androidx.drawerlayout.widget.DrawerLayout;
import com.termux.R;
import java.util.*;
import static com.termux.app.tertap.Book.*;

public class WriterActivity extends AppCompatActivity {
    Book book;
    PageEditor editor;
    SaveQueue saves;
    Library library;
    DrawerLayout drawer;
    private WriterBar bar;
    private SharedPreferences prefs;
    private TextView strip;
    private boolean ime;
    float size;
    boolean hyphens;
    static final Locale TR = new Locale("tr", "TR");

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS |
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_termux);
        View root = findViewById(R.id.activity_termux_root_view);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets pad = insets.getInsets(WindowInsetsCompat.Type.systemBars() |
                WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            ime = insets.isVisible(WindowInsetsCompat.Type.ime());
            v.setPadding(pad.left, pad.top, pad.right, pad.bottom);
            return insets;
        });
        prefs = getSharedPreferences("writer", MODE_PRIVATE);
        size = prefs.getFloat("size", 15f);
        hyphens = prefs.getBoolean("hyphens", true);
        strip = findViewById(R.id.writer_status);
        strip.setHorizontallyScrolling(false);
        drawer = findViewById(R.id.drawer_layout);
        BookStore store = new BookStore(getFilesDir());
        saves = new SaveQueue(this, store);
        editor = new PageEditor(this);
        library = new Library(this, store);
        FrameLayout content = findViewById(R.id.terminal_view);
        content.addView(editor.scroll, -1, -1);
        content.addView(library.desk, -1, -1);
        bar = new WriterBar(this);
        strip.setOnClickListener(v -> drawer.openDrawer(Gravity.START));
        drawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            @Override public void onDrawerOpened(View view) { library.refresh(); }
        });
        findViewById(R.id.settings_button).setOnClickListener(v -> settings());
        findViewById(R.id.toggle_keyboard_button).setOnClickListener(v -> {
            drawer.closeDrawers();
            if (ime) hideKeyboard();
            else if (bar.pager.getCurrentItem() == 1) keyboard(bar.input);
            else if (book != null) keyboard(editor.current());
            else bar.pager.setCurrentItem(1);
        });
        Book previous = library.find(prefs.getString("open", ""));
        if (previous == null) desk();
        else open(previous, -1, 0, false);
    }

    int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    void note(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }

    void keyboard(View v) {
        if (v == null) return;
        v.requestFocus();
        v.post(() -> {
            if (v.isAttachedToWindow() && v.hasFocus())
                ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE)).showSoftInput(v, 0);
        });
    }

    void hideKeyboard() {
        WindowCompat.getInsetsController(getWindow(), drawer).hide(WindowInsetsCompat.Type.ime());
    }

    @Override protected void onPause() {
        strip.removeCallbacks(savePrefs);
        savePrefs.run();
        saves.flush();
        super.onPause();
    }

    @Override protected void onDestroy() {
        saves.shutdown();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (drawer.isDrawerVisible(Gravity.START)) drawer.closeDrawers();
        else if (ime) hideKeyboard();
        else if (saves.flush()) finish();
    }

    void status() {
        if (book == null) {
            strip.setText("~/tertap · Komutlar için tuşları sola kaydırın");
            bar.highlight(null);
            return;
        }
        String title = book.title.toLowerCase(TR).replace(' ', '-');
        if (title.codePointCount(0, title.length()) > 15) title = title.substring(0, title.offsetByCodePoints(0, 14)) + "…";
        strip.setText("~/" + title + " · Sayfa " + (book.lastPageIndex + 1) + "/" + book.pages.size()
            + " · " + editor.words() + " kelime · " + Math.round(size) + "pt · " + saves.state);
        bar.highlight(book.page().lines.get(book.lastCursorParagraphIndex));
    }

    void dirty() {
        saves.dirty();
        status();
    }

    void desk() {
        hideKeyboard();
        drawer.closeDrawers();
        bar.pager.setCurrentItem(0, false);
        if (bar.input != null) bar.input.clearFocus();
        book = null;
        prefs.edit().remove("open").apply();
        editor.bind(null);
        editor.scroll.setVisibility(View.GONE);
        library.desk.setVisibility(View.VISIBLE);
        library.refresh();
        status();
    }

    void open(Book target, int page, int row, boolean type) {
        if (!saves.flush()) return;
        drawer.closeDrawers();
        bar.pager.setCurrentItem(0, false);
        book = target;
        library.desk.setVisibility(View.GONE);
        editor.scroll.setVisibility(View.VISIBLE);
        prefs.edit().putString("open", target.id).apply();
        if (page >= 0) book.position(page, row, 0);
        editor.bind(book);
        if (page >= 0) saves.save(book);
        status();
        if (type) keyboard(editor.current());
    }

    void complete(Book target) {
        Status previous = target.status;
        target.status = Status.COMPLETED;
        if (!saves.save(target)) { target.status = previous; return; }
        if (book == target) desk();
        else library.refresh();
        note("Kitap tamamlandı ✓");
    }

    void resume(Book target) {
        Status previous = target.status;
        target.status = Status.ACTIVE;
        if (!saves.save(target)) { target.status = previous; return; }
        open(target, -1, 0, true);
        note("Kitap etkin");
    }

    private void pauseBook() {
        if (saves.flush()) {
            desk();
            note("Duraklatıldı");
        }
    }

    private void go(int index) {
        if (index < 0 || index >= book.pages.size()) { note("Sayfa yok"); return; }
        if (index != book.lastPageIndex) open(book, index, 0, false);
        note("Sayfa " + (book.lastPageIndex + 1));
    }

    private void addPage(String chapter) {
        if (!saves.flush()) return;
        Page page = new Page();
        int next = book.lastPageIndex + 1;
        book.pages.add(next, page);
        if (chapter != null) {
            page.lines.set(0, new Paragraph("# " + chapter, Align.C, false));
            if (!chapter.isEmpty()) page.lines.add(new Paragraph(""));
        }
        book.position(next, page.lines.size() - 1, chapter != null && chapter.isEmpty() ? 2 : 0);
        editor.bind(book);
        saves.save(book);
        keyboard(editor.current());
    }

    private void deletePage() {
        confirm("Bu sayfa silinsin mi?", () -> {
            if (!saves.flush()) return;
            book.pages.remove(book.lastPageIndex);
            if (book.pages.isEmpty()) book.pages.add(new Page());
            book.position(book.lastPageIndex, 0, 0);
            editor.bind(book);
            saves.save(book);
        });
    }

    void zoom(float value, boolean enabled) {
        size = Math.max(10f, Math.min(32f, value));
        hyphens = enabled;
        editor.restyle();
        status();
        strip.removeCallbacks(savePrefs);
        strip.postDelayed(savePrefs, 250);
    }

    private final Runnable savePrefs = () -> prefs.edit().putFloat("size", size).putBoolean("hyphens", hyphens).apply();

    void key(int index) {
        if (book == null) { note("Önce kitap açın"); return; }
        switch (index) {
            case 0: go(book.lastPageIndex - 1); break;
            case 1: go(book.lastPageIndex + 1); break;
            case 2: addPage(null); break;
            case 3: addPage(""); break;
            case 4: editor.format(Align.J); break;
            case 5: editor.undo(false); break;
            case 6: editor.undo(true); break;
            case 7: editor.format(null); break;
            case 8: editor.insert(false); break;
            case 9: editor.insert(true); break;
            case 10: editor.format(Align.L); break;
            case 11: editor.format(Align.C); break;
            case 12: editor.format(Align.R); break;
            case 13:
                dialog(book.title).setPositiveButton("Duraklat", (d,i) -> pauseBook())
                    .setNeutralButton("Kitabı Bitir", (d,i) -> complete(book))
                    .setNegativeButton("İptal", null).show();
                break;
        }
    }

    AlertDialog.Builder dialog(String title) {
        return new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setCustomTitle(library.label(title, 17));
    }

    void confirm(String message, Runnable action) {
        dialog(message).setPositiveButton("Sil", (d,i) -> action.run()).setNegativeButton("İptal", null).show();
    }

    private void settings() {
        drawer.closeDrawers();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        TextView label = library.label(Math.round(size) + "pt", 15);
        SeekBar slider = new SeekBar(this);
        slider.setMax(22);
        slider.setProgress(Math.round(size) - 10);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int n, boolean user) { label.setText((n + 10) + "pt"); }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        CheckBox check = new CheckBox(this);
        check.setText("Türkçe tireleme");
        check.setTextColor(Color.WHITE);
        check.setChecked(hyphens);
        box.addView(label);
        box.addView(slider, -1, -2);
        box.addView(check);
        dialog("Yazma ayarları").setView(box).setPositiveButton("Tamam",
            (d,i) -> zoom(slider.getProgress() + 10, check.isChecked())).setNegativeButton("İptal", null).show();
    }

    private void message(String title, String text) {
        ScrollView box = new ScrollView(this);
        box.setBackgroundColor(Color.BLACK);
        box.addView(library.label(text, 14));
        dialog(title).setView(box).setPositiveButton("Tamam", null).show();
    }

    private void info() {
        if (!saves.flush()) return;
        long chars = 0;
        for (Page page : book.pages) for (Paragraph p : page.lines)
            chars += p.text.codePointCount(0, p.text.length());
        message(book.title, (book.status == Status.ACTIVE ? "Etkin" : "Tamamlandı ✓") +
            "\n" + book.pages.size() + " sayfa · " + editor.words() + " kelime\n" + chars +
            " karakter\nYaklaşık " + ((editor.words() + 249) / 250) + " roman sayfası\nSon kayıt " +
            java.text.DateFormat.getDateTimeInstance().format(new Date(book.updatedAt)));
    }

    static String normalize(String word) {
        return word.toLowerCase(TR).replace('ı','i').replace('ö','o').replace('ü','u').replace('ç','c');
    }

    void command(String raw) {
        String[] parts = raw.split("\\s+", 2);
        String cmd = normalize(parts[0]);
        String arg = parts.length == 2 ? parts[1].trim() : "";
        try {
            switch (cmd) {
                case "yardim":
                    message("Komutlar", "duraklat (kapat)\nbitir · devam\nsayfa N · sayfa sil\nbölüm başlık\npunto 10–32\ntireleme aç / kapat\nad yeni ad\nbilgi · yardım");
                    return;
                case "punto":
                    int n = Integer.parseInt(arg);
                    if (n < 10 || n > 32) { note("Punto 10–32 olmalı"); return; }
                    zoom(n, hyphens);
                    note(n + "pt");
                    return;
                case "tireleme":
                    String option = normalize(arg);
                    if (!option.equals("ac") && !option.equals("kapat")) { note("tireleme aç / kapat"); return; }
                    zoom(size, option.equals("ac"));
                    note(hyphens ? "Tireleme açık" : "Tireleme kapalı");
                    return;
            }
            if (book == null && cmd.equals("devam")) {
                Book completed = library.latestCompleted();
                if (completed == null) note("Tamamlanmış kitap yok");
                else resume(completed);
                return;
            }
            if (book == null) { note("Önce kitap açın"); return; }
            switch (cmd) {
                case "kapat": case "duraklat": pauseBook(); return;
                case "bitir": complete(book); return;
                case "devam": resume(book); return;
                case "sayfa":
                    if (normalize(arg).equals("sil")) deletePage();
                    else go(Integer.parseInt(arg) - 1);
                    return;
                case "bolum":
                    if (arg.isEmpty()) note("Bölüm adı gerekli");
                    else { addPage(arg); note("Bölüm eklendi"); }
                    return;
                case "ad":
                    if (arg.isEmpty()) note("Kitap adı gerekli");
                    else library.rename(book, arg);
                    return;
                case "bilgi": info(); return;
                default: note("Komutlar için yardım yazın");
            }
        } catch (NumberFormatException e) { note("Geçerli bir sayı girin"); }
    }
}

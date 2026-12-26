package com.termux.app.tertap;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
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
    WriterBar bar;
    SharedPreferences prefs;
    GuideBottomSheet activeGuideSheet;
    private TextView strip, statusTitle;
    private boolean ime;
    private boolean pendingExportTxt;
    float size;
    boolean hyphens;
    boolean bookFont;
    boolean flexibility;
    static final Locale TR = new Locale("tr", "TR");

    private final ActivityResultLauncher<Intent> exportLauncher =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != RESULT_OK || result.getData() == null || book == null) return;
            Uri uri = result.getData().getData();
            if (uri == null) return;
            boolean ok = BookTransfer.exportToUri(this, book, uri, pendingExportTxt);
            note(ok ? "Dışa aktarıldı" : "Dışa aktarılamadı");
        });

    private final ActivityResultLauncher<Intent> importLauncher =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
            if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
            Uri uri = result.getData().getData();
            if (uri == null) return;
            Book imported = BookTransfer.importFromUri(this, uri);
            if (imported == null) { note("İçe aktarılamadı"); return; }
            if (!saves.save(imported)) return;
            library.addBook(imported);
            open(imported, -1, 0, false);
            note("İçe aktarıldı");
        });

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
            boolean visible = insets.isVisible(WindowInsetsCompat.Type.ime());
            if (ime && !visible && editor != null) editor.deactivate();
            ime = visible;
            v.setPadding(pad.left, pad.top, pad.right, pad.bottom);
            return insets;
        });
        prefs = getSharedPreferences("writer", MODE_PRIVATE);
        size = prefs.getFloat("size", 15f);
        hyphens = prefs.getBoolean("hyphens", true);
        bookFont = prefs.getBoolean("bookFont", false);
        flexibility = prefs.getBoolean("flexibility", true);
        HyphenatedParagraphView.bookFont = bookFont;
        strip = findViewById(R.id.writer_status);
        statusTitle = findViewById(R.id.status_title);
        findViewById(R.id.status_row).addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (r - l != or - ol) fitStatus();
        });
        drawer = findViewById(R.id.drawer_layout);
        BookStore store = new BookStore(getFilesDir());
        saves = new SaveQueue(this, store);
        editor = new PageEditor(this);
        library = new Library(this, store);
        FrameLayout content = findViewById(R.id.terminal_view);
        content.addView(editor.scroll, -1, -1);
        content.addView(library.desk, -1, -1);
        bar = new WriterBar(this);
        findViewById(R.id.status_row).setOnClickListener(v -> drawer.openDrawer(Gravity.START));
        drawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            private boolean released;
            @Override public void onDrawerSlide(View view, float offset) {
                if (offset == 0) released = false;
                else if (!released) {
                    released = true;
                    if (editor.current() != null) editor.current().clearFocus();
                }
            }
            @Override public void onDrawerOpened(View view) {
                onDrawerSlide(view, 1);
                library.refresh();
            }
            @Override public void onDrawerClosed(View view) {
                released = false;
                if (bar.pager.getCurrentItem() == 0 && editor.current() != null) editor.current().requestFocus();
            }
        });
        findViewById(R.id.settings_button).setOnClickListener(v -> settings());
        findViewById(R.id.toggle_keyboard_button).setOnClickListener(v -> {
            drawer.closeDrawers();
            if (ime) hideKeyboard();
            else if (bar.pager.getCurrentItem() == 1) keyboard(bar.input);
            else if (book != null && book.status == Status.ACTIVE) keyboard(editor.activate());
            else bar.pager.setCurrentItem(1);
        });
        Book previous = library.firstGuide();
        if (previous == null) previous = library.find(prefs.getString("open", ""));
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
        if (activeGuideSheet != null && activeGuideSheet.dialog.isShowing()) {
            activeGuideSheet.dialog.dismiss();
        }
        saves.shutdown();
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (drawer.isDrawerVisible(Gravity.START)) drawer.closeDrawers();
        else if (ime) hideKeyboard();
        else if (saves.flush()) finish();
    }

    private void fitStatus() {
        int width = ((View) strip.getParent()).getWidth();
        if (width == 0) return;
        float base = 10 * getResources().getDisplayMetrics().scaledDensity;
        float measured = strip.getPaint().measureText(strip.getText().toString());
        float available = Math.max(1, width - dp(statusTitle.getVisibility() == View.VISIBLE ? 74 : 8));
        float px = measured == 0 ? base : Math.min(base, strip.getTextSize() * available / measured);
        strip.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px);
        statusTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px);
    }

    void status() {
        statusTitle.setVisibility(book == null ? View.GONE : View.VISIBLE);
        if (book == null) {
            strip.setText("~/tertap · Komutlar için tuşları sağa kaydırın");
            bar.highlight(null);
        } else {
            statusTitle.setText("~/" + book.title.toLowerCase(TR).replace(' ', '-'));
            String page = " · Sayfa " + (book.lastPageIndex + 1) + "/" + book.pages.size();
            strip.setText(page + (book.status == Status.COMPLETED ?
                " · Tamamlandı · düzenlemek için \"devam\"" :
                " · " + editor.words() + " kelime · " + Math.round(size) + "pt · " + saves.state));
            bar.highlight(book.page().lines.get(book.lastCursorParagraphIndex));
        }
        fitStatus();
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
        if (type) keyboard(editor.activate());
        else hideKeyboard();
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

    void go(int index) {
        if (index < 0 || index >= book.pages.size()) { note("Sayfa yok"); return; }
        if (index != book.lastPageIndex) open(book, index, 0, false);
        note("Sayfa " + (book.lastPageIndex + 1));
    }

    void addPage(String chapter) {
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
        keyboard(editor.activate());
    }

    private void deletePage() {
        confirm("Bu sayfa silinsin mi?", () -> {
            if (!saves.flush()) return;
            book.pages.remove(book.lastPageIndex);
            if (book.pages.isEmpty()) book.pages.add(new Page());
            book.position(book.lastPageIndex, 0, 0);
            editor.bind(book);
            if (saves.save(book)) note("Sayfa silindi");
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

    private boolean locked() {
        if (book.status != Status.COMPLETED) return false;
        note("Düzenlemek için 'devam' yaz");
        return true;
    }

    void key(int index) {
        TertapKeyAction item = bar.at(index);
        if (book == null && item != TertapKeyAction.COMMAND) { note("Önce kitap açın"); return; }
        if (item.edits && locked()) return;
        boolean passive = item.edits && editor.current() == null &&
            item != TertapKeyAction.PAGE && item != TertapKeyAction.CHAPTER;
        if (passive) editor.activate();
        item.action.run(this);
        if (passive) editor.deactivate();
    }

    AlertDialog.Builder dialog(String title) {
        return new AlertDialog.Builder(this, R.style.TerminalDialog) {
            @Override public AlertDialog create() {
                AlertDialog dialog = super.create();
                dialog.setOnShowListener(d -> {
                    for (int id : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE,
                            AlertDialog.BUTTON_NEUTRAL}) {
                        Button action = dialog.getButton(id);
                        if (action == null) continue;
                        action.setTextColor(Color.WHITE);
                        action.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
                    }
                });
                return dialog;
            }
        }.setCustomTitle(library.label(title, 17));
    }

    LinearLayout form() {
        LinearLayout form = new LinearLayout(new ContextThemeWrapper(this, R.style.TerminalDialog));
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(12), 0, dp(12), 0);
        return form;
    }

    ScrollView scroll(View child) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(child, -1, -2);
        return scroll;
    }

    EditText field(LinearLayout form, String title, String value) {
        TextView label = library.label(title, 13);
        label.setMinHeight(0);
        label.setPadding(0, dp(8), 0, 0);
        form.addView(label);
        EditText input = new EditText(form.getContext());
        input.setId(View.generateViewId());
        label.setLabelFor(input.getId());
        input.setSingleLine();
        input.setTextColor(Color.WHITE);
        input.setTypeface(android.graphics.Typeface.MONOSPACE);
        input.setText(value);
        form.addView(input, -1, -2);
        return input;
    }

    void jump() {
        LinearLayout form = form();
        EditText input = field(form, "Sayfa (1–" + book.pages.size() + ")", "");
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        AlertDialog dialog = dialog("Sayfaya Git").setView(scroll(form))
            .setPositiveButton("Git", null).setNegativeButton("İptal", null).create();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dialog.show();
        input.requestFocus();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            int number;
            try { number = Integer.parseInt(input.getText().toString()); }
            catch (NumberFormatException e) { number = 0; }
            if (number < 1 || number > book.pages.size()) { input.setError("Geçersiz sayfa"); return; }
            dialog.dismiss();
            go(number - 1);
        });
        input.setOnEditorActionListener((v, action, event) -> {
            if (event == null || event.getAction() == KeyEvent.ACTION_DOWN)
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            return true;
        });
    }

    void confirm(String message, Runnable action) {
        dialog(message).setPositiveButton("Sil", (d,i) -> action.run()).setNegativeButton("İptal", null).show();
    }

    private void settings() {
        drawer.closeDrawers();
        LinearLayout box = form();
        TextView label = library.label(Math.round(size) + "pt", 15);
        SeekBar slider = new SeekBar(box.getContext());
        slider.setMax(22);
        slider.setProgress(Math.round(size) - 10);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int n, boolean user) { label.setText((n + 10) + "pt"); }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        CheckBox check = new CheckBox(box.getContext());
        check.setText("Türkçe tireleme");
        check.setTextColor(Color.WHITE);
        check.setChecked(hyphens);
        box.addView(label);
        box.addView(slider, -1, -2);
        box.addView(check);
        EditText author = field(box, "Varsayılan yazar adı", prefs.getString("defaultAuthor", ""));
        box.addView(library.label("14. Tuş", 14));
        RadioGroup choices = new RadioGroup(box.getContext());
        for (TertapKeyAction action : TertapKeyAction.CHOICES) {
            RadioButton radio = new RadioButton(box.getContext());
            radio.setId(View.generateViewId());
            radio.setTextColor(Color.WHITE);
            radio.setTypeface(android.graphics.Typeface.MONOSPACE);
            radio.setText(action.label + (action == TertapKeyAction.DIVIDER ? "  Sahne ayracı" :
                action == TertapKeyAction.JUMP ? "  Sayfaya git" : "  Komut kutusu"));
            choices.addView(radio);
            radio.setChecked(action == bar.at(13));
            radio.setOnClickListener(v -> bar.lastKey(action));
        }
        box.addView(choices);
        dialog("Yazma ayarları").setView(scroll(box)).setPositiveButton("Tamam", (d,i) -> {
            prefs.edit().putString("defaultAuthor", author.getText().toString().trim()).apply();
            zoom(slider.getProgress() + 10, check.isChecked());
            note("Ayarlar kaydedildi");
        }).show();
    }

    private void message(String title, String text) {
        ScrollView box = new ScrollView(this);
        box.setBackgroundColor(0xff0d0d0d);
        box.addView(library.label(text, 14));
        dialog(title).setView(box).setPositiveButton("Tamam", null).show();
    }

    private void info() {
        if (!saves.flush()) return;
        long chars = 0;
        for (Page page : book.pages) for (Paragraph p : page.lines)
            chars += p.text.codePointCount(0, p.text.length());
        message(book.title, "Yazar • " + (book.author.isEmpty() ? "—" : book.author) + "\n" + (book.status == Status.ACTIVE ? "Etkin" : "Tamamlandı ✓") +
            "\n" + book.pages.size() + " sayfa · " + editor.words() + " kelime\n" + chars +
            " karakter\nYaklaşık " + ((editor.words() + 249) / 250) + " roman sayfası\nSon kayıt " +
            java.text.DateFormat.getDateTimeInstance().format(new Date(book.updatedAt)));
    }

    static String normalize(String word) {
        return CommandRegistry.normalize(word);
    }

    boolean requireBook() {
        if (book != null) return true;
        note("Önce kitap açın");
        return false;
    }

    boolean isBookLocked() {
        return locked();
    }

    void openGuideSheet() {
        hideKeyboard();
        drawer.closeDrawers();
        if (activeGuideSheet != null && activeGuideSheet.dialog.isShowing()) {
            activeGuideSheet.dialog.dismiss();
        }
        activeGuideSheet = GuideBottomSheet.show(this, prefix -> bar.prefill(prefix));
    }

    void openGuideBook() {
        Book guide = library.guide();
        if (guide != null) {
            open(guide, -1, 0, false);
            if (book == guide) note("Tertap Rehberi açıldı");
        }
    }

    void openLibraryDrawer() {
        hideKeyboard();
        bar.pager.setCurrentItem(0, false);
        library.refresh();
        drawer.openDrawer(Gravity.START);
    }

    void createBookCommand(String title) {
        if (title.isEmpty()) {
            library.metadata(null, false);
            return;
        }
        if (!saves.flush()) return;
        Book created = new Book(title);
        created.author = prefs.getString("defaultAuthor", "");
        if (!saves.save(created)) return;
        library.addBook(created);
        open(created, -1, 0, true);
        note("Kitap oluşturuldu");
    }

    void openBookCommand(String query) {
        if (query.isEmpty()) {
            openLibraryDrawer();
            return;
        }
        Book found = library.findByQuery(query);
        if (found == null) {
            note("Kitap bulunamadı");
            return;
        }
        open(found, -1, 0, false);
    }

    void setBookFont(boolean enabled) {
        bookFont = enabled;
        HyphenatedParagraphView.bookFont = enabled;
        prefs.edit().putBoolean("bookFont", enabled).apply();
        editor.restyle();
    }

    void setFlexibility(boolean enabled) {
        flexibility = enabled;
        prefs.edit().putBoolean("flexibility", enabled).apply();
        editor.restyle();
    }

    void alignCurrentParagraph(Align align) {
        boolean passive = editor.current() == null;
        if (passive) editor.activate();
        if (editor.current() != null) editor.format(align);
        if (passive) editor.deactivate();
        note("Hizalama güncellendi");
    }

    void deleteCurrentPage() {
        deletePage();
    }

    void pauseCurrentBook() {
        pauseBook();
    }

    void showBookInfo() {
        info();
    }

    void startExportBook(boolean asTxt) {
        if (!saves.flush()) return;
        pendingExportTxt = asTxt;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType(asTxt ? "text/plain" : "application/json");
        intent.putExtra(Intent.EXTRA_TITLE, BookTransfer.safeFileName(book.title, asTxt ? ".txt" : ".tertap"));
        exportLauncher.launch(intent);
    }

    void startImportBook() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        importLauncher.launch(intent);
    }

    void command(String raw) {
        CommandRegistry.execute(this, raw);
    }
}

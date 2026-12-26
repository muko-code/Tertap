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
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.*;
import androidx.drawerlayout.widget.DrawerLayout;
import com.tertap.core.storage.DocumentSession;
import com.tertap.core.storage.ImportResult;
import com.tertap.core.storage.TertapFile;
import com.tertap.core.text.Graphemes;
import com.tertap.core.document.StyledParagraph;
import com.tertap.core.document.TertapDocument;
import com.tertap.core.editor.A5Page;
import com.tertap.core.editor.A5PaginationResult;
import com.tertap.core.editor.A5PrintSpec;
import com.tertap.core.editor.A5SourceParagraph;
import com.tertap.core.editor.ParagraphAlign;
import com.tertap.core.editor.ParagraphFormat;
import com.tertap.core.text.TurkishTextRules;
import com.tertap.core.typography.FontMode;
import com.tertap.core.typography.FontState;
import com.tertap.core.typography.TertapTypography;
import com.termux.R;
import java.io.OutputStream;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import static com.termux.app.tertap.Book.*;

public class WriterActivity extends AppCompatActivity {
    static final int REQ_OPEN_TERTAP = 2001;
    static final int REQ_EXPORT_TERTAP = 2002;
    static final int REQ_EXPORT_PDF = 2003;
    static final int REQ_EXPORT_PNG = 2004;

    Book book;
    BookStore store;
    TertapEditorView editorView;
    SaveQueue saves;
    Library library;
    DrawerLayout drawer;
    WriterBar bar;
    CommandGuideSheet activeGuideSheet;
    SharedPreferences prefs;
    TertapFontManager fonts;
    private Book pendingExportBook;
    private A5BookExportSnapshot pendingExportPdfSnapshot;
    private A5Page pendingExportPngPage;
    private A5PrintSpec pendingExportPngSpec;
    private final ExecutorService ownedExportExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "tertap-a5-export");
        t.setDaemon(true);
        return t;
    });
    Executor exportExecutorForTest;
    private TextView strip, statusTitle;
    private boolean ime;
    private boolean syncingEditor;
    private int totalWords;
    static final String PREF_HYPHENS = "hyphens";
    static final String PREF_LETTER_FLEX = "letterFlex";
    static final String PREF_SMART_PUNCTUATION = "smartPunctuation";
    float size;
    boolean hyphens;
    boolean letterFlex;
    boolean smartPunctuation;
    FontMode fontMode;
    static final Locale TR = TurkishTextRules.TR_LOCALE;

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
            int imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom;
            ime = visible;
            v.setPadding(pad.left, pad.top, pad.right, pad.bottom);
            if (editorView != null) {
                editorView.setImeBottomInsetPx(imeBottom, v.getHeight());
                if (visible && editorView.isFocused()) editorView.post(() -> editorView.ensureCursorVisible());
            }
            return insets;
        });
        prefs = getSharedPreferences("writer", MODE_PRIVATE);
        size = prefs.getFloat("size", 15f);
        hyphens = prefs.getBoolean(PREF_HYPHENS, true);
        letterFlex = prefs.getBoolean(PREF_LETTER_FLEX, true);
        smartPunctuation = prefs.getBoolean(PREF_SMART_PUNCTUATION, true);
        FontMode savedFont = FontMode.fromId(prefs.getString("fontMode", FontMode.DEFAULT.getId()));
        fontMode = savedFont != null ? savedFont : FontMode.DEFAULT;
        fonts = new TertapFontManager(this);
        strip = findViewById(R.id.writer_status);
        statusTitle = findViewById(R.id.status_title);
        findViewById(R.id.status_row).addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (r - l != or - ol) fitStatus();
        });
        drawer = findViewById(R.id.drawer_layout);
        store = new BookStore(getFilesDir());
        saves = new SaveQueue(this, store);
        editorView = new TertapEditorView(this);
        editorView.setId(R.id.tertap_editor_view);
        editorView.setHyphenationEnabled(hyphens);
        editorView.setMicroTypographyEnabled(letterFlex);
        editorView.setSmartPunctuationEnabled(smartPunctuation);
        editorView.setFontState(fontState());
        editorView.setListener(new TertapEditorView.Listener() {
            @Override public void onDocumentEdited(TertapDocument document, int cursorOffset, boolean committed) {
                if (syncingEditor || book == null) return;
                syncBookPageFromDocument(document, cursorOffset);
                dirty();
            }

            @Override public void onCursorOrScrollChanged(int cursorOffset, float scrollYPx) {
                if (syncingEditor || book == null) return;
                updateBookCursorFromOffset(editorView.getDocument(), cursorOffset);
                status();
            }

            @Override public void onFontSizeChanged(float newFontSizePt) {
                size = Math.max(10f, Math.min(32f, newFontSizePt));
                status();
                strip.removeCallbacks(savePrefs);
                strip.postDelayed(savePrefs, 250);
            }
        });
        library = new Library(this, store);
        FrameLayout content = findViewById(R.id.terminal_view);
        content.addView(editorView, -1, -1);
        content.addView(library.desk, -1, -1);
        bar = new WriterBar(this);
        findViewById(R.id.status_row).setOnClickListener(v -> drawer.openDrawer(Gravity.START));
        drawer.addDrawerListener(new DrawerLayout.SimpleDrawerListener() {
            private boolean released;
            @Override public void onDrawerSlide(View view, float offset) {
                if (offset == 0) released = false;
                else if (!released) {
                    released = true;
                    if (editorView != null) editorView.finishComposingAndBlur();
                }
            }
            @Override public void onDrawerOpened(View view) {
                onDrawerSlide(view, 1);
                library.refresh();
            }
            @Override public void onDrawerClosed(View view) {
                released = false;
                if (bar.pager.getCurrentItem() == 0 && book != null && book.status == Status.ACTIVE && editorView != null) {
                    editorView.requestFocus();
                }
            }
        });
        findViewById(R.id.settings_button).setOnClickListener(v -> settings());
        findViewById(R.id.toggle_keyboard_button).setOnClickListener(v -> {
            drawer.closeDrawers();
            if (ime) hideKeyboard();
            else if (bar.pager.getCurrentItem() == 1) keyboard(bar.input);
            else if (book != null && book.status == Status.ACTIVE) keyboard(editorView);
            else bar.pager.setCurrentItem(1);
        });
        if (!handleViewIntent(getIntent())) {
            Book previous = library.firstGuide();
            if (previous == null) {
                String lastId = store.sessions().lastDocumentId();
                if (lastId == null || lastId.isEmpty()) lastId = prefs.getString("open", "");
                previous = library.find(lastId);
            }
            if (previous == null) desk();
            else open(previous, -1, 0, false);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleViewIntent(intent);
    }

    boolean handleViewIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return false;
        Uri uri = intent.getData();
        if (uri == null) return false;
        return importFromUri(uri);
    }

    boolean importFromUri(Uri uri) {
        if (uri == null) return false;
        ImportResult result = TertapAndroidBridge.importFromUri(this, store.storage(), uri);
        if (result instanceof ImportResult.Imported) {
            ImportResult.Imported ok = (ImportResult.Imported) result;
            Book imported = library.addOrReplaceImported(ok.getFile());
            open(imported, -1, 0, false);
            return true;
        } else if (result instanceof ImportResult.ImportedAsCopy) {
            ImportResult.ImportedAsCopy copy = (ImportResult.ImportedAsCopy) result;
            Book imported = library.addOrReplaceImported(copy.getFile());
            open(imported, -1, 0, false);
            return true;
        } else if (result instanceof ImportResult.Rejected) {
            note(((ImportResult.Rejected) result).getReason());
            return false;
        }
        return false;
    }

    void requestImportDocument() {
        try {
            startActivityForResult(TertapAndroidBridge.createOpenDocumentIntent(), REQ_OPEN_TERTAP);
        } catch (Exception ex) {
            note("Dosya seçici açılamadı");
        }
    }

    void requestExportDocument(Book target) {
        if (target == null) { note("Önce kitap açın"); return; }
        if (target == book && !saves.flushNow()) return;
        pendingExportBook = target;
        try {
            startActivityForResult(TertapAndroidBridge.createExportDocumentIntent(target.title), REQ_EXPORT_TERTAP);
        } catch (Exception ex) {
            pendingExportBook = null;
            note("Dosya kaydedici açılamadı");
        }
    }

    void shareTertap(Book target) {
        if (target == null) { note("Önce kitap açın"); return; }
        if (target == book && !saves.flushNow()) return;
        try {
            TertapFile file = store.toTertapFile(target, fontMode);
            Intent send = TertapAndroidBridge.createShareIntent(this, file);
            startActivity(Intent.createChooser(send, "Tertap belgesini paylaş"));
        } catch (Exception ex) {
            android.util.Log.e("Tertap", "Paylaşım başarısız", ex);
            note("Paylaşılamadı");
        }
    }

    static String buildPlainText(Book target) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < target.pages.size(); i++) {
            if (i > 0) sb.append("\n\n");
            List<Paragraph> lines = target.pages.get(i).lines;
            for (int j = 0; j < lines.size(); j++) {
                if (j > 0) sb.append('\n');
                sb.append(lines.get(j).text);
            }
        }
        return sb.toString();
    }

    void shareTxt(Book target) {
        if (target == null) { note("Önce kitap açın"); return; }
        if (target == book && !saves.flushNow()) return;
        try {
            Intent send = TertapAndroidBridge.createShareTxtIntent(this, target.title, buildPlainText(target));
            startActivity(Intent.createChooser(send, "Metin olarak paylaş"));
        } catch (Exception ex) {
            android.util.Log.e("Tertap", "TXT paylaşımı başarısız", ex);
            note("Paylaşılamadı");
        }
    }

    private Executor exportExecutor() {
        return exportExecutorForTest != null ? exportExecutorForTest : ownedExportExecutor;
    }

    private void postUiIfAlive(Runnable action) {
        if (isFinishing() || isDestroyed()) return;
        if (exportExecutorForTest != null && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            action.run();
            return;
        }
        runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed()) action.run();
        });
    }

    /** Captures an immutable book snapshot + global cursor offset on the UI thread for background A5 export. */
    A5BookExportSnapshot captureBookExportSnapshot(Book target) {
        if (target == book) saves.flushNow();
        List<A5SourceParagraph> paragraphs = new ArrayList<>();
        int docOffset = 0;
        int cursorCharOffset = 0;
        boolean cursorFound = false;

        int targetPageIdx = Math.max(0, Math.min(target.lastPageIndex, target.pages.size() - 1));
        for (int pIdx = 0; pIdx < target.pages.size(); pIdx++) {
            Page page = target.pages.get(pIdx);
            TertapDocument pageDoc = store.documentForPage(target, pIdx);
            int targetRowIdx = Math.max(0, Math.min(target.lastCursorParagraphIndex, page.lines.size() - 1));
            for (int rIdx = 0; rIdx < page.lines.size(); rIdx++) {
                Paragraph p = page.lines.get(rIdx);
                StyledParagraph sp = rIdx < pageDoc.getParagraphCount()
                    ? pageDoc.paragraph(rIdx)
                    : StyledParagraph.plain(p.text);
                ParagraphFormat fmt = new ParagraphFormat(toParagraphAlign(p.align), p.indent);
                paragraphs.add(new A5SourceParagraph(sp, fmt));
                if (!cursorFound && pIdx == targetPageIdx && rIdx == targetRowIdx) {
                    int clampedLocal = Math.max(0, Math.min(target.lastCursorOffset, sp.getLength()));
                    cursorCharOffset = docOffset + clampedLocal;
                    cursorFound = true;
                }
                docOffset += sp.getLength() + 1;
            }
        }
        return new A5BookExportSnapshot(
            target.title,
            target.author,
            paragraphs,
            cursorCharOffset,
            hyphens,
            letterFlex
        );
    }

    void sharePdf(Book target) {
        if (target == null) { fail("Önce kitap açın"); return; }
        A5BookExportSnapshot snapshot = captureBookExportSnapshot(target);
        feedback("pdf hazırlanıyor...", false);
        exportExecutor().execute(() -> {
            try {
                A5PageRenderer renderer = new A5PageRenderer(getApplicationContext());
                A5PaginationResult result = renderer.paginate(snapshot);
                Intent send = TertapAndroidBridge.createSharePdfIntent(
                    getApplicationContext(), snapshot.getTitle(), result, renderer);
                postUiIfAlive(() -> {
                    feedback("pdf hazır (" + result.getBodyPageCount() + " sayfa)", false);
                    try {
                        startActivity(Intent.createChooser(send, "A5 PDF paylaş"));
                    } catch (Exception ex) {
                        feedback("paylaşılamadı", true);
                    }
                });
            } catch (Exception ex) {
                android.util.Log.e("Tertap", "PDF paylaşımı başarısız", ex);
                postUiIfAlive(() -> feedback("pdf hazırlanamadı", true));
            }
        });
    }

    boolean sharePng(Book target, Integer requestedPage) {
        if (target == null) return fail("Önce kitap açın");
        if (requestedPage != null && requestedPage < 1) {
            return fail("sayfa bulunamadı: " + requestedPage);
        }
        A5BookExportSnapshot snapshot = captureBookExportSnapshot(target);
        feedback("png hazırlanıyor...", false);
        exportExecutor().execute(() -> {
            try {
                A5PageRenderer renderer = new A5PageRenderer(getApplicationContext());
                A5PaginationResult result = renderer.paginate(snapshot);
                A5Page page = requestedPage != null
                    ? result.bodyPage(requestedPage)
                    : result.findPageForCharOffset(snapshot.getCursorCharOffset());
                if (page == null) {
                    postUiIfAlive(() -> feedback("sayfa bulunamadı: " + requestedPage, true));
                    return;
                }
                Intent send = TertapAndroidBridge.createSharePngIntent(
                    getApplicationContext(), snapshot.getTitle(), page, result.getSpec(), renderer);
                postUiIfAlive(() -> {
                    feedback("png hazır (sayfa " + page.getPageNumber() + ")", false);
                    try {
                        startActivity(Intent.createChooser(send, "A5 PNG paylaş"));
                    } catch (Exception ex) {
                        feedback("paylaşılamadı", true);
                    }
                });
            } catch (Exception ex) {
                android.util.Log.e("Tertap", "PNG paylaşımı başarısız", ex);
                postUiIfAlive(() -> feedback("png hazırlanamadı", true));
            }
        });
        return true;
    }

    void requestExportPdf(Book target) {
        if (target == null) { fail("Önce kitap açın"); return; }
        pendingExportPdfSnapshot = captureBookExportSnapshot(target);
        try {
            startActivityForResult(TertapAndroidBridge.createExportPdfIntent(target.title), REQ_EXPORT_PDF);
        } catch (Exception ex) {
            pendingExportPdfSnapshot = null;
            feedback("dosya kaydedici açılamadı", true);
        }
    }

    boolean requestExportPng(Book target, Integer requestedPage) {
        if (target == null) return fail("Önce kitap açın");
        if (requestedPage != null && requestedPage < 1) {
            return fail("sayfa bulunamadı: " + requestedPage);
        }
        A5BookExportSnapshot snapshot = captureBookExportSnapshot(target);
        feedback("png hazırlanıyor...", false);
        exportExecutor().execute(() -> {
            try {
                A5PageRenderer renderer = new A5PageRenderer(getApplicationContext());
                A5PaginationResult result = renderer.paginate(snapshot);
                A5Page page = requestedPage != null
                    ? result.bodyPage(requestedPage)
                    : result.findPageForCharOffset(snapshot.getCursorCharOffset());
                if (page == null) {
                    postUiIfAlive(() -> feedback("sayfa bulunamadı: " + requestedPage, true));
                    return;
                }
                postUiIfAlive(() -> {
                    pendingExportPngPage = page;
                    pendingExportPngSpec = result.getSpec();
                    try {
                        startActivityForResult(
                            TertapAndroidBridge.createExportPngIntent(snapshot.getTitle(), page.getPageNumber()),
                            REQ_EXPORT_PNG
                        );
                    } catch (Exception ex) {
                        pendingExportPngPage = null;
                        pendingExportPngSpec = null;
                        feedback("dosya kaydedici açılamadı", true);
                    }
                });
            } catch (Exception ex) {
                android.util.Log.e("Tertap", "PNG hazırlama başarısız", ex);
                postUiIfAlive(() -> feedback("png hazırlanamadı", true));
            }
        });
        return true;
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            if (requestCode == REQ_EXPORT_TERTAP) pendingExportBook = null;
            else if (requestCode == REQ_EXPORT_PDF) pendingExportPdfSnapshot = null;
            else if (requestCode == REQ_EXPORT_PNG) {
                pendingExportPngPage = null;
                pendingExportPngSpec = null;
            }
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_OPEN_TERTAP) {
            importFromUri(uri);
        } else if (requestCode == REQ_EXPORT_TERTAP) {
            Book target = pendingExportBook != null ? pendingExportBook : book;
            pendingExportBook = null;
            if (target == null) return;
            try {
                TertapFile file = store.toTertapFile(target, fontMode);
                TertapAndroidBridge.exportToUri(this, uri, file);
            } catch (Exception ex) {
                android.util.Log.e("Tertap", "Dışa aktarma başarısız", ex);
                note("Dışa aktarılamadı");
            }
        } else if (requestCode == REQ_EXPORT_PDF) {
            A5BookExportSnapshot snapshot = pendingExportPdfSnapshot;
            pendingExportPdfSnapshot = null;
            if (snapshot == null && book != null) snapshot = captureBookExportSnapshot(book);
            if (snapshot == null) return;
            final A5BookExportSnapshot jobSnapshot = snapshot;
            feedback("pdf hazırlanıyor...", false);
            exportExecutor().execute(() -> {
                try {
                    A5PageRenderer renderer = new A5PageRenderer(getApplicationContext());
                    A5PaginationResult result = renderer.paginate(jobSnapshot);
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new java.io.IOException("Hedef dosya açılamadı");
                        renderer.renderPdf(result, out);
                    }
                    postUiIfAlive(() -> feedback("pdf hazır (" + result.getBodyPageCount() + " sayfa)", false));
                } catch (Exception ex) {
                    android.util.Log.e("Tertap", "PDF dışa aktarma başarısız", ex);
                    postUiIfAlive(() -> feedback("pdf kaydedilemedi", true));
                }
            });
        } else if (requestCode == REQ_EXPORT_PNG) {
            A5Page page = pendingExportPngPage;
            A5PrintSpec spec = pendingExportPngSpec != null ? pendingExportPngSpec : A5PrintSpec.DEFAULT;
            pendingExportPngPage = null;
            pendingExportPngSpec = null;
            if (page == null) return;
            final A5Page targetPage = page;
            final A5PrintSpec targetSpec = spec;
            exportExecutor().execute(() -> {
                try {
                    A5PageRenderer renderer = new A5PageRenderer(getApplicationContext());
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                        if (out == null) throw new java.io.IOException("Hedef dosya açılamadı");
                        renderer.renderPng(targetPage, targetSpec, out);
                    }
                    postUiIfAlive(() -> feedback("png hazır (sayfa " + targetPage.getPageNumber() + ")", false));
                } catch (Exception ex) {
                    android.util.Log.e("Tertap", "PNG dışa aktarma başarısız", ex);
                    postUiIfAlive(() -> feedback("png kaydedilemedi", true));
                }
            });
        }
    }

    int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    /** Silent feedback (no Toast): status strip + command-line feedback row. */
    void note(String message) { feedback(message, false); }

    String pendingPrefill;
    private String feedbackText;
    private long feedbackUntil;
    private final Runnable clearFeedback = () -> { feedbackText = null; status(); };

    String lastFeedback() { return feedbackText; }

    void feedback(String message, boolean error) {
        feedbackText = message;
        feedbackUntil = android.os.SystemClock.uptimeMillis() + 4000;
        if (strip != null) {
            strip.removeCallbacks(clearFeedback);
            strip.postDelayed(clearFeedback, 4000);
        }
        if (bar != null) bar.showFeedback(error || pendingPrefill != null ? message : null);
        if (strip != null) status();
    }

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
        saves.flushNow();
        super.onPause();
    }

    @Override protected void onStop() {
        strip.removeCallbacks(savePrefs);
        savePrefs.run();
        saves.flushNow();
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (activeGuideSheet != null && activeGuideSheet.isShowing()) {
            activeGuideSheet.dismiss();
        }
        activeGuideSheet = null;
        ownedExportExecutor.shutdownNow();
        if (editorView != null) editorView.getTypesetPipeline().shutdown();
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

    int words() {
        return totalWords;
    }

    private void recountWords() {
        int count = 0;
        if (book != null) {
            for (Page page : book.pages) for (Paragraph p : page.lines) count += p.words;
        }
        totalWords = count;
    }

    private static ParagraphAlign toParagraphAlign(Align align) {
        switch (align) {
            case L: return ParagraphAlign.LEFT;
            case C: return ParagraphAlign.CENTER;
            case R: return ParagraphAlign.RIGHT;
            default: return ParagraphAlign.JUSTIFY;
        }
    }

    private List<ParagraphFormat> currentPageFormats() {
        if (book == null) return Collections.emptyList();
        List<Paragraph> lines = book.page().lines;
        List<ParagraphFormat> out = new ArrayList<>(lines.size());
        for (Paragraph p : lines) {
            out.add(new ParagraphFormat(toParagraphAlign(p.align), p.indent));
        }
        return out;
    }

    private void bindEditorToCurrentPage(float initialScrollYPx) {
        if (book == null) return;
        syncingEditor = true;
        try {
            TertapDocument doc = store.documentForPage(book, book.lastPageIndex);
            int pIdx = Math.max(0, Math.min(book.lastCursorParagraphIndex, doc.getParagraphCount() - 1));
            int linearCursor = doc.paragraphStart(pIdx) +
                Math.max(0, Math.min(book.lastCursorOffset, doc.paragraph(pIdx).getLength()));
            editorView.setReadOnly(book.status == Status.COMPLETED);
            editorView.setHyphenationEnabled(hyphens);
            editorView.setFontState(fontState());
            editorView.bindDocument(doc, linearCursor, initialScrollYPx, currentPageFormats());
            recountWords();
        } finally {
            syncingEditor = false;
        }
    }

    private void syncBookPageFromDocument(TertapDocument doc, int cursorOffset) {
        if (book == null) return;
        List<Paragraph> existing = book.page().lines;
        List<Paragraph> updated = new ArrayList<>(doc.getParagraphCount());
        for (int i = 0; i < doc.getParagraphCount(); i++) {
            StyledParagraph sp = doc.paragraph(i);
            Align align = i < existing.size() ? existing.get(i).align : Align.J;
            boolean indent = i < existing.size() && existing.get(i).indent;
            updated.add(new Paragraph(sp.getText(), align, indent));
        }
        if (updated.isEmpty()) updated.add(new Paragraph(""));
        existing.clear();
        existing.addAll(updated);
        updateBookCursorFromOffset(doc, cursorOffset);
        recountWords();
    }

    private void updateBookCursorFromOffset(TertapDocument doc, int cursorOffset) {
        if (book == null || doc == null) return;
        int clamped = Math.max(0, Math.min(cursorOffset, doc.getLength()));
        int pIdx = doc.paragraphIndexAt(clamped);
        int local = clamped - doc.paragraphStart(pIdx);
        book.position(book.lastPageIndex, pIdx, local);
    }

    void status() {
        statusTitle.setVisibility(book == null ? View.GONE : View.VISIBLE);
        if (book == null) {
            strip.setText("~/tertap · Komutlar için tuşları sağa kaydırın");
            if (bar != null) bar.highlight(null);
        } else {
            statusTitle.setText("~/" + book.title.toLowerCase(TR).replace(' ', '-'));
            String page = " · Sayfa " + (book.lastPageIndex + 1) + "/" + book.pages.size();
            strip.setText(page + (book.status == Status.COMPLETED ?
                " · Tamamlandı · düzenlemek için \"devam\"" :
                " · " + words() + " kelime · " + Math.round(size) + "pt · " + saves.state));
            if (bar != null) bar.highlight(book.page().lines.get(book.lastCursorParagraphIndex));
        }
        if (feedbackText != null && android.os.SystemClock.uptimeMillis() < feedbackUntil) {
            strip.setText(feedbackText);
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
        if (editorView != null) editorView.finishComposingAndBlur();
        book = null;
        totalWords = 0;
        saves.bind(null);
        prefs.edit().remove("open").apply();
        store.sessions().setLastDocumentId(null);
        syncingEditor = true;
        try {
            editorView.bindDocument(new TertapDocument(), 0, 0f);
        } finally {
            syncingEditor = false;
        }
        editorView.setVisibility(View.GONE);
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
        editorView.setVisibility(View.VISIBLE);
        prefs.edit().putString("open", target.id).apply();
        store.sessions().setLastDocumentId(target.id);
        float savedScrollYPt = 0f;
        if (page >= 0) {
            book.position(page, row, 0);
        } else {
            DocumentSession savedSession = store.sessions().sessionFor(target.id);
            if (savedSession != null) {
                savedScrollYPt = savedSession.getScrollYPt() > 0f
                    ? savedSession.getScrollYPt()
                    : (float) savedSession.getScrollY();
            }
        }
        bindEditorToCurrentPage(savedScrollYPt);
        saves.bind(book);
        if (page >= 0) {
            saves.save(book);
        }
        status();
        if (type && book.status == Status.ACTIVE) keyboard(editorView);
        else hideKeyboard();
    }

    void resume(Book target) {
        Status previous = target.status;
        target.status = Status.ACTIVE;
        if (!saves.save(target)) { target.status = previous; return; }
        open(target, -1, 0, true);
    }

    private void pauseBook() {
        if (saves.flush()) {
            desk();
        }
    }

    void go(int index) {
        if (book == null || index < 0 || index >= book.pages.size()) return;
        if (index != book.lastPageIndex) open(book, index, 0, false);
    }

    void goClamped(int oneBasedPage) {
        if (book == null || book.pages.isEmpty()) return;
        int clamped = Math.max(1, Math.min(oneBasedPage, book.pages.size()));
        go(clamped - 1);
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
        bindEditorToCurrentPage(0f);
        saves.save(book);
        keyboard(editorView);
    }

    private void deletePage() {
        confirm("Bu sayfa silinsin mi?", () -> {
            if (!saves.flush()) return;
            book.pages.remove(book.lastPageIndex);
            if (book.pages.isEmpty()) book.pages.add(new Page());
            book.position(book.lastPageIndex, 0, 0);
            bindEditorToCurrentPage(0f);
            saves.save(book);
        });
    }

    FontState fontState() {
        return new FontState(fontMode, size, true, TertapTypography.DEFAULT_WDTH);
    }

    void setFontMode(FontMode mode) {
        if (mode == null) return;
        fontMode = mode;
        prefs.edit().putString("fontMode", fontMode.getId()).apply();
        if (editorView != null) editorView.setFontState(fontState());
        status();
    }

    /** Single source of truth for Layer 5 `Harf esnekliği` (used by both settings UI and `esneklik` command). */
    void setLetterFlex(boolean enabled) {
        letterFlex = enabled;
        prefs.edit().putBoolean(PREF_LETTER_FLEX, letterFlex).apply();
        if (editorView != null) editorView.setMicroTypographyEnabled(letterFlex);
        status();
    }

    /** Single source of truth for Turkish hyphenation (used by both settings UI and `tireleme` command). */
    void setHyphens(boolean enabled) {
        hyphens = enabled;
        prefs.edit().putBoolean(PREF_HYPHENS, hyphens).apply();
        if (editorView != null) editorView.setHyphenationEnabled(hyphens);
        status();
    }

    /** Single source of truth for Layer 8 automatic Turkish typographic punctuation (`noktalama` command). */
    void setSmartPunctuation(boolean enabled) {
        smartPunctuation = enabled;
        prefs.edit().putBoolean(PREF_SMART_PUNCTUATION, smartPunctuation).apply();
        if (editorView != null) editorView.setSmartPunctuationEnabled(smartPunctuation);
        feedback(smartPunctuation ? "noktalama açık" : "noktalama kapalı", false);
    }

    void zoom(float value, boolean enabled) {
        size = Math.max(10f, Math.min(32f, value));
        boolean hyphensChanged = hyphens != enabled;
        hyphens = enabled;
        if (hyphensChanged) {
            prefs.edit().putBoolean(PREF_HYPHENS, hyphens).apply();
        }
        if (editorView != null) {
            editorView.setHyphenationEnabled(hyphens);
            editorView.setFontState(fontState());
        }
        status();
        strip.removeCallbacks(savePrefs);
        strip.postDelayed(savePrefs, 250);
    }

    private final Runnable savePrefs = () -> prefs.edit()
        .putFloat("size", size).putBoolean(PREF_HYPHENS, hyphens)
        .putBoolean(PREF_LETTER_FLEX, letterFlex)
        .putString("fontMode", fontMode.getId()).apply();

    private boolean locked() {
        if (book.status != Status.COMPLETED) return false;
        feedback("Düzenlemek için 'devam' yaz", true);
        return true;
    }

    void key(int index) {
        TertapKeyAction item = bar.at(index);
        if (book == null && item != TertapKeyAction.COMMAND) { note("Önce kitap açın"); return; }
        if (item.edits && locked()) return;
        item.action.run(this);
    }

    void editorUndo(boolean redo) {
        if (redo) editorView.performRedo();
        else editorView.performUndo();
    }

    void editorInsert(String value) {
        if ("\"".equals(value) && editorView.getImeController().getHasSelection()) {
            String sel = editorView.getImeController().getSelectedText();
            if (sel != null) {
                editorView.insertProgrammatically("\"" + sel + "\"");
                return;
            }
        }
        editorView.insertProgrammatically(value);
    }

    void editorSubheading() {
        TertapDocument doc = editorView.getDocument();
        int cur = editorView.getCursorOffset();
        int pIdx = doc.paragraphIndexAt(cur);
        int base = doc.paragraphStart(pIdx);
        String old = doc.paragraph(pIdx).getText();
        String next = TertapKeyAction.toggleHeading(old);
        int newCursor = Math.max(base, cur + next.length() - old.length());
        doc.replace(base, base + old.length(), next);
        editorView.getImeController().moveCursorExternally(newCursor);
        editorView.onDocumentChanged(true);
    }

    void editorFormat(Align align) {
        int row = book.lastCursorParagraphIndex;
        Paragraph p = book.page().lines.get(row);
        Paragraph next = align == null ? new Paragraph(p.text, p.align, !p.indent) :
            new Paragraph(p.text, align, p.indent);
        book.page().lines.set(row, next);
        if (editorView != null) editorView.setParagraphFormats(currentPageFormats());
        dirty();
    }

    void editorDivider() {
        TertapDocument doc = editorView.getDocument();
        int cur = editorView.getCursorOffset();
        int pIdx = doc.paragraphIndexAt(cur);
        int base = doc.paragraphStart(pIdx);
        String line = doc.paragraph(pIdx).getText();
        if (line.trim().isEmpty()) {
            doc.replace(base, base + line.length(), "---\n");
            editorView.getImeController().moveCursorExternally(base + 4);
        } else {
            int end = base + line.length();
            doc.insert(end, "\n---\n");
            editorView.getImeController().moveCursorExternally(end + 5);
        }
        editorView.onDocumentChanged(true);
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
        CheckBox flexCheck = new CheckBox(box.getContext());
        flexCheck.setText("Harf esnekliği");
        flexCheck.setTextColor(Color.WHITE);
        flexCheck.setChecked(letterFlex);
        box.addView(label);
        box.addView(slider, -1, -2);
        box.addView(check);
        box.addView(flexCheck);
        EditText author = field(box, "Varsayılan yazar adı", prefs.getString("defaultAuthor", ""));
        box.addView(library.label("Yazı tipi", 14));
        RadioGroup fontChoices = new RadioGroup(box.getContext());
        final FontMode[] selectedFont = {fontMode};
        for (FontMode mode : FontMode.values()) {
            RadioButton radio = new RadioButton(box.getContext());
            radio.setId(View.generateViewId());
            radio.setTextColor(Color.WHITE);
            radio.setTypeface(android.graphics.Typeface.MONOSPACE);
            radio.setText(mode.getId() + "  (" + mode.getLabel() + ")");
            fontChoices.addView(radio);
            radio.setChecked(mode == fontMode);
            radio.setOnClickListener(v -> selectedFont[0] = mode);
        }
        box.addView(fontChoices);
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
            prefs.edit().putString("defaultAuthor", TurkishTextRules.nfc(author.getText().toString().trim())).apply();
            if (selectedFont[0] != fontMode) setFontMode(selectedFont[0]);
            if (flexCheck.isChecked() != letterFlex) setLetterFlex(flexCheck.isChecked());
            zoom(slider.getProgress() + 10, check.isChecked());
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
            chars += Graphemes.count(p.text);
        message(book.title, "Yazar • " + (book.author.isEmpty() ? "—" : book.author) + "\n" + (book.status == Status.ACTIVE ? "Etkin" : "Tamamlandı ✓") +
            "\n" + book.pages.size() + " sayfa · " + words() + " kelime\n" + chars +
            " karakter\nYaklaşık " + ((words() + 249) / 250) + " roman sayfası\nSon kayıt " +
            java.text.DateFormat.getDateTimeInstance().format(new Date(book.updatedAt)));
    }

    void showCommandGuide() {
        hideKeyboard();
        if (activeGuideSheet != null && activeGuideSheet.isShowing()) {
            activeGuideSheet.dismiss();
        }
        CommandGuideSheet sheet = new CommandGuideSheet(this, fillText -> {
            if (bar != null) bar.prefillCommand(fillText);
        });
        sheet.setOnDismissListener(d -> {
            if (activeGuideSheet == sheet) activeGuideSheet = null;
        });
        activeGuideSheet = sheet;
        sheet.show();
    }

    private void showBookList() {
        List<Book> all = library.all();
        if (all.isEmpty()) {
            message("Kitaplar", "Kayıtlı kitap yok.\nYeni kitap için: yeni <ad>");
            return;
        }
        String[] labels = new String[all.size()];
        for (int i = 0; i < all.size(); i++) {
            Book b = all.get(i);
            labels[i] = (b == book ? "▸ " : "") + (b.status == Status.COMPLETED ? "✓ " : "") + b.title;
        }
        dialog("Kitaplar").setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int index, View old, ViewGroup parent) {
                return library.label(labels[index], 14);
            }
        }, (d, which) -> open(all.get(which), -1, 0, false)).show();
    }

    private void showPageList() {
        int count = book.pages.size();
        String[] labels = new String[count];
        for (int i = 0; i < count; i++) {
            String preview = "";
            for (Paragraph p : book.pages.get(i).lines) {
                String t = p.text.trim();
                if (!t.isEmpty()) { preview = t.length() > 28 ? t.substring(0, 28) + "…" : t; break; }
            }
            String prefix = i == book.lastPageIndex ? "▸ " : "";
            labels[i] = prefix + "Sayfa " + (i + 1) + (preview.isEmpty() ? "" : "  · " + preview);
        }
        dialog("Sayfalar (" + count + ")").setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int index, View old, ViewGroup parent) {
                return library.label(labels[index], 14);
            }
        }, (d, which) -> go(which)).show();
    }

    private static final class ChapterRef {
        final int page;
        final int row;
        final String title;
        ChapterRef(int page, int row, String title) {
            this.page = page;
            this.row = row;
            this.title = title;
        }
    }

    private List<ChapterRef> collectChapters(Book target) {
        List<ChapterRef> out = new ArrayList<>();
        if (target == null) return out;
        for (int i = 0; i < target.pages.size(); i++) {
            List<Paragraph> lines = target.pages.get(i).lines;
            for (int j = 0; j < lines.size(); j++) {
                Paragraph p = lines.get(j);
                if (p.type == Type.H1) {
                    String title = p.text.length() > 2 ? p.text.substring(2).trim() : "";
                    out.add(new ChapterRef(i, j, title));
                }
            }
        }
        return out;
    }

    private void showChapterList() {
        List<ChapterRef> chapters = collectChapters(book);
        if (chapters.isEmpty()) {
            message("Bölümler", "Bu kitapta henüz # BLM başlığı yok.");
            return;
        }
        String[] labels = new String[chapters.size()];
        for (int i = 0; i < chapters.size(); i++) {
            ChapterRef ch = chapters.get(i);
            labels[i] = "# " + (ch.title.isEmpty() ? "(Adsız bölüm)" : ch.title) + "  s." + (ch.page + 1);
        }
        dialog("Bölümler (" + chapters.size() + ")").setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, labels) {
            @Override public View getView(int index, View old, ViewGroup parent) {
                return library.label(labels[index], 14);
            }
        }, (d, which) -> {
            ChapterRef ch = chapters.get(which);
            open(book, ch.page, ch.row, false);
        }).show();
    }

    private boolean jumpToChapter(String rawQuery) {
        List<ChapterRef> chapters = collectChapters(book);
        String qTr = TurkishTextRules.lower(TurkishTextRules.nfc(rawQuery.trim()));
        String qFold = normalize(rawQuery.trim());
        ChapterRef exact = null, prefix = null, contains = null;
        for (ChapterRef ch : chapters) {
            String tTr = TurkishTextRules.lower(TurkishTextRules.nfc(ch.title));
            String tFold = normalize(ch.title);
            if (tTr.equals(qTr) || tFold.equals(qFold)) { exact = ch; break; }
            if (prefix == null && (tTr.startsWith(qTr) || tFold.startsWith(qFold))) prefix = ch;
            if (contains == null && (tTr.contains(qTr) || tFold.contains(qFold))) contains = ch;
        }
        ChapterRef match = exact != null ? exact : (prefix != null ? prefix : contains);
        if (match == null) return false;
        open(book, match.page, match.row, false);
        return true;
    }

    private static boolean isQuoteChar(char c) {
        return c == '"' || c == '\'' || c == '“' || c == '”' || c == '‘' || c == '’' || c == '«' || c == '»';
    }

    /** Strips accidental leading/trailing straight or curly quotes around a command or argument. */
    static String stripWrappingQuotes(String raw) {
        if (raw == null) return "";
        String s = TurkishTextRules.nfc(raw).trim();
        while (s.length() >= 2 && isQuoteChar(s.charAt(0)) && isQuoteChar(s.charAt(s.length() - 1))) {
            s = s.substring(1, s.length() - 1).trim();
        }
        while (!s.isEmpty() && isQuoteChar(s.charAt(0))) {
            s = s.substring(1).trim();
        }
        while (!s.isEmpty() && isQuoteChar(s.charAt(s.length() - 1))) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }

    static String normalize(String word) {
        return TertapCommandRegistry.fold(word);
    }

    private static FontMode parseFontModeArg(String rawArg) {
        String norm = normalize(rawArg);
        if (norm.equals("kitap")) return FontMode.BOOK;
        if (norm.equals("sade") || norm.equals("terminal")) return FontMode.TERMINAL;
        return FontMode.fromId(rawArg);
    }

    private static Align parseAlignArg(String rawArg) {
        String norm = normalize(rawArg);
        switch (norm) {
            case "yasli": case "j": return Align.J;
            case "sol": case "sola": case "l": return Align.L;
            case "orta": case "ortala": case "c": return Align.C;
            case "sag": case "saga": case "r": return Align.R;
            default: return null;
        }
    }

    // ------------------------------------------------------------------ Komut~$ engine

    private String pendingDeleteId;
    private String searchQuery = "";
    private boolean searchFold;
    private int searchPage = -1, searchPara = -1, searchOff = -1;

    private boolean fail(String message) {
        feedback(message, true);
        return false;
    }

    private boolean usageError(String head) {
        return fail(TertapCommandRegistry.usageMessage(head));
    }

    /**
     * Runs one `Komut~$` command. Returns false when the command was rejected (usage error, unknown
     * command, missing book…) so the command line can keep the text for correction; feedback is
     * always silent (status strip + command-line feedback row, never a Toast).
     */
    boolean command(String raw) {
        String clean = stripWrappingQuotes(raw);
        if (clean.isEmpty()) return true;
        pendingPrefill = null;
        TertapCommandRegistry.Parsed parsed = TertapCommandRegistry.parse(clean);
        String cmd = parsed.head;
        String arg = stripWrappingQuotes(parsed.arg);
        if (!cmd.equals("sil")) pendingDeleteId = null;
        if (!TertapCommandRegistry.isKnownHead(cmd)) {
            return fail("Bilinmeyen komut: " + parsed.typed + " · rehber yazın");
        }
        try {
            switch (cmd) {
                case "rehber":
                case "yardim":
                    showCommandGuide();
                    return true;
                case "kilavuz":
                    Book guide = library.guide();
                    if (guide != null) open(guide, -1, 0, false);
                    return true;
                case "yeni":
                    if (arg.isEmpty()) {
                        library.metadata(null, false);
                    } else {
                        Book created = library.createBook(arg);
                        if (created != null) open(created, -1, 0, true);
                    }
                    return true;
                case "ac":
                    if (arg.isEmpty()) {
                        showBookList();
                    } else {
                        Book found = library.findByTitle(arg);
                        if (found == null) return fail("Kitap bulunamadı: " + arg);
                        open(found, -1, 0, false);
                    }
                    return true;
                case "kitaplar":
                    showBookList();
                    return true;
                case "sil":
                    return deleteBookCommand(arg);
                case "boyut":
                case "punto":
                    int n = Integer.parseInt(arg);
                    if (n < 10 || n > 32) return usageError(cmd);
                    zoom(n, hyphens);
                    return true;
                case "yazi":
                case "font":
                    FontMode target = arg.isEmpty() ? null : parseFontModeArg(arg);
                    if (target == null) return usageError(cmd);
                    setFontMode(target);
                    return true;
                case "tireleme":
                    if (arg.isEmpty()) { setHyphens(!hyphens); return true; }
                    String option = normalize(arg);
                    if (option.equals("ac")) { setHyphens(true); return true; }
                    if (option.equals("kapat")) { setHyphens(false); return true; }
                    return usageError(cmd);
                case "esneklik":
                    if (arg.isEmpty()) { setLetterFlex(!letterFlex); return true; }
                    String flexOpt = normalize(arg);
                    if (flexOpt.equals("ac")) { setLetterFlex(true); return true; }
                    if (flexOpt.equals("kapat")) { setLetterFlex(false); return true; }
                    return usageError(cmd);
                case "noktalama":
                    if (arg.isEmpty()) { setSmartPunctuation(!smartPunctuation); return true; }
                    String punctOpt = normalize(arg);
                    if (punctOpt.equals("ac")) { setSmartPunctuation(true); return true; }
                    if (punctOpt.equals("kapat")) { setSmartPunctuation(false); return true; }
                    return usageError(cmd);
                case "ice":
                    if (arg.isEmpty() || normalize(arg).equals("aktar")) {
                        requestImportDocument();
                        return true;
                    }
                    return usageError(cmd);
                default:
                    break;
            }
            if (book == null && cmd.equals("devam")) {
                Book completed = library.latestCompleted();
                if (completed == null) return fail("Tamamlanmış kitap yok");
                resume(completed);
                return true;
            }
            if (book == null) return fail("Önce kitap açın");
            switch (cmd) {
                case "kaydet":
                    saves.flushNow();
                    feedback("Kaydedildi", false);
                    return true;
                case "kapat":
                case "duraklat":
                    pauseBook();
                    return true;
                case "bitir":
                    if (!locked()) library.metadata(book, true);
                    return true;
                case "devam":
                    resume(book);
                    return true;
                case "git":
                    goClamped(Integer.parseInt(arg));
                    return true;
                case "sayfa":
                    if (arg.isEmpty()) { showPageList(); return true; }
                    String pageOpt = normalize(arg);
                    if (pageOpt.equals("sil")) {
                        if (locked()) return false;
                        deletePage();
                        return true;
                    }
                    if (pageOpt.equals("yeni")) {
                        if (locked()) return false;
                        addPage(null);
                        return true;
                    }
                    goClamped(Integer.parseInt(arg));
                    return true;
                case "sonraki":
                case "onceki":
                    return stepPage(cmd.equals("sonraki") ? 1 : -1);
                case "bolum":
                    if (arg.isEmpty()) { showChapterList(); return true; }
                    String[] chapterParts = arg.split("\\s+", 2);
                    if (normalize(chapterParts[0]).equals("yeni")) {
                        String chapterTitle = chapterParts.length == 2 ? stripWrappingQuotes(chapterParts[1]) : "";
                        if (chapterTitle.isEmpty()) return usageError(cmd);
                        return newChapter(chapterTitle);
                    }
                    if (!jumpToChapter(arg)) return fail("Bölüm bulunamadı: " + arg);
                    return true;
                case "bul":
                    return findCommand(arg);
                case "degistir":
                    return replaceCommand(arg);
                case "hizala":
                    Align targetAlign = parseAlignArg(arg);
                    if (targetAlign == null) return usageError(cmd);
                    if (locked()) return false;
                    editorFormat(targetAlign);
                    return true;
                case "isim":
                case "ad":
                    if (arg.isEmpty()) return usageError(cmd);
                    if (library.update(book, arg, book.author, false)) {
                        library.refresh();
                        status();
                    }
                    return true;
                case "yazar":
                    if (arg.isEmpty()) return usageError(cmd);
                    library.update(book, book.title, arg, false);
                    return true;
                case "gonder":
                case "paylas":
                    return handleShareCommand(cmd, arg);
                case "disa":
                    return handleExportCommand(cmd, arg);
                case "bilgi":
                case "istatistik":
                    info();
                    return true;
                default:
                    return fail("Bilinmeyen komut: " + parsed.typed + " · rehber yazın");
            }
        } catch (NumberFormatException e) {
            return usageError(cmd);
        }
    }

    private boolean handleShareCommand(String cmd, String arg) {
        if (arg.isEmpty()) { shareTertap(book); return true; }
        String[] tokens = arg.trim().split("\\s+");
        String fmt = normalize(tokens[0]);
        if (tokens.length == 1) {
            if (fmt.equals("tertap")) { shareTertap(book); return true; }
            if (fmt.equals("txt")) { shareTxt(book); return true; }
            if (fmt.equals("pdf")) { sharePdf(book); return true; }
            if (fmt.equals("png")) return sharePng(book, null);
            return usageError(cmd);
        }
        if (tokens.length == 2 && fmt.equals("png")) {
            int pageNo = Integer.parseInt(tokens[1]);
            return sharePng(book, pageNo);
        }
        return usageError(cmd);
    }

    private boolean handleExportCommand(String cmd, String arg) {
        if (arg.isEmpty()) { requestExportDocument(book); return true; }
        String[] rawTokens = arg.trim().split("\\s+");
        int idx = 0;
        if (normalize(rawTokens[0]).equals("aktar")) {
            idx = 1;
        } else {
            return usageError(cmd);
        }
        int remaining = rawTokens.length - idx;
        if (remaining == 0) { requestExportDocument(book); return true; }
        String fmt = normalize(rawTokens[idx]);
        if (remaining == 1) {
            if (fmt.equals("tertap")) { requestExportDocument(book); return true; }
            if (fmt.equals("pdf")) { requestExportPdf(book); return true; }
            if (fmt.equals("png")) return requestExportPng(book, null);
            return usageError(cmd);
        }
        if (remaining == 2 && fmt.equals("png")) {
            int pageNo = Integer.parseInt(rawTokens[idx + 1]);
            return requestExportPng(book, pageNo);
        }
        return usageError(cmd);
    }

    private boolean stepPage(int delta) {
        int next = book.lastPageIndex + delta;
        if (next < 0) { feedback("İlk sayfadasın", false); return true; }
        if (next >= book.pages.size()) { feedback("Son sayfadasın", false); return true; }
        go(next);
        return true;
    }

    /** Re-binds the editor to the (already mutated) current page, keeping scroll, then autosaves. */
    private void rebindAfterBookEdit(boolean keepScroll) {
        bindEditorToCurrentPage(keepScroll && editorView != null ? editorView.getScrollYPx() : 0f);
        if (editorView != null) editorView.post(() -> editorView.ensureCursorVisible());
        dirty();
    }

    private boolean newChapter(String title) {
        if (locked()) return false;
        List<Paragraph> lines = book.page().lines;
        int row = Math.max(0, Math.min(book.lastCursorParagraphIndex, lines.size() - 1));
        Paragraph heading = new Paragraph("# " + title, Align.C, false);
        int at;
        if (lines.get(row).text.trim().isEmpty()) {
            lines.set(row, heading);
            at = row;
        } else {
            lines.add(row + 1, heading);
            at = row + 1;
        }
        if (at == lines.size() - 1) lines.add(new Paragraph(""));
        book.position(book.lastPageIndex, at + 1, 0);
        rebindAfterBookEdit(false);
        feedback("Bölüm eklendi: " + title, false);
        return true;
    }

    /** Moves the caret to a (page, paragraph, offset) inside the open book and scrolls it into view. */
    private void jumpTo(int page, int para, int offset) {
        boolean samePage = page == book.lastPageIndex;
        if (!samePage) open(book, page, para, false);
        book.position(page, para, offset);
        bindEditorToCurrentPage(samePage && editorView != null ? editorView.getScrollYPx() : 0f);
        if (editorView != null) editorView.post(() -> editorView.ensureCursorVisible());
        status();
    }

    private static String searchKey(String text, boolean fold) {
        String lower = TertapCommandRegistry.lowerTr(text);
        return fold ? TertapCommandRegistry.foldChars(lower) : lower;
    }

    private boolean findCommand(String arg) {
        boolean again = arg.isEmpty();
        if (again && searchQuery.isEmpty()) return usageError("bul");
        String query = again ? searchQuery : TurkishTextRules.nfc(arg);
        int page = book.lastPageIndex, para = book.lastCursorParagraphIndex, off = book.lastCursorOffset;
        if (again && searchPage >= 0 && searchPage == page && searchPara == para && searchOff == off) {
            off = off + 1;
        }
        boolean mode = again ? searchFold : false;
        int[] hit = searchBook(searchKey(query, mode), mode, page, para, off);
        if (hit == null && !again) {
            mode = true;
            hit = searchBook(searchKey(query, true), true, page, para, off);
        }
        if (hit == null) return fail("Bulunamadı: " + query);
        searchQuery = query;
        searchFold = mode;
        searchPage = hit[0];
        searchPara = hit[1];
        searchOff = hit[2];
        jumpTo(hit[0], hit[1], hit[2]);
        feedback("bul «" + query + "» · sayfa " + (hit[0] + 1) + " · tekrar için: bul", false);
        return true;
    }

    private int[] searchBook(String needle, boolean fold, int startPage, int startPara, int startOff) {
        if (needle.isEmpty()) return null;
        List<int[]> order = new ArrayList<>();
        for (int i = 0; i < book.pages.size(); i++) {
            int count = book.pages.get(i).lines.size();
            for (int j = 0; j < count; j++) order.add(new int[]{i, j});
        }
        int start = 0;
        for (int k = 0; k < order.size(); k++) {
            if (order.get(k)[0] == startPage && order.get(k)[1] == startPara) { start = k; break; }
        }
        for (int step = 0; step <= order.size(); step++) {
            int[] at = order.get((start + step) % order.size());
            String text = searchKey(book.pages.get(at[0]).lines.get(at[1]).text, fold);
            int from = step == 0 ? Math.min(startOff, text.length()) : 0;
            int idx = text.indexOf(needle, from);
            if (idx >= 0) return new int[]{at[0], at[1], idx};
        }
        return null;
    }

    private boolean replaceCommand(String arg) {
        int gt = arg.indexOf('>');
        if (gt < 0) return usageError("degistir");
        String oldText = TurkishTextRules.nfc(stripWrappingQuotes(arg.substring(0, gt)));
        String newText = TurkishTextRules.nfc(stripWrappingQuotes(arg.substring(gt + 1)));
        if (oldText.isEmpty()) return usageError("degistir");
        if (locked()) return false;
        boolean fold = false;
        int count = countOccurrences(oldText, fold);
        if (count == 0) {
            fold = true;
            count = countOccurrences(oldText, true);
        }
        if (count == 0) return fail("Eşleşme yok: " + oldText);
        String needle = searchKey(oldText, fold);
        for (Page page : book.pages) {
            List<Paragraph> lines = page.lines;
            for (int i = 0; i < lines.size(); i++) {
                Paragraph p = lines.get(i);
                String key = searchKey(p.text, fold);
                if (!key.contains(needle)) continue;
                StringBuilder out = new StringBuilder();
                int pos = 0, idx;
                while ((idx = key.indexOf(needle, pos)) >= 0) {
                    out.append(p.text, pos, idx).append(newText);
                    pos = idx + needle.length();
                }
                out.append(p.text, pos, p.text.length());
                lines.set(i, new Paragraph(out.toString(), p.align, p.indent));
            }
        }
        searchPage = searchPara = searchOff = -1;
        rebindAfterBookEdit(true);
        feedback(count + " değişiklik · «" + oldText + "» → «" + newText + "»", false);
        return true;
    }

    private int countOccurrences(String oldText, boolean fold) {
        String needle = searchKey(oldText, fold);
        int count = 0;
        for (Page page : book.pages) for (Paragraph p : page.lines) {
            String key = searchKey(p.text, fold);
            int pos = 0, idx;
            while ((idx = key.indexOf(needle, pos)) >= 0) { count++; pos = idx + needle.length(); }
        }
        return count;
    }

    /** Exact (folded) title match first, then a unique prefix; never a fuzzy "contains" for deletion. */
    private Book findBookStrict(String query) {
        String q = normalize(query);
        if (q.isEmpty()) return null;
        Book prefix = null;
        int prefixCount = 0;
        for (Book b : library.all()) {
            String t = normalize(b.title);
            if (t.equals(q)) return b;
            if (t.startsWith(q)) { prefix = b; prefixCount++; }
        }
        return prefixCount == 1 ? prefix : null;
    }

    private boolean deleteBookCommand(String arg) {
        if (arg.isEmpty()) return usageError("sil");
        String title = arg;
        boolean confirm = false;
        String[] tokens = arg.split("\\s+");
        if (tokens.length >= 1 && normalize(tokens[tokens.length - 1]).equals("onayla")) {
            confirm = true;
            title = arg.substring(0, arg.length() - tokens[tokens.length - 1].length()).trim();
        }
        if (title.isEmpty()) return usageError("sil");
        Book target = findBookStrict(title);
        if (target == null) return fail("Kitap bulunamadı: " + title);
        if (!confirm || !target.id.equals(pendingDeleteId)) {
            pendingDeleteId = target.id;
            pendingPrefill = "sil " + target.title + " onayla";
            feedback("Onay için: sil " + target.title + " onayla", false);
            return true;
        }
        pendingDeleteId = null;
        if (!saves.flush()) return fail("Kaydedilemedi, silinmedi");
        String deletedTitle = target.title;
        if (target == book) {
            Book other = null;
            for (Book b : library.all()) if (b != target) { other = b; break; }
            if (other != null) open(other, -1, 0, false);
            else desk();
        }
        if (!library.deleteBook(target)) return fail("Silinemedi: " + deletedTitle);
        feedback("Silindi: " + deletedTitle, false);
        return true;
    }
}

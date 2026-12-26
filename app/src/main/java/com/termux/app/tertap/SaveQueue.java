package com.termux.app.tertap;

import android.os.Handler;
import android.os.Looper;
import com.tertap.core.storage.TertapAutoSaver;
import com.tertap.core.storage.TertapFile;
import com.tertap.core.typography.FontMode;
import java.util.concurrent.*;

/**
 * Single writer backed by Layer 2 [BookStore] / [TertapStorage]:
 * - Debounces silent auto-saves by 1.5 seconds ([TertapAutoSaver.DEFAULT_DEBOUNCE_MS]).
 * - Checks canonical `contentHash` before writing `.tertap`; if unchanged, skips disk write
 *   and leaves `updatedAt` untouched (persisting only lightweight cursor/scroll session).
 * - Guarantees immediate synchronous flush on `onPause()`, `onStop()`, and book switching.
 */
final class SaveQueue {
    private final ScheduledThreadPoolExecutor writer = new ScheduledThreadPoolExecutor(1);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BookStore store;
    private final WriterActivity owner;
    private int generation;
    private boolean pending;
    private String lastSavedBookId;
    private String lastSavedHash;
    String state = "Kaydedildi";

    SaveQueue(WriterActivity owner, BookStore store) {
        this.owner = owner;
        this.store = store;
        writer.setKeepAliveTime(2, TimeUnit.SECONDS);
        writer.allowCoreThreadTimeOut(true);
    }

    void bind(Book target) {
        if (target == null) {
            lastSavedBookId = null;
            lastSavedHash = null;
            return;
        }
        lastSavedBookId = target.id;
        lastSavedHash = store.storage().exists(target.id)
            ? store.toTertapFile(target, currentFontMode()).getContentHash()
            : null;
    }

    private FontMode currentFontMode() {
        return owner.fontMode != null ? owner.fontMode : FontMode.DEFAULT;
    }

    private float currentScrollYPt() {
        return owner.editorView != null ? owner.editorView.getScrollYPt() : 0f;
    }

    private final Runnable delayed = this::submit;

    void dirty() {
        pending = true;
        generation++;
        state = "Yazılıyor";
        main.removeCallbacks(delayed);
        main.postDelayed(delayed, TertapAutoSaver.DEFAULT_DEBOUNCE_MS);
    }

    private void submit() {
        Book target = owner.book;
        if (target == null) return;
        Book copy = target.snapshot();
        FontMode mode = currentFontMode();
        float scrollYPt = currentScrollYPt();
        TertapFile candidate = store.toTertapFile(copy, mode);
        String candidateHash = candidate.getContentHash();
        boolean unchanged = target.id.equals(lastSavedBookId) && candidateHash.equals(lastSavedHash);
        int token = generation;

        if (unchanged) {
            writer.execute(() -> {
                store.writeSession(copy, scrollYPt);
                main.post(() -> {
                    if (generation != token || owner.book != target) return;
                    pending = false;
                    state = "Kaydedildi";
                    owner.status();
                });
            });
            return;
        }

        copy.updatedAt = System.currentTimeMillis();
        writer.execute(() -> {
            boolean saved = write(copy, mode, scrollYPt);
            main.post(() -> {
                if (generation != token || owner.book != target) return;
                pending = !saved;
                state = saved ? "Kaydedildi" : "Kayıt hatası";
                if (saved) {
                    target.updatedAt = copy.updatedAt;
                    lastSavedBookId = target.id;
                    lastSavedHash = candidateHash;
                } else {
                    owner.note("Kaydedilemedi. Depolama alanını kontrol edin.");
                }
                owner.status();
            });
        });
    }

    private boolean write(Book book, FontMode mode, float scrollYPt) {
        try {
            store.write(book, mode, scrollYPt);
            return true;
        } catch (Exception ex) {
            android.util.Log.e("Tertap", "Kayıt başarısız", ex);
            return false;
        }
    }

    boolean flushNow() {
        return flush();
    }

    boolean flush() {
        Book target = owner.book;
        if (target == null) return true;
        float scrollYPt = currentScrollYPt();
        if (!pending) {
            store.writeSession(target, scrollYPt);
            return true;
        }
        FontMode mode = currentFontMode();
        String candidateHash = store.toTertapFile(target, mode).getContentHash();
        boolean unchanged = target.id.equals(lastSavedBookId) && candidateHash.equals(lastSavedHash);
        if (unchanged) {
            main.removeCallbacks(delayed);
            generation++;
            store.writeSession(target, scrollYPt);
            pending = false;
            state = "Kaydedildi";
            owner.status();
            return true;
        }
        return save(target);
    }

    boolean save(Book target) {
        boolean active = target == owner.book;
        if (active) {
            main.removeCallbacks(delayed);
            generation++;
        }
        FontMode mode = currentFontMode();
        float scrollYPt = active ? currentScrollYPt() : 0f;
        long previous = target.updatedAt;
        target.updatedAt = System.currentTimeMillis();
        boolean ok = false;
        try {
            ok = writer.submit(() -> write(target, mode, scrollYPt)).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            android.util.Log.e("Tertap", "Kayıt başarısız", exOrNull(e));
        }
        if (!ok) {
            target.updatedAt = previous;
            owner.note("Kaydedilemedi. Depolama alanını kontrol edin.");
        } else if (active) {
            lastSavedBookId = target.id;
            lastSavedHash = store.toTertapFile(target, mode).getContentHash();
        }
        if (active) {
            pending = !ok;
            state = ok ? "Kaydedildi" : "Kayıt hatası";
            owner.status();
        }
        return ok;
    }

    private static Throwable exOrNull(ExecutionException e) {
        return e.getCause() != null ? e.getCause() : e;
    }

    void shutdown() {
        generation++;
        main.removeCallbacksAndMessages(null);
        writer.shutdown();
    }
}

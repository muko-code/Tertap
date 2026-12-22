package com.termux.app.tertap;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.*;

/** Single writer: a delayed snapshot must never overwrite a newer explicit save. */
final class SaveQueue {
    private final ScheduledThreadPoolExecutor writer = new ScheduledThreadPoolExecutor(1);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BookStore store;
    private final WriterActivity owner;
    private int generation;
    private boolean pending;
    String state = "Kaydedildi";

    SaveQueue(WriterActivity owner, BookStore store) {
        this.owner = owner;
        this.store = store;
        writer.setKeepAliveTime(2, TimeUnit.SECONDS);
        writer.allowCoreThreadTimeOut(true);
    }

    private final Runnable delayed = this::submit;
    void dirty() {
        pending = true;
        generation++;
        state = "Yazılıyor";
        main.removeCallbacks(delayed);
        main.postDelayed(delayed, 500);
    }

    private void submit() {
        Book target = owner.book;
        Book copy = target.snapshot();
        copy.updatedAt = System.currentTimeMillis();
        int token = generation;
        writer.execute(() -> {
            boolean saved = write(copy);
            main.post(() -> {
                if (generation != token || owner.book != target) return;
                pending = !saved;
                state = saved ? "Kaydedildi" : "Kayıt hatası";
                if (saved) target.updatedAt = copy.updatedAt;
                else owner.note("Kaydedilemedi. Depolama alanını kontrol edin.");
                owner.status();
            });
        });
    }

    private boolean write(Book book) {
        try {
            store.write(book);
            return true;
        } catch (Exception ex) {
            android.util.Log.e("Tertap", "Kayıt başarısız", ex);
            return false;
        }
    }

    boolean flush() {
        if (!pending || owner.book == null) return true;
        return save(owner.book);
    }

    boolean save(Book target) {
        boolean active = target == owner.book;
        if (active) {
            main.removeCallbacks(delayed);
            generation++;
        }
        long previous = target.updatedAt;
        target.updatedAt = System.currentTimeMillis();
        boolean ok = false;
        try {
            ok = writer.submit(() -> write(target)).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException e) {
            android.util.Log.e("Tertap", "Kayıt başarısız", e);
        }
        if (!ok) {
            target.updatedAt = previous;
            owner.note("Kaydedilemedi. Depolama alanını kontrol edin.");
        }
        if (active) {
            pending = !ok;
            state = ok ? "Kaydedildi" : "Kayıt hatası";
            owner.status();
        }
        return ok;
    }

    void shutdown() {
        generation++;
        main.removeCallbacksAndMessages(null);
        writer.shutdown();
    }
}

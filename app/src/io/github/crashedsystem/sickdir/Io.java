package io.github.crashedsystem.sickdir;

import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Off-main-thread work with the result delivered back on the UI thread.
 *
 * <p>Two pools on purpose: listings and searches run in parallel because the user scrolls
 * into a new folder while a search is still running, but disk-mutating operations (delete,
 * move, rename) go on a single-threaded queue so two of them can never race on the same
 * folder.
 */
final class Io {

    interface Then<T> {
        void ok(T value);
    }

    interface Fail {
        void fail(Throwable error);
    }

    private static final ExecutorService READ = Executors.newFixedThreadPool(4);
    private static final ExecutorService WRITE = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Io() {
    }

    @FunctionalInterface
    interface Work<T> {
        T run() throws Exception;
    }

    static <T> void read(Work<T> work, Then<T> then, Fail fail) {
        run(READ, work, then, fail);
    }

    static <T> void write(Work<T> work, Then<T> then, Fail fail) {
        run(WRITE, work, then, fail);
    }

    private static <T> void run(ExecutorService pool, Work<T> work, Then<T> then, Fail fail) {
        pool.execute(() -> {
            try {
                T value = work.run();
                if (then != null) {
                    MAIN.post(() -> then.ok(value));
                }
            } catch (Throwable t) {
                if (fail != null) {
                    MAIN.post(() -> fail.fail(t));
                }
            }
        });
    }

    /** Post to the UI thread without a result, for callbacks that are already on a worker. */
    static void ui(Runnable r) {
        MAIN.post(r);
    }
}

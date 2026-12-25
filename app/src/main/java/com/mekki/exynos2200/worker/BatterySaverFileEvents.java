package com.mekki.exynos2200.worker;

import android.os.FileObserver;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

final class BatterySaverFileEvents implements AutoCloseable {
    private static final String DOCUMENT = "settings_global.xml";
    private static final int UPDATES = FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.DELETE;
    private static final int ENDED = FileObserver.DELETE_SELF | FileObserver.MOVE_SELF;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final FileObserver observer;
    private volatile boolean ended;

    @android.annotation.SuppressLint("BlockedPrivateApi")
    BatterySaverFileEvents(Runnable changed) throws IOException {
        Objects.requireNonNull(changed);
        Path document = Paths.get("/data/system/users/0").resolve(DOCUMENT);
        if (!Files.isDirectory(document.getParent(), LinkOption.NOFOLLOW_LINKS) ||
                !Files.isRegularFile(document, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(document))
            throw new IOException("Battery Saver event source unavailable");
        observer = new FileObserver(document.getParent().toFile(), UPDATES | ENDED) {
            @Override public void onEvent(int event, String name) {
                if (closed.get()) return;
                if (directoryEnded(event)) ended = true;
                if (ended || settingChanged(event, name)) changed.run();
            }
        };
        try {
            observer.startWatching();
            Field field = FileObserver.class.getDeclaredField("mDescriptors");
            field.setAccessible(true);
            Object descriptors = field.get(observer);
            if (!(descriptors instanceof int[]) || !registered((int[]) descriptors))
                throw new IOException("Battery Saver event watch was not registered");
        } catch (Exception failure) {
            observer.stopWatching();
            if (failure instanceof IOException) throw (IOException) failure;
            throw new IOException("Battery Saver event registration unavailable", failure);
        }
    }

    static boolean settingChanged(int event, String name) {
        return DOCUMENT.equals(name) && (event & UPDATES) != 0;
    }
    static boolean directoryEnded(int event) { return (event & ENDED) != 0; }
    static boolean registered(int[] descriptors) {
        return descriptors != null && descriptors.length == 1 && descriptors[0] >= 0;
    }
    boolean healthy() { return !closed.get() && !ended; }
    @Override public void close() {
        if (closed.compareAndSet(false, true)) observer.stopWatching();
    }
}

package jp.xz.music;

import android.content.*;
import android.database.ContentObserver;
import android.os.Handler;
import android.provider.MediaStore;
import java.io.File;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** A single process-wide reader survives rotation. A change invalidates the next read, not playback. */
final class LibraryCache {
    private static final ExecutorService io = new ThreadPoolExecutor(
            0, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    private static final AtomicInteger changes = new AtomicInteger();
    private static boolean observing;
    private static SoftReference<Library> cached = new SoftReference<>(null);
    private static String lastKey;

    private static void observe(Context app, Handler main) {
        if (observing) return;
        try {
            app.getContentResolver().registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    true, new ContentObserver(main) {
                        @Override public void onChange(boolean selfChange) { changes.incrementAndGet(); }
                    });
            IntentFilter media = new IntentFilter();
            media.addAction(Intent.ACTION_MEDIA_MOUNTED);
            media.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
            media.addAction(Intent.ACTION_MEDIA_EJECT);
            media.addAction(Intent.ACTION_MEDIA_REMOVED);
            media.addDataScheme("file");
            app.registerReceiver(new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) { changes.incrementAndGet(); }
            }, media);
            observing = true;
        } catch (SecurityException denied) {
            // If changes cannot be observed, do not reuse a stale catalog.
            changes.incrementAndGet();
        }
    }

    static void load(Home home, boolean force) {
        Context app = home.getApplicationContext();
        WeakReference<Home> target = new WeakReference<>(home);
        Handler main = home.main;
        observe(app, main);
        io.execute(() -> {
            try {
                List<File> files = Library.exportFiles(app);
                StringBuilder key = new StringBuilder().append(changes.get());
                for (File file : files) {
                    key.append('|').append(file).append(':').append(file.length()).append(':').append(file.lastModified());
                }
                String version = key.toString();
                Library library = cached.get();
                boolean fresh = force || library == null || !version.equals(lastKey);
                if (fresh) {
                    library = Library.read(app, files);
                    cached = new SoftReference<>(library);
                    lastKey = version;
                }
                deliver(main, target, library, fresh);
            } catch (RuntimeException error) {
                cached.clear();
                deliver(main, target, null, false);
            }
        });
    }

    private static void deliver(Handler main, WeakReference<Home> target, Library library, boolean fresh) {
        main.post(() -> {
            Home owner = target.get();
            if (owner != null && !owner.isDestroyed()) owner.libraryReady(library, fresh);
        });
    }
}

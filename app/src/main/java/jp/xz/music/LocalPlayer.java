package jp.xz.music;

import android.content.Context;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import java.io.*;
import java.util.concurrent.*;

/** The worker only opens the file. All MediaPlayer calls and callbacks stay on the main looper. */
final class LocalPlayer {
    interface Events {
        void prepared(LocalPlayer source);
        void complete(LocalPlayer source);
        void error(LocalPlayer source, boolean storageUnavailable);
        void seekComplete(LocalPlayer source);
    }

    private static final ExecutorService files = new ThreadPoolExecutor(
            0, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    final Playback.QueueTrack entry;
    private final Handler main;
    private final Events listener;
    private final Context context;
    private volatile boolean released;
    MediaPlayer media;
    boolean ready;
    int duration, audioSession;
    private long fileMs, mainWaitMs, setupMs, preparingAt, prepareMs;

    LocalPlayer(Context context, Handler main, Events listener, Playback.QueueTrack entry) {
        this.context = context;
        this.main = main;
        this.listener = listener;
        this.entry = entry;
    }

    void open(int sharedSession) {
        long requested = SystemClock.elapsedRealtime();
        files.execute(() -> {
            if (released) return;
            File audio = new File(entry.song.path);
            try {
                FileInputStream stream = new FileInputStream(audio);
                long opened = SystemClock.elapsedRealtime();
                fileMs = opened - requested;
                if (!released && main.post(() -> prepare(stream, sharedSession, opened))) return;
                stream.close();
            } catch (IOException | SecurityException e) {
                File dir = audio.getParentFile();
                boolean unavailable = e instanceof SecurityException || dir == null || !dir.isDirectory();
                main.post(() -> { if (!released) listener.error(this, unavailable); });
            }
        });
    }

    private void prepare(FileInputStream input, int sharedSession, long opened) {
        long begin = SystemClock.elapsedRealtime();
        mainWaitMs = begin - opened;
        try (FileInputStream source = input) {
            if (released) return;
            media = new MediaPlayer();
            if (sharedSession > 0) {
                try { media.setAudioSessionId(sharedSession); }
                catch (RuntimeException unsupported) {
                    media.release();
                    media = new MediaPlayer();
                }
            }
            media.setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK);
            media.setAudioStreamType(AudioManager.STREAM_MUSIC);
            media.setDataSource(source.getFD());
            media.setOnPreparedListener(p -> {
                if (released) return;
                prepareMs = SystemClock.elapsedRealtime() - preparingAt;
                try {
                    duration = Math.max(0, p.getDuration());
                    audioSession = p.getAudioSessionId();
                    ready = true;
                } catch (IllegalStateException failed) {
                    listener.error(this, false);
                    return;
                }
                listener.prepared(this);
            });
            media.setOnCompletionListener(p -> { if (!released) listener.complete(this); });
            media.setOnSeekCompleteListener(p -> { if (!released) listener.seekComplete(this); });
            media.setOnErrorListener((p, what, extra) -> {
                if (!released) listener.error(this, what == MediaPlayer.MEDIA_ERROR_SERVER_DIED);
                return true;
            });
            preparingAt = SystemClock.elapsedRealtime();
            setupMs = preparingAt - begin;
            media.prepareAsync();
        } catch (IOException | RuntimeException e) {
            if (!released) listener.error(this, e instanceof SecurityException);
        }
    }

    void trace(String path, long request, long focusMs, long eqMs, long startMs) {
        // For warm transitions file/setup/prepare happened before the request. No track names or paths.
        Log.d("XZPlayback", "route=" + path + " requestToStartMs=" + (SystemClock.elapsedRealtime() - request)
                + " focusMs=" + focusMs + " fileMs=" + fileMs + " mainWaitMs=" + mainWaitMs + " setupMs=" + setupMs
                + " prepareMs=" + prepareMs + " eqMs=" + eqMs + " startMs=" + startMs);
    }

    void release() {
        released = true;
        ready = false;
        if (media != null) {
            media.release();
            media = null;
        }
    }
}

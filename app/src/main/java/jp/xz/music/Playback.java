package jp.xz.music;

import android.app.*;
import android.content.*;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.media.*;
import android.media.audiofx.Equalizer;
import android.media.session.*;
import android.os.*;
import android.util.Log;
import android.widget.Toast;
import java.util.*;

public class Playback extends Service implements AudioManager.OnAudioFocusChangeListener, LocalPlayer.Events {
    private static final int NOTIFICATION_ID = 7;
    class Link extends Binder { Playback get() { return Playback.this; } }
    private final Link link = new Link();
    static final class QueueTrack {
        final Library.Song song;
        final int order;

        QueueTrack(Library.Song song, int order) {
            this.song = song;
            this.order = order;
        }
    }
    private final ArrayList<QueueTrack> queue = new ArrayList<>();
    final List<Library.Song> history = new ArrayList<>();
    private QueueTrack startedTrack;
    private boolean shuffle;
    private boolean foreground;
    int index;
    private int repeat;
    int queueSize() { return queue.size(); }
    Library.Song songAt(int at) { return queue.get(at).song; }
    private static final long PREFETCH_DELAY_MS = 1200;
    private static final long PARK_DELAY_MS = 5 * 60_000L;
    private static final int MAX_CONSECUTIVE_ERRORS = 5;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BitSet played = new BitSet();
    private final Runnable preload = this::prepareNext;
    private final Runnable checkpoint = this::saveNow;
    private final Runnable park = this::parkPlayer;
    private final Runnable saveBands = this::flushBands;
    private PlaybackStore store;
    private SharedPreferences prefs, eqPrefs;
    private SharedPreferences.Editor pendingBands;
    private boolean orderDirty, destroyed, restoring, debug, serviceStarted, untouchedRestore;
    private int orderVersion;
    private int parkedPosition, knownDuration, failures;
    private LocalPlayer active, standby;
    private boolean linked, autoAdvance, initialSeek, seeking, focusHeld, ducked, started;
    private int pendingSeek = -1;
    private long requestedAt, focusMs;
    private long lastHookTime;
    private int hookCount;
    private final Runnable hookAction = this::runHookAction;
    private String route;
    private MediaSession session;
    private AudioManager audio;
    private boolean wantPlay, resumeAfterFocus;
    Equalizer eq;
    Runnable changed;
    private Bitmap artwork;
    private Covers.Request coverWork;
    private Library.Song publishedSong;
    private Bitmap publishedArtwork;
    private int publishedDuration;

    int orderVersion() { return orderVersion; }
    int repeatMode() { return repeat; }
    void setRepeatMode(int mode) {
        if (mode < 0 || mode > 2 || repeat == mode) return;
        repeat = mode;
        if (loops()) dropNext();
        if (ready()) applyLoop();
        scheduleNext();
        scheduleSave();
    }
    private boolean loops() { return repeat == 1 || repeat == 2 && queue.size() == 1; }
    private void applyLoop() {
        try {
            active.media.setLooping(loops());
            if (debug) Log.d("XZPlayback", "nativeLoop=" + loops());
        } catch (IllegalStateException unsupported) {
            // A late completion is handled by complete() without reopening the file.
        }
    }

    private void orderChanged() {
        orderDirty = true;
        orderVersion++;
        scheduleSave();
    }
    void jump(int at) {
        if(at<0 || at>=queue.size()) return;
        if(shuffle && at>index+1) {
            queue.add(index+1,queue.remove(at));
            orderChanged();
            at=index+1;
        }
        index=at;
        open(false, false, 0);
    }
    boolean moveUpcoming(int from,int to) {
        if(from<=index || to<=index || from>=queue.size() || to>=queue.size() || from==to) return false;
        queue.add(to,queue.remove(from));
        orderChanged();
        scheduleNext();
        return true;
    }
    boolean shuffleEnabled() { return shuffle; }
    private void setShuffle(boolean enabled) {
        shuffle=enabled;
        prefs.edit().putBoolean("shuffle",shuffle).apply();
    }
    void toggleShuffle() {
        setShuffle(!shuffle);
        if(!queue.isEmpty()) {
            if(shuffle) {
                // Keep played entries in order. Everything displaced goes into the shuffle.
                int write=0;
                for(int at=0;at<index;at++) {
                    if(!played.get(queue.get(at).order)) continue;
                    if(write!=at) Collections.swap(queue,write,at);
                    write++;
                }
                Collections.swap(queue,write,index);
                index=write;
                Collections.shuffle(queue.subList(index+1,queue.size()));
            } else {
                // Every occurrence has a unique original position, even for repeated songs.
                index=queue.get(index).order;
                for(int i=0;i<queue.size();i++) {
                    while(queue.get(i).order!=i) Collections.swap(queue,i,queue.get(i).order);
                }
            }
        }
        orderChanged();
        scheduleNext();
        if(changed!=null) changed.run();
    }
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        public void onReceive(Context c,Intent i) { pause(); }
    };
    @Override public void onCreate() {
        super.onCreate();
        debug = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        prefs = getSharedPreferences("playback", MODE_PRIVATE);
        eqPrefs = getSharedPreferences("eq", MODE_PRIVATE);
        shuffle = prefs.getBoolean("shuffle", false);
        store = new PlaybackStore(this, main);
        store.loadHistory(prefs, previous -> {
            if (destroyed || previous.isEmpty()) return;
            history.addAll(0, previous);
            int excess = history.size() - PlaybackStore.HISTORY_LIMIT;
            if (excess > 0) history.subList(0, excess).clear();
            if (changed != null) changed.run();
        });
        audio = (AudioManager)getSystemService(AUDIO_SERVICE);
        registerReceiver(noisy,new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        session = new MediaSession(this,"XZ Music");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            public void onPlay() { resume(); }
            public void onPause() { pause(); }
            public void onSkipToNext() { step(1); }
            public void onSkipToPrevious() { step(-1); }
            public void onSeekTo(long ms) { seek((int)ms); }
            public void onStop() { finishQueue(); }
            @Override public boolean onMediaButtonEvent(android.content.Intent mediaButtonIntent) {
                android.view.KeyEvent event = mediaButtonIntent.getParcelableExtra(android.content.Intent.EXTRA_KEY_EVENT);
                if (event != null && debug) Log.d("XZPlayback", "mediaButton key=" + event.getKeyCode() + " action=" + event.getAction());
                if (event != null && event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                    int key = event.getKeyCode();
                    if (key == android.view.KeyEvent.KEYCODE_HEADSETHOOK) {
                        long now = SystemClock.elapsedRealtime();
                        if (now - lastHookTime > 500) hookCount = 0;
                        hookCount++;
                        lastHookTime = now;
                        main.removeCallbacks(hookAction);
                        main.postDelayed(hookAction, 500);
                        return true;
                    }
                    if (key == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                        toggle();
                        return true;
                    }
                    if (key == android.view.KeyEvent.KEYCODE_MEDIA_NEXT) { step(1); return true; }
                    if (key == android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS) { step(-1); return true; }
                }
                return super.onMediaButtonEvent(mediaButtonIntent);
            }
        });
        session.setSessionActivity(openApp());
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("music","音楽再生",NotificationManager.IMPORTANCE_LOW);
            ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).createNotificationChannel(ch);
        }
    }
    PendingIntent openApp() {
        return PendingIntent.getActivity(this,0,new Intent(this,Home.class),PendingIntent.FLAG_IMMUTABLE);
    }
    PendingIntent command(String action) {
        return PendingIntent.getService(this,0,new Intent(this,Playback.class).setAction(action),PendingIntent.FLAG_IMMUTABLE);
    }
    @Override public IBinder onBind(Intent intent) { return link; }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        String action = intent == null ? null : intent.getAction();
        if ("toggle".equals(action)) toggle();
        if ("next".equals(action)) step(1);
        if ("prev".equals(action)) step(-1);
        if ("stop".equals(action)) finishQueue();
        return START_NOT_STICKY;
    }
    void restoreQueue(Library library) {
        if (destroyed || restoring || !queue.isEmpty() || library.songs.isEmpty()) return;
        restoring = true;
        int version = orderVersion;
        store.restore(library, saved -> {
            restoring = false;
            if (destroyed || saved == null || !queue.isEmpty() || orderVersion != version) return;
            store.accept(saved);
            queue.addAll(saved.queue);
            played.or(saved.played);
            index = saved.index;
            repeat = saved.repeat;
            shuffle = saved.shuffle;
            parkedPosition = saved.position;
            knownDuration = saved.duration;
            orderDirty = saved.changed;
            untouchedRestore = true;
            orderVersion++;
            // Do not start the service, acquire focus, post a notification or autoplay on restore.
            if (changed != null) changed.run();
        });
    }

    private void scheduleSave() {
        untouchedRestore = false;
        main.removeCallbacks(checkpoint);
        if (!queue.isEmpty()) main.postDelayed(checkpoint, 600);
    }
    private void saveNow() {
        main.removeCallbacks(checkpoint);
        if (queue.isEmpty() || untouchedRestore) return;
        if (orderDirty) {
            store.saveOrder(queue);
            orderDirty = false;
        }
        store.savePosition(index, position(), knownDuration, repeat, shuffle, played);
    }

    Library.Song current() { return queue.isEmpty() ? null : songAt(index); }
    private boolean ready() { return active != null && active.ready; }
    // isPlaying() may briefly lag behind start/pause. Do not poll the media service on UI ticks.
    boolean playing() { return started; }
    int position() {
        if (!ready() || initialSeek || seeking) return parkedPosition;
        try { return Math.max(0, active.media.getCurrentPosition()); }
        catch (IllegalStateException ended) { return parkedPosition; }
    }
    int duration() { return knownDuration; }
    int sessionId() { return ready() ? active.audioSession : 0; }
    boolean preparing() { return active != null && !active.ready && wantPlay; }
    void seek(int ms) {
        if (queue.isEmpty()) return;
        parkedPosition = Math.max(0, knownDuration > 0 ? Math.min(ms, knownDuration) : ms);
        if (ready()) {
            if (initialSeek || seeking) {
                // A seek is already in flight; update the target and apply it when the current one finishes.
                pendingSeek = parkedPosition;
                return;
            }
            seeking = true;
            pendingSeek = -1;
            active.media.seekTo(parkedPosition);
        } else {
            pendingSeek = -1;
            scheduleSave();
            if (publishedSong != null) publish();
        }
    }

    void play(List<Library.Song> songs,int at) {
        if (at < 0 || at >= songs.size()) return;
        queue.clear();
        played.clear();
        queue.ensureCapacity(songs.size());
        for(int i=0;i<songs.size();i++) queue.add(new QueueTrack(songs.get(i),i));
        index = at;
        if(shuffle) {
            Collections.swap(queue,0,at);
            Collections.shuffle(queue.subList(1,queue.size()));
            index=0;
        }
        orderChanged();
        open(false, false, 0);
    }
    void playShuffled(List<Library.Song> songs) {
        if(songs.isEmpty()) return;
        setShuffle(true);
        play(songs,new Random().nextInt(songs.size()));
    }
    void step(int delta) {
        if (queue.isEmpty()) return;
        if (delta < 0 && position() > 3000) { seek(0); return; }
        advance(delta, false, false);
    }
    private void advance(int delta, boolean automatic, boolean completed) {
        int next = Math.floorMod(index + delta, queue.size());
        if (delta > 0 && next == 0) played.clear();
        if (shuffle && delta > 0 && next == 0 && queue.size() > 1) {
            QueueTrack last = queue.get(index);
            Collections.shuffle(queue);
            if (queue.get(0) == last) Collections.swap(queue, 0, 1);
            orderChanged();
        }
        index = next;
        open(automatic, completed, 0);
    }

    private QueueTrack upcoming() {
        if (loops() || queue.size() < 2) return null;
        if (index + 1 < queue.size()) return queue.get(index + 1);
        // The first entry of a new shuffle cycle isn't known until advance().
        return repeat == 2 && !shuffle ? queue.get(0) : null;
    }

    private void scheduleNext() {
        main.removeCallbacks(preload);
        QueueTrack target = upcoming();
        if (standby != null && standby.entry != target) dropNext();
        if (target != null && standby == null && wantPlay && ready() && !initialSeek) {
            // Rapid skips and short listens should not open a second file for every tap.
            main.postDelayed(preload, PREFETCH_DELAY_MS);
        }
    }
    private void prepareNext() {
        QueueTrack target = upcoming();
        if (target == null || standby != null || !wantPlay || !playing()) return;
        standby = new LocalPlayer(this, main, this, target);
        standby.open(sessionId());
    }
    private void unlink() {
        if (!linked) return;
        linked = false;
        if (ready()) {
            try { active.media.setNextMediaPlayer(null); }
            catch (RuntimeException ignored) { /* The old track may already be complete. */ }
        }
    }
    private void dropNext() {
        main.removeCallbacks(preload);
        unlink();
        if (standby != null) { standby.release(); standby = null; }
    }
    private void cancelArt() {
        if (coverWork != null) { coverWork.cancel(); coverWork = null; }
    }
    private boolean focus() {
        long begin = SystemClock.elapsedRealtime();
        if (!focusHeld) {
            focusHeld = audio.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                    == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }
        focusMs = SystemClock.elapsedRealtime() - begin;
        return focusHeld;
    }
    private void abandonFocus() {
        if (focusHeld || resumeAfterFocus || ducked) audio.abandonAudioFocus(this);
        focusHeld = false;
        resumeAfterFocus = false;
        ducked = false;
    }

    private void ensureStarted() {
        if (serviceStarted) return;
        startService(new Intent(this, Playback.class));
        serviceStarted = true;
    }

    private void open(boolean automatic, boolean completed, int resumePosition) {
        requestedAt = SystemClock.elapsedRealtime();
        main.removeCallbacks(park);
        main.removeCallbacks(preload);
        cancelArt();
        LocalPlayer old = active;
        QueueTrack target = queue.get(index);
        boolean reuse = standby != null && standby.entry == target;
        boolean handedOff = completed && reuse && linked;
        if (handedOff) linked = false;
        else unlink();
        if (!completed && started) old.media.pause();
        started = false;
        if (!reuse) dropNext();
        active = reuse ? standby : new LocalPlayer(this, main, this, target);
        standby = null;
        route = handedOff ? "automatic" : !reuse ? "cold" : active.ready ? "warm" : "preparing";
        if (!reuse) active.open(0);
        if (!automatic) failures = 0;
        autoAdvance = automatic;
        initialSeek = seeking = false;
        pendingSeek = -1;
        untouchedRestore = false;
        parkedPosition = resumePosition;
        knownDuration = 0;
        artwork = null;
        // A parked player can reopen the very same queue entry without finishing the listen.
        if (old != null || startedTrack != target) rememberStartedSong();
        if (old == null || !active.ready || active.audioSession <= 0 || active.audioSession != old.audioSession)
            releaseEq();
        resumeAfterFocus = false;
        wantPlay = focus();
        if (wantPlay) ensureStarted();
        if (!foreground) session.setActive(true);
        try {
            if (active.ready) becomeReady(handedOff);
            else publish();
        } finally {
            // Start a prepared replacement before releasing the old decoder.
            if (old != null) {
                long begin = SystemClock.elapsedRealtime();
                old.release();
                if (debug) Log.d("XZPlayback", "previousReleaseMs=" + (SystemClock.elapsedRealtime() - begin));
            }
        }
    }

    @Override public void prepared(LocalPlayer source) {
        if (source == active) {
            becomeReady(false);
        } else if (source == standby && ready() && wantPlay && source.entry == upcoming()) {
            try {
                if (ducked) source.media.setVolume(.2f, .2f);
                active.media.setNextMediaPlayer(source.media);
                linked = true;
            } catch (RuntimeException unsupported) {
                // Keep the prepared decoder for a manual handoff on devices without chaining.
                linked = false;
            }
        }
    }
    private void becomeReady(boolean handedOff) {
        knownDuration = active.duration;
        if (loops()) applyLoop();
        if (parkedPosition > 0 && parkedPosition < knownDuration) {
            initialSeek = true;
            active.media.seekTo(parkedPosition);
        } else if (wantPlay) {
            if (!startPlayer(handedOff)) return;
        }
        publish();
        // Opening the audio and extracting embedded art can contend for the same SD card.
        refreshCover();
        if (!wantPlay) schedulePark();
    }
    @Override public void seekComplete(LocalPlayer source) {
        if (source != active) return;
        seeking = false;
        if (pendingSeek >= 0) {
            int target = pendingSeek;
            pendingSeek = -1;
            seeking = true;
            parkedPosition = target;
            active.media.seekTo(target);
            return;
        }
        if (initialSeek) {
            initialSeek = false;
            if (wantPlay && !startPlayer(false)) return;
        }
        scheduleSave();
        publish();
    }

    private boolean startPlayer(boolean handedOff) {
        if (!ready() || !wantPlay || !focusHeld || initialSeek) return false;
        long begin = SystemClock.elapsedRealtime();
        if (eq == null && eqPrefs.getBoolean("enabled", false)) setupEq();
        long beforeStart = SystemClock.elapsedRealtime();
        try {
            if (ducked) active.media.setVolume(.2f, .2f);
            if (!handedOff) active.media.start();
        } catch (IllegalStateException failure) {
            error(active, false);
            return false;
        }
        if (debug) active.trace(route, requestedAt, focusMs, beforeStart - begin,
                SystemClock.elapsedRealtime() - beforeStart);
        played.set(active.entry.order);
        startedTrack = active.entry;
        started = true;
        scheduleSave();
        scheduleNext();
        return true;
    }

    @Override public void complete(LocalPlayer source) {
        if (source != active || !wantPlay || !focusHeld || !started) return;
        started = false;
        failures = 0;
        if (loops()) {
            // Native looping normally never reports completion. Reuse the prepared player if it does.
            main.post(() -> {
                if (source != active || !wantPlay || !focusHeld || started || !loops()) return;
                requestedAt = SystemClock.elapsedRealtime();
                route = "loop-fallback";
                focusMs = 0;
                if (startPlayer(false)) publish();
            });
        } else if (index + 1 < queue.size() || repeat == 2) {
            advance(1, true, true);
        } else {
            seek(0);
            pause();
        }
    }

    @Override public void error(LocalPlayer source, boolean storageUnavailable) {
        if (source == standby) { dropNext(); return; }
        if (source != active) return;
        boolean canSkip = !storageUnavailable && autoAdvance && wantPlay && focusHeld && !loops()
                && ++failures < Math.min(MAX_CONSECUTIVE_ERRORS, queue.size())
                && (index + 1 < queue.size() || repeat == 2);
        if (debug) Log.d("XZPlayback", "sourceFailed skip=" + canSkip);
        releasePlayer();
        parkedPosition = knownDuration = 0;
        if (canSkip) {
            if (failures == 1) toast("再生できない曲をスキップします。");
            advance(1, true, false);
        } else {
            toast("再生できません。音源の場所と形式を確認してください。");
            // Keep the selected occurrence and remaining queue. A later play command can retry.
            pause();
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    void refreshCover() {
        cancelArt();
        Library.Song song = current();
        if (song == null || !ready()) return;
        coverWork = Covers.load(this, song, 480, bitmap -> {
            if (song == current() && active != null && artwork != bitmap) {
                artwork = bitmap;
                if (publishedSong == song) notifyPlayback(song, playing() || wantPlay);
            }
        });
    }

    void toggle() { if (wantPlay || playing()) pause(); else resume(); }
    private void runHookAction() {
        if (hookCount == 1) toggle();
        else if (hookCount == 2) step(1);
        else if (hookCount >= 3) step(-1);
        hookCount = 0;
    }
    void resume() {
        if (current() == null || wantPlay) return;
        if (active == null) {
            open(false, false, parkedPosition);
            return;
        }
        requestedAt = SystemClock.elapsedRealtime();
        route = "resume";
        if (!focus()) return;
        ensureStarted();
        main.removeCallbacks(park);
        resumeAfterFocus = false;
        wantPlay = true;
        if (ready() && !initialSeek && !startPlayer(false)) return;
        publish();
    }
    private void volume(boolean reduced) {
        ducked = reduced;
        float gain = reduced ? .2f : 1f;
        if (ready()) active.media.setVolume(gain, gain);
        if (standby != null && standby.ready) standby.media.setVolume(gain, gain);
    }
    private void pausePlayer() {
        wantPlay = false;
        unlink();
        if (started) active.media.pause();
        started = false;
        dropNext();
        if (ducked) volume(false);
        schedulePark();
        saveNow();
        publish();
    }
    void pause() {
        if (active == null && publishedSong == null && !wantPlay && !resumeAfterFocus) return;
        pausePlayer();
        abandonFocus();
    }

    @Override public void onAudioFocusChange(int change) {
        if (!focusHeld && !resumeAfterFocus) return;
        if (change == AudioManager.AUDIOFOCUS_LOSS) pause();
        else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            resumeAfterFocus |= wantPlay;
            focusHeld = false;
            pausePlayer();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (focusHeld && wantPlay) volume(true);
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            if (ducked) volume(false);
            if (resumeAfterFocus) {
                focusHeld = true;
                resumeAfterFocus = false;
                resume();
            }
        }
    }

    private void schedulePark() {
        main.removeCallbacks(park);
        if (active != null) main.postDelayed(park, PARK_DELAY_MS);
    }
    private void parkPlayer() {
        if (active == null || wantPlay) return;
        parkedPosition = position();
        releasePlayer();
        saveNow();
        if (changed != null) changed.run();
    }

    Equalizer equalizerForControls() {
        if (eq == null && ready()) setupEq();
        return eq;
    }
    void closeEqualizer(Equalizer edited) {
        if (edited != eq || eq == null) return;
        flushBands();
        if (!eqPrefs.getBoolean("enabled", false)) releaseEq();
    }
    private void setupEq() {
        if (sessionId() <= 0) return;
        try {
            eq = new Equalizer(0, sessionId());
            short[] limits = eq.getBandLevelRange();
            short bands = eq.getNumberOfBands();
            for (short i = 0; i < bands; i++) {
                int level = eqPrefs.getInt("hz" + eq.getCenterFreq(i), 0);
                eq.setBandLevel(i, (short)Math.max(limits[0], Math.min(limits[1], level)));
            }
            eq.setEnabled(eqPrefs.getBoolean("enabled", false));
        } catch (RuntimeException unavailable) { releaseEq(); }
    }
    void setEq(boolean enabled) {
        if (eq != null && eq.setEnabled(enabled) == 0)
            eqPrefs.edit().putBoolean("enabled", enabled).apply();
    }
    void band(short i, short level) {
        if (eq == null || i >= eq.getNumberOfBands()) return;
        eq.setBandLevel(i, level);
        if (pendingBands == null) pendingBands = eqPrefs.edit();
        pendingBands.putInt("hz" + eq.getCenterFreq(i), level);
        main.removeCallbacks(saveBands);
        main.postDelayed(saveBands, 350);
    }
    private void flushBands() {
        main.removeCallbacks(saveBands);
        if (pendingBands != null) { pendingBands.apply(); pendingBands = null; }
    }
    private void releaseEq() {
        flushBands();
        if (eq != null) { eq.release(); eq = null; }
    }
    private void releasePlayer() {
        main.removeCallbacks(park);
        dropNext();
        cancelArt();
        releaseEq();
        initialSeek = seeking = false;
        pendingSeek = -1;
        started = false;
        if (active != null) { active.release(); active = null; }
    }
    private void rememberStartedSong() {
        if (startedTrack == null) return;
        history.add(startedTrack.song);
        if (history.size() > PlaybackStore.HISTORY_LIMIT) history.remove(0);
        store.append(startedTrack.song);
        startedTrack = null;
    }
    private void finishQueue() {
        main.removeCallbacks(checkpoint);
        rememberStartedSong();
        releasePlayer();
        queue.clear();
        played.clear();
        orderVersion++;
        orderDirty = false;
        store.clearQueue();
        index = parkedPosition = knownDuration = 0;
        publishedSong = null;
        artwork = publishedArtwork = null;
        wantPlay = false;
        abandonFocus();
        session.setActive(false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIFICATION_ID);
        serviceStarted = false;
        stopSelf();
        if (changed != null) changed.run();
    }
    private void publish() {
        Library.Song song=current();
        if(song==null) return;
        if(foreground && wantPlay && !ready()) {
            if(changed!=null) changed.run();
            return;
        }
        boolean audible=playing();
        int length=duration();
        if(publishedSong!=song || publishedDuration!=length) {
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE,song.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST,song.artist)
                    .putString(MediaMetadata.METADATA_KEY_ALBUM,song.album)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION,length).build());
            publishedDuration=length;
        }
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .setState(wantPlay && (!ready() || initialSeek) ? PlaybackState.STATE_BUFFERING : audible ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        position(),audible ? 1f : 0f).build());
        boolean keepForeground=audible || wantPlay;
        if(publishedSong!=song || foreground!=keepForeground || publishedArtwork!=artwork)
            notifyPlayback(song,keepForeground);
        if(changed!=null) changed.run();
    }
    private void notifyPlayback(Library.Song song,boolean keepForeground) {
        Notification.Builder n = Build.VERSION.SDK_INT>=26 ? new Notification.Builder(this,"music") : new Notification.Builder(this);
        n.setSmallIcon(R.drawable.note).setContentTitle(song.title).setContentText(song.artist).setLargeIcon(artwork)
                .setShowWhen(false).setContentIntent(openApp()).setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setDeleteIntent(command("stop"))
                .addAction(R.drawable.transport_prev,"前の曲",command("prev"))
                .addAction(keepForeground ? R.drawable.transport_pause : R.drawable.transport_play,keepForeground ? "一時停止" : "再生",command("toggle"))
                .addAction(R.drawable.transport_next,"次の曲",command("next"))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1,2));
        Notification notification=n.build();
        if(keepForeground && !foreground) {
            startForeground(NOTIFICATION_ID,notification);
            foreground=true;
        } else {
            if(!keepForeground && foreground) {
                stopForeground(STOP_FOREGROUND_DETACH);
                foreground=false;
            }
            ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).notify(NOTIFICATION_ID,notification);
        }
        publishedSong=song;
        publishedArtwork=artwork;
    }
    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        boolean low = level >= TRIM_MEMORY_BACKGROUND
                || level >= TRIM_MEMORY_RUNNING_LOW && level < TRIM_MEMORY_UI_HIDDEN;
        if (low) dropNext();
        if (low || level >= TRIM_MEMORY_UI_HIDDEN) Covers.trimMemory(low);
    }

    @Override public void onDestroy() {
        destroyed = true;
        changed = null;
        saveNow();
        rememberStartedSong();
        releasePlayer();
        abandonFocus();
        unregisterReceiver(noisy);
        session.release();
        ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIFICATION_ID);
        super.onDestroy();
    }
}

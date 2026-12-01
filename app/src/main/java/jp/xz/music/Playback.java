package jp.xz.music;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.media.*;
import android.media.audiofx.Equalizer;
import android.media.session.*;
import android.os.*;
import android.widget.Toast;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONException;

public class Playback extends Service implements AudioManager.OnAudioFocusChangeListener {
    private static final int HISTORY_LIMIT = 100;
    private static final int NOTIFICATION_ID = 7;
    class Link extends Binder { Playback get() { return Playback.this; } }
    private final Link link = new Link();
    private static final class QueueTrack {
        final Library.Song song;
        final int order;
        boolean played;

        QueueTrack(Library.Song song, int order) {
            this.song = song;
            this.order = order;
        }
    }
    private final List<QueueTrack> queue = new ArrayList<>();
    final List<Library.Song> history = new ArrayList<>();
    private Library.Song startedSong;
    private boolean shuffle;
    private boolean foreground;
    int index;
    int repeat;
    int queueSize() { return queue.size(); }
    Library.Song songAt(int at) { return queue.get(at).song; }
    void jump(int at) {
        if(at<0 || at>=queue.size()) return;
        if(shuffle && at>index+1) {
            queue.add(index+1,queue.remove(at));
            at=index+1;
        }
        index=at;
        open();
    }
    boolean moveUpcoming(int from,int to) {
        if(from<=index || to<=index || from>=queue.size() || to>=queue.size() || from==to) return false;
        queue.add(to,queue.remove(from));
        return true;
    }
    boolean shuffleEnabled() { return shuffle; }
    private void setShuffle(boolean enabled) {
        shuffle=enabled;
        getSharedPreferences("playback",MODE_PRIVATE).edit().putBoolean("shuffle",shuffle).apply();
    }
    void toggleShuffle() {
        setShuffle(!shuffle);
        if(!queue.isEmpty()) {
            if(shuffle) {
                for(int at=index-1; at>=0; at--) {
                    if(!queue.get(at).played) {
                        queue.add(queue.remove(at));
                        index--;
                    }
                }
                Collections.shuffle(queue.subList(index+1,queue.size()));
            } else {
                QueueTrack now=queue.get(index);
                queue.sort(Comparator.comparingInt(track -> track.order));
                index=queue.indexOf(now);
            }
        }
        if(changed!=null) changed.run();
    }
    private MediaPlayer player;
    private MediaSession session;
    private AudioManager audio;
    private boolean ready, wantPlay, resumeAfterFocus;
    Equalizer eq;
    android.media.audiofx.Visualizer analyzer;
    void prepareAnalyzer() {
        if(analyzer!=null || !ready || checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        try {
            analyzer=new android.media.audiofx.Visualizer(sessionId());
            int[] range=android.media.audiofx.Visualizer.getCaptureSizeRange();
            analyzer.setCaptureSize(Math.max(range[0],Math.min(range[1],1024)));
            analyzer.setScalingMode(android.media.audiofx.Visualizer.SCALING_MODE_NORMALIZED);
            analyzer.setEnabled(true);
        } catch(RuntimeException e) { releaseAnalyzer(); }
    }
    private void releaseAnalyzer() {
        if(analyzer!=null) { analyzer.release(); analyzer=null; }
    }
    Runnable changed;
    private Bitmap artwork;
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        public void onReceive(Context c,Intent i) { pause(); }
    };
    @Override public void onCreate() {
        super.onCreate();
        shuffle=getSharedPreferences("playback",MODE_PRIVATE).getBoolean("shuffle",false);
        restoreHistory();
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
    Library.Song current() { return queue.isEmpty() ? null : songAt(index); }
    boolean playing() { return ready && player != null && player.isPlaying(); }
    int position() { return ready ? player.getCurrentPosition() : 0; }
    int duration() { return ready ? player.getDuration() : 0; }
    void seek(int ms) { if (ready) { player.seekTo(ms); publish(); } }
    void play(List<Library.Song> songs,int at) {
        if (at < 0 || at >= songs.size()) return;
        queue.clear();
        for(int i=0;i<songs.size();i++) queue.add(new QueueTrack(songs.get(i),i));
        index = at;
        if(shuffle) {
            QueueTrack selected=queue.remove(at);
            Collections.shuffle(queue);
            queue.add(0,selected);
            index=0;
        }
        open();
    }
    void playShuffled(List<Library.Song> songs) {
        if(songs.isEmpty()) return;
        setShuffle(true);
        play(songs,new Random().nextInt(songs.size()));
    }
    void step(int delta) {
        if (queue.isEmpty()) return;
        if (delta < 0 && position() > 3000) { seek(0); return; }
        int next=Math.floorMod(index+delta,queue.size());
        if(shuffle && delta>0 && next==0 && queue.size()>1) {
            QueueTrack last=queue.get(index);
            Collections.shuffle(queue);
            if(queue.get(0)==last) Collections.swap(queue,0,1);
        }
        index=next;
        open();
    }
    private boolean focus() {
        return audio.requestAudioFocus(this,AudioManager.STREAM_MUSIC,AudioManager.AUDIOFOCUS_GAIN)
                == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }
    private void open() {
        releasePlayer();
        artwork = null;
        resumeAfterFocus = false;
        wantPlay = focus();
        if(!foreground) startService(new Intent(this,Playback.class));
        Library.Song song = current();
        MediaPlayer next = new MediaPlayer();
        player = next;
        try {
            next.setWakeMode(this,PowerManager.PARTIAL_WAKE_LOCK);
            next.setAudioStreamType(AudioManager.STREAM_MUSIC);
            next.setDataSource(song.path);
            next.setOnPreparedListener(p -> {
                if (p != player) return;
                ready = true;
                setupEq();
                prepareAnalyzer();
                if (wantPlay) startPlayer();
                publish();
            });
            next.setOnCompletionListener(p -> {
                if (p != player) return;
                if(repeat==1) open();
                else if (index+1 < queue.size() || repeat==2) step(1);
                else { p.seekTo(0); pause(); }
            });
            next.setOnErrorListener((p,a,b) -> { if (p == player) failed(); return true; });
            next.prepareAsync();
            session.setActive(true);
            publish();
            refreshCover();
        } catch (Exception e) { failed(); }
    }
    private void failed() {
        Toast.makeText(this,"この曲を再生できません。音源の場所と形式を確認してください。",Toast.LENGTH_LONG).show();
        finishQueue();
    }
    int sessionId() { return ready && player!=null ? player.getAudioSessionId() : 0; }
    void refreshCover() {
        MediaPlayer expected=player;
        if(current()!=null) Covers.load(this,current(),480,b -> { if(expected==player && player!=null) { artwork=b; publish(); } });
    }
    void toggle() { if (wantPlay || playing()) pause(); else resume(); }
    void resume() {
        if (current() == null || !focus()) return;
        wantPlay=true;
        if (ready) startPlayer();
        publish();
    }
    private void startPlayer() {
        player.start();
        QueueTrack track=queue.get(index);
        track.played=true;
        startedSong=track.song;
    }
    void pause() {
        resumeAfterFocus=false;
        wantPlay=false;
        if (playing()) player.pause();
        audio.abandonAudioFocus(this);
        publish();
    }
    public void onAudioFocusChange(int focus) {
        if (focus == AudioManager.AUDIOFOCUS_LOSS) pause();
        else if (focus == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
            resumeAfterFocus=wantPlay;
            wantPlay=false;
            if (playing()) player.pause();
            publish();
        } else if (focus == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK && player != null) player.setVolume(.2f,.2f);
        else if (focus == AudioManager.AUDIOFOCUS_GAIN && player != null) {
            player.setVolume(1f,1f);
            if (resumeAfterFocus) { resumeAfterFocus=false; resume(); }
        }
    }
    private void setupEq() {
        try {
            eq = new Equalizer(0,player.getAudioSessionId());
            SharedPreferences prefs=getSharedPreferences("eq",0);
            short[] limits=eq.getBandLevelRange();
            for(short i=0;i<eq.getNumberOfBands();i++)
                eq.setBandLevel(i,(short)Math.max(limits[0],Math.min(limits[1],prefs.getInt("hz"+eq.getCenterFreq(i),0))));
            eq.setEnabled(prefs.getBoolean("enabled",false));
        } catch (RuntimeException e) { releaseEq(); }
    }
    void setEq(boolean enabled) {
        if (eq != null && eq.setEnabled(enabled)==0)
            getSharedPreferences("eq",0).edit().putBoolean("enabled",enabled).apply();
    }
    void band(short i,short level) {
        if(eq==null || i>=eq.getNumberOfBands()) return;
        eq.setBandLevel(i,level);
        getSharedPreferences("eq",0).edit().putInt("hz"+eq.getCenterFreq(i),level).apply();
    }
    private void releaseEq() { if(eq!=null) { eq.release(); eq=null; } }
    private void releasePlayer() {
        rememberStartedSong();
        releaseAnalyzer();
        ready=false;
        releaseEq();
        if (player!=null) { player.release(); player=null; }
    }
    private void rememberStartedSong() {
        if(startedSong==null) return;
        history.add(startedSong);
        startedSong=null;
        if(history.size()>HISTORY_LIMIT) history.remove(0);
        JSONArray entries=new JSONArray();
        for(Library.Song song:history) {
            entries.put(new JSONArray().put(song.path).put(song.title).put(song.artist)
                    .put(song.album).put(song.albumArtist));
        }
        getSharedPreferences("playback",MODE_PRIVATE).edit().putString("history",entries.toString()).apply();
    }
    private void restoreHistory() {
        String saved=getSharedPreferences("playback",MODE_PRIVATE).getString("history","[]");
        try {
            JSONArray entries=new JSONArray(saved);
            for(int i=Math.max(0,entries.length()-HISTORY_LIMIT);i<entries.length();i++) {
                JSONArray entry=entries.optJSONArray(i);
                if(entry==null || entry.optString(0).isEmpty()) continue;
                history.add(new Library.Song(entry.optString(0),entry.optString(1),entry.optString(2),
                        entry.optString(3),entry.optString(4),0,0));
            }
        } catch(JSONException invalidHistory) {
            history.clear();
        }
    }
    private void finishQueue() {
        releasePlayer();
        queue.clear();
        wantPlay=false;
        resumeAfterFocus=false;
        audio.abandonAudioFocus(this);
        session.setActive(false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground=false;
        ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIFICATION_ID);
        stopSelf();
        if(changed!=null) changed.run();
    }
    private void publish() {
        Library.Song song=current();
        if(song==null) return;
        if(foreground && wantPlay && !ready) {
            if(changed!=null) changed.run();
            return;
        }
        boolean active=playing();
        MediaMetadata.Builder meta=new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE,song.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST,song.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM,song.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION,duration());
        // Android 7 uses MediaSession artwork as the lock-screen backdrop.
        session.setMetadata(meta.build());
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS
                | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_STOP)
                .setState(!ready ? PlaybackState.STATE_BUFFERING : active ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        position(),active ? 1f : 0f).build());
        Notification.Builder n = Build.VERSION.SDK_INT>=26 ? new Notification.Builder(this,"music") : new Notification.Builder(this);
        boolean keepForeground=active || wantPlay;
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
        if(changed!=null) changed.run();
    }
    @Override public void onDestroy() {
        changed=null;
        releasePlayer();
        audio.abandonAudioFocus(this);
        unregisterReceiver(noisy);
        session.release();
        ((NotificationManager)getSystemService(NOTIFICATION_SERVICE)).cancel(NOTIFICATION_ID);
        super.onDestroy();
    }
}

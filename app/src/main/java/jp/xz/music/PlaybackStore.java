package jp.xz.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.util.AtomicFile;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** One writer across service recreation. No timer and no disk access on the audio transition path. */
final class PlaybackStore {
    static final int HISTORY_LIMIT = 100;
    private static final String TAG = "XZPlayback";
    private static final ExecutorService io = new ThreadPoolExecutor(
            0, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    private final AtomicFile orderFile, cursorFile;
    private final File historyFile;
    private final Handler main;
    private long orderId;
    private byte[] lastPosition; // accessed only by io
    private final ArrayDeque<Library.Song> tail = new ArrayDeque<>();
    private int lines;

    PlaybackStore(Context context, Handler main) {
        this.main = main;
        File dir = context.getFilesDir();
        orderFile = new AtomicFile(new File(dir, "queue-v1"));
        cursorFile = new AtomicFile(new File(dir, "position-v1"));
        historyFile = new File(dir, "history-v1.jsonl");
    }

    private interface Write { void run(DataOutputStream stream) throws IOException; }

    private static boolean write(AtomicFile file, Write action) {
        FileOutputStream raw = null;
        try {
            raw = file.startWrite();
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(raw));
            action.run(out);
            out.flush();
            file.finishWrite(raw);
            return true;
        } catch (IOException | RuntimeException error) {
            if (raw != null) file.failWrite(raw);
            Log.w(TAG, "Could not save playback state", error);
            return false;
        }
    }

    // Only structural changes copy the queue. Song and original occurrence number are immutable.
    void saveOrder(List<Playback.QueueTrack> queue) {
        Playback.QueueTrack[] copy = queue.toArray(new Playback.QueueTrack[0]);
        long id = orderId = System.nanoTime();
        io.execute(() -> write(orderFile, out -> writeOrder(out, id, copy)));
    }

    static void writeOrder(DataOutputStream out, long id, Playback.QueueTrack[] copy) throws IOException {
        out.writeLong(id);
        out.writeInt(copy.length);
        for (Playback.QueueTrack entry : copy) {
            out.writeInt(entry.order);
            out.writeUTF(entry.song.path);
        }
    }

    static byte[] positionBytes(long id, int index, int position, int duration, int repeat, boolean shuffle, byte[] flags) {
        int header = Long.BYTES + 5 * Integer.BYTES + 1;
        return java.nio.ByteBuffer.allocate(header + flags.length)
                .putLong(id).putInt(index).putInt(Math.max(0, position)).putInt(repeat)
                .put((byte)(shuffle ? 1 : 0)).putInt(flags.length).put(flags).putInt(duration).array();
    }

    void savePosition(int index, int position, int duration, int repeat, boolean shuffle, BitSet played) {
        long id = orderId;
        byte[] flags = played.toByteArray();
        io.execute(() -> {
            byte[] data = positionBytes(id, index, position, duration, repeat, shuffle, flags);
            if (Arrays.equals(lastPosition, data)) return;
            if (write(cursorFile, out -> out.write(data))) lastPosition = data;
        });
    }

    void clearQueue() {
        orderId = 0;
        io.execute(() -> {
            lastPosition = null;
            cursorFile.delete();
            orderFile.delete();
        });
    }

    static final class Resume {
        final List<Playback.QueueTrack> queue = new ArrayList<>();
        final BitSet played = new BitSet();
        int index, position, duration, repeat;
        boolean shuffle, changed;
        long id;
    }

    void restore(Library library, Consumer<Resume> callback) {
        io.execute(() -> {
            Resume state = readQueue(library);
            main.post(() -> callback.accept(state));
        });
    }

    void accept(Resume state) { orderId = state.id; }

    // Resolve paths against the current library so a restored queue shares its Song objects.
    private Resume readQueue(Library library) {
        try (DataInputStream cursor = new DataInputStream(cursorFile.openRead());
             DataInputStream order = new DataInputStream(new BufferedInputStream(orderFile.openRead()))) {
            return readSnapshot(library, cursor, order);
        } catch (IOException | RuntimeException missing) {
            return null;
        }
    }

    static Resume readSnapshot(Library library, DataInputStream cursor, DataInputStream order) throws IOException {
        Resume state = new Resume();
        state.id = cursor.readLong();
        if (state.id != order.readLong()) return null;
        int count = order.readInt(), selected = cursor.readInt();
        // Each record in this local file has at least an int and the UTF length prefix.
        if (count <= 0 || count > order.available() / 6 || selected < 0 || selected >= count) return null;
        state.position = cursor.readInt();
        state.repeat = cursor.readInt();
        state.shuffle = cursor.readBoolean();
        int bytes = cursor.readInt();
        if (state.repeat < 0 || state.repeat > 2 || state.position < 0
                || bytes < 0 || bytes > (count + 7) / 8) return null;
        byte[] flags = new byte[bytes];
        cursor.readFully(flags);
        state.duration = Math.max(0, cursor.readInt());
        BitSet played = BitSet.valueOf(flags);
        Map<String,Library.Song> songs = new HashMap<>();
        for (Library.Song song : library.songs) songs.put(song.path, song);
        // Keep duplicate occurrences separate. Renumber the original order if files disappeared.
        int[] rank = new int[count];
        for (int i = 0; i < count; i++) {
            int original = order.readInt();
            if (original < 0 || original >= count || rank[original] != 0) return null;
            Library.Song song = songs.get(order.readUTF());
            rank[original] = song == null ? -1 : 1;
            if (i == selected) {
                state.index = state.queue.size();
                if (song == null) state.position = state.duration = 0;
            }
            if (song != null) state.queue.add(new Playback.QueueTrack(song, original));
        }
        if (state.queue.isEmpty()) return null;
        state.index = Math.min(state.index, state.queue.size() - 1);
        state.changed = state.queue.size() != count;
        int next = 0;
        for (int i = 0; i < rank.length; i++) {
            if (rank[i] < 0) continue;
            if (played.get(i)) state.played.set(next);
            rank[i] = next++;
        }
        if (state.changed) {
            for (int i = 0; i < state.queue.size(); i++) {
                Playback.QueueTrack track = state.queue.get(i);
                state.queue.set(i, new Playback.QueueTrack(track.song, rank[track.order]));
            }
        }
        return state;
    }

    private void push(Library.Song song) {
        if (tail.size() == HISTORY_LIMIT) tail.removeFirst();
        tail.addLast(song);
    }

    private void parse(JSONArray entry) {
        if (entry == null || entry.optString(0).isEmpty()) return;
        String revision = entry.optString(5);
        push(new Library.Song(entry.optString(0), entry.optString(1), entry.optString(2),
                entry.optString(3), entry.optString(4), 0, 0, revision.isEmpty() ? null : revision));
    }

    void loadHistory(SharedPreferences old, Consumer<List<Library.Song>> callback) {
        io.execute(() -> {
            try (BufferedReader in = new BufferedReader(new InputStreamReader(
                    new AtomicFile(historyFile).openRead(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = in.readLine()) != null) {
                    lines++;
                    try { parse(new JSONArray(line)); }
                    catch (JSONException partial) { lines = 2 * HISTORY_LIMIT; }
                }
            } catch (FileNotFoundException absent) {
                String legacy = old.getString("history", null);
                if (legacy != null) {
                    try {
                        JSONArray array = new JSONArray(legacy);
                        for (int i = Math.max(0, array.length() - HISTORY_LIMIT); i < array.length(); i++) {
                            parse(array.optJSONArray(i));
                        }
                        if (compact()) old.edit().remove("history").apply();
                    } catch (JSONException invalid) { Log.w(TAG, "Unreadable legacy history"); }
                }
            } catch (IOException error) { Log.w(TAG, "Could not open history", error); }
            List<Library.Song> loaded = new ArrayList<>(tail);
            main.post(() -> callback.accept(loaded));
        });
    }

    private static byte[] line(Library.Song song) {
        return (new JSONArray().put(song.path).put(song.title).put(song.artist).put(song.album)
                .put(song.albumArtist).put(song.artVersion == null ? "" : song.artVersion)
                .toString() + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private boolean compact() {
        boolean success = write(new AtomicFile(historyFile), out -> {
            for (Library.Song song : tail) out.write(line(song));
        });
        if (success) lines = tail.size();
        return success;
    }

    void append(Library.Song song) {
        io.execute(() -> {
            push(song);
            if (lines >= HISTORY_LIMIT * 2) {
                compact();
                return;
            }
            try (FileOutputStream out = new FileOutputStream(historyFile, true)) {
                out.write(line(song));
                lines++;
            } catch (IOException error) { Log.w(TAG, "Could not append history", error); }
        });
    }
}

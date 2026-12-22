package jp.xz.music;

import java.io.*;
import java.util.*;
import jp.xz.music.Library.Song;
import jp.xz.music.Playback.QueueTrack;

/** Host regression checks for the exact format used to resume a playlist. No Android device required. */
public final class PlaybackStateTest {
    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }

    private static byte[] order(QueueTrack... tracks) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PlaybackStore.writeOrder(new DataOutputStream(bytes), 7L, tracks);
        return bytes.toByteArray();
    }

    private static PlaybackStore.Resume read(Library library, byte[] cursor, byte[] order) throws IOException {
        return PlaybackStore.readSnapshot(library, new DataInputStream(new ByteArrayInputStream(cursor)),
                new DataInputStream(new ByteArrayInputStream(order)));
    }

    private static Song song(String name) {
        return new Song("/Music/" + name + ".m4a", name, "Artist", "Album", "Band", 0, 1);
    }

    public static void main(String[] args) throws Exception {
        Library library = new Library();
        Song a = song("テスト A"), b = song("B"), c = song("C");
        library.songs.addAll(Arrays.asList(a, b, c));
        // Original order A B A C. The selected track is the second occurrence of A.
        byte[] order = order(new QueueTrack(b, 1), new QueueTrack(a, 2),
                new QueueTrack(c, 3), new QueueTrack(a, 0));
        byte[] cursor = PlaybackStore.positionBytes(7L, 1, 41234, 204000, 2, true, new byte[]{6});
        PlaybackStore.Resume full = read(library, cursor, order);
        check(full.queue.size() == 4 && full.queue.get(full.index).order == 2, "duplicate position");
        check(full.queue.get(1).song == a && full.queue.get(3).song == a, "library identity");
        check(full.position == 41234 && full.duration == 204000 && full.repeat == 2 && full.shuffle, "state");
        check(full.played.get(1) && full.played.get(2) && !full.played.get(0), "played mask");
        check(read(library, PlaybackStore.positionBytes(9L, 1, 0, 0, 0, false, new byte[0]), order) == null,
                "mismatched snapshot");
        check(read(library, cursor, order(new QueueTrack(a, 0), new QueueTrack(b, 0))) == null,
                "invalid permutation");
        check(read(library, cursor, Arrays.copyOf(order, 12)) == null, "truncated order");

        library.songs.remove(b);
        PlaybackStore.Resume partial = read(library, cursor, order);
        check(partial.changed && partial.index == 0 && partial.queue.get(0).order == 1, "renumbering");
        check(partial.played.get(1) && partial.played.cardinality() == 1, "renumbered mask");
        library.songs.remove(a);
        partial = read(library, cursor, order);
        check(partial.queue.get(0).song == c && partial.position == 0 && partial.duration == 0, "missing current");
        library.songs.clear();
        check(read(library, cursor, order) == null, "no playable songs");

        library.songs.add(a);
        List<QueueTrack> many = new ArrayList<>();
        for (int i = 0; i < 30000; i++) many.add(new QueueTrack(a, i));
        Collections.shuffle(many, new Random(42));
        BitSet flags = new BitSet();
        flags.set(29999);
        cursor = PlaybackStore.positionBytes(7L, 17213, 0, 0, 1, true, flags.toByteArray());
        full = read(library, cursor, order(many.toArray(new QueueTrack[0])));
        check(full.index == 17213 && full.played.get(29999) && full.queue.size() == many.size(), "large list");
        for (int i = 0; i < many.size(); i++) check(full.queue.get(i).order == many.get(i).order, "large order");
        System.out.println("Resume format, duplicates, missing media, shuffled order and 30000 entries OK");
    }
}

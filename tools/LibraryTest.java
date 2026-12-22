package jp.xz.music;

import java.util.*;
import jp.xz.music.Library.Song;

/** Host-side checks. The SDK android.jar supplies types, no device is required. */
public final class LibraryTest {
    private static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    private static void checkSearch(Library lib, String query) {
        String needle = Library.fold(query);
        Library.Results result = lib.search(needle);
        List<Song> hits = new ArrayList<>();
        for (Song song : lib.songs) {
            if (!needle.isEmpty() && song.search.contains(needle)) hits.add(song);
        }
        equal(hits, result.songs);
        // Reference order: group only the matched songs, before album track sorting.
        int i = 0;
        for (boolean album : new boolean[]{false, true}) {
            Map<String, List<Song>> groups = new LinkedHashMap<>();
            for (Song song : hits) {
                String key = album ? song.albumKey() : song.artist;
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(song);
            }
            for (List<Song> tracks : groups.values()) {
                Song first = tracks.get(0);
                String name = album ? first.album : first.artist;
                if (!Library.fold(name).contains(needle)) continue;
                Library.Group group = result.groups.get(i++);
                equal(album, group.album);
                equal(name, group.name());
                equal(first, group.first);
                equal(tracks.size(), group.tracks.size());
            }
        }
        equal(i + hits.size(), result.size());
    }

    private static void checkLibrary(Library lib) {
        lib.songs.sort(Comparator.comparing(s -> s.title, String.CASE_INSENSITIVE_ORDER));
        lib.buildIndex();
        List<Song> byDate = new ArrayList<>(lib.songs);
        byDate.sort(Comparator.comparingLong((Song s) -> s.added).reversed());
        Map<String, Song> newest = new LinkedHashMap<>();
        for (Song song : byDate) newest.putIfAbsent(song.albumKey(), song);
        equal(new ArrayList<>(newest.values()), lib.recentAlbums);
        Map<String, Song> first = new LinkedHashMap<>();
        for (Song song : lib.songs) first.putIfAbsent(song.albumKey(), song);
        List<Song> covers = new ArrayList<>(first.values());
        covers.sort(Comparator.comparing(s -> s.album, String.CASE_INSENSITIVE_ORDER));
        equal(covers, lib.albumCovers);
        for (List<Song> album : lib.albums.values()) {
            for (int i = 1; i < album.size(); i++) {
                if (album.get(i-1).order > album.get(i).order) throw new AssertionError("Track order");
            }
        }
        for (String query : new String[]{"", "曲", "テスト", "てすと", "ﾃｽﾄ", "Ｂａｎｄ", "01", "盤", "不明", "該当なし"}) {
            checkSearch(lib, query);
        }
    }

    public static void main(String[] args) {
        equal("abc がっこう", Library.fold("ＡbC　ｶﾞｯｺｳ"));
        equal("音源.mp3", new Song("Music/音源.mp3", "<unknown>", null, "", null, 0, 0).title);
        checkLibrary(new Library());
        Random random = new Random(42);
        for (int pass = 0; pass < 20; pass++) {
            Library lib = new Library();
            for (int i = 0; i < 500; i++) {
                // Equal titles/dates and albums with the same name but different credits.
                lib.songs.add(new Song("Music/"+i, "曲"+random.nextInt(70),
                        i%13==0 ? null : "Band テスト"+random.nextInt(30),
                        "試聴盤"+random.nextInt(15), "Band"+random.nextInt(4),
                        random.nextInt(5), random.nextInt(20), "v"));
            }
            checkLibrary(lib);
        }
        System.out.println("Library ordering and search OK");
    }
}

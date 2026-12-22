package jp.xz.music;

import android.content.Context;
import android.database.Cursor;
import android.os.Environment;
import android.provider.MediaStore;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.*;
import java.text.Normalizer;
import java.util.*;

final class Library {
    private static final java.util.regex.Pattern AUDIO_NAME =
            java.util.regex.Pattern.compile("[0-9A-F]{16}\\.[a-z0-9]+");

    static String fold(String value) {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        char[] result = null;
        for (int i=0; i<normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (c >= 'ァ' && c <= 'ヶ') {
                if (result == null) result = normalized.toCharArray();
                result[i] = (char)(c - 96);
            }
        }
        return result == null ? normalized : new String(result);
    }
    static final class Song {
        final String path, title, artist, album, albumArtist, search;
        final long added;
        final int order;
        final String artVersion;
        Song(String path, String title, String artist, String album, String albumArtist, long added, int order) {
            this(path,title,artist,album,albumArtist,added,order,null);
        }
        Song(String path, String title, String artist, String album, String albumArtist, long added, int order, String version) {
            this.path = path;
            this.title = unknown(title) ? new File(path).getName() : title;
            this.artist = clean(artist, "不明なアーティスト");
            this.album = clean(album, "不明なアルバム");
            this.albumArtist = clean(albumArtist, this.artist);
            this.added = added;
            this.order = order;
            // Historical entries have no revision. Resolve it only if their art is requested.
            artVersion=version;
            search = fold(this.title + "\n" + this.artist + "\n" + this.album);
        }
        private static boolean unknown(String s) {
            return s == null || s.isEmpty() || "<unknown>".equals(s);
        }
        static String clean(String s, String fallback) {
            return unknown(s) ? fallback : s;
        }
        String albumKey() { return album + "\n" + albumArtist; }
    }
    final List<Song> songs = new ArrayList<>();
    final Map<String,List<Song>> playlists = new LinkedHashMap<>();
    final List<String> warnings = new ArrayList<>();

    final Map<String,List<Song>> albums=new LinkedHashMap<>();
    final Map<String,List<Song>> artists=new TreeMap<>();
    final List<Song> albumCovers=new ArrayList<>(), recentAlbums=new ArrayList<>();

    static final class Group {
        final Song first;
        final boolean album;
        final List<Song> tracks;
        final String search;

        Group(List<Song> tracks, boolean album) {
            this.tracks = tracks;
            this.first = tracks.get(0);
            this.album = album;
            this.search = fold(name());
        }

        String name() { return album ? first.album : first.artist; }
    }

    static final class Results {
        final List<Group> groups = new ArrayList<>();
        final List<Song> songs = new ArrayList<>();
        int size() { return groups.size() + songs.size(); }
    }

    private final List<Group> searchGroups = new ArrayList<>();

    // The input is in title order. Search shows artists first, then albums,
    // each in order of the first matching track, before any album is reordered.
    void buildIndex() {
        for(Song song:songs) {
            albums.computeIfAbsent(song.albumKey(),k->new ArrayList<>()).add(song);
            List<Song> tracks=artists.computeIfAbsent(song.artist,k->new ArrayList<>());
            tracks.add(song);
            if(tracks.size()==1) searchGroups.add(new Group(tracks,false));
        }
        Set<Song> newest=new HashSet<>();
        for(List<Song> tracks:albums.values()) {
            searchGroups.add(new Group(tracks,true));
            Song latest=tracks.get(0);
            albumCovers.add(latest);
            for(Song track:tracks) if(track.added>latest.added) latest=track;
            newest.add(latest);
            tracks.sort(Comparator.comparingInt(song->song.order));
        }
        albumCovers.sort((a,b)->a.album.compareToIgnoreCase(b.album));
        // Sort only the representatives, preserving title order for equal timestamps.
        for(Song song:songs) if(newest.remove(song)) recentAlbums.add(song);
        recentAlbums.sort((a,b)->Long.compare(b.added,a.added));
    }

    Results search(String needle) {
        Results matches=new Results();
        if(needle.isEmpty()) return matches;
        Thread thread=Thread.currentThread();
        for(Group group:searchGroups) {
            if(thread.isInterrupted()) return matches;
            if(group.search.contains(needle)) matches.groups.add(group);
        }
        for(Song song:songs) {
            if(thread.isInterrupted()) return matches;
            if(song.search.contains(needle)) matches.songs.add(song);
        }
        return matches;
    }

    static List<File> exportFiles(Context context) {
        List<File> result = new ArrayList<>();
        for (File dir : context.getExternalFilesDirs(null)) {
            File root = dir;
            while (root != null && !"Android".equals(root.getName())) root = root.getParentFile();
            if (root == null) continue;
            for (String name : new String[]{"XZMusic", "XZVocacolle"}) {
                File folder = new File(root.getParentFile(), Environment.DIRECTORY_MUSIC + "/" + name);
                File index = new File(folder, "library.json");
                if (index.isFile()) result.add(index);
            }
        }
        return result;
    }

    static Library read(Context context, List<File> exports) {
        Library lib = new Library();
        Map<String,Song> indexed = new LinkedHashMap<>();
        Set<String> managed = new HashSet<>();
        for (File index : exports) {
            try {
                lib.readExport(index, indexed);
                managed.add(new File(index.getParentFile(), "Audio").getAbsolutePath() + "/");
            } catch (IOException | RuntimeException e) {
                if (Thread.currentThread().isInterrupted()) return lib;
                lib.warnings.add("転送データを読み込めません: " + index.getPath());
            }
        }
        String[] columns = {"_data","title","artist","album","album_artist","date_added","track","date_modified","_size"};
        try (Cursor c = context.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                columns, "is_music != 0", null, null)) {
            if (c != null) while (c.moveToNext()) {
                if (Thread.currentThread().isInterrupted()) return lib;
                String path = c.getString(0);
                if (path == null || indexed.containsKey(path)) continue;
                boolean owned = false;
                for (String prefix : managed) if (path.startsWith(prefix)) { owned=true; break; }
                if (!owned) indexed.put(path, new Song(path,c.getString(1),c.getString(2),c.getString(3),
                        c.getString(4),c.getLong(5),c.getInt(6),
                        c.isNull(7) || c.isNull(8) ? null : c.getLong(7)*1000L+":"+c.getLong(8)));
            }
        }
        lib.songs.addAll(indexed.values());
        Collections.sort(lib.songs, (a,b) -> a.title.compareToIgnoreCase(b.title));
        lib.buildIndex();
        return lib;
    }
    // Stream the manifest and commit it only after both arrays have been read.
    // Playlists may precede tracks, or contain the same ID more than once.
    private void readExport(File index, Map<String,Song> indexed) throws IOException {
        Map<String,Song> ids = new LinkedHashMap<>();
        Map<String,List<String>> lists = null;
        int missing = -1;
        try (JsonReader in = new JsonReader(new InputStreamReader(new FileInputStream(index), "UTF-8"))) {
            in.beginObject();
            while (in.hasNext()) {
                switch (in.nextName()) {
                    case "tracks":
                        if (missing >= 0) throw new IOException("Duplicate tracks");
                        missing = readTracks(in, new File(index.getParentFile(), "Audio"), ids);
                        break;
                    case "playlists":
                        if (lists != null) throw new IOException("Duplicate playlists");
                        lists = readPlaylists(in);
                        break;
                    default: in.skipValue();
                }
            }
            in.endObject();
            if (missing < 0 || lists == null || in.peek() != JsonToken.END_DOCUMENT)
                throw new IOException("Invalid music library");
        }
        for (Map.Entry<String,List<String>> entry : lists.entrySet()) {
            List<Song> tracks = new ArrayList<>(entry.getValue().size());
            for (String id : entry.getValue()) {
                Song song = ids.get(id);
                if (song != null) tracks.add(song);
            }
            playlists.put(entry.getKey(), tracks);
        }
        for (Song s : ids.values()) indexed.put(s.path,s);
        if (missing > 0) warnings.add("転送フォルダーに音源がない曲: " + missing);
    }

    private static int readTracks(JsonReader in, File folder, Map<String,Song> ids) throws IOException {
        int missing = 0;
        in.beginArray();
        while (in.hasNext()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            String id=null, name=null, title=null, artist=null, album=null, albumArtist=null, version=null;
            int disc=0, number=0;
            in.beginObject();
            while (in.hasNext()) {
                String field = in.nextName();
                JsonToken type = in.peek();
                if (type != JsonToken.STRING && type != JsonToken.NUMBER) {
                    in.skipValue();
                    continue;
                }
                switch (field) {
                    case "id": id=in.nextString(); break;
                    case "file": name=in.nextString(); break;
                    case "title": title=in.nextString(); break;
                    case "artist": artist=in.nextString(); break;
                    case "album": album=in.nextString(); break;
                    case "albumArtist": albumArtist=in.nextString(); break;
                    case "sha256": version=in.nextString(); break;
                    case "disc": disc=trackNumber(in); break;
                    case "number": number=trackNumber(in); break;
                    default: in.skipValue();
                }
            }
            in.endObject();
            if (name == null) throw new IOException("Missing file name");
            if (!AUDIO_NAME.matcher(name).matches()) continue;
            File audio = new File(folder, name);
            // One metadata lookup per exported track, including on removable storage.
            StructStat stat;
            try { stat=Os.stat(audio.getPath()); }
            catch (ErrnoException unavailable) { missing++; continue; }
            if (!OsConstants.S_ISREG(stat.st_mode)) { missing++; continue; }
            if (id == null) throw new IOException("Missing track ID");
            if(version==null || version.isEmpty()) version=audio.lastModified()+":"+stat.st_size;
            ids.put(id, new Song(audio.getPath(),title,artist,album,albumArtist,
                    stat.st_mtime,disc*1000+number,version));
        }
        in.endArray();
        return missing;
    }

    private static int trackNumber(JsonReader in) throws IOException {
        try { return in.nextInt(); }
        catch (NumberFormatException ignored) { in.skipValue(); return 0; }
    }

    private Map<String,List<String>> readPlaylists(JsonReader in) throws IOException {
        Map<String,List<String>> result = new LinkedHashMap<>();
        in.beginArray();
        while (in.hasNext()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            String base = null;
            List<String> entries = null;
            in.beginObject();
            while (in.hasNext()) {
                switch (in.nextName()) {
                    case "name": base=in.nextString(); break;
                    case "tracks":
                        entries = new ArrayList<>();
                        in.beginArray();
                        while (in.hasNext()) entries.add(in.nextString());
                        in.endArray();
                        break;
                    default: in.skipValue();
                }
            }
            in.endObject();
            if (base == null || entries == null) throw new IOException("Incomplete playlist");
            String label = base;
            for (int n=2; playlists.containsKey(label) || result.containsKey(label); n++)
                label = base + " (" + n + ")";
            result.put(label,entries);
        }
        in.endArray();
        return result;
    }
}

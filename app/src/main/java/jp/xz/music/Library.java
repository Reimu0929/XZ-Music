package jp.xz.music;

import android.content.Context;
import android.database.Cursor;
import android.os.Environment;
import android.provider.MediaStore;
import org.json.*;
import java.io.*;
import java.text.Normalizer;
import java.util.*;

final class Library {
    static String fold(String value) {
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder result = new StringBuilder();
        for (char c : normalized.toCharArray()) result.append(c >= 'ァ' && c <= 'ヶ' ? (char)(c - 96) : c);
        return result.toString();
    }
    static final class Song {
        final String path, title, artist, album, albumArtist, search;
        final long added;
        final int order;
        String artVersion;
        Song(String path, String title, String artist, String album, String albumArtist, long added, int order) {
            this.path = path;
            this.title = clean(title, new File(path).getName());
            this.artist = clean(artist, "不明なアーティスト");
            this.album = clean(album, "不明なアルバム");
            this.albumArtist = clean(albumArtist, this.artist);
            this.added = added;
            this.order = order;
            File file=new File(path);
            artVersion=file.lastModified()+":"+file.length();
            search = fold(this.title + "\n" + this.artist + "\n" + this.album);
        }
        static String clean(String s, String fallback) {
            return s == null || s.isEmpty() || "<unknown>".equals(s) ? fallback : s;
        }
        String albumKey() { return album + "\n" + albumArtist; }
    }
    final List<Song> songs = new ArrayList<>();
    final Map<String,List<Song>> playlists = new LinkedHashMap<>();
    final List<String> warnings = new ArrayList<>();

    static Library read(Context context) {
        Library lib = new Library();
        Map<String,Song> indexed = new LinkedHashMap<>();
        Set<String> managed = new HashSet<>();
        for (File dir : context.getExternalFilesDirs(null)) {
            if (dir == null) continue;
            File root = dir;
            while (root != null && !"Android".equals(root.getName())) root = root.getParentFile();
            if (root == null) continue;
            File folder = new File(root.getParentFile(), Environment.DIRECTORY_MUSIC + "/XZMusic");
            File index = new File(folder, "library.json");
            if (!index.isFile()) continue;
            try {
                lib.readExport(index, indexed);
                managed.add(new File(folder, "Audio").getAbsolutePath() + "/");
            } catch (Exception e) { lib.warnings.add("iTunes転送データを読み込めません: " + index.getPath()); }
        }
        String[] columns = {"_data","title","artist","album","album_artist","date_added","track"};
        try (Cursor c = context.getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                columns, "is_music != 0", null, null)) {
            if (c != null) while (c.moveToNext()) {
                String path = c.getString(0);
                if (path == null || indexed.containsKey(path)) continue;
                boolean owned = false;
                for (String prefix : managed) if (path.startsWith(prefix)) owned = true;
                if (!owned) indexed.put(path, new Song(path,c.getString(1),c.getString(2),c.getString(3),
                        c.getString(4),c.getLong(5),c.getInt(6)));
            }
        }
        lib.songs.addAll(indexed.values());
        Collections.sort(lib.songs, (a,b) -> a.title.compareToIgnoreCase(b.title));
        return lib;
    }
    private void readExport(File index, Map<String,Song> indexed) throws Exception {
        StringBuilder text = new StringBuilder();
        try (Reader reader = new InputStreamReader(new FileInputStream(index), "UTF-8")) {
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) != -1) text.append(buf,0,n);
        }
        JSONObject data = new JSONObject(text.toString());
        Map<String,Song> ids = new LinkedHashMap<>();
        JSONArray tracks = data.getJSONArray("tracks");
        int missing = 0;
        for (int i=0; i<tracks.length(); i++) {
            JSONObject t = tracks.getJSONObject(i);
            String name = t.getString("file");
            if (!name.matches("[0-9A-F]{16}\\.[a-z0-9]+")) continue;
            File audio = new File(index.getParentFile(), "Audio/" + name);
            if (!audio.isFile()) { missing++; continue; }
            Song s = new Song(audio.getPath(),t.optString("title"),t.optString("artist"),t.optString("album"),
                    t.optString("albumArtist"),audio.lastModified()/1000,t.optInt("disc")*1000+t.optInt("number"));
            ids.put(t.getString("id"),s);
            s.artVersion=t.optString("sha256",s.artVersion);
        }
        JSONArray lists = data.getJSONArray("playlists");
        Map<String,List<Song>> importedPlaylists = new LinkedHashMap<>();
        for (int i=0; i<lists.length(); i++) {
            JSONObject p = lists.getJSONObject(i);
            JSONArray entries = p.getJSONArray("tracks");
            List<Song> songs = new ArrayList<>();
            for (int j=0; j<entries.length(); j++) {
                Song s = ids.get(entries.getString(j));
                if (s != null) songs.add(s);
            }
            String base = p.getString("name"), label = base;
            for (int n=2; playlists.containsKey(label) || importedPlaylists.containsKey(label); n++)
                label = base + " (" + n + ")";
            importedPlaylists.put(label,songs);
        }
        playlists.putAll(importedPlaylists);
        for (Song s : ids.values()) indexed.put(s.path,s);
        if (missing > 0) warnings.add("転送フォルダーに音源がない曲: " + missing);
    }
}

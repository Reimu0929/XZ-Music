package jp.xz.music;

import android.graphics.*;
import android.media.MediaMetadataRetriever;
import android.os.*;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

final class Covers {
    static final Handler main = new Handler(Looper.getMainLooper());
    static final ThreadPoolExecutor io = new ThreadPoolExecutor(
            0, 1, 15, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    private static LruCache<String,Bitmap> bitmapCache(int mib) {
        return new LruCache<String,Bitmap>(mib*1024*1024) {
            protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
        };
    }
    private static final LruCache<String,Bitmap> thumbnails=bitmapCache(8), playerArt=bitmapCache(4);
    static final LruCache<String,Boolean> missing = new LruCache<>(512);
    private static final LruCache<String,String> recentVersions = new LruCache<>(1024);
    interface Ready { void show(Bitmap bitmap); }
    static File custom(Context context,String album) {
        return new File(context.getFilesDir(),"cover-"+UUID.nameUUIDFromBytes(album.getBytes(StandardCharsets.UTF_8))+".jpg");
    }
    static Bitmap square(Bitmap b) {
        if(b==null) return null;
        int side=Math.min(b.getWidth(),b.getHeight());
        return Bitmap.createBitmap(b,(b.getWidth()-side)/2,(b.getHeight()-side)/2,side,side);
    }
    static void change(Context context,String album,Uri uri) throws IOException {
        AtomicFile file=new AtomicFile(custom(context,album));
        if(uri==null) file.delete();
        else {
            BitmapFactory.Options options=new BitmapFactory.Options();
            options.inJustDecodeBounds=true;
            try(InputStream in=context.getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in,null,options);
            }
            options.inSampleSize=1;
            while(Math.max(options.outWidth,options.outHeight)/options.inSampleSize>1536) options.inSampleSize*=2;
            options.inJustDecodeBounds=false;
            Bitmap bitmap;
            try(InputStream in=context.getContentResolver().openInputStream(uri)) {
                bitmap=square(BitmapFactory.decodeStream(in,null,options));
            }
            if(bitmap==null) throw new IOException("画像を読み込めません");
            FileOutputStream out=file.startWrite();
            try {
                if(!bitmap.compress(Bitmap.CompressFormat.JPEG,92,out)) throw new IOException("保存できません");
                file.finishWrite(out);
            } catch(Exception e) { file.failWrite(out); throw e; }
        }
        forgetVersions();
    }
    // Requests are serialized on io. Reuse at most one small compressed source across sizes.
    private static final class Embedded {
        final String key;
        final byte[] bytes;
        Embedded(String key, byte[] bytes) { this.key=key; this.bytes=bytes; }
    }
    private static volatile Embedded lastEmbedded;

    static void forgetVersions() {
        recentVersions.evictAll();
        lastEmbedded=null;
    }
    static void trimMemory(boolean low) {
        lastEmbedded=null;
        if(low) {
            thumbnails.evictAll();
            playerArt.evictAll();
            recentVersions.evictAll();
            missing.evictAll();
        } else {
            thumbnails.trimToSize(2*1024*1024);
            playerArt.trimToSize(2*1024*1024);
        }
    }
    private static File directory(Context context) {
        return new File(context.getCacheDir(),"jackets-v1");
    }
    static boolean clear(Context context) {
        thumbnails.evictAll(); playerArt.evictAll(); diskCount=-1; missing.evictAll(); forgetVersions();
        File[] files=directory(context).listFiles();
        boolean ok=true;
        if(files!=null) for(File file:files) if(!file.delete()) ok=false;
        return ok;
    }
    // Only the single IO worker updates these estimates. Recount before eviction.
    private static int diskCount=-1, writes;
    private static long diskBytes;
    private static final long LIMIT=48L*1024*1024;
    private static final class Entry {
        final File file;
        final long bytes, modified;
        Entry(File file) {
            this.file=file;
            bytes=file.length();
            modified=file.lastModified();
        }
    }
    private static void trim(File dir,File written) {
        if(diskCount>=0) {
            diskCount++;
            diskBytes+=written.length();
            if(++writes%32!=0 || (diskBytes<=LIMIT && diskCount<=4096)) return;
        }
        File[] files=dir.listFiles();
        if(files==null) { diskCount=-1; return; }
        diskCount=files.length;
        diskBytes=0;
        List<Entry> entries=new ArrayList<>(diskCount);
        for(File file:files) {
            Entry entry=new Entry(file);
            entries.add(entry);
            diskBytes+=entry.bytes;
        }
        if(diskBytes<=LIMIT && diskCount<=4096) return;
        entries.sort(Comparator.comparingLong(entry->entry.modified));
        // Leave room for subsequent writes before scanning again.
        for(Entry entry:entries) {
            if(diskBytes<=LIMIT*95/100 && diskCount<=3900) break;
            if(entry.file.delete()) { diskBytes-=entry.bytes; diskCount--; }
        }
    }
    static final class Request {
        final String key;
        volatile boolean cancelled;
        volatile Runnable work;
        Request(String key) { this.key=key; }
        void cancel() {
            cancelled=true;
            Runnable pending=work;
            if(pending!=null) io.remove(pending);
        }
    }
    static Request load(Context context,Library.Song song,int size,Ready ready) {
        String key=key(song,size,song.artVersion);
        String version=recentVersions.get(key);
        Bitmap cached=version==null?null:playerArt.get(version);
        if(cached!=null || (version!=null && missing.get(version)!=null)) {
            ready.show(cached);
            return null;
        }
        Request request=new Request(key);
        load(context,song,size,request,ready,playerArt);
        return request;
    }
    private static String key(Library.Song song,int size,String revision) {
        return song.path+"|"+revision+"|"+song.albumKey()+"|"+size;
    }
    private static void load(Context context,Library.Song song,int size,Request request,Ready ready,LruCache<String,Bitmap> cache) {
        request.work=()->{
            request.work=null;
            if(request.cancelled) return;
            File override=custom(context,song.albumKey());
            File audio=new File(song.path);
            File audioDir=audio.getParentFile();
            String revision=song.artVersion==null?audio.lastModified()+":"+audio.length():song.artVersion;
            File sidecar=new File(audioDir,"cover.jpg");
            if(!sidecar.isFile()) sidecar=new File(audioDir,"folder.jpg");
            String suffix="|"+override.lastModified()+"|"+override.length()+"|"+sidecar.getName()+"|"+sidecar.lastModified()+"|"+sidecar.length();
            String sourceKey=key(song,0,revision)+suffix;
            String version=key(song,size,revision)+suffix;
            Bitmap b=cache.get(version);
            if(b==null && missing.get(version)==null) {
                File dir=directory(context);
                File thumb=new File(dir,UUID.nameUUIDFromBytes(version.getBytes(StandardCharsets.UTF_8)).toString());
                boolean exists=thumb.isFile();
                boolean knownMissing=missing.get(sourceKey)!=null || (exists && thumb.length()==0);
                if(!knownMissing) {
                    if(request.cancelled) return;
                    if(size<480) b=playerArt.get(key(song,480,revision)+suffix);
                    if(b==null && size<640) b=playerArt.get(key(song,640,revision)+suffix);
                    if(b!=null && b.getWidth()>size) b=Bitmap.createScaledBitmap(b,size,size,true);
                    if(b==null && exists) b=BitmapFactory.decodeFile(thumb.getPath());
                    if(b==null && !request.cancelled) {
                        try {
                            if(override.isFile()) {
                                b=decodeImage(null,override,size);
                                if(b==null) throw new IOException("Unreadable cover");
                            } else b=square(decode(song.path,sidecar,size,sourceKey));
                        } catch(IOException | RuntimeException failed) {
                            // Do not persist a transient read failure as a permanent zero-length cache hit.
                            main.post(()->{if(!request.cancelled) ready.show(null);});
                            return;
                        }
                        if(request.cancelled) return;
                        if(b!=null && b.getWidth()>size) b=Bitmap.createScaledBitmap(b,size,size,true);
                        if(dir.isDirectory() || dir.mkdirs()) {
                            AtomicFile atomic=new AtomicFile(thumb);
                            FileOutputStream out=null;
                            try {
                                out=atomic.startWrite();
                                if(b!=null && !b.compress(Bitmap.CompressFormat.JPEG,88,out)) throw new IOException();
                                atomic.finishWrite(out);
                                trim(dir,thumb);
                            } catch(IOException e) { if(out!=null) atomic.failWrite(out); }
                        }
                    }
                }
                if(b!=null) cache.put(version,b);
                else if(!request.cancelled) {
                    missing.put(sourceKey,true);
                    missing.put(version,true);
                }
            }
            if(request.cancelled) return;
            recentVersions.put(request.key,version);
            Bitmap result=b;
            main.post(()->{if(!request.cancelled) ready.show(result);});
        };
        io.execute(request.work);
    }
    static void cancel(ImageView view) {
        Object old=view.getTag();
        if(old instanceof Request) ((Request)old).cancel();
        view.setTag(null);
    }
    static void bind(ImageView view,Library.Song song,int size) {
        String key=key(song,size,song.artVersion);
        Object old=view.getTag();
        if(old instanceof Request && key.equals(((Request)old).key)) return;
        if(old==null) {
            view.removeOnAttachStateChangeListener(cancelOnDetach);
            view.addOnAttachStateChangeListener(cancelOnDetach);
        }
        cancel(view);
        Request request=new Request(key);
        view.setTag(request);
        String version=recentVersions.get(key);
        Bitmap bitmap=version==null?null:thumbnails.get(version);
        if(bitmap!=null) {
            view.setImageBitmap(bitmap);
            return;
        }
        view.setImageResource(R.drawable.note);
        if(version!=null && missing.get(version)!=null) return;
        load(view.getContext(),song,size,request,b->{
            if(b!=null && view.getTag()==request) view.setImageBitmap(b);
        },thumbnails);
    }
    private static final View.OnAttachStateChangeListener cancelOnDetach = new View.OnAttachStateChangeListener() {
        public void onViewAttachedToWindow(View view) {}
        public void onViewDetachedFromWindow(View view) {
            cancel((ImageView)view);
            view.removeOnAttachStateChangeListener(this);
        }
    };
    private static Bitmap decodeImage(byte[] bytes,File cover,int target) {
        BitmapFactory.Options o=new BitmapFactory.Options();
        o.inJustDecodeBounds=true;
        if(bytes!=null) BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        else BitmapFactory.decodeFile(cover.getPath(),o);
        o.inSampleSize=1;
        while(Math.max(o.outWidth,o.outHeight)/o.inSampleSize>target*2) o.inSampleSize*=2;
        o.inJustDecodeBounds=false;
        return bytes!=null ? BitmapFactory.decodeByteArray(bytes,0,bytes.length,o)
                : BitmapFactory.decodeFile(cover.getPath(),o);
    }
    private static Bitmap decode(String path,File cover,int target,String sourceKey) throws IOException {
        Embedded recent=lastEmbedded;
        byte[] bytes;
        if(recent!=null && recent.key.equals(sourceKey)) bytes=recent.bytes;
        else {
            MediaMetadataRetriever retriever=new MediaMetadataRetriever();
            try {
                retriever.setDataSource(path);
                bytes=retriever.getEmbeddedPicture();
            } finally { try { retriever.release(); } catch(Exception ignored) {} }
            lastEmbedded=bytes!=null && bytes.length<=512*1024 ? new Embedded(sourceKey,bytes) : null;
        }
        if(bytes==null && !cover.isFile()) return null;
        Bitmap decoded=decodeImage(bytes,cover,target);
        if(decoded==null) throw new IOException("Invalid cover data");
        return decoded;
    }
}

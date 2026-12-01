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
            1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    static final LruCache<String,Bitmap> cache = new LruCache<String,Bitmap>(6*1024*1024) {
        protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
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
    static void forgetVersions() { recentVersions.evictAll(); }
    private static File directory(Context context) {
        return new File(context.getCacheDir(),"jackets-v1");
    }
    static boolean clear(Context context) {
        cache.evictAll(); missing.evictAll(); forgetVersions();
        File[] files=directory(context).listFiles();
        boolean ok=true;
        if(files!=null) for(File file:files) if(!file.delete()) ok=false;
        return ok;
    }
    private static int writes;
    private static void trim(File dir) {
        if(writes++ % 32 != 0) return;
        File[] files=dir.listFiles();
        if(files==null) return;
        long bytes=0;
        for(File f:files) bytes+=f.length();
        long limit=48L*1024*1024;
        if(bytes<=limit && files.length<=4096) return;
        Arrays.sort(files,Comparator.comparingLong(File::lastModified));
        int count=files.length;
        for(File f:files) {
            if(bytes<=limit && count<=4096) break;
            long size=f.length();
            if(f.delete()) { bytes-=size; count--; }
        }
    }
    private static class Request {
        final String key;
        volatile boolean cancelled;
        Runnable work;
        Request(String key) { this.key=key; }
        void cancel() {
            cancelled=true;
            if(work!=null) io.remove(work);
        }
    }
    static void load(Context context,Library.Song song,int size,Ready ready) {
        load(context,song,size,new Request(key(song,size)),ready);
    }
    private static String key(Library.Song song,int size) {
        return song.path+"|"+song.artVersion+"|"+song.albumKey()+"|"+size;
    }
    static Bitmap cached(Library.Song song,int size) {
        String version=recentVersions.get(key(song,size));
        return version==null?null:cache.get(version);
    }
    private static void load(Context context,Library.Song song,int size,Request request,Ready ready) {
        request.work=()->{
            if(request.cancelled) return;
            File override=custom(context,song.albumKey());
            File audioDir=new File(song.path).getParentFile();
            File sidecar=new File(audioDir,"cover.jpg");
            if(!sidecar.isFile()) sidecar=new File(audioDir,"folder.jpg");
            String version=request.key+"|"+override.lastModified()+"|"+override.length()+"|"+sidecar.getName()+"|"+sidecar.lastModified()+"|"+sidecar.length();
            Bitmap b=cache.get(version);
            if(b==null && missing.get(version)==null) {
                File dir=directory(context);
                File thumb=new File(dir,UUID.nameUUIDFromBytes(version.getBytes(StandardCharsets.UTF_8)).toString());
                boolean knownMissing=thumb.isFile() && thumb.length()==0;
                if(!knownMissing) {
                    if(thumb.isFile()) b=BitmapFactory.decodeFile(thumb.getPath());
                    if(b==null && !request.cancelled) {
                        if(override.isFile()) b=BitmapFactory.decodeFile(override.getPath());
                        if(b==null) b=square(decode(song.path,size));
                        if(b!=null && b.getWidth()>size) b=Bitmap.createScaledBitmap(b,size,size,true);
                        if(dir.isDirectory() || dir.mkdirs()) {
                            AtomicFile atomic=new AtomicFile(thumb);
                            FileOutputStream out=null;
                            try {
                                out=atomic.startWrite();
                                if(b!=null && !b.compress(Bitmap.CompressFormat.JPEG,88,out)) throw new IOException();
                                atomic.finishWrite(out);
                                trim(dir);
                            } catch(IOException e) { if(out!=null) atomic.failWrite(out); }
                        }
                    }
                }
                if(b!=null) cache.put(version,b);
                else if(!request.cancelled) missing.put(version,true);
            }
            if(b!=null) recentVersions.put(request.key,version);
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
        String key=key(song,size);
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
        Bitmap bitmap=version==null?null:cache.get(version);
        if(bitmap!=null) {
            view.setImageBitmap(bitmap);
            return;
        }
        view.setImageResource(R.drawable.note);
        load(view.getContext(),song,size,request,b->{
            if(b!=null && view.getTag()==request) view.setImageBitmap(b);
        });
    }
    private static final View.OnAttachStateChangeListener cancelOnDetach = new View.OnAttachStateChangeListener() {
        public void onViewAttachedToWindow(View view) {}
        public void onViewDetachedFromWindow(View view) {
            cancel((ImageView)view);
            view.removeOnAttachStateChangeListener(this);
        }
    };
    static Bitmap decode(String path,int target) {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(path);
            byte[] bytes = retriever.getEmbeddedPicture();
            File folder = new File(path).getParentFile();
            File cover = new File(folder,"cover.jpg");
            if (!cover.isFile()) cover = new File(folder,"folder.jpg");
            if (bytes == null && !cover.isFile()) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            if (bytes != null) BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
            else BitmapFactory.decodeFile(cover.getPath(),o);
            o.inSampleSize = 1;
            while (Math.max(o.outWidth,o.outHeight)/o.inSampleSize > target*2) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            return bytes != null ? BitmapFactory.decodeByteArray(bytes,0,bytes.length,o) : BitmapFactory.decodeFile(cover.getPath(),o);
        } catch (Exception e) { return null; }
        finally { try { retriever.release(); } catch (Exception ignored) {} }
    }
}

package jp.xz.music;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.audiofx.Equalizer;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.IntFunction;

public class Home extends Activity {
    static final int BG=0xff101014, PANEL=0xff202025, WHITE=0xfffafafa, MUTED=0xffbabac2, PINK=0xffff5478;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final Handler main=new Handler(Looper.getMainLooper());
    Library library=new Library();
    Playback service;
    LinearLayout root, content, tabs;
    private ViewTreeObserver.OnGlobalLayoutListener keyboardLayout;
    String page="ライブラリ", detail="", query="", status="読み込み中…";
    String detailKind="", detailKey="";
    boolean searchTab, loading, full;
    SeekBar timeline;
    TextView elapsed;
    ImageButton playButton, shuffleButton;
    ImageView playerCover, miniCover;
    boolean waitingForArt;
    private Covers.Request playerCoverWork;
    TextView playerTitle, playerArtist, playerAlbum, playerDot;
    Library.Song displayedSong;
    int displayedSession;
    boolean displayedPlaying, displayedShuffle;
    String editingAlbum;
    Spectrum spectrum;
    float[] pausedSpectrum;
    int spectrumSession, artworkSlide;
    float backSwipeX, backSwipeY;
    boolean trackingBackSwipe, backSwipeHandled;
    boolean showingQueue;
    QueuePanel queuePanel;
    boolean visible, rebuildOnStart;
    private boolean keepPositions;
    final ServiceConnection connection=new ServiceConnection() {
        public void onServiceConnected(ComponentName name,IBinder binder) {
            service=((Playback.Link)binder).get();
            service.changed=Home.this::playbackChanged;
            service.restoreQueue(library);
            if(full) screen(); else footer();
        }
        public void onServiceDisconnected(ComponentName name) { service=null; full=false; showingQueue=false; screen(); }
    };
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if(state!=null) {
            editingAlbum=state.getString("editingAlbum");
            showingQueue=state.getBoolean("showingQueue");
            full=state.getBoolean("full",showingQueue);
            page=state.getString("page",page);
            parent=state.getString("parent",parent);
            detail=state.getString("detail","");
            detailKey=state.getString("detailKey","");
            detailKind=state.getString("detailKind","");
            parentDetail=state.getString("parentDetail","");
            parentDetailKey=state.getString("parentDetailKey","");
            parentDetailKind=state.getString("parentDetailKind","");
            query=state.getString("query","");
            searchTab=state.getBoolean("searchTab");
            fromSearch=state.getBoolean("fromSearch");
            Bundle offsets=state.getBundle("listOffsets");
            if(offsets!=null) for(String key:offsets.keySet()) {
                int[] value=offsets.getIntArray(key);
                if(value!=null && value.length==2) positions.put(key,value);
            }
        }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        screen();
        bindService(new Intent(this,Playback.class),connection,BIND_AUTO_CREATE);
        if(!permitted()) requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},3);
    }
    boolean permitted() { return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED; }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g) {
        super.onRequestPermissionsResult(r,p,g);
        if(r==4) {
            boolean allowed=g.length>0 && g[0]==PackageManager.PERMISSION_GRANTED;
            getPreferences(0).edit().putBoolean("spectrum",allowed).apply();
            if(!allowed) toast("バー表示には録音権限が必要です。");
            screen();
            return;
        }
        if(permitted()) refresh(); else { status="音楽を表示するにはストレージのアクセスを許可してください。"; screen(); }
    }
    void refresh() { loadLibrary(true); }
    void loadLibrary(boolean force) {
        if(!permitted()) { requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},3); return; }
        if(loading) return;
        loading=true;
        LibraryCache.load(this,force);
    }
    void libraryReady(Library result, boolean fresh) {
        loading=false;
        if(!permitted()) return;
        if(result==null) {
            status="曲を読み込めません。権限を確認して再読み込みしてください。";
        } else {
            if(result==library) return;
            library=result;
            if(fresh) Covers.forgetVersions();
            if(service!=null) {
                service.restoreQueue(result);
                if(fresh && service.current()!=null) service.refreshCover();
            }
            status="本体またはSDカードのMusicフォルダーに曲を追加してください。";
            if(visible && !result.warnings.isEmpty()) toast(TextUtils.join("\n",result.warnings));
        }
        if(!visible) { rebuildOnStart=true; return; }
        if(!full) screen();
        else if(playerTitle!=null && service!=null && service.current()!=null) updateTrack(service.current());
    }
    int dp(float n) { return (int)(getResources().getDisplayMetrics().density*n+.5f); }
    LinearLayout box(boolean horizontal) {
        LinearLayout l=new LinearLayout(this);
        l.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if(horizontal) l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }
    void pad(View v,int x,int y) { v.setPadding(dp(x),dp(y),dp(x),dp(y)); }
    GradientDrawable shape(int color,int radius) {
        GradientDrawable g=new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(radius)); return g;
    }
    TextView label(String s,int size,int color) {
        TextView t=new TextView(this);
        t.setText(s); t.setTextSize(size); t.setTextColor(color);
        t.setShadowLayer(0,0,0,Color.TRANSPARENT);
        return t;
    }
    void bold(TextView t) { t.setTypeface(Typeface.DEFAULT,Typeface.BOLD); }
    void single(TextView t) { t.setSingleLine(); t.setEllipsize(TextUtils.TruncateAt.END); }
    void marquee(TextView t) {
        t.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        t.setMarqueeRepeatLimit(Integer.MAX_VALUE);
        t.setHorizontallyScrolling(true);
        t.setFocusable(true);
        t.setFocusableInTouchMode(true);
        t.postDelayed(()->{ if(t.isAttachedToWindow()) t.setSelected(true); },1200);
    }
    private String stripFeaturing(String title) {
        if(title==null) return "";
        return title.replaceAll("(?i)\\s*\\(feat\\.[^)]*\\)","")
                    .replaceAll("(?i)\\s*feat\\..*","")
                    .trim();
    }
    private boolean isUnknownAlbum(String album) {
        if(album==null || album.isEmpty()) return true;
        String folded=Library.fold(album);
        return folded.contains("不明") || folded.contains("unknown album") || folded.contains("<unknown>");
    }
    TextView action(String s,Runnable fn) {
        TextView t=label(s,16,PINK); t.setGravity(Gravity.CENTER); pad(t,10,4); t.setMinHeight(dp(46)); t.setOnClickListener(v -> fn.run()); return t;
    }
    void stretch(LinearLayout layout,View v,boolean horizontal) {
        layout.addView(v,new LinearLayout.LayoutParams(horizontal ? 0 : -1,horizontal ? -2 : 0,1));
    }
    void toast(String message) { Toast.makeText(this,message,Toast.LENGTH_LONG).show(); }
    boolean deep() { return !searchTab && !page.equals("ライブラリ"); }
    ImageButton icon(int drawable,String name,Runnable click) {
        ImageButton b=new ImageButton(this);
        b.setImageResource(drawable); b.setColorFilter(WHITE); b.setContentDescription(name);
        b.setBackground(null); pad(b,10,8);
        b.setMinimumHeight(dp(48)); b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.setOnClickListener(v->click.run()); return b;
    }
    ImageButton icon(android.graphics.drawable.Drawable drawable,String name,Runnable click) {
        ImageButton b=new ImageButton(this);
        b.setImageDrawable(drawable); b.setColorFilter(WHITE); b.setContentDescription(name);
        b.setBackground(null); pad(b,10,8);
        b.setMinimumHeight(dp(48)); b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.setOnClickListener(v->click.run()); return b;
    }
    private void setupSkipOnLongPress(ImageButton b,final int direction){
        final boolean[] longPressed={false};
        final Runnable[] repeater=new Runnable[1];
        b.setOnTouchListener((v,event)->{
            switch(event.getActionMasked()){
                case MotionEvent.ACTION_DOWN:
                    longPressed[0]=false;
                    main.removeCallbacks(repeater[0]);
                    repeater[0]=()->{
                        longPressed[0]=true;
                        if(service!=null) service.seek(Math.max(0,Math.min(service.duration(),service.position()+direction*10000)));
                        main.postDelayed(repeater[0],120);
                    };
                    main.postDelayed(repeater[0],400);
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(repeater[0]);
                    break;
            }
            return false;
        });
        b.setOnClickListener(v->{ if(!longPressed[0]) service.step(direction); });
    }
    private android.graphics.drawable.Drawable playIcon() {
        int size=dp(18);
        Bitmap bitmap=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
        bitmap.setDensity(getResources().getDisplayMetrics().densityDpi);
        Canvas canvas=new Canvas(bitmap);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(WHITE); paint.setStyle(Paint.Style.FILL);
        Path path=new Path();
        path.moveTo(dp(3),dp(2));
        path.lineTo(size-dp(4),size/2f);
        path.lineTo(dp(3),size-dp(2));
        path.close();
        canvas.drawPath(path,paint);
        return new android.graphics.drawable.BitmapDrawable(getResources(),bitmap);
    }
    private android.graphics.drawable.Drawable pauseIcon() {
        int size=dp(18);
        Bitmap bitmap=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
        bitmap.setDensity(getResources().getDisplayMetrics().densityDpi);
        Canvas canvas=new Canvas(bitmap);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(WHITE); paint.setStyle(Paint.Style.FILL);
        float bar=dp(5),gap=dp(3);
        canvas.drawRect((size-gap)/2-bar,dp(2),(size-gap)/2,size-dp(2),paint);
        canvas.drawRect((size+gap)/2,dp(2),(size+gap)/2+bar,size-dp(2),paint);
        return new android.graphics.drawable.BitmapDrawable(getResources(),bitmap);
    }
    private android.graphics.drawable.Drawable fastForwardIcon() {
        int size=dp(18);
        Bitmap bitmap=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
        bitmap.setDensity(getResources().getDisplayMetrics().densityDpi);
        Canvas canvas=new Canvas(bitmap);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(WHITE); paint.setStyle(Paint.Style.FILL);
        Path path=new Path();
        float mid=size/2f;
        path.moveTo(dp(1),dp(1)); path.lineTo(mid,mid); path.lineTo(dp(1),size-dp(1)); path.close();
        canvas.drawPath(path,paint);
        path.reset();
        path.moveTo(mid,dp(1)); path.lineTo(size-dp(1),mid); path.lineTo(mid,size-dp(1)); path.close();
        canvas.drawPath(path,paint);
        return new android.graphics.drawable.BitmapDrawable(getResources(),bitmap);
    }
    private void unbindScreen() {
        main.removeCallbacks(tick);
        cancelPlayerCover();
        if(searchWork!=null) { searchWork.cancel(true); searchWork=null; }
        if(keyboardLayout!=null) {
            root.getViewTreeObserver().removeOnGlobalLayoutListener(keyboardLayout);
            keyboardLayout=null;
        }
        if(spectrum!=null) {
            if(service!=null && service.sessionId()==spectrumSession) pausedSpectrum=spectrum.copyPeaks();
            spectrum.suspend();
            spectrum=null;
        }
        content=tabs=null;
        timeline=null;
        playerCover=miniCover=null;
        waitingForArt=false;
        elapsed=playerTitle=playerArtist=playerAlbum=playerDot=null;
        playButton=shuffleButton=null;
        displayedSong=null;
    }
    void screen() {
        backSwipeHandled=false;
        trackingBackSwipe=false;
        unbindScreen();
        if(!keepPositions) positions.clear();
        keepPositions=false;
        if(service!=null && service.current()==null) showingQueue=false;
        queuePanel=full && showingQueue && service!=null ? new QueuePanel(this,service,queuePanel) : null;
        root=box(false); root.setBackgroundColor(BG); setContentView(root);
        if(full) { playerScreen(); return; }
        LinearLayout top=box(true); pad(top,14,6); root.addView(top);
        if(!searchTab && !page.equals("ライブラリ")) top.addView(backButton(false),dp(48),dp(48));
        TextView title=label(searchTab ? "検索" : page.equals("詳細") ? detail : page,30,WHITE);
        bold(title); single(title); stretch(top,title,true);
        if(deep()) top.addView(icon(R.drawable.tab_search,"検索",()->{searchTab=true; screen();}),dp(48),dp(48));
        options(top);
        content=box(false); pad(content,14,0); stretch(root,content,false);
        divider(root);
        tabs=box(true); root.addView(tabs);
        if(searchTab) {
            search();
            LinearLayout surface=root;
            Rect frame=new Rect();
            keyboardLayout=()->{
                if(surface!=root) return;
                surface.getWindowVisibleDisplayFrame(frame);
                boolean typing=surface.getRootView().getHeight()-frame.bottom>dp(120);
                top.setVisibility(typing?View.GONE:View.VISIBLE);
                tabs.setVisibility(typing?View.GONE:View.VISIBLE);
            };
            surface.getViewTreeObserver().addOnGlobalLayoutListener(keyboardLayout);
        } else if(page.equals("ライブラリ")) libraryHome();
        else if(page.equals("詳細")) {
            tracks(detailSongs());
        }
        else if(page.equals("曲")) tracks(library.songs);
        else groups();
        footer();
    }
    ImageButton backButton(boolean down) {
        ImageButton button=icon(R.drawable.nav_back,"戻る",this::back);
        pad(button,4,4);
        if(down) button.setRotation(-90);
        return button;
    }
    TextView tab(String name,int drawable,boolean selected,Runnable click) {
        TextView t=action(name,click);
        int color=selected?PINK:MUTED;
        android.graphics.drawable.Drawable image=getDrawable(drawable).mutate();
        image.setTint(color);
        image.setBounds(0,0,dp(21),dp(21));
        t.setCompoundDrawables(null,image,null,null);
        t.setMinHeight(dp(48)); t.setTextSize(12); t.setTextColor(color);
        pad(t,0,4); t.setSelected(selected); t.setBackgroundResource(R.drawable.library_row);
        return t;
    }
    void footer() {
        if(full || tabs==null) return;
        Library.Song song=service==null?null:service.current();
        boolean active=service!=null && service.playing();
        if(tabs.getChildCount()>0 && displayedSong==song) {
            if(waitingForArt && miniCover!=null && song!=null && !service.preparing()) {
                waitingForArt=false;
                Covers.bind(miniCover,song,96);
            }
            updatePlaying(active);
            return;
        }
        displayedSong=song;
        displayedPlaying=active;
        playButton=null;
        tabs.removeAllViews();
        waitingForArt=false;
        miniCover=null;
        int height=dp(50);
        Runnable home=()->{page="ライブラリ"; searchTab=false; screen();};
        if(deep()) tabs.addView(icon(R.drawable.tab_library,"ライブラリ",home),dp(48),height);
        else tabs.addView(tab("ライブラリ",R.drawable.tab_library,!searchTab,home),new LinearLayout.LayoutParams(0,height,0.6f));
        LinearLayout statusBar=box(true);
        pad(statusBar,4,0);
        statusBar.setBackgroundResource(R.drawable.library_row);
        statusBar.setOnClickListener(v->{full=true; screen();});
        statusBar.setContentDescription("再生画面");
        if(song==null) {
            TextView empty=label("再生停止",14,MUTED); empty.setGravity(Gravity.CENTER);
            stretch(statusBar,empty,true);
        } else {
            waitingForArt=service.preparing();
            miniCover=cover(waitingForArt ? null : song,36);
            statusBar.addView(miniCover,dp(36),dp(36));
            LinearLayout words=box(false); pad(words,5,0);
            TextView title=label(stripFeaturing(song.title),14,WHITE), artist=label(song.artist,11,MUTED);
            single(title); single(artist); marquee(title); marquee(artist); words.addView(title,-1,-2); words.addView(artist,-1,-2);
            stretch(statusBar,words,true);
            statusBar.setContentDescription("再生画面、"+stripFeaturing(song.title)+"、"+song.artist);
        }
        if(song!=null) {
            playButton=icon(active?pauseIcon():playIcon(),
                    active?"一時停止":"再生",service::toggle);
            pad(playButton,4,5);
            statusBar.addView(playButton,dp(40),height);
            if(deep()) statusBar.addView(icon(fastForwardIcon(),"10秒早送り",()->service.seek(Math.min(service.duration(),service.position()+10000))),dp(38),height);
        }
        statusBar.setClickable(song!=null); statusBar.setFocusable(song!=null);
        if(song==null) statusBar.setContentDescription("再生停止");

        tabs.addView(statusBar,new LinearLayout.LayoutParams(0,height,2));
        if(!deep()) tabs.addView(tab("検索",R.drawable.tab_search,searchTab,()->{
            searchTab=true; page="ライブラリ"; screen();
        }),new LinearLayout.LayoutParams(0,height,0.6f));
    }
    ImageView cover(Library.Song s,int size) {
        ImageView image=new ImageView(this);
        image.setBackground(shape(PANEL,7)); image.setClipToOutline(true);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if(s==null) image.setImageResource(R.drawable.note);
        else Covers.bind(image,s,size<=64 ? 96 : 240);
        return image;
    }
    void divider(LinearLayout parent) {
        View line=new View(this);
        line.setBackgroundColor(0xff424248);
        parent.addView(line,-1,dp(1));
    }
    String[] categories() {
        return getPreferences(0).getString("categories","アーティスト,アルバム,曲,プレイリスト").split(",");
    }
    void reorderCategories() {
        String[] names=categories();
        new AlertDialog.Builder(this).setTitle("移動する項目").setItems(names,(d,i)->{
            new AlertDialog.Builder(this).setTitle("移動先").setItems(new String[]{"1番目","2番目","3番目","4番目"},(dialog,to)->{
                List<String> order=new ArrayList<>(Arrays.asList(names));
                order.add(to,order.remove(i));
                getPreferences(0).edit().putString("categories",TextUtils.join(",",order)).apply(); screen();
            }).show();
        }).show();
    }
    private String sortKey() {
        if (!page.equals("詳細")) return "sort" + page;
        return "sortDetail:" + detailKind + (detailKind.equals("プレイリスト") ? ":" + detailKey : "");
    }
    private <T> List<T> ordered(List<T> original,Function<T,String> title) {
        int mode=getPreferences(0).getInt(sortKey(),0);
        if(mode==0 || (mode==1 && (page.equals("曲") || page.equals("アルバム")))) return original;
        List<T> copy=new ArrayList<>(original);
        Comparator<T> byTitle=Comparator.comparing(title,String.CASE_INSENSITIVE_ORDER);
        copy.sort(mode==1?byTitle:byTitle.reversed());
        return copy;
    }
    void libraryHome() {
        LinearLayout header=box(false);
        for(String category:categories()) {
            LinearLayout row=box(true);
            pad(row,10,4);
            row.setMinimumHeight(dp(48));
            row.setBackgroundResource(R.drawable.library_row);
            row.setFocusable(true);
            row.setContentDescription(category);
            row.setOnClickListener(v -> { page=category; screen(); });
            stretch(row,label(category,16,PINK),true);
            row.addView(forwardIndicator(),dp(24),dp(24));
            header.addView(row);
            divider(header);
        }
        TextView heading=label("最近追加したアルバム",21,WHITE); bold(heading); pad(heading,0,8); header.addView(heading);
        albums(library.recentAlbums,header);
    }
    ImageView forwardIndicator() {
        ImageView arrow=new ImageView(this);
        arrow.setImageResource(R.drawable.nav_back);
        arrow.setColorFilter(MUTED);
        arrow.setRotation(180);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return arrow;
    }
    void albums(List<Library.Song> original,View header) {
        List<Library.Song> songs=header==null?ordered(original,s->s.album):original;
        showAlbums(rows(songs.size(),i->{
            Library.Song s=songs.get(i);
            return new Row(s.album,s.albumArtist,s,()->openDetail(s.album,"アルバム",s.albumKey()));
        }),header);
    }
    void groups() {
        if(page.equals("アルバム")) { albums(library.albumCovers,null); return; }
        boolean artists=page.equals("アーティスト");
        Map<String,List<Library.Song>> groups=artists ? library.artists : library.playlists;
        List<String> names=ordered(new ArrayList<>(groups.keySet()),name->name);
        show(rows(names.size(),i->{
            String name=names.get(i);
            List<Library.Song> list=groups.get(name);
            return new Row(name,list.size()+"曲",list.isEmpty()?null:list.get(0),
                    ()->openDetail(name,artists?"アーティスト":"プレイリスト",name));
        }),artists ? status : "iTunesやボカコレから転送したプレイリストがここに表示されます。");
    }
    String parent="ライブラリ";
    boolean fromSearch;
    String parentDetail="", parentDetailKind="", parentDetailKey="";
    List<Library.Song> detailSongs() {
        if(detailKind.equals("プレイリスト")) return library.playlists.getOrDefault(detailKey,Collections.emptyList());
        return (detailKind.equals("アルバム") ? library.albums : library.artists)
                .getOrDefault(detailKey,Collections.emptyList());
    }
    void openDetail(String name,String kind,String key) {
        fromSearch=searchTab;
        searchTab=false;
        parentDetail=detail; parentDetailKind=detailKind; parentDetailKey=detailKey;
        parent=page; detail=name; detailKind=kind; detailKey=key; page="詳細"; screen();
    }
    void play(List<Library.Song> songs,int i) { if(service!=null) service.play(songs,i); }
    void tracks(List<Library.Song> original) {
        List<Library.Song> songs=ordered(original,s->s.title);
        View shuffle=null;
        if(!songs.isEmpty() && (page.equals("曲") || (page.equals("詳細") && detailKind.equals("プレイリスト")))) {
            shuffle=action("シャッフル再生",()->{if(service!=null) service.playShuffled(songs);});
        }
        show(rows(songs.size(),i->{
            Library.Song s=songs.get(i);
            return new Row(s.title,s.artist+" · "+s.album,s,()->play(songs,i));
        }),page.equals("詳細") ? "このリストに曲はありません。" : status,shuffle);
    }
    void search() {
        EditText field=new EditText(this); field.setSingleLine(); field.setHint("曲・アーティスト・アルバム"); field.setText(query);
        View.OnClickListener dismiss=v->{
            android.view.inputmethod.InputMethodManager ime=(android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
            ime.hideSoftInputFromWindow(field.getWindowToken(),0);
        };
        content.setOnClickListener(dismiss);
        field.setSelection(query.length()); content.addView(field);
        Runnable results=()-> {
            if(field.getParent()!=content || !searchTab || full || isDestroyed()) return;
            String input=query;
            Library source=library;
            if(searchWork!=null) searchWork.cancel(true);
            searchWork=worker.submit(()->{
                String needle=Library.fold(input.trim());
                Library.Results matches=source.search(needle);
                if(Thread.currentThread().isInterrupted()) return;
                main.post(()->{
                    if(isDestroyed() || field.getParent()!=content || !searchTab || full
                            || library!=source || !query.equals(input)) return;
                    while(content.getChildCount()>1) content.removeViewAt(1);
                    if(matches.size()==0) content.addView(label(needle.isEmpty() ? "ライブラリを検索" : "該当する曲がありません。",16,MUTED));
                    else show(rows(matches.size(),i->searchRow(matches,i)),"");
                });
            });
        };
        results.run();
        field.addTextChangedListener(new TextWatcher(){
            public void afterTextChanged(Editable s) {
                query=s.toString();
                if(searchWork!=null) searchWork.cancel(true);
                main.removeCallbacks(results); main.postDelayed(results,150);
            }
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {}
        });
    }
    private Future<?> searchWork;
    private Row searchRow(Library.Results matches,int i) {
        if(i<matches.groups.size()) {
            Library.Group group=matches.groups.get(i);
            String name=group.name(), kind=group.album?"アルバム":"アーティスト";
            return new Row(name,kind+" · "+group.tracks.size()+"曲",group.first,
                    ()->openDetail(name,kind,group.album?group.first.albumKey():name));
        }
        int at=i-matches.groups.size();
        Library.Song song=matches.songs.get(at);
        return new Row(song.title,"曲 · "+song.artist,song,()->play(matches.songs,at));
    }
    // Resolve labels and actions only for positions requested by the list adapter.
    private static List<Row> rows(int count,IntFunction<Row> factory) {
        return new AbstractList<Row>() {
            @Override public int size() { return count; }
            @Override public Row get(int index) { return factory.apply(index); }
        };
    }
    static class Row {
        final String title,sub; final Library.Song song; final Runnable click;
        Row(String t,String s,Library.Song song,Runnable click) { title=t; sub=s; this.song=song; this.click=click; }
    }
    LinearLayout cell(boolean tile) {
        LinearLayout cell=box(!tile);
        pad(cell,0,4);
        ImageView art=tile ? new ImageView(this) {
            @Override protected void onMeasure(int width,int height) {
                int side=MeasureSpec.getSize(width);
                setMeasuredDimension(side,side);
            }
        } : new ImageView(this);
        art.setScaleType(ImageView.ScaleType.FIT_CENTER);
        art.setBackground(shape(PANEL,7)); art.setClipToOutline(true);
        cell.addView(art,tile?-1:dp(46),tile?-2:dp(46));
        LinearLayout words=box(false); pad(words,tile?0:10,3);
        TextView title=label("",16,WHITE), sub=label("",13,MUTED);
        single(title); single(sub);
        words.addView(title,-1,-2); words.addView(sub,-1,-2);
        if(tile) cell.addView(words,-1,-2); else stretch(cell,words,true);
        return cell;
    }
    void bindCell(LinearLayout cell,Row row,boolean tile) { bindCell(cell,row,tile,0); }
    void bindCell(LinearLayout cell,Row row,boolean tile,int tileSize) {
        ImageView art=(ImageView)cell.getChildAt(0);
        if(row.song!=null) Covers.bind(art,row.song,tile?(tileSize>0?tileSize:Math.min(1024,Math.max(320,(getResources().getDisplayMetrics().widthPixels-dp(40))/2))):96);
        else { Covers.cancel(art); art.setImageResource(R.drawable.note); }
        LinearLayout words=(LinearLayout)cell.getChildAt(1);
        ((TextView)words.getChildAt(0)).setText(row.title);
        ((TextView)words.getChildAt(1)).setText(row.sub);
    }
    void showAlbums(List<Row> rows,View header) {
        boolean landscape=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        final int columns=landscape?3:2;
        final int tileSize=Math.min(1024,Math.max(320,(getResources().getDisplayMetrics().widthPixels-dp(40)-dp(12)*(columns-1))/columns));
        ListView list=new ListView(this);
        list.setDivider(null);
        list.setRecyclerListener(row->{
            LinearLayout pair=(LinearLayout)row;
            for(int c=0;c<columns;c++) {
                LinearLayout tile=(LinearLayout)pair.getChildAt(c*2);
                Covers.cancel((ImageView)tile.getChildAt(0));
            }
        });
        if(header!=null) list.addHeaderView(header,null,false);
        if(rows.isEmpty()) list.addHeaderView(label(status,16,MUTED),null,false);
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return (rows.size()+columns-1)/columns;}
            public Object getItem(int i){return rows.get(columns*i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                LinearLayout pair=(LinearLayout)recycled;
                if(pair==null){
                    pair=box(true); pair.setGravity(Gravity.TOP);
                    for(int c=0;c<columns;c++) {
                        if(c>0) pair.addView(new View(Home.this),dp(12),1);
                        stretch(pair,cell(true),true);
                    }
                }
                for(int col=0;col<columns;col++){
                    LinearLayout tile=(LinearLayout)pair.getChildAt(col*2);
                    int pos=i*columns+col;
                    tile.setVisibility(pos<rows.size()?View.VISIBLE:View.INVISIBLE);
                    if(pos<rows.size()){
                        Row row=rows.get(pos); bindCell(tile,row,true,tileSize);
                        tile.setOnClickListener(v->row.click.run());
                    } else Covers.cancel((ImageView)tile.getChildAt(0));
                }
                return pair;
            }
        });
        mountList(list);
    }
    void show(List<Row> rows,String empty) { show(rows,empty,null); }
    void show(List<Row> rows,String empty,View header) {
        if(rows.isEmpty()) { TextView msg=label(empty,16,MUTED); pad(msg,4,12); content.addView(msg); return; }
        ListView list=new ListView(this);
        if(header!=null) list.addHeaderView(header,null,false);
        boolean groups=!searchTab && (page.equals("プレイリスト") || page.equals("アーティスト"));
        list.setRecyclerListener(row->Covers.cancel((ImageView)((LinearLayout)row).getChildAt(0)));
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return rows.size();}
            public Row getItem(int i){return rows.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View convert,ViewGroup parent){
                LinearLayout item=(LinearLayout)convert;
                if(item==null) {
                    item=cell(false);
                    if(groups) item.addView(forwardIndicator(),dp(24),dp(24));
                }
                bindCell(item,getItem(i),false); return item;
            }
        });
        if(searchTab) list.setOnTouchListener((v,event)->{
            if(event.getActionMasked()==MotionEvent.ACTION_UP && list.pointToPosition((int)event.getX(),(int)event.getY())==ListView.INVALID_POSITION)
                content.performClick();
            return false;
        });
        list.setOnItemClickListener((a,b,i,id)->{
            int pos=i-list.getHeaderViewsCount();
            if(pos>=0 && pos<rows.size()) rows.get(pos).click.run();
        });
        mountList(list);
    }
    final Map<String,int[]> positions=new LinkedHashMap<String,int[]>(32,.75f,true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String,int[]> eldest) { return size()>32; }
    };
    void mountList(ListView list) {
        String key=searchTab ? "検索" : page.equals("詳細") ? detailKind+"\n"+detailKey : page;
        if (!searchTab) key+="\n"+getPreferences(0).getInt(sortKey(),0);
        FrameLayout frame=new FrameLayout(this);
        frame.addView(list,-1,-1);
        ImageButton up=icon(R.drawable.nav_back,"上に戻る",()->list.setSelection(0));
        up.setRotation(90); up.setBackground(shape(PANEL,24)); up.setElevation(dp(4));
        FrameLayout.LayoutParams placement=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.BOTTOM|Gravity.RIGHT);
        placement.setMargins(0,0,dp(6),dp(14)); frame.addView(up,placement);
        up.setVisibility(View.GONE);
        int[] pos=positions.computeIfAbsent(key,k->new int[2]);
        list.setSelectionFromTop(Math.min(pos[0],Math.max(0,list.getCount()-1)),pos[1]);
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView v,int state){}
            public void onScroll(AbsListView v,int first,int visible,int total){
                if(v.getChildCount()>0) { pos[0]=first; pos[1]=v.getChildAt(0).getTop(); }
                up.setVisibility(first>0?View.VISIBLE:View.GONE);
            }
        });
        stretch(content,frame,false);
    }
    private void chooseLauncherIcon() {
        ComponentName record=new ComponentName(this,getPackageName()+".RecordLauncher");
        ComponentName note=new ComponentName(this,getPackageName()+".NoteLauncher");
        PackageManager packages=getPackageManager();
        int selected=packages.getComponentEnabledSetting(record)==PackageManager.COMPONENT_ENABLED_STATE_ENABLED?0:1;
        String[] names={"レコード（新）","音符（従来）"};
        int[] icons={R.drawable.launcher_record,R.drawable.note};
        ArrayAdapter<String> choices=new ArrayAdapter<String>(this,android.R.layout.simple_list_item_single_choice,names) {
            @Override public View getView(int position,View recycled,ViewGroup parent) {
                TextView row=(TextView)super.getView(position,recycled,parent);
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(icons[position],0,0,0);
                row.setCompoundDrawablePadding(dp(12));
                return row;
            }
        };
        new AlertDialog.Builder(this).setTitle("アプリアイコン")
                .setSingleChoiceItems(choices,selected,null)
                .setNegativeButton("キャンセル",null)
                .setPositiveButton("適用",(dialog,which)->{
                    int choice=((AlertDialog)dialog).getListView().getCheckedItemPosition();
                    if(choice==selected || choice==ListView.INVALID_POSITION) return;
                    setLauncherIcon(choice==0?record:note,choice==0?note:record);
                }).show();
    }

    private void setLauncherIcon(ComponentName enable,ComponentName disable) {
        PackageManager packages=getPackageManager();
        int enabled=PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        int disabled=PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        int flags=PackageManager.DONT_KILL_APP;
        if(Build.VERSION.SDK_INT>=33) {
            packages.setComponentEnabledSettings(Arrays.asList(
                    new PackageManager.ComponentEnabledSetting(enable,enabled,flags),
                    new PackageManager.ComponentEnabledSetting(disable,disabled,flags)));
        } else {
            packages.setComponentEnabledSetting(enable,enabled,flags);
            packages.setComponentEnabledSetting(disable,disabled,flags);
        }
        toast("ホーム画面のアイコンを変更しました。");
    }

    void options(LinearLayout top) {
        TextView more=label("⋮",26,WHITE);
        more.setGravity(Gravity.CENTER);
        more.setContentDescription("オプション");
        more.setBackgroundResource(R.drawable.library_row);
        more.setFocusable(true);
        top.addView(more,dp(48),dp(48));
        more.setOnClickListener(v->{
            PopupMenu popup=new PopupMenu(this,more,Gravity.END);
            Menu menu=popup.getMenu();
            menu.add("設定").setOnMenuItemClickListener(item->{
                showSettings();
                return true;
            });
            if(service!=null && service.current()!=null) {
                menu.add("イコライザー").setOnMenuItemClickListener(item->{
                    if(service!=null && service.current()!=null) equalizer();
                    return true;
                });
            }
            popup.show();
        });
    }

    private void showSettings() {
        Map<String,Runnable> settings=new LinkedHashMap<>();
        settings.put("アプリアイコン",this::chooseLauncherIcon);
        settings.put("ビジュアライザーのフレームレート",()->{
            int[] rates={10,30,60,90,120};
            new AlertDialog.Builder(this).setTitle("ビジュアライザーのフレームレート")
                    .setItems(new String[]{"10 fps","30 fps","60 fps","90 fps","120 fps"},(d,i)->{
                        getPreferences(0).edit().putInt("fps",rates[i]).apply();
                        screen();
                    }).show();
        });
        settings.put("ビジュアライザーの減衰",()->{
            float current=getPreferences(0).getFloat("spectrumDecayFactor",0.72f);
            LinearLayout row=box(true); pad(row,22,12);
            TextView value=label(String.format(Locale.getDefault(),"%.2f",current),18,WHITE);
            SeekBar slider=new SeekBar(this);
            slider.setMax(100);
            slider.setProgress(Math.round((current-.35f)/.60f*100));
            FrameLayout sliderFrame=new FrameLayout(this);
            sliderFrame.addView(slider,new FrameLayout.LayoutParams(-1,-1));
            View marker=new View(this);
            marker.setBackgroundColor(MUTED);
            int markerWidth=dp(2);
            int markerHeight=dp(28);
            FrameLayout.LayoutParams markerParams=new FrameLayout.LayoutParams(markerWidth,markerHeight,Gravity.CENTER_VERTICAL|Gravity.LEFT);
            sliderFrame.addView(marker,markerParams);
            final float baselineRatio=(0.72f-.35f)/.60f;
            sliderFrame.addOnLayoutChangeListener((v,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
                int trackWidth=slider.getWidth()-slider.getPaddingLeft()-slider.getPaddingRight();
                markerParams.leftMargin=slider.getPaddingLeft()+Math.round(trackWidth*baselineRatio);
                marker.setLayoutParams(markerParams);
            });
            row.addView(value,dp(64),dp(36));
            stretch(row,sliderFrame,true);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar b,int p,boolean user){
                    float v=.35f+.60f*p/100f;
                    if(user && Math.abs(v-0.72f)<=0.03f){
                        p=Math.round(baselineRatio*100);
                        b.setProgress(p);
                        v=0.72f;
                    }
                    value.setText(String.format(Locale.getDefault(),"%.2f",v));
                    if(user){
                        getPreferences(0).edit().putFloat("spectrumDecayFactor",v).apply();
                        if(spectrum!=null) spectrum.setDecayFactor(v);
                    }
                }
                public void onStartTrackingTouch(SeekBar b){}
                public void onStopTrackingTouch(SeekBar b){}
            });
            new AlertDialog.Builder(this).setTitle("ビジュアライザーの減衰 (0.35〜0.95)")
                    .setView(row)
                    .setPositiveButton("閉じる",null)
                    .show();
        });
        if(!full && !searchTab) {
            settings.put("並べ替え",()->{
                if(page.equals("ライブラリ")) reorderCategories();
                else new AlertDialog.Builder(this).setTitle("並べ替え")
                        .setItems(new String[]{"元の順序","名前の昇順","名前の降順"},(d,i)->{
                            getPreferences(0).edit().putInt(sortKey(),i).apply();
                            screen();
                        }).show();
            });
        }
        settings.put("ライブラリを再読込",this::refresh);
        settings.put("ジャケットキャッシュをクリア",()->Covers.io.execute(()->{
            boolean cleared=Covers.clear(getApplicationContext());
            main.post(()->{if(!isDestroyed()) toast(cleared?"ジャケットキャッシュをクリアしました":"一部のキャッシュを削除できませんでした");});
        }));
        Library.Song song=service==null ? null : service.current();
        if(song!=null) {
            String album=song.albumKey();
            settings.put("再生中のジャケットを変更",()->{
                editingAlbum=album;
                startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),5);
            });
            if(Covers.custom(this,album).isFile()) {
                settings.put("元のジャケットに戻す",()->changeCover(album,null));
            }
            if(full && !showingQueue) {
                boolean bars=getPreferences(0).getBoolean("spectrum",false);
                settings.put(bars?"ジャケットを表示":"ビジュアライザーを表示",()->showBars(!bars));
            }
        }
        String[] labels=settings.keySet().toArray(new String[0]);
        new AlertDialog.Builder(this).setTitle("設定")
                .setItems(labels,(dialog,which)->settings.get(labels[which]).run())
                .setNegativeButton("閉じる",null)
                .show();
    }

    void showBars(boolean show) {
        showBars(show,0);
    }
    void showBars(boolean show,int slide) {
        if(show && checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO},4);
            return;
        }
        getPreferences(0).edit().putBoolean("spectrum",show).apply();
        artworkSlide=slide;
        screen();
    }
    void playerScreen() {
        Library.Song s=service==null ? null : service.current();
        LinearLayout top=box(true); root.addView(top);
        top.setContentDescription("戻る");
        top.setOnClickListener(v->back());
        top.setBackgroundResource(R.drawable.library_row);
        ImageButton arrow=backButton(!showingQueue);
        arrow.setClickable(false);
        arrow.setFocusable(false);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        top.addView(arrow,dp(48),dp(48));
        TextView heading=label(showingQueue?"キュー":"再生中",20,WHITE); bold(heading); stretch(top,heading,true);
        options(top);
        if(s==null) {
            TextView empty=label("再生する曲を選んでください",18,MUTED);
            empty.setGravity(Gravity.CENTER); stretch(root,empty,false);
            root.addView(action("曲を選ぶ",()->{full=false; searchTab=false; page="曲"; screen();}));
            return;
        }
        boolean landscape=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        LinearLayout body=box(false); pad(body,landscape?12:22,landscape?4:8); stretch(root,body,false);
        if(queuePanel!=null) {
            if(landscape) body.setPadding(0,0,0,0);
            stretch(body,queuePanel,false);
        } else if(landscape) {
            LinearLayout horizontal=box(true);
            stretch(body,horizontal,false);
            LinearLayout left=box(false);
            left.setGravity(Gravity.CENTER);
            LinearLayout right=box(false);
            right.setGravity(Gravity.CENTER_VERTICAL);
            pad(right,16,0);
            stretch(horizontal,left,true);
            stretch(horizontal,right,true);
            playerArtwork(left,s);
            playerInfo(right,s);
            playerControls(right);
            updateTrack(s);
        } else {
            playerArtwork(body,s);
            playerInfo(body,s);
            playerControls(body);
            updateTrack(s);
        }
    }
    void playerArtwork(LinearLayout body,Library.Song s) {
        boolean bars=getPreferences(0).getBoolean("spectrum",false);
        FrameLayout panel=new FrameLayout(this);
        stretch(body,panel,false);
        panel.setContentDescription(bars?"ビジュアライザー":"ジャケット");
        panel.setOnTouchListener(new View.OnTouchListener(){
            float startX,startY;
            boolean dragging;
            public boolean onTouch(View v,android.view.MotionEvent event) {
                View visual=panel.getChildAt(0);
                switch(event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        startX=event.getRawX(); startY=event.getRawY(); dragging=false; return true;
                    case MotionEvent.ACTION_MOVE:
                        float offset=event.getRawX()-startX, vertical=event.getRawY()-startY;
                        if(!dragging && Math.abs(offset)>dp(8) && Math.abs(offset)>Math.abs(vertical)*1.3f)
                            dragging=bars?offset>0:offset<0;
                        if(dragging) {
                            float travel=Math.min(panel.getWidth()*.40f,Math.max(0,(bars?offset:-offset)*.55f));
                            visual.animate().cancel();
                            visual.setTranslationX(bars?travel:-travel);
                            visual.setAlpha(1-.8f*travel/Math.max(1,panel.getWidth()));
                        }
                        // Let vertical swipes pass through so the top-edge back gesture can handle them.
                        return dragging;
                    case MotionEvent.ACTION_UP:
                        float dx=event.getRawX()-startX, dy=event.getRawY()-startY;
                        visual.animate().translationX(0).alpha(1).setDuration(160).start();
                        if(Math.abs(dx)>=dp(40) && Math.abs(dx)>Math.abs(dy)*1.3f && (bars ? dx>0 : dx<0))
                            showBars(!bars,bars?-1:1);
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        visual.animate().translationX(0).alpha(1).setDuration(160).start();
                        return true;
                    default: return true;
                }
            }
        });
        if(!bars) {
            playerCover=new ImageView(this);
            playerCover.setScaleType(ImageView.ScaleType.FIT_CENTER);
            panel.addView(playerCover,-1,-1);
        } else {
            boolean playing=service.playing();
            int session=service.sessionId();
            if(session!=spectrumSession) pausedSpectrum=null;
            spectrumSession=session;
            float decayFactor=getPreferences(0).getFloat("spectrumDecayFactor",0.72f);
            spectrum=new Spectrum(this,getPreferences(0).getInt("fps",10),decayFactor);
            spectrum.restorePeaks(pausedSpectrum,!playing);
            panel.addView(spectrum,-1,-1);
            if(visible && playing && session>0 && !spectrum.start(session)) {
                toast("この出力ではバーを表示できません。");
                getPreferences(0).edit().putBoolean("spectrum",false).apply();
                main.post(()->{if(!isDestroyed() && full) screen();});
            }
        }
        if(artworkSlide!=0) {
            View visual=panel.getChildAt(0);
            visual.setTranslationX(artworkSlide*dp(72));
            visual.setAlpha(.45f);
            visual.animate().translationX(0).alpha(1).setDuration(230).start();
            artworkSlide=0;
        }
    }
    void playerInfo(LinearLayout body,Library.Song s) {
        playerTitle=label("",25,WHITE); bold(playerTitle); single(playerTitle); marquee(playerTitle); body.addView(playerTitle);
        LinearLayout subtitleRow=box(true);
        subtitleRow.setGravity(Gravity.CENTER_VERTICAL);
        playerArtist=label("",17,MUTED); single(playerArtist); marquee(playerArtist);
        playerDot=label(" · ",17,MUTED);
        playerAlbum=label("",17,MUTED); single(playerAlbum); marquee(playerAlbum);
        subtitleRow.addView(playerArtist); subtitleRow.addView(playerDot); subtitleRow.addView(playerAlbum);
        body.addView(subtitleRow);
        boolean unknownAlbum=isUnknownAlbum(s.album);
        playerDot.setVisibility(unknownAlbum?View.GONE:View.VISIBLE);
        playerAlbum.setVisibility(unknownAlbum?View.GONE:View.VISIBLE);
        playerArtist.setOnClickListener(v->{ full=false; openDetail(s.artist,"アーティスト",s.artist); });
        playerAlbum.setOnClickListener(v->{ full=false; openDetail(s.album,"アルバム",s.albumKey()); });
    }
    private void cancelPlayerCover() {
        if(playerCoverWork!=null) {
            playerCoverWork.cancel();
            playerCoverWork=null;
        }
    }
    void updateTrack(Library.Song s) {
        cancelPlayerCover();
        displayedSong=s;
        playerTitle.setText(stripFeaturing(s.title));
        playerArtist.setText(s.artist);
        playerAlbum.setText(s.album);
        boolean unknownAlbum=isUnknownAlbum(s.album);
        playerAlbum.setVisibility(unknownAlbum?View.GONE:View.VISIBLE);
        if(playerDot!=null) playerDot.setVisibility(unknownAlbum?View.GONE:View.VISIBLE);
        if(playerCover!=null) playerCover.setImageResource(R.drawable.note);
        root.setBackgroundColor(BG);
        waitingForArt=service.preparing();
        if(waitingForArt) return;
        LinearLayout surface=root;
        // The spectrum only needs a tint. Share the notification image instead of decoding 640px.
        // Use the application context so the IO worker never retains the Activity.
        playerCoverWork=Covers.load(getApplicationContext(),s,playerCover==null?480:640,b->{
            if(b==null || surface!=root || displayedSong!=s) return;
            if(playerCover!=null) playerCover.setImageBitmap(b);
            int color=b.getPixel(b.getWidth()/2,b.getHeight()/2);
            int tint=Color.rgb(Color.red(color)/2,Color.green(color)/2,Color.blue(color)/2);
            surface.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{tint,BG}));
        });
    }
    void playbackChanged() {
        if(!visible) return;
        if(!full) { footer(); return; }
        boolean playing=service.playing();
        Library.Song current=service.current();
        int session=service.sessionId();
        boolean shuffleChanged=displayedShuffle!=service.shuffleEnabled();
        boolean trackChanged=displayedSong!=current || displayedSession!=session;
        if(timeline==null || current==null || (spectrum!=null && (displayedSession!=session || displayedPlaying!=playing))) {
            screen(); return;
        }
        if(queuePanel!=null) {
            queuePanel.refresh();
            displayedSong=current;
        } else if(displayedSong!=current || waitingForArt && !service.preparing()) updateTrack(current);
        if(trackChanged) {
            displayedSession=session;
            timeline.setMax(Math.max(1,service.duration()));
        }
        if(shuffleChanged) updateShuffle();
        updatePlaying(playing);
        tick.run();
    }
    private void updatePlaying(boolean playing) {
        if(displayedPlaying==playing || playButton==null) return;
        displayedPlaying=playing;
        playButton.setImageDrawable(playing?pauseIcon():playIcon());
        playButton.setContentDescription(playing?"一時停止":"再生");
    }
    void playerControls(LinearLayout body) {
        displayedSong=service.current(); displayedSession=service.sessionId();
        displayedShuffle=service.shuffleEnabled(); displayedPlaying=service.playing();
        timeline=new SeekBar(this); timeline.setMax(Math.max(1,service.duration())); body.addView(timeline);
        timeline.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar b,int p,boolean user){ if(user) elapsed.setText(clock(p)+" / "+clock(service.duration())); }
            public void onStartTrackingTouch(SeekBar b){}
            public void onStopTrackingTouch(SeekBar b){service.seek(b.getProgress());}
        });
        elapsed=label("",12,MUTED); body.addView(elapsed); tick.run();
        LinearLayout controls=box(true); body.addView(controls);
        ImageButton prev=icon(R.drawable.transport_prev,"前の曲",()->service.step(-1));
        setupSkipOnLongPress(prev,-1);
        stretch(controls,prev,true);
        playButton=icon(displayedPlaying?pauseIcon():playIcon(),displayedPlaying?"一時停止":"再生",service::toggle);
        stretch(controls,playButton,true);
        ImageButton next=icon(R.drawable.transport_next,"次の曲",()->service.step(1));
        setupSkipOnLongPress(next,1);
        stretch(controls,next,true);
        LinearLayout modes=box(true); body.addView(modes);
        ImageButton queue=icon(R.drawable.queue_icon,showingQueue?"キューを閉じる":"キュー",()->{
            showingQueue=!showingQueue;
            screen();
        });
        queue.setSelected(showingQueue);
        queue.setColorFilter(showingQueue?PINK:WHITE);
        stretch(modes,queue,true);
        String[] repeatLabels={"リピート切","1曲リピート","全曲リピート"};
        ImageButton repeat=icon(R.drawable.repeat_icon,repeatLabels[service.repeatMode()],()->{});
        Runnable updateRepeat=()->{
            repeat.setContentDescription(repeatLabels[service.repeatMode()]);
            repeat.setImageResource(service.repeatMode()==1?R.drawable.repeat_one:R.drawable.repeat_icon);
            repeat.setColorFilter(service.repeatMode()==0?MUTED:PINK);
        };
        updateRepeat.run();
        repeat.setOnClickListener(v->{service.setRepeatMode((service.repeatMode()+1)%3); updateRepeat.run();});
        stretch(modes,repeat,true);
        shuffleButton=icon(R.drawable.shuffle_icon,"シャッフル",service::toggleShuffle);
        updateShuffle();
        stretch(modes,shuffleButton,true);
    }
    void updateShuffle() {
        displayedShuffle=service.shuffleEnabled();
        shuffleButton.setContentDescription(displayedShuffle?"シャッフル オン":"シャッフル オフ");
        shuffleButton.setSelected(displayedShuffle);
        shuffleButton.setColorFilter(displayedShuffle?PINK:MUTED);
    }
    String clock(int ms) {
        int seconds=ms/1000%60;
        return ms/60000+(seconds<10?":0":":")+seconds;
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("page",page);
        state.putString("parent",parent);
        state.putString("detail",detail);
        state.putString("detailKey",detailKey);
        state.putString("detailKind",detailKind);
        state.putString("parentDetail",parentDetail);
        state.putString("parentDetailKey",parentDetailKey);
        state.putString("parentDetailKind",parentDetailKind);
        state.putString("query",query);
        state.putBoolean("full",full);
        state.putBoolean("searchTab",searchTab);
        state.putBoolean("fromSearch",fromSearch);
        state.putString("editingAlbum",editingAlbum);
        state.putBoolean("showingQueue",showingQueue);
        Bundle offsets=new Bundle();
        for(Map.Entry<String,int[]> entry:positions.entrySet())
            offsets.putIntArray(entry.getKey(),entry.getValue().clone());
        state.putBundle("listOffsets",offsets);
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==5) {
            if(result==RESULT_OK && data!=null && data.getData()!=null && editingAlbum!=null)
                changeCover(editingAlbum,data.getData());
            editingAlbum=null;
        }
    }
    void changeCover(String album,android.net.Uri uri) {
        Covers.io.execute(()->{
            try {
                Covers.change(getApplicationContext(),album,uri);
                main.post(()->{
                    if(isDestroyed()) return;
                    screen();
                    if(service!=null && service.current()!=null && album.equals(service.current().albumKey())) service.refreshCover();
                });
            } catch(Exception e) { main.post(()->{if(!isDestroyed()) toast("ジャケットを変更できませんでした。");}); }
        });
    }
    @Override protected void onStart() {
        super.onStart();
        visible=true;
        if(full || rebuildOnStart) screen(); else footer();
        rebuildOnStart=false;
        if(permitted()) loadLibrary(false);
    }
    @Override protected void onStop() {
        visible=false;
        main.removeCallbacks(tick);
        cancelPlayerCover();
        if(spectrum!=null) spectrum.suspend();
        super.onStop();
    }
    final Runnable tick=new Runnable(){ public void run(){
        main.removeCallbacks(this);
        if(!visible || timeline==null || service==null || isDestroyed()) return;
        if(!timeline.isPressed()) {
            int position=service.position();
            timeline.setProgress(position);
            String times=clock(position)+" / "+clock(service.duration());
            if(!times.contentEquals(elapsed.getText())) elapsed.setText(times);
        }
        if(service.playing()) main.postDelayed(this,1000);
    }};
    void equalizer() {
        Playback owner=service;
        Equalizer eq=owner.equalizerForControls();
        if(eq==null) { toast("この出力ではイコライザーを利用できません。"); return; }
        LinearLayout bands=box(false); pad(bands,22,8);
        Switch enabled=new Switch(this); enabled.setText("イコライザー"); enabled.setChecked(eq.getEnabled()); bands.addView(enabled);
        enabled.setOnCheckedChangeListener((v,on)->{if(owner.eq==eq) owner.setEq(on);});
        short[] limits=eq.getBandLevelRange();
        for(short i=0;i<eq.getNumberOfBands();i++){
            final short band=i; int hz=eq.getCenterFreq(i)/1000;
            TextView label=label(hz+" Hz",14,WHITE); bands.addView(label);
            FrameLayout sliderFrame=new FrameLayout(this);
            SeekBar slider=new SeekBar(this); slider.setMax(limits[1]-limits[0]); slider.setProgress(eq.getBandLevel(i)-limits[0]);
            sliderFrame.addView(slider,new FrameLayout.LayoutParams(-1,-1));
            View marker=new View(this);
            marker.setBackgroundColor(MUTED);
            FrameLayout.LayoutParams markerParams=new FrameLayout.LayoutParams(dp(2),dp(28),Gravity.CENTER_VERTICAL|Gravity.LEFT);
            float zeroRatio=(0f-limits[0])/(float)(limits[1]-limits[0]);
            sliderFrame.addOnLayoutChangeListener((v,left,top,right,bottom,oldLeft,oldTop,oldRight,oldBottom)->{
                int trackWidth=slider.getWidth()-slider.getPaddingLeft()-slider.getPaddingRight();
                markerParams.leftMargin=slider.getPaddingLeft()+Math.round(trackWidth*zeroRatio);
                marker.setLayoutParams(markerParams);
            });
            sliderFrame.addView(marker,markerParams);
            bands.addView(sliderFrame);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar b,int p,boolean user) {
                    if(user && owner.eq==eq) { owner.band(band,(short)(limits[0]+p)); label.setText(hz+" Hz　"+((limits[0]+p)/100f)+" dB"); }
                }
                public void onStartTrackingTouch(SeekBar b){}
                public void onStopTrackingTouch(SeekBar b){}
            });
        }
        ScrollView scroll=new ScrollView(this); scroll.addView(bands);
        new AlertDialog.Builder(this).setTitle("イコライザー").setView(scroll).setPositiveButton("完了",null)
                .setOnDismissListener(dialog->owner.closeEqualizer(eq)).show();
    }
    void back(){
        if(showingQueue) showingQueue=false;
        else if(full) { full=false; keepPositions=true; }
        else if(searchTab) searchTab=false;
        else if(page.equals("詳細")) {
            if("詳細".equals(parent)) { detail=parentDetail; detailKind=parentDetailKind; detailKey=parentDetailKey; }
            page=parent; searchTab=fromSearch; fromSearch=false;
        }
        else if(!page.equals("ライブラリ")) page="ライブラリ";
        else { super.onBackPressed(); return; }
        screen();
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        switch(event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                backSwipeHandled=false;
                backSwipeX=event.getRawX();
                backSwipeY=event.getRawY();
                trackingBackSwipe=false;
                if(root!=null && full) {
                    trackingBackSwipe=true;
                }
                if(showingQueue && queuePanel!=null) {
                    int[] loc=new int[2];
                    queuePanel.getLocationOnScreen(loc);
                    float x=event.getRawX(), y=event.getRawY();
                    if(x>=loc[0] && x<loc[0]+queuePanel.getWidth() && y>=loc[1] && y<loc[1]+queuePanel.getHeight()) {
                        trackingBackSwipe=false;
                    }
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if(backSwipeHandled) return true;
                float dx=event.getRawX()-backSwipeX, dy=event.getRawY()-backSwipeY;
                if(trackingBackSwipe && dy>=dp(48) && dy>Math.abs(dx)*1.35f) {
                    MotionEvent cancel=MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    backSwipeHandled=true;
                    trackingBackSwipe=false;
                    back();
                    return true;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                trackingBackSwipe=false;
                if(backSwipeHandled) return true;
                break;
        }
        return super.dispatchTouchEvent(event);
    }
    @Override public void onBackPressed(){back();}
    @Override public void onDestroy() {
        if(spectrum!=null) {
            // Release the shared Visualizer effect only when the user really exits the app.
            // Rotation also calls onDestroy(); keeping the effect alive avoids re-enabling it.
            if(isFinishing()) spectrum.stop(); else spectrum.suspend();
            spectrum=null;
        }
        unbindScreen();
        if(service!=null) service.changed=null;
        unbindService(connection);
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}

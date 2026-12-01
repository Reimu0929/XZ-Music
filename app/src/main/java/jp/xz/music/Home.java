package jp.xz.music;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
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

public class Home extends Activity {
    static final int BG=0xff101014, PANEL=0xff202025, WHITE=0xfffafafa, MUTED=0xffbabac2, PINK=0xffff5478;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final Handler main=new Handler(Looper.getMainLooper());
    Library library=new Library();
    Playback service;
    LinearLayout root, content, tabs;
    String page="ライブラリ", detail="", query="", status="読み込み中…";
    String detailKind="", detailKey="";
    boolean searchTab, loading, full;
    SeekBar timeline;
    TextView elapsed;
    ImageButton playButton;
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
    boolean visible;
    final ServiceConnection connection=new ServiceConnection() {
        public void onServiceConnected(ComponentName name,IBinder binder) {
            service=((Playback.Link)binder).get();
            service.changed=Home.this::playbackChanged;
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
            query=state.getString("query","");
            searchTab=state.getBoolean("searchTab");
            fromSearch=state.getBoolean("fromSearch");
        }
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        screen();
        bindService(new Intent(this,Playback.class),connection,BIND_AUTO_CREATE);
        if(permitted()) refresh(); else requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},3);
    }
    boolean permitted() { return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)==PackageManager.PERMISSION_GRANTED; }
    @Override public void onRequestPermissionsResult(int r,String[] p,int[] g) {
        super.onRequestPermissionsResult(r,p,g);
        if(r==4) {
            boolean allowed=g.length>0 && g[0]==PackageManager.PERMISSION_GRANTED;
            getPreferences(0).edit().putBoolean("spectrum",allowed).apply();
            if(allowed && service!=null) service.prepareAnalyzer();
            if(!allowed) toast("バー表示には録音権限が必要です。");
            screen();
            return;
        }
        if(permitted()) refresh(); else { status="音楽を表示するにはストレージのアクセスを許可してください。"; screen(); }
    }
    void refresh() {
        if(!permitted()) { requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},3); return; }
        if(loading) return;
        loading=true;
        worker.execute(() -> {
            try {
                Library result=Library.read(this);
                main.post(() -> {
                    if(isDestroyed()) return;
                    library=result; loading=false;
                    Covers.forgetVersions();
                    if(service!=null && service.current()!=null) service.refreshCover();
                    status="本体またはSDカードのMusicフォルダーに曲を追加してください。";
                    if(!result.warnings.isEmpty()) toast(android.text.TextUtils.join("\n",result.warnings));
                    screen();
                });
            } catch(RuntimeException e) {
                main.post(() -> { if(!isDestroyed()) { loading=false; status="曲を読み込めません。権限を確認して再読み込みしてください。"; screen(); } });
            }
        });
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
        b.setBackgroundColor(0); pad(b,10,8);
        b.setMinimumHeight(dp(48)); b.setScaleType(ImageView.ScaleType.FIT_CENTER);
        b.setOnClickListener(v->click.run()); return b;
    }
    void screen() {
        if(searchWork!=null) { searchWork.cancel(true); searchWork=null; }
        if(spectrum!=null) {
            if(service!=null && service.sessionId()==spectrumSession) pausedSpectrum=spectrum.copyPeaks();
            spectrum.stop();
            spectrum=null;
        }
        if(service!=null && service.current()==null) showingQueue=false;
        queuePanel=full && showingQueue && service!=null ? new QueuePanel(this,service,queuePanel) : null;
        timeline=null;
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
            surface.getViewTreeObserver().addOnGlobalLayoutListener(()->{
                if(surface!=root) return;
                surface.getWindowVisibleDisplayFrame(frame);
                boolean typing=surface.getRootView().getHeight()-frame.bottom>dp(120);
                top.setVisibility(typing?View.GONE:View.VISIBLE);
                tabs.setVisibility(typing?View.GONE:View.VISIBLE);
            });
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
        tabs.removeAllViews();
        int height=dp(50);
        Runnable home=()->{page="ライブラリ"; searchTab=false; screen();};
        if(deep()) tabs.addView(icon(R.drawable.tab_library,"ライブラリ",home),dp(48),height);
        else tabs.addView(tab("ライブラリ",R.drawable.tab_library,!searchTab,home),new LinearLayout.LayoutParams(0,height,1));
        LinearLayout statusBar=box(true);
        pad(statusBar,4,0);
        statusBar.setBackgroundResource(R.drawable.library_row);
        statusBar.setOnClickListener(v->{full=true; screen();});
        statusBar.setContentDescription("再生画面");
        Library.Song song=service==null?null:service.current();
        boolean active=service!=null && service.playing();
        if(song==null) {
            TextView empty=label("再生停止",14,MUTED); empty.setGravity(Gravity.CENTER);
            stretch(statusBar,empty,true);
        } else {
            statusBar.addView(cover(song,36),dp(36),dp(36));
            LinearLayout words=box(false); pad(words,5,0);
            TextView title=label(song.title,14,WHITE), artist=label(song.artist,11,MUTED);
            single(title); single(artist); words.addView(title,-1,-2); words.addView(artist,-1,-2);
            stretch(statusBar,words,true);
            statusBar.setContentDescription("再生画面、"+song.title+"、"+song.artist);
        }
        if(song!=null) {
            ImageButton toggle=icon(active?R.drawable.transport_pause:R.drawable.transport_play,
                    active?"一時停止":"再生",service::toggle);
            pad(toggle,4,5);
            statusBar.addView(toggle,dp(48),height);
            if(deep()) statusBar.addView(icon(android.R.drawable.ic_media_ff,"10秒早送り",()->service.seek(Math.min(service.duration(),service.position()+10000))),dp(deep()?44:32),height);
        }
        statusBar.setClickable(song!=null); statusBar.setFocusable(song!=null);
        if(song==null) statusBar.setContentDescription("再生停止");

        tabs.addView(statusBar,new LinearLayout.LayoutParams(0,height,2));
        if(!deep()) tabs.addView(tab("検索",R.drawable.tab_search,searchTab,()->{
            searchTab=true; page="ライブラリ"; screen();
        }),new LinearLayout.LayoutParams(0,height,1));
    }
    ImageView cover(Library.Song s,int size) {
        ImageView image=new ImageView(this);
        image.setBackground(shape(PANEL,7)); image.setClipToOutline(true);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Covers.bind(image,s,size<=64 ? 96 : 240);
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
    void sortRows(List<Row> rows) {
        int mode=getPreferences(0).getInt("sort"+page,0);
        if(mode!=0) rows.sort((a,b)->mode==1?a.title.compareToIgnoreCase(b.title):b.title.compareToIgnoreCase(a.title));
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
        List<Library.Song> recent=new ArrayList<>(library.songs);
        Collections.sort(recent,(a,b) -> Long.compare(b.added,a.added));
        albums(recent,header);
    }
    ImageView forwardIndicator() {
        ImageView arrow=new ImageView(this);
        arrow.setImageResource(R.drawable.nav_back);
        arrow.setColorFilter(MUTED);
        arrow.setRotation(180);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return arrow;
    }
    Map<String,List<Library.Song>> group(boolean album,List<Library.Song> songs) {
        Map<String,List<Library.Song>> buckets=new LinkedHashMap<>();
        for(Library.Song s:songs) buckets.computeIfAbsent(album ? s.albumKey() : s.artist,k->new ArrayList<>()).add(s);
        return buckets;
    }
    void albums(List<Library.Song> songs,View header) {
        Map<String,List<Library.Song>> groups=group(true,songs);
        List<Row> rows=new ArrayList<>();
        for(List<Library.Song> list:groups.values()) {
            Library.Song s=list.get(0);
            Collections.sort(list,(a,b)->Integer.compare(a.order,b.order));
            rows.add(new Row(s.album,s.albumArtist,s,()->openDetail(s.album,"アルバム",s.albumKey())));
        }
        if(page.equals("アルバム")) rows.sort((a,b)->a.title.compareToIgnoreCase(b.title));
        if(header==null) sortRows(rows);
        showAlbums(rows,header);
    }
    void groups() {
        if(page.equals("アルバム")) { albums(library.songs,null); return; }
        boolean artists=page.equals("アーティスト");
        Map<String,List<Library.Song>> groups=artists ? new TreeMap<>(group(false,library.songs)) : library.playlists;
        List<Row> rows=new ArrayList<>();
        for(Map.Entry<String,List<Library.Song>> entry:groups.entrySet()) {
            List<Library.Song> list=entry.getValue(); String name=entry.getKey();
            rows.add(new Row(name,list.size()+"曲",list.isEmpty()?null:list.get(0),()->openDetail(name,artists?"アーティスト":"プレイリスト",name)));
        }
        sortRows(rows);
        show(rows,artists ? status : "iTunesから転送したプレイリストがここに表示されます。");
    }
    String parent="ライブラリ";
    boolean fromSearch;
    List<Library.Song> detailSongs() {
        if(detailKind.equals("プレイリスト")) return library.playlists.getOrDefault(detailKey,Collections.emptyList());
        boolean album=detailKind.equals("アルバム");
        List<Library.Song> songs=new ArrayList<>();
        for(Library.Song song:library.songs) {
            if(detailKey.equals(album?song.albumKey():song.artist)) songs.add(song);
        }
        if(album) songs.sort(Comparator.comparingInt(song->song.order));
        return songs;
    }
    void openDetail(String name,String kind,String key) {
        fromSearch=searchTab;
        searchTab=false;
        parent=page; detail=name; detailKind=kind; detailKey=key; page="詳細"; screen();
    }
    void play(List<Library.Song> songs,int i) { if(service!=null) service.play(songs,i); }
    void tracks(List<Library.Song> original) {
        List<Library.Song> songs=new ArrayList<>(original);
        int mode=getPreferences(0).getInt("sort"+page,0);
        if(mode!=0) songs.sort((a,b)->mode==1?a.title.compareToIgnoreCase(b.title):b.title.compareToIgnoreCase(a.title));
        if(!songs.isEmpty() && (page.equals("曲") || (page.equals("詳細") && detailKind.equals("プレイリスト")))) {
            content.addView(action("シャッフル再生",()->{if(service!=null) service.playShuffled(songs);}));
        }
        List<Row> rows=new ArrayList<>();
        for(int i=0;i<songs.size();i++) {
            Library.Song s=songs.get(i); int at=i;
            rows.add(new Row(s.title,s.artist+" · "+s.album,s,()->play(songs,at)));
        }
        show(rows,page.equals("詳細") ? "このリストに曲はありません。" : status);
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
                List<Row> rows=searchRows(source,needle);
                if(Thread.currentThread().isInterrupted()) return;
                main.post(()->{
                    if(isDestroyed() || field.getParent()!=content || !searchTab || full
                            || library!=source || !query.equals(input)) return;
                    while(content.getChildCount()>1) content.removeViewAt(1);
                    if(rows.isEmpty()) content.addView(label(needle.isEmpty() ? "ライブラリを検索" : "該当する曲がありません。",16,MUTED));
                    else show(rows,"");
                });
            });
        };
        results.run();
        field.addTextChangedListener(new TextWatcher(){
            public void afterTextChanged(Editable s) {
                query=s.toString(); main.removeCallbacks(results); main.postDelayed(results,150);
            }
            public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            public void onTextChanged(CharSequence s,int start,int before,int count) {}
        });
    }
    private Future<?> searchWork;
    private List<Row> searchRows(Library source,String needle) {
        List<Row> rows=new ArrayList<>();
        if(needle.isEmpty()) return rows;
        List<Library.Song> matches=new ArrayList<>();
        for(Library.Song song:source.songs) {
            if(Thread.currentThread().isInterrupted()) return rows;
            if(song.search.contains(needle)) matches.add(song);
        }
        for(boolean album:new boolean[]{false,true}) {
            for(List<Library.Song> songs:group(album,matches).values()) {
                if(Thread.currentThread().isInterrupted()) return rows;
                Library.Song first=songs.get(0);
                String kind=album?"アルバム":"アーティスト";
                String name=album?first.album:first.artist;
                if(Library.fold(name).contains(needle))
                    rows.add(new Row(name,kind+" · "+songs.size()+"曲",first,
                            ()->openDetail(name,kind,album?first.albumKey():name)));
            }
        }
        for(int i=0;i<matches.size();i++) {
            int at=i; Library.Song song=matches.get(i);
            rows.add(new Row(song.title,"曲 · "+song.artist,song,()->play(matches,at)));
        }
        return rows;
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
    void bindCell(LinearLayout cell,Row row,boolean tile) {
        ImageView art=(ImageView)cell.getChildAt(0);
        if(row.song!=null) Covers.bind(art,row.song,tile?Math.min(1024,Math.max(320,(getResources().getDisplayMetrics().widthPixels-dp(40))/2)):96);
        else { Covers.cancel(art); art.setImageResource(R.drawable.note); }
        LinearLayout words=(LinearLayout)cell.getChildAt(1);
        ((TextView)words.getChildAt(0)).setText(row.title);
        ((TextView)words.getChildAt(1)).setText(row.sub);
    }
    void showAlbums(List<Row> rows,View header) {
        ListView list=new ListView(this);
        list.setDivider(null);
        list.setRecyclerListener(row->{
            LinearLayout pair=(LinearLayout)row;
            for(int i=0;i<2;i++) {
                LinearLayout tile=(LinearLayout)pair.getChildAt(i*2);
                Covers.cancel((ImageView)tile.getChildAt(0));
            }
        });
        if(header!=null) list.addHeaderView(header,null,false);
        if(rows.isEmpty()) list.addHeaderView(label(status,16,MUTED),null,false);
        list.setAdapter(new BaseAdapter(){
            public int getCount(){return (rows.size()+1)/2;}
            public Object getItem(int i){return rows.get(2*i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                LinearLayout pair=(LinearLayout)recycled;
                if(pair==null){
                    pair=box(true); pair.setGravity(Gravity.TOP);
                    stretch(pair,cell(true),true);
                    pair.addView(new View(Home.this),dp(12),1);
                    stretch(pair,cell(true),true);
                }
                for(int col=0;col<2;col++){
                    LinearLayout tile=(LinearLayout)pair.getChildAt(col*2);
                    int pos=i*2+col;
                    tile.setVisibility(pos<rows.size()?View.VISIBLE:View.INVISIBLE);
                    if(pos<rows.size()){
                        Row row=rows.get(pos); bindCell(tile,row,true);
                        tile.setOnClickListener(v->row.click.run());
                    } else Covers.cancel((ImageView)tile.getChildAt(0));
                }
                return pair;
            }
        });
        mountList(list);
    }
    void show(List<Row> rows,String empty) {
        if(rows.isEmpty()) { TextView msg=label(empty,16,MUTED); pad(msg,4,12); content.addView(msg); return; }
        ListView list=new ListView(this);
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
        list.setOnItemClickListener((a,b,i,id)->rows.get(i).click.run());
        mountList(list);
    }
    final Map<String,int[]> positions=new HashMap<>();
    void mountList(ListView list) {
        String key=searchTab?"検索":page.equals("詳細") || page.equals("曲") ? null : page;
        FrameLayout frame=new FrameLayout(this);
        frame.addView(list,-1,-1);
        ImageButton up=icon(R.drawable.nav_back,"上に戻る",()->list.setSelection(0));
        up.setRotation(90); up.setBackground(shape(PANEL,24)); up.setElevation(dp(4));
        FrameLayout.LayoutParams placement=new FrameLayout.LayoutParams(dp(48),dp(48),Gravity.BOTTOM|Gravity.RIGHT);
        placement.setMargins(0,0,dp(6),dp(14)); frame.addView(up,placement);
        up.setVisibility(View.GONE);
        int[] pos=key==null?null:positions.get(key);
        if(pos!=null) list.setSelectionFromTop(pos[0],pos[1]);
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            public void onScrollStateChanged(AbsListView v,int state){}
            public void onScroll(AbsListView v,int first,int visible,int total){
                if(key!=null && v.getChildCount()>0) positions.put(key,new int[]{first,v.getChildAt(0).getTop()});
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
            Library.Song song=service==null ? null : service.current();
            PopupMenu popup=new PopupMenu(this,more,Gravity.END);
            Menu menu=popup.getMenu();
            menu.add("アプリアイコン").setOnMenuItemClickListener(item->{chooseLauncherIcon(); return true;});
            menu.add("ビジュアライザーのフレームレート").setOnMenuItemClickListener(item->{
                int[] rates={5,10,15,20,30,60};
                new AlertDialog.Builder(this).setItems(new String[]{"5 fps","10 fps","15 fps","20 fps","30 fps","60 fps"},(d,i)->{
                    getPreferences(0).edit().putInt("fps",rates[i]).apply(); screen();
                }).show(); return true;
            });
            if(!full && !searchTab && (deep() || page.equals("ライブラリ"))) menu.add("並べ替え").setOnMenuItemClickListener(item->{
                if(page.equals("ライブラリ")) reorderCategories();
                else new AlertDialog.Builder(this).setItems(new String[]{"元の順序","名前の昇順","名前の降順"},(d,i)->{
                    getPreferences(0).edit().putInt("sort"+page,i).apply(); screen();
                }).show();
                return true;
            });
            menu.add("ライブラリを再読込").setOnMenuItemClickListener(item->{refresh(); return true;});
            menu.add("ジャケットキャッシュをクリア").setOnMenuItemClickListener(item->{
                Covers.io.execute(()->{
                    boolean cleared=Covers.clear(this);
                    main.post(()->{if(!isDestroyed()) toast(cleared?"ジャケットキャッシュをクリアしました":"一部のキャッシュを削除できませんでした");});
                });
                return true;
            });
            if(song!=null) {
                menu.add("イコライザー").setOnMenuItemClickListener(item->{equalizer(); return true;});
                menu.add("再生中のジャケットを変更").setOnMenuItemClickListener(item->{
                    editingAlbum=song.albumKey();
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),5);
                    return true;
                });
                if(Covers.custom(this,song.albumKey()).isFile())
                    menu.add("元のジャケットに戻す").setOnMenuItemClickListener(item->{changeCover(song.albumKey(),null); return true;});
                if(full && !showingQueue) {
                    boolean bars=getPreferences(0).getBoolean("spectrum",false);
                    menu.add(bars?"ジャケットを表示":"ビジュアライザーを表示").setOnMenuItemClickListener(item->{showBars(!bars); return true;});
                }
            }
            popup.show();
        });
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
        LinearLayout body=box(false); pad(body,22,8); stretch(root,body,false);
        if(queuePanel!=null) stretch(body,queuePanel,false);
        else playerArtwork(body,s);
        playerControls(body);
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
                        return true;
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
        ImageView art=new ImageView(this);
        if(!bars) {
            art.setScaleType(ImageView.ScaleType.FIT_CENTER);
            art.setImageResource(R.drawable.note);
            panel.addView(art,-1,-1);
        } else {
            boolean playing=service.playing();
            int session=service.sessionId();
            if(session!=spectrumSession) pausedSpectrum=null;
            spectrumSession=session;
            spectrum=new Spectrum(this,getPreferences(0).getInt("fps",10));
            spectrum.restorePeaks(pausedSpectrum,!playing);
            panel.addView(spectrum,-1,-1);
            if(visible && playing && session>0 && !spectrum.start(service.analyzer)) {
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
        LinearLayout surface=root;
        Covers.Ready displayCover=b->{
            if(b==null || surface!=root) return;
            art.setImageBitmap(b);
            int color=b.getPixel(b.getWidth()/2,b.getHeight()/2);
            int tint=Color.rgb(Color.red(color)/2,Color.green(color)/2,Color.blue(color)/2);
            surface.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{tint,BG}));
        };
        Bitmap cachedCover=Covers.cached(s,640);
        if(cachedCover!=null) displayCover.show(cachedCover);
        else Covers.load(this,s,640,displayCover);
        TextView title=label(s.title,25,WHITE); bold(title); single(title); body.addView(title);
        TextView sub=label(s.artist+" · "+s.album,17,MUTED); single(sub); body.addView(sub);
    }
    void playbackChanged() {
        if(!visible) return;
        if(!full) { footer(); return; }
        boolean playing=service.playing();
        if(timeline==null || displayedSong!=service.current() || displayedSession!=service.sessionId()
                || displayedShuffle!=service.shuffleEnabled() || (spectrum!=null && displayedPlaying!=playing)) {
            screen(); return;
        }
        displayedPlaying=playing;
        playButton.setImageResource(playing?R.drawable.transport_pause:R.drawable.transport_play);
        playButton.setContentDescription(playing?"一時停止":"再生");
        tick.run();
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
        stretch(controls,icon(R.drawable.transport_prev,"前の曲",()->service.step(-1)),true);
        playButton=icon(displayedPlaying?R.drawable.transport_pause:R.drawable.transport_play,displayedPlaying?"一時停止":"再生",service::toggle);
        stretch(controls,playButton,true);
        stretch(controls,icon(R.drawable.transport_next,"次の曲",()->service.step(1)),true);
        LinearLayout modes=box(true); body.addView(modes);
        ImageButton queue=icon(R.drawable.queue_icon,showingQueue?"キューを閉じる":"キュー",()->{
            showingQueue=!showingQueue;
            screen();
        });
        queue.setSelected(showingQueue);
        queue.setColorFilter(showingQueue?PINK:WHITE);
        stretch(modes,queue,true);
        String[] repeatLabels={"リピート切","1曲リピート","全曲リピート"};
        ImageButton repeat=icon(R.drawable.repeat_icon,repeatLabels[service.repeat],()->{});
        Runnable updateRepeat=()->{
            repeat.setContentDescription(repeatLabels[service.repeat]);
            repeat.setImageResource(service.repeat==1?R.drawable.repeat_one:R.drawable.repeat_icon);
            repeat.setColorFilter(service.repeat==0?MUTED:PINK);
        };
        updateRepeat.run();
        repeat.setOnClickListener(v->{service.repeat=(service.repeat+1)%3; updateRepeat.run();});
        stretch(modes,repeat,true);
        boolean shuffled=service.shuffleEnabled();
        ImageButton shuffle=icon(R.drawable.shuffle_icon,shuffled?"シャッフル オン":"シャッフル オフ",service::toggleShuffle);
        shuffle.setSelected(shuffled);
        shuffle.setColorFilter(shuffled?PINK:MUTED);
        stretch(modes,shuffle,true);
    }
    String clock(int ms) { return String.format(Locale.ROOT,"%d:%02d",ms/60000,ms/1000%60); }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("page",page);
        state.putString("parent",parent);
        state.putString("detail",detail);
        state.putString("detailKey",detailKey);
        state.putString("detailKind",detailKind);
        state.putString("query",query);
        state.putBoolean("full",full);
        state.putBoolean("searchTab",searchTab);
        state.putBoolean("fromSearch",fromSearch);
        state.putString("editingAlbum",editingAlbum);
        state.putBoolean("showingQueue",showingQueue);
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
    @Override protected void onStart() { super.onStart(); visible=true; if(full) screen(); else footer(); }
    @Override protected void onStop() { visible=false; main.removeCallbacks(tick); if(spectrum!=null) spectrum.suspend(); super.onStop(); }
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
        Equalizer eq=service.eq;
        if(eq==null) { toast("この出力ではイコライザーを利用できません。"); return; }
        LinearLayout bands=box(false); pad(bands,22,8);
        Switch enabled=new Switch(this); enabled.setText("イコライザー"); enabled.setChecked(eq.getEnabled()); bands.addView(enabled);
        enabled.setOnCheckedChangeListener((v,on)->{if(service.eq==eq) service.setEq(on);});
        short[] limits=eq.getBandLevelRange();
        for(short i=0;i<eq.getNumberOfBands();i++){
            final short band=i; int hz=eq.getCenterFreq(i)/1000;
            TextView label=label(hz+" Hz",14,WHITE); bands.addView(label);
            SeekBar slider=new SeekBar(this); slider.setMax(limits[1]-limits[0]); slider.setProgress(eq.getBandLevel(i)-limits[0]); bands.addView(slider);
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar b,int p,boolean user) {
                    if(user && service.eq==eq) { service.band(band,(short)(limits[0]+p)); label.setText(hz+" Hz　"+((limits[0]+p)/100f)+" dB"); }
                }
                public void onStartTrackingTouch(SeekBar b){}
                public void onStopTrackingTouch(SeekBar b){}
            });
        }
        ScrollView scroll=new ScrollView(this); scroll.addView(bands);
        new AlertDialog.Builder(this).setTitle("イコライザー").setView(scroll).setPositiveButton("完了",null).show();
    }
    void back(){
        if(showingQueue) showingQueue=false;
        else if(full) full=false;
        else if(searchTab) searchTab=false;
        else if(page.equals("詳細")) { page=parent; searchTab=fromSearch; fromSearch=false; }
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
                if(root!=null && (full || deep() || searchTab)) {
                    int[] location=new int[2];
                    root.getLocationOnScreen(location);
                    trackingBackSwipe=backSwipeY>=location[1] && backSwipeY<=location[1]+dp(full?56:48);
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
    @Override public void onDestroy(){if(service!=null) service.changed=null; unbindService(connection); worker.shutdownNow(); main.removeCallbacksAndMessages(null); super.onDestroy();}
}

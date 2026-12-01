package jp.xz.music;

import android.view.DragEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

final class QueuePanel extends LinearLayout {
    private final Home home;
    private final Playback playback;
    private final Library.Song current;
    private final int firstUpcoming;
    private final int nowPosition;
    private final List<Library.Song> history;
    private final QueueList list;
    private final QueueAdapter adapter;
    private int dragFrom = ListView.INVALID_POSITION;
    private int dragTo = ListView.INVALID_POSITION;
    private int dragX, dragY;
    private final Runnable dragScroll = this::scrollWhileDragging;

    QueuePanel(Home home, Playback playback, QueuePanel previous) {
        super(home);
        this.home = home;
        this.playback = playback;
        current = playback.current();
        firstUpcoming = playback.index + 1;
        history = new ArrayList<>(playback.history);
        nowPosition = history.isEmpty() ? 0 : history.size() + 1;
        setOrientation(VERTICAL);

        list = new QueueList(home);
        list.setDivider(null);
        list.setRecyclerListener(row -> {
            if (row.getTag() instanceof ImageView) Covers.cancel((ImageView) row.getTag());
        });
        adapter = new QueueAdapter();
        list.setAdapter(adapter);
        list.setOnDragListener(this::drag);
        home.stretch(this, list, false);

        int position = nowPosition;
        int top = 0;
        if (previous != null && previous.current == current && previous.firstUpcoming == firstUpcoming
                && previous.history.equals(history)) {
            View first = previous.list.getChildAt(0);
            if (first != null) {
                position = previous.list.getFirstVisiblePosition();
                top = first.getTop();
            }
        }
        list.setSelectionFromTop(position, top);
    }

    private int upcomingCount() { return Math.max(0, playback.queueSize() - firstUpcoming); }
    private int firstUpcomingPosition() { return nowPosition + 2; }

    private LinearLayout currentCard() {
        LinearLayout now = home.box(true);
        home.pad(now, 12, 10);
        now.setBackground(home.shape(Home.PANEL, 12));
        now.addView(home.cover(current, 72), home.dp(72), home.dp(72));
        LinearLayout words = home.box(false);
        words.setPadding(home.dp(12), 0, 0, 0);
        words.addView(home.label("再生中", 12, Home.PINK));
        TextView title = home.label(current.title, 19, Home.WHITE);
        home.single(title);
        home.bold(title);
        words.addView(title);
        TextView artist = home.label(current.artist, 14, Home.MUTED);
        home.single(artist);
        words.addView(artist);
        home.stretch(now, words, true);
        return now;
    }

    private View section(String title, String hint) {
        LinearLayout section = home.box(false);
        LinearLayout heading = home.box(true);
        heading.setPadding(0, home.dp(12), 0, home.dp(6));
        TextView name = home.label(title, 17, Home.WHITE);
        home.bold(name);
        home.stretch(heading, name, true);
        section.addView(heading, -1, -2);
        if (hint != null) {
            TextView help = home.label(hint, 13, Home.MUTED);
            help.setPadding(0, 0, 0, home.dp(8));
            section.addView(help, -1, -2);
        }
        home.divider(section);
        return section;
    }

    private boolean drag(View view, DragEvent event) {
        if (event.getLocalState() != this) return false;
        switch (event.getAction()) {
            case DragEvent.ACTION_DRAG_LOCATION:
                dragX = (int) event.getX();
                dragY = (int) event.getY();
                previewDrop();
                list.removeCallbacks(dragScroll);
                list.postDelayed(dragScroll, 35);
                return true;
            case DragEvent.ACTION_DROP:
                int position = list.pointToPosition((int) event.getX(), (int) event.getY());
                return position >= firstUpcomingPosition()
                        && position < firstUpcomingPosition() + upcomingCount()
                        && playback.moveUpcoming(dragFrom, firstUpcoming + position - firstUpcomingPosition());
            case DragEvent.ACTION_DRAG_EXITED:
                list.removeCallbacks(dragScroll);
                return true;
            case DragEvent.ACTION_DRAG_ENDED:
                list.removeCallbacks(dragScroll);
                dragFrom = ListView.INVALID_POSITION;
                dragTo = ListView.INVALID_POSITION;
                adapter.notifyDataSetChanged();
                return true;
            default:
                return true;
        }
    }

    private void previewDrop() {
        int target = list.pointToPosition(dragX, dragY);
        if (target < firstUpcomingPosition() || target >= firstUpcomingPosition() + upcomingCount()) return;
        int to = firstUpcoming + target - firstUpcomingPosition();
        if (to == dragTo) return;
        dragTo = to;
        adapter.notifyDataSetChanged();
    }

    private void scrollWhileDragging() {
        if (dragFrom == ListView.INVALID_POSITION) return;
        int edge = home.dp(36);
        int direction = dragY < edge && list.getFirstVisiblePosition() >= firstUpcomingPosition()
                ? -1 : dragY > list.getHeight() - edge ? 1 : 0;
        if (direction == 0 || !list.canScrollList(direction)) return;
        list.scrollListBy(direction * home.dp(8));
        previewDrop();
        list.postDelayed(dragScroll, 35);
    }

    private int previewIndex(int index) {
        if (dragFrom == ListView.INVALID_POSITION || dragTo == ListView.INVALID_POSITION) return index;
        if (index == dragTo) return dragFrom;
        if (index >= dragFrom && index < dragTo) return index + 1;
        if (index <= dragFrom && index > dragTo) return index - 1;
        return index;
    }

    private boolean startDrag(View handle, View row, int index) {
        if (dragFrom != ListView.INVALID_POSITION) return true;
        dragFrom = dragTo = index;
        if (handle.startDragAndDrop(null, new View.DragShadowBuilder(row), this, 0)) return true;
        dragFrom = ListView.INVALID_POSITION;
        dragTo = ListView.INVALID_POSITION;
        return false;
    }

    // A single touch or fling can reach the current track. A new gesture can cross it.
    private final class QueueList extends ListView {
        private int gestureSide;
        private boolean stopped;
        private int spacerHeight;

        QueueList(Home context) {
            super(context);
            setOnScrollListener(new OnScrollListener() {
                @Override public void onScrollStateChanged(AbsListView view, int state) {}
                @Override public void onScroll(AbsListView view, int first, int visible, int total) {
                    if (gestureSide == 0 || dragFrom != INVALID_POSITION || getChildCount() == 0) return;
                    if (side() == gestureSide) return;
                    gestureSide = 0;
                    stopped = true;
                    post(() -> {
                        if (!stopped) return;
                        smoothScrollBy(0, 0);
                        setSelectionFromTop(nowPosition, 0);
                    });
                }
            });
        }

        private int side() {
            int first = getFirstVisiblePosition();
            if (first != nowPosition) return Integer.compare(first, nowPosition);
            View card = getChildAt(0);
            return card == null ? 0 : Integer.compare(getPaddingTop(), card.getTop());
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                stopped = false;
                gestureSide = history.isEmpty() ? 0 : side();
            }
            if (stopped) return true;
            boolean handled = super.dispatchTouchEvent(event);
            if (stopped && event.getActionMasked() == MotionEvent.ACTION_MOVE) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            return handled;
        }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            super.onSizeChanged(width, height, oldWidth, oldHeight);
            if (history.isEmpty() || width == 0 || height == 0) return;
            int tracks = upcomingCount();
            int contentHeight = measuredHeight(currentCard(), width)
                    + measuredHeight(section("次に再生", tracks == 0 ? "次に再生する曲はありません" : null), width)
                    + tracks * measuredHeight(home.cell(false), width);
            int needed = Math.max(0, height - contentHeight);
            if (needed == spacerHeight) return;
            spacerHeight = needed;
            post(() -> {
                adapter.notifyDataSetChanged();
                if (oldHeight == 0) setSelectionFromTop(nowPosition, 0);
            });
        }

        private int measuredHeight(View row, int width) {
            row.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            return row.getMeasuredHeight();
        }
    }

    private final class QueueAdapter extends BaseAdapter {
        private int endOfTracks() { return firstUpcomingPosition() + upcomingCount(); }
        @Override public int getCount() { return endOfTracks() + 1; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) {
            return position == nowPosition || position >= firstUpcomingPosition() && position < endOfTracks();
        }
        @Override public int getItemViewType(int position) {
            return position == 0 || position == nowPosition || position == nowPosition + 1 || position == endOfTracks()
                    ? IGNORE_ITEM_VIEW_TYPE : 0;
        }
        @Override public Library.Song getItem(int position) {
            if (position == nowPosition) return current;
            if (position == 0 || position == nowPosition + 1 || position == endOfTracks()) return null;
            if (position < nowPosition) return history.get(position - 1);
            return playback.songAt(previewIndex(firstUpcoming + position - firstUpcomingPosition()));
        }
        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View recycled, ViewGroup parent) {
            if (position == nowPosition) return currentCard();
            if (position == 0) return section("再生履歴", null);
            if (position == nowPosition + 1) {
                return section("次に再生", upcomingCount() == 0 ? "次に再生する曲はありません" : null);
            }
            if (position == endOfTracks()) {
                View spacer = new View(home);
                spacer.setLayoutParams(new AbsListView.LayoutParams(-1, list.spacerHeight));
                return spacer;
            }
            LinearLayout row = (LinearLayout) recycled;
            if (row == null) {
                row = home.cell(false);
                row.setTag(row.getChildAt(0));
                ImageButton grip = home.icon(R.drawable.queue_reorder, "", () -> {});
                grip.setColorFilter(Home.PINK);
                row.addView(grip, home.dp(48), home.dp(48));
            }
            Library.Song song = getItem(position);
            int index = firstUpcoming + position - firstUpcomingPosition();
            boolean upcoming = position >= firstUpcomingPosition();
            boolean target = upcoming && dragTo == index;
            home.bindCell(row, new Home.Row(song.title, song.artist, song, null), false);
            if (target) row.setBackgroundColor(0xff402633);
            else row.setBackgroundResource(R.drawable.library_row);
            row.setOnClickListener(upcoming ? view -> playback.jump(index) : null);
            row.setClickable(upcoming);
            ImageButton grip = (ImageButton) row.getChildAt(2);
            grip.setVisibility(upcoming && upcomingCount() > 1 ? View.VISIBLE : View.GONE);
            grip.setContentDescription("ドラッグして順番を変更 " + song.title);
            LinearLayout dragRow = row;
            grip.setOnLongClickListener(view -> startDrag(view, dragRow, index));
            grip.setOnTouchListener(new OnTouchListener() {
                private float startY;
                private final int slop = ViewConfiguration.get(home).getScaledTouchSlop();
                @Override public boolean onTouch(View view, MotionEvent event) {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        startY = event.getY();
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                    } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE
                            && Math.abs(event.getY() - startY) > slop) {
                        return startDrag(view, dragRow, index);
                    }
                    return false;
                }
            });
            return row;
        }
    }

    @Override protected void onDetachedFromWindow() {
        list.removeCallbacks(dragScroll);
        super.onDetachedFromWindow();
    }
}

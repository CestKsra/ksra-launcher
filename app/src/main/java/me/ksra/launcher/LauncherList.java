package me.ksra.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The Niagara-style app column: one narrow column of names on the right of the screen,
 * the focused row at a fixed height, rows above and below smaller and dimmer, a star on
 * the focused row that toggles a favourite, snap-to-row scrolling, and a full-height
 * alphabet rail hugging the right edge that doubles as the fast scroller.
 *
 * Drawn and scrolled by hand: no list widgets, no inflation, nothing to misbehave.
 */
public class LauncherList extends View {

    public interface Callback {
        void onAppTap(MainActivity.App app);

        void onAppLongPress(MainActivity.App app);

        void onToggleFavorite(MainActivity.App app);
    }

    public static final class Item {
        final String label;
        final MainActivity.App app;

        public Item(String label, MainActivity.App app) {
            this.label = label;
            this.app = app;
        }
    }

    private static final int ROW_DP = 40;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ#";
    private static final String[] RAIL = new String[ALPHABET.length()];

    static {
        for (int i = 0; i < ALPHABET.length(); i++) {
            RAIL[i] = String.valueOf(ALPHABET.charAt(i));
        }
    }

    private final List<Item> rows = new ArrayList<>();
    private final Set<String> favorites = new HashSet<>();
    private final int[] letterStart = new int[ALPHABET.length()]; // row index, or -1

    private final TextPaint namePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint railPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint railHotPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint bigPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint emptyPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint starFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path starPath = new Path();

    private OverScroller scroller;
    private VelocityTracker tracker;
    private int touchSlop;
    private int minFling;

    private float density;
    private float rowH;
    private float offset;
    private float maxOffset;
    private float focusY;
    private float nameX;
    private float nameAvail;
    private float starCx;
    private float starCy;
    private float starR;
    private float railX;
    private float railTop;
    private float railStep;

    private int textColor = 0xFFFFFFFF;
    private int dimColor = 0xFF9C9CA8;
    private int accentColor = 0xFF6C7CFF;

    private float downY;
    private float lastY;
    private boolean moved;
    private boolean scrubbing;
    private boolean longFired;
    private String scrubLetter;
    private Callback callback;
    private String emptyText = "";

    public LauncherList(Context context) {
        super(context);
        init(context);
    }

    private void init(Context context) {
        density = getResources().getDisplayMetrics().density;
        rowH = ROW_DP * density;
        scroller = new OverScroller(context);
        ViewConfiguration vc = ViewConfiguration.get(context);
        touchSlop = vc.getScaledTouchSlop();
        minFling = vc.getScaledMinimumFlingVelocity();

        namePaint.setTextSize(sp(17));
        namePaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        namePaint.setLetterSpacing(0.02f);

        railPaint.setTextSize(sp(10));
        railPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        railPaint.setTextAlign(Paint.Align.RIGHT);
        railHotPaint.setTextSize(sp(10));
        railHotPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        railHotPaint.setTextAlign(Paint.Align.RIGHT);

        bigPaint.setTextSize(sp(44));
        bigPaint.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        bigPaint.setTextAlign(Paint.Align.CENTER);

        emptyPaint.setTextSize(sp(13));
        emptyPaint.setTextAlign(Paint.Align.CENTER);

        starPaint.setStyle(Paint.Style.STROKE);
        starPaint.setStrokeWidth(1.4f * density);
        starPaint.setStrokeJoin(Paint.Join.ROUND);
        starFillPaint.setStyle(Paint.Style.FILL);

        setClickable(true);
        for (int i = 0; i < letterStart.length; i++) {
            letterStart[i] = -1;
        }
    }

    private float sp(float value) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value,
                getResources().getDisplayMetrics());
    }

    public void setCallback(Callback callback) {
        this.callback = callback;
    }

    public void applyColors(int text, int dim, int accent) {
        textColor = text;
        dimColor = dim;
        accentColor = accent;
        namePaint.setColor(text);
        railPaint.setColor(dim);
        railHotPaint.setColor(text);
        bigPaint.setColor(dim);
        emptyPaint.setColor(dim);
        starPaint.setColor(dim);
        starFillPaint.setColor(accent);
        invalidate();
    }

    public void setEmptyText(String text) {
        emptyText = text == null ? "" : text;
    }

    public void setFavorites(Set<String> favs) {
        favorites.clear();
        if (favs != null) {
            favorites.addAll(favs);
        }
        invalidate();
    }

    public void setRows(List<Item> newRows) {
        rows.clear();
        if (newRows != null) {
            rows.addAll(newRows);
        }
        for (int i = 0; i < letterStart.length; i++) {
            letterStart[i] = -1;
        }
        for (int i = 0; i < rows.size(); i++) {
            int slot = letterSlot(rows.get(i).label);
            if (slot >= 0 && letterStart[slot] < 0) {
                letterStart[slot] = i;
            }
        }
        offset = clamp(offset);
        invalidate();
    }

    public void resetScroll() {
        offset = 0;
        if (scroller != null) {
            scroller.forceFinished(true);
        }
        invalidate();
    }

    private static int letterSlot(String label) {
        if (label == null || label.length() == 0) {
            return ALPHABET.length() - 1;
        }
        char c = Character.toUpperCase(label.charAt(0));
        if (c < 'A' || c > 'Z') {
            return ALPHABET.length() - 1;
        }
        return c - 'A';
    }

    private float clamp(float value) {
        if (value < 0) {
            return 0;
        }
        return Math.min(value, maxOffset);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        focusY = h * 0.40f;
        nameX = 22 * density;
        railX = w - 16 * density;
        nameAvail = Math.max(60 * density, railX - nameX - 36 * density);
        starCx = 11 * density;
        starCy = focusY;
        starR = 7.5f * density;
        railStep = 14 * density;
        float stack = railStep * (ALPHABET.length() - 1);
        railTop = focusY - stack / 2f;
        if (railTop < 8 * density) {
            railTop = 8 * density;
        }
        if (railTop + stack > h - 8 * density) {
            railTop = Math.max(8 * density, h - 8 * density - stack);
        }
        maxOffset = Math.max(0, (rows.size() - 1) * rowH);
        offset = clamp(offset);
    }

    // ------------------------------------------------------------------- draw

    @Override
    protected void onDraw(Canvas canvas) {
        try {
            drawContent(canvas);
        } catch (Throwable ignored) {
            // Never take the home screen down over a draw.
        }
    }

    private void drawContent(Canvas canvas) {
        int height = getHeight();
        int width = getWidth();
        if (height <= 0 || width <= 0) {
            return;
        }
        maxOffset = Math.max(0, (rows.size() - 1) * rowH);
        offset = clamp(offset);

        if (rows.isEmpty()) {
            if (emptyText.length() > 0) {
                canvas.drawText(emptyText, width / 2f, focusY, emptyPaint);
            }
            drawRail(canvas);
            return;
        }

        int first = Math.max(0, (int) Math.floor((offset - focusY) / rowH));
        int last = Math.min(rows.size() - 1, (int) Math.ceil((offset + height - focusY) / rowH));
        for (int i = first; i <= last; i++) {
            Item it = rows.get(i);
            float y = focusY + (i * rowH - offset);
            if (y < -rowH * 2 || y > height + rowH * 2) {
                continue;
            }
            float distance = Math.abs(y - focusY);
            float scale = clampF(1f - 0.10f * (distance / rowH), 0.68f, 1f);
            float alpha = clampF(1f / (1f + 0.85f * (distance / rowH)), 0.08f, 1f);

            float size = sp(17) * scale;
            namePaint.setTextSize(size);
            int color = distance < 1f ? 0xFFFFFFFF : textColor;
            namePaint.setColor((color & 0x00FFFFFF) | (((int) (alpha * 255)) << 24));

            float baseline = y - (namePaint.ascent() + namePaint.descent()) / 2f;
            canvas.save();
            canvas.clipRect(nameX, y - rowH / 2f, nameX + nameAvail, y + rowH / 2f);
            canvas.drawText(it.label, nameX, baseline, namePaint);
            canvas.restore();
        }

        drawStar(canvas);
        drawRail(canvas);

        if (scrubbing && scrubLetter != null) {
            canvas.drawText(scrubLetter, width / 2f, height / 2f, bigPaint);
        }
    }

    private void drawStar(Canvas canvas) {
        int index = Math.round(offset / rowH);
        if (index < 0 || index >= rows.size()) {
            return;
        }
        Item it = rows.get(index);
        boolean fav = it.app != null && favorites.contains(it.app.pkg);
        starPath.reset();
        int points = 5;
        for (int i = 0; i < points * 2; i++) {
            double angle = -Math.PI / 2 + i * Math.PI / points;
            float r = (i % 2 == 0) ? starR : starR * 0.45f;
            float x = starCx + (float) (Math.cos(angle) * r);
            float y = starCy + (float) (Math.sin(angle) * r);
            if (i == 0) {
                starPath.moveTo(x, y);
            } else {
                starPath.lineTo(x, y);
            }
        }
        starPath.close();
        if (fav) {
            canvas.drawPath(starPath, starFillPaint);
        } else {
            canvas.drawPath(starPath, starPaint);
        }
    }

    private void drawRail(Canvas canvas) {
        for (int i = 0; i < ALPHABET.length(); i++) {
            char c = ALPHABET.charAt(i);
            float y = railTop + railStep * i;
            float baseline = y - (railPaint.ascent() + railPaint.descent()) / 2f;
            boolean present = letterStart[i] >= 0;
            boolean hot = scrubLetter != null && scrubLetter.length() > 0
                    && Character.toUpperCase(scrubLetter.charAt(0)) == c;
            if (hot) {
                canvas.drawText(RAIL[i], railX, baseline, railHotPaint);
            } else {
                int alpha = present ? 150 : 55;
                int color = dimColor;
                railPaint.setColor((color & 0x00FFFFFF) | (alpha << 24));
                canvas.drawText(RAIL[i], railX, baseline, railPaint);
            }
        }
        railPaint.setColor(dimColor);
    }

    private static float clampF(float value, float min, float max) {
        if (value < min) {
            return min;
        }
        return Math.min(value, max);
    }

    // ------------------------------------------------------------------ touch

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        try {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    return onDown(event);
                case MotionEvent.ACTION_MOVE:
                    return onMove(event);
                case MotionEvent.ACTION_UP:
                    return onUp(event);
                case MotionEvent.ACTION_CANCEL:
                    cancelTouch();
                    return true;
                default:
                    return true;
            }
        } catch (Throwable ignored) {
            cancelTouch();
            return true;
        }
    }

    private boolean onDown(MotionEvent event) {
        downY = event.getY();
        lastY = downY;
        moved = false;
        longFired = false;
        if (scroller != null) {
            scroller.forceFinished(true);
        }
        if (tracker == null) {
            tracker = VelocityTracker.obtain();
        } else {
            tracker.clear();
        }
        tracker.addMovement(event);
        if (event.getX() >= railX - 18 * density) {
            scrubbing = true;
            scrubTo(downY);
        } else {
            postDelayed(longPress, 420L);
        }
        return true;
    }

    private boolean onMove(MotionEvent event) {
        if (tracker != null) {
            tracker.addMovement(event);
        }
        float y = event.getY();
        if (scrubbing) {
            scrubTo(y);
            return true;
        }
        if (Math.abs(y - downY) > touchSlop) {
            moved = true;
            removeCallbacks(longPress);
        }
        if (moved) {
            offset = clamp(offset + (lastY - y));
            invalidate();
        }
        lastY = y;
        return true;
    }

    private boolean onUp(MotionEvent event) {
        removeCallbacks(longPress);
        if (scrubbing) {
            scrubbing = false;
            scrubLetter = null;
            invalidate();
            snapToRow();
            recycleTracker();
            return true;
        }
        if (!moved && !longFired) {
            tapAt(event.getX(), event.getY());
            recycleTracker();
            return true;
        }
        float velocity = 0;
        if (tracker != null) {
            tracker.computeCurrentVelocity(1000);
            velocity = tracker.getYVelocity();
        }
        recycleTracker();
        if (Math.abs(velocity) > minFling) {
            scroller.fling(0, (int) offset, 0, (int) -velocity, 0, 0, 0, (int) maxOffset);
            postInvalidateOnAnimation();
        } else {
            snapToRow();
        }
        return true;
    }

    private void recycleTracker() {
        if (tracker != null) {
            tracker.recycle();
            tracker = null;
        }
    }

    private void cancelTouch() {
        removeCallbacks(longPress);
        recycleTracker();
        scrubbing = false;
        scrubLetter = null;
        invalidate();
    }

    private final Runnable longPress = new Runnable() {
        @Override
        public void run() {
            if (moved || scrubbing) {
                return;
            }
            longFired = true;
            Item it = rowAtY(downY);
            if (it != null && it.app != null && callback != null) {
                callback.onAppLongPress(it.app);
            }
        }
    };

    private Item rowAtY(float y) {
        int index = Math.round((offset + (y - focusY)) / rowH);
        if (index < 0 || index >= rows.size()) {
            return null;
        }
        return rows.get(index);
    }

    private void tapAt(float x, float y) {
        int index = Math.round((offset + (y - focusY)) / rowH);
        if (index < 0 || index >= rows.size()) {
            return;
        }
        Item it = rows.get(index);
        if (it.app == null || callback == null) {
            return;
        }
        boolean onStar = x < nameX - 4 * density && Math.abs(y - focusY) < rowH / 2f;
        if (onStar) {
            callback.onToggleFavorite(it.app);
        } else {
            callback.onAppTap(it.app);
        }
    }

    private void scrubTo(float y) {
        if (railStep <= 0) {
            return;
        }
        int slot = Math.round((y - railTop) / railStep);
        if (slot < 0) {
            slot = 0;
        }
        if (slot > ALPHABET.length() - 1) {
            slot = ALPHABET.length() - 1;
        }
        scrubLetter = String.valueOf(ALPHABET.charAt(slot));
        int target = -1;
        for (int i = slot; i < ALPHABET.length(); i++) {
            if (letterStart[i] >= 0) {
                target = letterStart[i];
                break;
            }
        }
        if (target < 0) {
            for (int i = slot; i >= 0; i--) {
                if (letterStart[i] >= 0) {
                    target = letterStart[i];
                    break;
                }
            }
        }
        if (target >= 0) {
            offset = clamp(target * rowH);
            invalidate();
        }
    }

    private void snapToRow() {
        if (rowH <= 0) {
            return;
        }
        float target = clamp(Math.round(offset / rowH) * rowH);
        int delta = (int) (target - offset);
        if (Math.abs(delta) <= 1) {
            offset = target;
            invalidate();
            return;
        }
        scroller.startScroll(0, (int) offset, 0, delta, 150);
        postInvalidateOnAnimation();
    }

    @Override
    public void computeScroll() {
        try {
            if (scroller != null && scroller.computeScrollOffset()) {
                offset = clamp(scroller.getCurrY());
                postInvalidateOnAnimation();
                if (scroller.isFinished()) {
                    snapToRow();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}

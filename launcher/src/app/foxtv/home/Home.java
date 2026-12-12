package app.foxtv.home;

import android.app.Activity;
import android.app.ActivityOptions;
import android.animation.ObjectAnimator;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.view.FocusFinder;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The home screen, laid out like Apple TV and Google TV:
 *
 *   date                                         [options] [settings]  time
 *   App name                       (the "top shelf": the focused app's blurred
 *   Favorit · zuletzt geöffnet …    artwork and colour behind it)
 *   Favoriten           ▢ ▢ ▢ ▢ ▢   large cards, your order
 *   Zuletzt verwendet   ▢ ▢ ▢ ▢ ▢   other apps you opened, newest first
 *   Alle Apps           ▢ ▢ ▢ ▢ ▢   everything else, A–Z
 *
 * Nothing else: no ads, no recommendations, no network.
 */
public final class Home extends Activity {
    static volatile boolean inFront;

    static final int FAVORITES = 0, RECENTS = 1, ALL = 2, FOLDER = 10;
    static final String[] BG_NAMES = {"Ambient", "Glow", "Himmel", "Graphit", "Schwarz"};
    static final String[] CLOCK_NAMES = {"System", "24 Stunden", "12 Stunden"};

    Apps apps;
    private ScrollView scroll;
    private LinearLayout content;
    private final Rect where = new Rect();
    private Ambient ambient;

    private TextClock clock;
    private TextView title, meta;
    private TextView favLabel, recentLabel, allLabel;
    private HorizontalScrollView favScroll, recentScroll;
    private LinearLayout favRow, recentRow;
    private Grid grid;
    private Chip optionsChip, castChip, lightChip, searchChip;
    private Weather weather;
    private TextView nowPlaying;
    private boolean airplayLive;
    private LinearLayout folderBox;
    private final List<HorizontalScrollView> folderScrolls = new ArrayList<>();
    private Sheet sheet;
    private final List<Tile> tiles = new ArrayList<>();
    private Tile current;
    private App moving;
    private boolean stale, away = true;

    private final BroadcastReceiver packages = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (inFront) refresh();
            else stale = true;
        }
    };

    float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    int px(float v) {
        return Math.round(dp(v));
    }

    int accent() {
        return 0xFFC7C7CC;          // a neutral light for apps without a colour of their own
    }

    private static int clamp(int i, int n) {
        return ((i % n) + n) % n;
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Ui.init(this);
        L.init(this);
        apps = new Apps(this);
        setContentView(build());
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_CHANGED);
        f.addDataScheme("package");
        registerReceiver(packages, f);
        applyPrefs();
        refresh();
        focusFirst();
        if (reopenOptions) {
            reopenOptions = false;
            getWindow().getDecorView().post(this::options);
        }
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(packages);
        super.onDestroy();
    }

    @Override
    protected void onResume() {
        super.onResume();
        inFront = true;
        Guard.arrived(this);
        if (weather != null) weather.refresh(false);
        ambient.live(true);
        ambient.refreshSky();
        getWindow().getDecorView().removeCallbacks(skyTick);
        getWindow().getDecorView().postDelayed(skyTick, 10 * 60_000);
        askCapture(false);
        if (current != null) Hue.follow(this, current.app.color);
        watchAirPlay.run();
        if (stale) {
            stale = false;
            refresh();
        }
        if (away) {
            away = false;
            enter();
        }
        final View decor = getWindow().getDecorView();
        decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                decor.getViewTreeObserver().removeOnPreDrawListener(this);
                decor.post(Guard::shown);
                return true;
            }
        });
        decor.invalidate();
    }

    /**
     * The screensaver and Fire TV's own panels cover FoxTV without pausing it: the background
     * stands still while FoxTV is not in front, and moves again when it is.
     */
    @Override
    public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        if (inFront) ambient.live(focus);
    }

    @Override
    protected void onPause() {
        getWindow().getDecorView().removeCallbacks(watchAirPlay);
        ambient.live(false);                                 // nothing moves while an app plays
        getWindow().getDecorView().removeCallbacks(skyTick);
        inFront = false;
        away = true;
        endMove();
        super.onPause();
    }

    /** HOME while already home: back to the start. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        sheet.close();
        endMove();
        focusFirst();
        if (inFront) enter();
    }

    @Override
    public void onBackPressed() {
        if (sheet.isOpen()) sheet.goBack();
        else if (moving != null) endMove();
        else focusFirst();
    }

    // ---------------------------------------------------------------- layout

    private View build() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        ambient = new Ambient(this);
        root.addView(ambient, new FrameLayout.LayoutParams(-1, -1));
        ambient.fx = new SkyFx(this);
        root.addView(ambient.fx, new FrameLayout.LayoutParams(-1, -1));

        // Scrolling is done in focused(): Android's own scroll-to-focus ignores the section title
        // above a card and its name below it.
        scroll = new ScrollView(this) {
            @Override
            protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) {
                return 0;
            }

            /** Fade only at the top, so the name under a card at the bottom stays readable. */
            @Override
            protected float getBottomFadingEdgeStrength() {
                return 0;
            }
        };
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(false);
        scroll.setFillViewport(true);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(px(48));
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        content.setPadding(0, px(26), 0, px(60));
        content.setClipToPadding(false);      // the chosen weather pill grows into the top margin
        scroll.addView(content);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        // Top bar: date left; buttons and the time right.
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(px(48), 0, px(48), 0);
        bar.setClipChildren(false);
        bar.setClipToPadding(false);          // the chosen weather pill grows into the margin
        TextClock date = Ui.style(new TextClock(this), Ui.medium, 16, 0xB3FFFFFF);
        String datePattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEdMMMM");
        date.setFormat12Hour(datePattern);
        date.setFormat24Hour(datePattern);
        bar.addView(date);
        bar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        searchChip = new Chip(this, R.drawable.ic_search, "Suchen", this::search);
        castChip = new Chip(this, R.drawable.ic_cast, "Streamen", this::cast);
        lightChip = new Chip(this, R.drawable.ic_light, "Licht", this::light);
        optionsChip = new Chip(this, R.drawable.ic_options, "Optionen", this::options);
        Chip settingsChip = new Chip(this, R.drawable.ic_settings, "Einstellungen", this::fireSettings);
        for (Chip c : new Chip[] {searchChip, castChip, lightChip, optionsChip, settingsChip}) {
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(-2, -2);
            chipLp.leftMargin = px(8);
            bar.addView(c, chipLp);
        }
        // Weather and time sit in a pill of glass like the menus (a light top, the same fine edge;
        // no blur, as the background moves), so they read as status, not as buttons.
        LinearLayout status = new LinearLayout(this);
        status.setOrientation(LinearLayout.HORIZONTAL);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setPadding(px(16), 0, px(18), 0);
        final int[] glass = {0x2EFFFFFF, 0x12FFFFFF}, white = {0xFFF5F5F7, 0xFFF5F5F7};
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, glass);
        pill.setStroke(Math.max(1, px(1)), 0x24FFFFFF);
        pill.setCornerRadius(dp(20));
        status.setBackground(pill);
        weather = new Weather(this);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(-2, -2);
        wLp.rightMargin = px(14);
        status.addView(weather, wLp);
        clock = Ui.style(new TextClock(this), Ui.display, 20, Color.WHITE);
        clock.setFontFeatureSettings("tnum");                 // equal-width digits: the pill keeps its width
        status.addView(clock);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(-2, px(40));
        sLp.leftMargin = px(18);
        bar.addView(status, sLp);
        // The pill can be chosen like a button (right of the settings): OK shows the forecast.
        status.setFocusable(true);
        status.setClickable(true);
        status.setOnClickListener(v -> forecast());
        status.setOnFocusChangeListener((v, f) -> {
            pill.setColors(f ? white : glass);
            weather.setInk(f ? 0xFF0A0A0C : 0xE6FFFFFF);
            clock.setTextColor(f ? 0xFF0A0A0C : Color.WHITE);
            v.animate().scaleX(f ? 1.06f : 1f).scaleY(f ? 1.06f : 1f).setDuration(160).start();
            if (f) {
                ambient.show(null, 0);
                current = null;
                depth(null);
                boolean has = apps.prefs.contains("w.lat");
                setShelf(has ? apps.prefs.getString("w.name", "Wetter") : "Wetter", has ? "Vorhersage" : "Ort wählen");
                glide(scroll, "scrollY", 0);
            }
        });
        content.addView(bar);

        // Top shelf: the focused app.
        title = Ui.style(new TextView(this), Ui.display, 44, Color.WHITE);
        title.setSingleLine();
        title.setLetterSpacing(-0.01f);
        title.setShadowLayer(dp(16), 0, dp(2), 0x80000000);
        title.setPadding(px(48), px(50), px(48), 0);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        content.addView(title);
        meta = Ui.style(new TextView(this), Ui.text, 16, 0xA6FFFFFF);
        meta.setSingleLine();
        meta.setPadding(px(50), px(10), px(48), 0);
        content.addView(meta);
        nowPlaying = buildNowPlaying();
        LinearLayout.LayoutParams npLp = new LinearLayout.LayoutParams(-2, px(40));
        npLp.leftMargin = px(44);
        npLp.topMargin = px(18);
        content.addView(nowPlaying, npLp);

        favLabel = section("Favoriten");
        favLabel.setPadding(px(48), px(36), px(48), 0);
        content.addView(favLabel);
        favScroll = row();
        favRow = (LinearLayout) favScroll.getChildAt(0);
        content.addView(favScroll);

        recentLabel = section("Zuletzt verwendet");
        content.addView(recentLabel);
        recentScroll = row();
        recentRow = (LinearLayout) recentScroll.getChildAt(0);
        content.addView(recentScroll);

        folderBox = new LinearLayout(this);
        folderBox.setOrientation(LinearLayout.VERTICAL);
        folderBox.setClipChildren(false);
        content.addView(folderBox);

        allLabel = section("Alle Apps");
        content.addView(allLabel);
        grid = new Grid(this, px(136), px(76), px(22), px(56));
        grid.setPadding(px(48), px(14), px(48), px(40));
        content.addView(grid);

        sheet = new Sheet(this);
        root.addView(sheet, new FrameLayout.LayoutParams(-1, -1));
        return root;
    }

    private TextView section(String name) {
        TextView t = Ui.style(new TextView(this), Ui.display, 19, 0xF2FFFFFF);
        t.setText(L.s(name));
        t.setPadding(px(48), px(10), px(48), 0);
        t.setTranslationZ(dp(12));            // above a focused card's glow: titles stay crisp
        return t;
    }

    /** A horizontal row that scrolls under the screen edges and keeps the focus glow visible. */
    private HorizontalScrollView row() {
        HorizontalScrollView s = new HorizontalScrollView(this) {
            // Scrolling is animated in reveal(), not jumped by Android.
            @Override
            protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) {
                return 0;
            }

            // While a row fades (depth()), Android would otherwise paint it into a layer the size
            // of the row and cut off the focused card's glow until the fade ends.
            @Override
            public boolean hasOverlappingRendering() {
                return false;
            }
        };
        s.setHorizontalScrollBarEnabled(false);
        s.setOverScrollMode(View.OVER_SCROLL_NEVER);
        s.setClipChildren(false);
        s.setClipToPadding(false);
        s.setPadding(px(48), px(14), px(48), px(40));
        LinearLayout r = new LinearLayout(this) {
            @Override
            protected void dispatchDraw(Canvas c) {
                Tile.drawGlows(this, c);                 // the focused card's light, behind all cards
                super.dispatchDraw(c);
            }
        };
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setClipChildren(false);
        s.addView(r);
        return s;
    }

    /** Rebuilds the rows from the installed apps, keeping the focus where it was. */
    void refresh() {
        String keepPkg = current != null ? current.app.pkg : null;
        int keepSection = current != null ? current.section : -1;
        boolean keepFocus = current != null && current.isFocused();
        apps.reload();
        tiles.clear();
        favRow.removeAllViews();
        recentRow.removeAllViews();
        grid.removeAllViews();
        current = null;

        for (App a : apps.favorites) addToRow(favRow, tile(a, FAVORITES, true), 176, 99);
        for (App a : apps.recents) addToRow(recentRow, tile(a, RECENTS, false), 120, 68);
        folderBox.removeAllViews();
        folderScrolls.clear();
        int nonEmpty = 0;
        for (List<App> in : apps.folders.values()) if (!in.isEmpty()) nonEmpty++;
        if (nonEmpty >= 2) {
            // Two folders or more share one row: a small card per folder, opened as a menu.
            folderBox.addView(section(L.en ? "Folders" : "Ordner"));
            HorizontalScrollView hs = row();
            LinearLayout r = (LinearLayout) hs.getChildAt(0);
            for (java.util.Map.Entry<String, List<App>> e : apps.folders.entrySet()) {
                if (e.getValue().isEmpty()) continue;
                App fa = new App("folder:" + e.getKey());
                fa.label = e.getKey();
                Tile ft = new Tile(this, fa, FOLDER, false, new ArrayList<>(e.getValue()));
                tiles.add(ft);
                for (App a : e.getValue()) Art.load(this, a, this::artReady);
                ft.folderArtChanged();
                addToRow(r, ft, 120, 68);
            }
            folderBox.addView(hs);
            folderScrolls.add(hs);
        } else {
            // A single folder keeps its own row: its apps are one press away.
            int f = 0;
            for (java.util.Map.Entry<String, List<App>> e : apps.folders.entrySet()) {
                int section = FOLDER + f++;
                if (e.getValue().isEmpty()) continue;
                folderBox.addView(section(e.getKey()));
                HorizontalScrollView hs = row();
                LinearLayout r = (LinearLayout) hs.getChildAt(0);
                for (App a : e.getValue()) addToRow(r, tile(a, section, false), 120, 68);
                folderBox.addView(hs);
                folderScrolls.add(hs);
            }
        }
        for (App a : apps.others) grid.addView(tile(a, ALL, false));

        boolean anyFav = !apps.favorites.isEmpty();
        favLabel.setText(L.s(anyFav ? "Favoriten" : "Favoriten  ·  ☰ auf einer App drücken, um sie hier anzuheften"));
        favScroll.setVisibility(anyFav ? View.VISIBLE : View.GONE);
        boolean anyRecent = !apps.recents.isEmpty();
        recentLabel.setVisibility(anyRecent ? View.VISIBLE : View.GONE);
        recentScroll.setVisibility(anyRecent ? View.VISIBLE : View.GONE);
        allLabel.setVisibility(apps.others.isEmpty() ? View.GONE : View.VISIBLE);

        if (!keepFocus) return;
        Tile back = find(keepPkg, keepSection);
        if (back != null) back.requestFocus();
        else focusFirst();
    }

    private void addToRow(LinearLayout row, Tile t, int w, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(w), px(h));
        lp.rightMargin = px(w < 136 ? 20 : 24);
        row.addView(t, lp);
    }

    private Tile tile(App a, int section, boolean big) {
        Tile t = new Tile(this, a, section, big);
        tiles.add(t);
        Art.load(this, a, this::artReady);
        return t;
    }

    /** The card for an app in a section, else in any section. */
    private Tile find(String pkg, int section) {
        Tile any = null;
        for (Tile t : tiles) {
            if (!t.app.pkg.equals(pkg)) continue;
            if (t.section == section) return t;
            if (any == null) any = t;
        }
        return any;
    }

    private void artReady(App a) {
        for (Tile t : tiles) {
            if (t.app == a) t.invalidate();
            else if (t.folder != null && t.folder.contains(a)) t.folderArtChanged();
        }
        // Remembered for "Licht folgt Bild": with copy-protected video the lamps take this colour.
        if (a.color != 0 && apps.prefs.getInt("color." + a.pkg, 0) != a.color) apps.prefs.edit().putInt("color." + a.pkg, a.color).apply();
        if (current != null && current.app == a) showAmbient(a);
    }

    /** Position of a card within its section. */
    private int indexIn(Tile t) {
        int i = 0;
        for (Tile x : tiles) {
            if (x == t) return i;
            if (x.section == t.section) i++;
        }
        return 0;
    }

    /** Focuses the card now at this place of a section (the next one after a removal), else the one before. */
    private void focusAt(int section, int index) {
        Tile last = null;
        int i = 0;
        for (Tile x : tiles) {
            if (x.section != section) continue;
            if (i++ == index) {
                x.requestFocus();
                return;
            }
            last = x;
        }
        if (last != null) last.requestFocus();
        else focusFirst();
    }

    void focusFirst() {
        View first = airplayLive && nowPlaying.getVisibility() == View.VISIBLE ? nowPlaying
                : favRow.getChildCount() > 0 ? favRow.getChildAt(0)
                : recentRow.getChildCount() > 0 ? recentRow.getChildAt(0)
                : grid.getChildCount() > 0 ? grid.getChildAt(0) : optionsChip;
        first.requestFocus();
        glide(favScroll, "scrollX", 0);
        glide(recentScroll, "scrollX", 0);
        for (HorizontalScrollView hs : folderScrolls) glide(hs, "scrollX", 0);
        glide(scroll, "scrollY", 0);
    }

    void lockContent(boolean lock) {
        scroll.setDescendantFocusability(lock ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_AFTER_DESCENDANTS);
    }

    // ---------------------------------------------------------------- focus

    void focused(Tile t) {
        current = t;
        setShelf(t.app.label, t.folder != null ? folderInfo(t.folder) : describe(t.app), t.arrivedFrom);
        depth(t.getParent() == grid ? grid : (View) t.getParent().getParent());
        showAmbient(t.app);
        reveal(t);
        if (inFront) Hue.follow(this, t.app.color);
    }

    /**
     * Favourites keep the top shelf on screen. Lower rows scroll just far enough that the card,
     * its section title above and its name below are all visible.
     */
    private void reveal(Tile t) {
        if (t.getParent() != null && t.getParent().getParent() instanceof HorizontalScrollView) {
            HorizontalScrollView hs = (HorizontalScrollView) t.getParent().getParent();
            View r = (View) t.getParent();
            int left = r.getLeft() + t.getLeft() - px(48), right = r.getLeft() + t.getRight() + px(48);
            int x = hs.getScrollX(), w = hs.getWidth();
            if (right > x + w) x = right - w;
            if (left < x) x = left;
            int max = Math.max(0, r.getWidth() + hs.getPaddingLeft() + hs.getPaddingRight() - w);
            glide(hs, "scrollX", Math.max(0, Math.min(max, x)));
        }
        if (t.section == FAVORITES) {
            glide(scroll, "scrollY", 0);
            return;
        }
        t.getDrawingRect(where);
        content.offsetDescendantRectToMyCoords(t, where);
        boolean firstRow = t.section != ALL || where.top - grid.getTop() < px(40);
        int top = where.top - px(firstRow ? 58 : 26);
        int bottom = where.bottom + px(60);
        int y = scroll.getScrollY(), h = scroll.getHeight();
        if (bottom > y + h) y = bottom - h;
        if (top < y) y = top;
        glide(scroll, "scrollY", Math.max(0, y));
    }

    /**
     * Focus layers: the row you are in stands in front, the others step back a little (dimmer).
     * row null (top bar, pill): all rows equal.
     */
    private void depth(View row) {
        List<View> rows = new ArrayList<>();
        rows.add(favScroll);
        rows.add(recentScroll);
        rows.addAll(folderScrolls);
        rows.add(grid);
        for (View r : rows) {
            float a = row == null || r == row ? 1f : 0.45f;
            fade(r, a);
            ViewGroup parent = (ViewGroup) r.getParent();
            int i = parent == null ? -1 : parent.indexOfChild(r);
            if (i > 0 && parent.getChildAt(i - 1) instanceof TextView) fade(parent.getChildAt(i - 1), a);
        }
    }

    private static void fade(View v, float to) {
        if (Math.abs(v.getAlpha() - to) < 0.01f) return;
        v.animate().alpha(to).setDuration(280).setInterpolator(new DecelerateInterpolator()).start();
    }

    /** New weather or a new place: "Himmel" shows it at once, not only at the next ten-minute look. */
    void skyChanged() {
        if (ambient != null) ambient.refreshSky();
    }

    /** "Himmel" follows the day and the weather: looked at again every ten minutes while in front. */
    private final Runnable skyTick = new Runnable() {
        @Override
        public void run() {
            if (!inFront) return;
            ambient.refreshSky();
            getWindow().getDecorView().postDelayed(this, 10 * 60_000);
        }
    };

    /** A menu opens: the home screen recedes a little, like a window behind a dialog. */
    void recede(boolean back) {
        // Dimmed, not shrunk: shrinking would pull in the screen edge where the rows are cut off
        // and show it as a frame.
        scroll.animate().cancel();
        scroll.animate().alpha(back ? 0.55f : 1f).setDuration(back ? 380 : 260)
                .setInterpolator(new DecelerateInterpolator(2f)).start();
    }

    void chipFocused(Chip c) {
        depth(null);
        if (c == lightChip) preloadScenes(null);
        ambient.show(null, 0);       // the top bar is a calm zone: the app colour fades out
        current = null;
        String sub = c == optionsChip ? "Startseite anpassen"
                : c == castChip ? "Vom Handy auf den Fernseher"
                : c == searchChip ? "Apps nach Namen finden"
                : c == lightChip ? (Hue.paired(this) ? apps.prefs.getString("hue.roomName", Hue.ha(this) ? "Home Assistant" : "Philips Hue") : "Hue oder Home Assistant")
                : "Fire TV-Einstellungen";
        setShelf(c.name, sub);
        glide(scroll, "scrollY", 0);
    }

    /** Scrolls with a soft ease-out instead of a jump; a new target takes over mid-flight. */
    private void glide(View v, String axis, int to) {
        Object running = v.getTag();
        if (running instanceof ObjectAnimator) ((ObjectAnimator) running).cancel();
        int from = axis.equals("scrollX") ? v.getScrollX() : v.getScrollY();
        if (from == to) return;
        ObjectAnimator a = ObjectAnimator.ofInt(v, axis, from, to);
        // Between rows the page settles with a slight spring; never past the top (to 0).
        boolean spring = axis.equals("scrollY") && to > 0;
        a.setDuration(spring ? 460 : 340);
        a.setInterpolator(spring ? new android.view.animation.OvershootInterpolator(0.7f) : new DecelerateInterpolator(2.4f));
        v.setTag(a);
        a.start();
    }

    /** Coming home: the screen settles in from slightly below, like a card being put down. */
    private void enter() {
        content.animate().cancel();
        content.setScaleX(1);
        content.setScaleY(1);
        content.setAlpha(0);
        content.animate().alpha(1).setDuration(420).setInterpolator(new DecelerateInterpolator(2f)).start();
        // The rows arrive one after another, each settling in from slightly below.
        // (Own animators for the slide: the rows' fades and the title's slide keep running.)
        for (int i = 0; i < content.getChildCount(); i++) {
            ObjectAnimator slide = ObjectAnimator.ofFloat(content.getChildAt(i), View.TRANSLATION_Y, dp(22), 0);
            slide.setStartDelay(Math.min(i, 8) * 35L);
            slide.setDuration(520);
            slide.setInterpolator(new DecelerateInterpolator(2.4f));
            slide.start();
        }
        ambient.setAlpha(0);
        ambient.animate().alpha(1).setDuration(600).start();
        ambient.fx.setAlpha(0);                              // the weather comes in with its sky
        ambient.fx.animate().alpha(1).setDuration(600).start();
    }

    private String describe(App a) {
        StringBuilder s = new StringBuilder();
        if (apps.isFavorite(a)) s.append(L.s("Favorit")).append("  ·  ");
        long used = apps.lastUsed(a);
        long now = System.currentTimeMillis();
        if (used > 0 && now - used < DateUtils.MINUTE_IN_MILLIS) {
            s.append(L.s("Gerade eben geöffnet"));
        } else if (used > 0) {
            s.append(L.en ? "Opened " : "Zuletzt geöffnet ").append(L.ago(used, now));
        } else {
            s.append(L.s("Noch nicht geöffnet"));
        }
        return s.toString();
    }

    private void setShelf(String head, String sub) {
        setShelf(head, sub, 0);
    }

    /** The title slides in from the side the focus moved to (right: from the right, and so on). */
    private void setShelf(String head, String sub, int dir) {
        head = L.s(head);
        sub = L.s(sub);
        meta.setText(sub);
        if (head.contentEquals(title.getText())) return;
        title.setText(head);
        title.animate().cancel();
        title.setAlpha(0.1f);
        title.setTranslationX(dir == View.FOCUS_RIGHT ? dp(30) : dir == View.FOCUS_LEFT ? -dp(30) : dp(8));
        title.setTranslationY(dir == View.FOCUS_DOWN ? dp(14) : dir == View.FOCUS_UP ? -dp(14) : 0);
        title.animate().alpha(1).translationX(0).translationY(0).setDuration(340)
                .setInterpolator(new DecelerateInterpolator(2.2f)).start();
        meta.setAlpha(0);
        meta.animate().alpha(1).setStartDelay(80).setDuration(260).start();
    }

    private void showAmbient(App a) {
        // Grey artwork (a white banner) would only leave a grey haze: then the screen stays black.
        ambient.show(a.color != 0 ? a.blur : null, a.color != 0 ? a.color : (a.banner ? 0 : accent()));
    }

    // ---------------------------------------------------------------- keys

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        return keys(e);
    }

    private boolean keys(KeyEvent e) {
        int code = e.getKeyCode();
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;

        if (moving != null) {
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (down) moveBy(code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            if (down && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER
                    || code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_MENU)) {
                endMove();
                return true;
            }
        }

        if (code == KeyEvent.KEYCODE_MENU && !sheet.isOpen()) {
            if (down && e.getRepeatCount() == 0) {
                View f = getCurrentFocus();
                if (f instanceof Tile) menu((Tile) f);
                else options();
            }
            return true;
        }

        // ◀ ▶ stay in their row (Android would jump diagonally into another one at the end).
        // Nowhere to go: bump the card instead of doing nothing.
        if (down && !sheet.isOpen()) {
            int dir = direction(code);
            View f = getCurrentFocus();
            if (dir != 0 && (f instanceof Tile || f instanceof Chip)) {
                View next = FocusFinder.getInstance().findNextFocus((ViewGroup) scroll, f, dir);
                boolean horizontal = dir == View.FOCUS_LEFT || dir == View.FOCUS_RIGHT;
                if (next == null || (horizontal && !sameRow(f, next))) {
                    if (f instanceof Tile) {
                        ((Tile) f).nudge(dir == View.FOCUS_LEFT ? -1 : dir == View.FOCUS_RIGHT ? 1 : 0,
                                dir == View.FOCUS_UP ? -1 : dir == View.FOCUS_DOWN ? 1 : 0);
                    }
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private final int[] locA = new int[2], locB = new int[2];

    private boolean sameRow(View a, View b) {
        a.getLocationOnScreen(locA);
        b.getLocationOnScreen(locB);
        float centerB = locB[1] + b.getHeight() * b.getScaleY() / 2f;
        return centerB >= locA[1] && centerB <= locA[1] + a.getHeight() * a.getScaleY();
    }

    private static int direction(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return View.FOCUS_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return View.FOCUS_RIGHT;
            case KeyEvent.KEYCODE_DPAD_UP: return View.FOCUS_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return View.FOCUS_DOWN;
            default: return 0;
        }
    }

    // ---------------------------------------------------------------- actions

    void launch(Tile t) {
        if (t.folder != null) {
            openFolder(t);
            return;
        }
        launch(t, t.app);
    }

    /** Opens an app, growing out of the card 'from'. */
    private void launch(View from, App a) {
        try {
            Bundle zoom = ActivityOptions.makeScaleUpAnimation(from, 0, 0, from.getWidth(), from.getHeight()).toBundle();
            startActivity(a.launchIntent(), zoom);
            // The app grows out of its card while the home screen steps back behind it.
            content.setPivotX(scroll.getWidth() / 2f);
            content.setPivotY(scroll.getScrollY() + scroll.getHeight() / 2f);
            content.animate().scaleX(0.93f).scaleY(0.93f).alpha(0.35f).setDuration(320)
                    .setInterpolator(new DecelerateInterpolator(2f)).start();
            apps.used(a);
            stale = true;
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, a.label + (L.en ? " can't be opened" : " lässt sich nicht öffnen"), Toast.LENGTH_SHORT).show();
        }
    }

    /** "3 Apps", the line under a folder's name. */
    private static String folderInfo(List<App> in) {
        return L.en ? (in.size() == 1 ? "1 app" : in.size() + " apps") : (in.size() == 1 ? "1 App" : in.size() + " Apps");
    }

    /** A folder card opens as a menu of its apps; ☰ there edits the folder. */
    private void openFolder(final Tile t) {
        List<Sheet.Row> rows = new ArrayList<>();
        for (final App a : t.folder) rows.add(new Sheet.Row(a.label, () -> launch(t, a)));
        sheet.open(t.app.label, folderInfo(t.folder), rows);
    }

    void menu(final Tile t) {
        if (t.folder != null) {
            folderEdit(t.app.label);
            return;
        }
        final App a = t.app;
        final boolean fav = apps.isFavorite(a);
        List<Sheet.Row> rows = new ArrayList<>();
        rows.add(new Sheet.Row("Öffnen", () -> launch(t)));
        rows.add(new Sheet.Row(fav ? "Aus Favoriten" : "Zu Favoriten", () -> {
            apps.toggleFavorite(a);
            refresh();
            Tile n = find(a.pkg, fav ? ALL : FAVORITES);
            if (n != null) n.requestFocus();
        }));
        if (fav && apps.favorites.size() > 1) rows.add(new Sheet.Row("Verschieben", () -> startMove(a)));
        final String folder = apps.folderOf(a);
        rows.add(Sheet.Row.link("Ordner", folder == null ? "" : folder, () -> folderMenu(a)));
        rows.add(new Sheet.Row("Ausblenden", () -> {
            int section = t.section, index = indexIn(t);
            apps.hide(a, true);
            refresh();
            focusAt(section, index);
        }));
        rows.add(new Sheet.Row("App-Info", () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", a.pkg, null)))));
        String size = appSize(a.pkg);
        sheet.open(a.label, describe(a) + (size != null ? "  ·  " + size : ""), rows);
    }

    private void startMove(App a) {
        Tile t = find(a.pkg, FAVORITES);
        if (t == null) return;
        moving = a;
        t.requestFocus();
        t.setMoving(true);
        setShelf(a.label, "Verschieben mit ◀ ▶, ablegen mit OK");
    }

    private void moveBy(int d) {
        if (!apps.move(moving, d)) {
            Tile t = find(moving.pkg, FAVORITES);
            if (t != null) t.nudge(d, 0);
            return;
        }
        App a = moving;
        refresh();
        Tile t = find(a.pkg, FAVORITES);
        if (t != null) {
            t.requestFocus();
            t.setMoving(true);
            setShelf(a.label, "Verschieben mit ◀ ▶, ablegen mit OK");
        }
    }

    private void endMove() {
        if (moving == null) return;
        Tile t = find(moving.pkg, FAVORITES);
        moving = null;
        if (t != null) {
            t.setMoving(false);
            setShelf(t.app.label, describe(t.app));
        }
    }

    void options() {
        List<Sheet.Row> rows = new ArrayList<>();
        rows.add(new Sheet.Row("Sprache", () -> L.NAMES[clamp(apps.prefs.getInt("lang", 0), 3)], d -> {
            apps.prefs.edit().putInt("lang", clamp(apps.prefs.getInt("lang", 0) + d, 3)).apply();
            // Rebuild everything in the new language, with the options open again.
            getWindow().getDecorView().removeCallbacks(relaunch);
            getWindow().getDecorView().postDelayed(relaunch, 700);
        }));
        rows.add(new Sheet.Row("Hintergrund", () -> BG_NAMES[clamp(apps.prefs.getInt("bg4", 0), BG_NAMES.length)],
                d -> step("bg4", d, BG_NAMES.length)));
        rows.add(new Sheet.Row("Bewegter Hintergrund", () -> apps.prefs.getBoolean("motion", true) ? "An" : "Aus", d -> {
            apps.prefs.edit().putBoolean("motion", !apps.prefs.getBoolean("motion", true)).apply();
            applyPrefs();
        }));
        rows.add(new Sheet.Row("Uhr", () -> CLOCK_NAMES[clamp(apps.prefs.getInt("clock", 0), 3)],
                d -> step("clock", d, 3)));
        rows.add(Sheet.Row.link("Wetter", apps.prefs.getString("w.name", "Aus"), this::weatherMenu));
        rows.add(Sheet.Row.link(L.en ? "Folders" : "Ordner", String.valueOf(apps.folderNames().size()), this::foldersMenu));
        rows.add(Sheet.Row.link("Ausgeblendet", String.valueOf(apps.hidden.size()), this::hiddenApps));
        rows.add(Sheet.Row.link("Speicher", freeSpace(), this::fireSettings));
        rows.add(new Sheet.Row("Verlauf löschen", () -> {
            apps.prefs.edit().remove("recent").apply();
            refresh();
            focusFirst();
        }));
        rows.add(new Sheet.Row("Pro-Tasten 1 & 2", this::remoteHelp));
        rows.add(new Sheet.Row("Fire TV-Einstellungen", this::fireSettings));
        rows.add(new Sheet.Row("Amazon-Startseite", () -> Guard.amazon(this)));
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        sheet.open("FoxTV", "Version " + version, rows);
    }

    /** After a language change: build the screen anew and reopen the options. */
    private final Runnable relaunch = () -> {
        reopenOptions = true;
        recreate();
    };
    private static boolean reopenOptions;

    private void step(String key, int d, int n) {
        apps.prefs.edit().putInt(key, clamp(apps.prefs.getInt(key, 0) + d, n)).apply();
        applyPrefs();
    }

    private void applyPrefs() {
        if (!apps.prefs.contains("bg4")) {
            // Earlier looks carry over: gradients become Glow, grey ones Graphit, Ambient, Himmel and
            // Schwarz stay ("Fast schwarz" becomes Schwarz).
            int to;
            if (apps.prefs.contains("bg3")) {
                int[] v3 = {Ambient.AMBIENT, Ambient.GLOW, Ambient.SKY, Ambient.BLACK, Ambient.BLACK};
                to = v3[clamp(apps.prefs.getInt("bg3", 0), v3.length)];
            } else if (apps.prefs.contains("bg2")) {
                int[] v2 = {Ambient.AMBIENT, Ambient.GLOW, Ambient.GLOW, Ambient.GLOW, Ambient.GRAPHITE, Ambient.BLACK};
                to = v2[clamp(apps.prefs.getInt("bg2", 0), v2.length)];
            } else {
                int[] v1 = {Ambient.AMBIENT, Ambient.GLOW, Ambient.BLACK, Ambient.GRAPHITE, Ambient.GRAPHITE, Ambient.GRAPHITE};
                to = v1[clamp(apps.prefs.getInt("bg", 0), v1.length)];
            }
            apps.prefs.edit().putInt("bg4", to).remove("bg3").remove("bg2").remove("bg").apply();
        }
        ambient.setMode(clamp(apps.prefs.getInt("bg4", 0), BG_NAMES.length));
        ambient.setMotion(apps.prefs.getBoolean("motion", true));
        int c = clamp(apps.prefs.getInt("clock", 0), 3);
        String h24 = "HH:mm", h12 = "h:mm";
        clock.setFormat24Hour(c == 2 ? h12 : h24);
        clock.setFormat12Hour(c == 1 ? h24 : h12);
        for (Tile t : tiles) t.invalidate();
        if (current != null) showAmbient(current.app);
        // The frosted menu shows the screen behind it: capture it again once the new look is in.
        if (sheet != null && sheet.isOpen()) getWindow().getDecorView().postDelayed(sheet::frost, 900);
    }

    /** The forecast for the weather place; without a place, choosing one. */
    private void forecast() {
        if (!apps.prefs.contains("w.lat")) {
            weatherMenu();
            return;
        }
        final String place = apps.prefs.getString("w.name", "");
        // The last forecast (or blanks) at once, so the menu does not grow when the new one comes.
        sheet.open(place, L.s("Vorhersage"), Weather.cached(this));
        Weather.forecast(this, rows -> {
            if (!sheet.isOpen() || !place.equals(sheet.heading())) return;
            if (rows == null) {
                rows = Weather.cached(this);
                rows.add(Sheet.Row.info("Keine Verbindung"));
            } else {
                weather.load();                               // the pill shows the same weather
            }
            sheet.refill(rows);
        });
    }

    /** Free space on the device, e.g. "3,2 GB frei". */
    private String freeSpace() {
        android.os.StatFs fs = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
        return android.text.format.Formatter.formatShortFileSize(this, fs.getAvailableBytes()) + (L.en ? " free" : " frei");
    }

    /**
     * An app's size (program, data and cache), or null when Android does not tell: it needs the
     * usage-access permission, which foxtv.sh grants. Called by reflection, as this build targets
     * an Android version from before the storage-statistics API.
     */
    private String appSize(String pkg) {
        try {
            Object ssm = getSystemService("storagestats");
            java.util.UUID uuid = (java.util.UUID) android.os.storage.StorageManager.class.getField("UUID_DEFAULT").get(null);
            Object st = ssm.getClass().getMethod("queryStatsForPackage", java.util.UUID.class, String.class,
                    android.os.UserHandle.class).invoke(ssm, uuid, pkg, android.os.Process.myUserHandle());
            long bytes = 0;
            for (String m : new String[] {"getAppBytes", "getDataBytes", "getCacheBytes"}) {
                bytes += (Long) st.getClass().getMethod(m).invoke(st);
            }
            return android.text.format.Formatter.formatShortFileSize(this, bytes);
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    private void hiddenApps() {
        List<Sheet.Row> rows = new ArrayList<>();
        for (final App a : apps.hidden) {
            rows.add(new Sheet.Row(a.label, () -> {
                apps.hide(a, false);
                refresh();
                Tile t = find(a.pkg, ALL);
                if (t != null) t.requestFocus();
            }));
        }
        if (rows.isEmpty()) rows.add(Sheet.Row.info("Keine ausgeblendeten Apps"));
        sheet.open("Ausgeblendet", "OK zeigt sie wieder", rows);
        sheet.back(this::options);
    }

    // ---------------------------------------------------------------- search

    /** Finds apps by name while typing; films and series are left to the remote's voice search. */
    private void search() {
        sheet.keyboard("Suchen", "App-Name", "", q -> {
            List<App> hits = matches(q);
            if (!hits.isEmpty()) {
                sheet.close();
                launchApp(hits.get(0));
            }
        }, q -> {
            List<Sheet.Row> rows = new ArrayList<>();
            if (q.isEmpty()) {
                rows.add(Sheet.Row.info("Filme & Serien: Mikrofon-Taste"));
                return rows;
            }
            for (final App a : matches(q)) {
                if (rows.size() == 5) break;
                rows.add(new Sheet.Row(a.label, () -> launchApp(a)));
            }
            if (rows.isEmpty()) rows.add(Sheet.Row.info("Keine App gefunden"));
            return rows;
        });
    }

    private List<App> matches(String q) {
        String needle = fold(q);
        List<App> hits = new ArrayList<>();
        List<App> all = new ArrayList<>(apps.favorites);
        all.addAll(apps.others);
        for (List<App> f : apps.folders.values()) all.addAll(f);
        for (App a : all) {
            if (!hits.contains(a) && fold(a.label).contains(needle)) hits.add(a);
        }
        // Names that start with the query first ("Net" → Netflix before Disney+ Network).
        java.util.Collections.sort(hits, (x, y) -> Boolean.compare(!fold(x.label).startsWith(needle),
                !fold(y.label).startsWith(needle)));
        return hits;
    }

    private void launchApp(App a) {
        Tile t = find(a.pkg, FAVORITES);
        if (t == null) t = find(a.pkg, ALL);
        if (t == null) for (Tile x : tiles) if (x.folder != null && x.folder.contains(a)) t = x;
        if (t != null) launch((View) t, a);
        else open(a.launchIntent());
    }

    /** Lower case without accents, so "Arte" finds "ARTE" and "ZDF Mediathek" finds "zdf". */
    private static String fold(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).trim();
    }

    // ---------------------------------------------------------------- folders

    private void folderMenu(final App a) {
        List<Sheet.Row> rows = new ArrayList<>();
        final String current = apps.folderOf(a);
        for (final String f : apps.folderNames()) {
            if (f.equals(current)) continue;
            rows.add(new Sheet.Row(f, () -> putInFolder(a, f)));
        }
        rows.add(new Sheet.Row("Neuer Ordner …", () -> sheet.input("Neuer Ordner", "z. B. Kinder", "",
                name -> {
                    sheet.close();
                    putInFolder(a, name);
                })));
        if (current != null) rows.add(new Sheet.Row("Aus Ordner nehmen", () -> putInFolder(a, null)));
        sheet.open("Ordner", a.label, rows);
    }

    private void putInFolder(App a, String folder) {
        apps.setFolder(a, folder);
        refresh();
        int i = folder == null ? -1 : apps.folderNames().indexOf(folder.replace("|", " ").trim());
        Tile t = find(a.pkg, i < 0 ? ALL : FOLDER + i);
        if (t == null && i >= 0) t = find("folder:" + folder.replace("|", " ").trim(), FOLDER);   // shared row
        if (t != null) t.requestFocus();
    }

    private void foldersMenu() {
        List<Sheet.Row> rows = new ArrayList<>();
        for (final String f : apps.folderNames()) {
            List<App> in = apps.folders.get(f);
            rows.add(Sheet.Row.link(f, String.valueOf(in == null ? 0 : in.size()), () -> folderEdit(f)));
        }
        if (rows.isEmpty()) rows.add(Sheet.Row.info("Noch keine Ordner. ☰ auf einer App › Ordner"));
        sheet.open("Ordner", null, rows);
        sheet.back(this::options);
    }

    private void folderEdit(final String f) {
        List<Sheet.Row> rows = new ArrayList<>();
        rows.add(new Sheet.Row("Umbenennen", () -> sheet.input("Umbenennen", f, f, name -> {
            apps.renameFolder(f, name);
            sheet.close();
            refresh();
        })));
        rows.add(new Sheet.Row("Nach oben", () -> {
            apps.moveFolder(f, -1);
            refresh();
        }));
        rows.add(new Sheet.Row("Nach unten", () -> {
            apps.moveFolder(f, 1);
            refresh();
        }));
        rows.add(new Sheet.Row("Löschen", () -> {
            apps.deleteFolder(f);
            refresh();
        }));
        sheet.open(f, null, rows);
        sheet.back(this::foldersMenu);
    }

    // ---------------------------------------------------------------- streaming to the TV

    static final String AIRPLAY = "io.github.jqssun.airplay";
    private static final String MIRROR = "com.amazon.cast.sink";

    private void cast() {
        List<Sheet.Row> rows = new ArrayList<>();
        final PackageManager pm = getPackageManager();
        final Intent airplay = pm.getLeanbackLaunchIntentForPackage(AIRPLAY) != null
                ? pm.getLeanbackLaunchIntentForPackage(AIRPLAY) : pm.getLaunchIntentForPackage(AIRPLAY);
        if (airplay != null) {
            // Opened on demand, like Android's mirroring: the receiver starts its server when it
            // opens, and switches to full screen by itself when an iPhone connects.
            if (airplayLive) rows.add(Sheet.Row.link("iPhone & iPad", "Läuft", () -> open(airplay)));
            else rows.add(new Sheet.Row("iPhone & iPad", () -> open(airplay)));
        } else {
            rows.add(Sheet.Row.link("iPhone & iPad", "Einrichten", () -> {
                List<Sheet.Row> r = new ArrayList<>();
                r.add(Sheet.Row.info("Am PC einmal ausführen:"));
                r.add(Sheet.Row.info("./foxtv.sh airplay"));
                sheet.open("AirPlay", "Empfänger für iPhone & iPad", r);
                sheet.back(this::cast);
            }));
        }
        final Intent mirror = mirrorIntent(pm);
        rows.add(new Sheet.Row("Android", () -> {
            if (mirror != null) open(mirror);
            else Toast.makeText(this, L.s("HOME gedrückt halten › Spiegeln"), Toast.LENGTH_LONG).show();
        }));
        if (airplay != null) rows.add(Sheet.Row.info("iPhone: Bildschirmsynchronisierung › FoxTV"));
        rows.add(Sheet.Row.info("Streaming-Apps: Cast-Symbol in der App"));
        sheet.open("Streamen", "Im selben WLAN", rows);
    }

    // ---------------------------------------------------------------- AirPlay "now playing"

    /**
     * The receiver shrinks to picture-in-picture while an iPhone streams and the user leaves it.
     * Guard checks every few seconds, while the home screen shows, whether such a window of the
     * receiver is on screen; the pill appears and goes with it.
     */
    private final Runnable watchAirPlay = new Runnable() {
        @Override
        public void run() {
            View decor = getWindow().getDecorView();
            decor.removeCallbacks(this);
            if (!inFront) return;
            setAirPlayLive(Guard.pipOf(AIRPLAY));
            decor.postDelayed(this, 3000);
        }
    };

    private void setAirPlayLive(boolean live) {
        if (live == airplayLive) return;
        airplayLive = live;
        if (live) {
            nowPlaying.setVisibility(View.VISIBLE);
            nowPlaying.setAlpha(0);
            nowPlaying.animate().alpha(1).setDuration(300).start();
            if (!sheet.isOpen()) {
                nowPlaying.requestFocus();      // one OK and the picture is big again
                glide(scroll, "scrollY", 0);
            }
        } else {
            boolean had = nowPlaying.isFocused();
            nowPlaying.setVisibility(View.GONE);
            if (had) focusFirst();
        }
    }

    private TextView buildNowPlaying() {
        final TextView v = Ui.style(new TextView(this), Ui.medium, 15, Color.WHITE);
        v.setText(L.s("AirPlay läuft  ·  Vollbild"));
        v.setGravity(Gravity.CENTER_VERTICAL);
        v.setPadding(px(16), 0, px(18), 0);
        v.setFocusable(true);
        v.setClickable(true);
        v.setVisibility(View.GONE);
        final android.graphics.drawable.Drawable icon = getDrawable(R.drawable.ic_cast).mutate();
        icon.setBounds(0, 0, px(20), px(20));
        v.setCompoundDrawables(icon, null, null, null);
        v.setCompoundDrawablePadding(px(10));
        final android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(dp(20));
        v.setBackground(bg);
        final Runnable paint = () -> {
            boolean f = v.isFocused();
            bg.setColor(f ? 0xFFF5F5F7 : 0x29FFFFFF);
            v.setTextColor(f ? 0xFF0A0A0C : Color.WHITE);
            icon.setTint(f ? 0xFF0A0A0C : Color.WHITE);
            v.animate().scaleX(f ? 1.05f : 1f).scaleY(f ? 1.05f : 1f).setDuration(200).start();
        };
        paint.run();
        v.setOnFocusChangeListener((x, f) -> {
            paint.run();
            if (f) {
                current = null;
                ambient.show(null, 0);
                depth(null);
                setShelf("AirPlay", "Übertragung vom iPhone");
            }
        });
        v.setOnClickListener(x -> {
            Intent ap = getPackageManager().getLaunchIntentForPackage(AIRPLAY);
            if (ap != null) open(ap.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        });
        return v;
    }

    /** Fire TV's own Miracast receiver ("Display Mirroring"), if this build lets apps open it. */
    private Intent mirrorIntent(PackageManager pm) {
        Intent i = pm.getLaunchIntentForPackage(MIRROR);
        if (i == null) i = pm.getLeanbackLaunchIntentForPackage(MIRROR);
        if (i != null) return i;
        try {
            android.content.pm.PackageInfo info = pm.getPackageInfo(MIRROR, PackageManager.GET_ACTIVITIES);
            if (info.activities == null) return null;
            for (android.content.pm.ActivityInfo ai : info.activities) {
                if (ai.exported && ai.enabled && ai.permission == null) {
                    return new Intent().setClassName(MIRROR, ai.name);
                }
            }
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        return null;
    }

    // ---------------------------------------------------------------- Philips Hue

    /** Scenes of the chosen room, loaded ahead (when the light button gets focus), so the menu opens complete. */
    private List<Hue.Item> sceneCache;
    private String sceneCacheRoom;

    private void preloadScenes(final Runnable then) {
        final String room = apps.prefs.getString("hue.room", "");
        if (!Hue.paired(this) || room.isEmpty()) return;
        Hue.scenes(this, room, scenes -> {
            if (scenes != null) {
                sceneCache = scenes;
                sceneCacheRoom = room;
            }
            if (then != null) then.run();
        });
    }

    private void light() {
        if (!Hue.paired(this)) {
            hueSetup();
            return;
        }
        final String room = apps.prefs.getString("hue.room", "");
        if (room.isEmpty()) {
            hueRooms();
            return;
        }
        boolean cached = sceneCache != null && room.equals(sceneCacheRoom);
        sheet.open("Licht", apps.prefs.getString("hue.roomName", ""), lightRows(cached ? sceneCache : null, false));
        if (!cached) {
            // Not loaded yet: the menu is already complete, only "Szenen" fills in (or says why not).
            Hue.scenes(this, room, scenes -> {
                if (!sheet.isOpen() || !L.s("Licht").equals(sheet.heading())) return;
                if (scenes != null) {
                    sceneCache = scenes;
                    sceneCacheRoom = room;
                }
                // Same rows, same place: the focus stays where the user is.
                sheet.refill(lightRows(scenes, scenes == null));
            });
        } else {
            preloadScenes(null);                             // keep it fresh for next time
        }
    }

    private int offIndex() {
        return Math.max(0, java.util.Arrays.asList(Hue.OFF_VALUES).indexOf(apps.prefs.getString("hue.off", Hue.RESTORE)));
    }

    /** The scenes as loaded so far (the menu may have opened before they arrived). */
    private List<Hue.Item> knownScenes(List<Hue.Item> shown) {
        if (shown != null) return shown;
        return sceneCache != null && apps.prefs.getString("hue.room", "").equals(sceneCacheRoom) ? sceneCache : null;
    }

    private List<Sheet.Row> lightRows(final List<Hue.Item> scenes, boolean failed) {
        final String roomName = apps.prefs.getString("hue.roomName", "");
        List<Sheet.Row> rows = new ArrayList<>();
        if (failed) {
            rows.add(Sheet.Row.info("Bridge antwortet nicht"));
            rows.add(new Sheet.Row("Erneut versuchen", this::light));
        } else {
            rows.add(Sheet.Row.link("Szenen", scenes == null ? "…" : String.valueOf(scenes.size()), () -> {
                List<Hue.Item> now = knownScenes(scenes);
                if (now != null) hueScenes(roomName, now);
            }));
        }
        rows.add(new Sheet.Row("Licht an", () -> Hue.lights(this, true)));
        rows.add(new Sheet.Row("Licht aus", () -> Hue.lights(this, false)));
        rows.add(new Sheet.Row("Automatik", () -> Hue.AUTO_NAMES[clamp(apps.prefs.getInt("hue.auto", 0), 3)],
                d -> apps.prefs.edit().putInt("hue.auto", clamp(apps.prefs.getInt("hue.auto", 0) + d, 3)).apply()));
        rows.add(new Sheet.Row("Zeitraum", () -> Hue.whenName(apps.prefs),
                d -> apps.prefs.edit().putInt("hue.when", clamp(apps.prefs.getInt("hue.when", 0) + d, 2)).apply()));
        rows.add(Sheet.Row.link("Beim Schauen", sceneName("hue.watch", "Aus"), () -> hueChoose("hue.watch", knownScenes(scenes), true)));
        rows.add(Sheet.Row.link("Startseite", sceneName("hue.home", "Wie vorher"), () -> hueChoose("hue.home", knownScenes(scenes), false)));
        rows.add(new Sheet.Row("Fernseher aus", () -> Hue.OFF_NAMES[offIndex()], d -> apps.prefs.edit()
                .putString("hue.off", Hue.OFF_VALUES[clamp(offIndex() + d, Hue.OFF_VALUES.length)]).apply()));
        rows.add(Sheet.Row.link(Hue.ha(this) ? "Bereich" : "Raum", roomName, this::hueRooms));
        rows.add(new Sheet.Row("Trennen", () -> {
            Hue.unpair(this);
            sceneCache = null;
            Toast.makeText(this, L.s("Hue getrennt"), Toast.LENGTH_SHORT).show();
        }));
        return rows;
    }

    private void hueScenes(String roomName, List<Hue.Item> scenes) {
        List<Sheet.Row> rows = new ArrayList<>();
        for (final Hue.Item sc : scenes) rows.add(new Sheet.Row(sc.name, () -> Hue.recall(this, sc.id)));
        if (scenes.isEmpty()) rows.add(Sheet.Row.info("Keine Szenen in diesem Raum"));
        sheet.open("Szenen", roomName, rows);
        sheet.back(this::light);
    }

    private String sceneName(String key, String fallback) {
        String id = apps.prefs.getString(key, key.equals("hue.home") ? Hue.RESTORE : "off");
        if (key.equals("hue.home") && (id.isEmpty() || id.equals(Hue.RESTORE))) return "Wie vorher";
        if (id.equals(Hue.KEEP)) return "Unverändert";
        if (id.equals(Hue.SYNC)) return "Kachelfarbe";
        if (id.equals(Hue.SCREEN)) return "Licht folgt Bild";
        if (id.equals("off")) return "Aus";
        if (id.equals("on")) return "An";
        return apps.prefs.getString(key + "Name", "Szene");
    }

    private void hueChoose(final String key, List<Hue.Item> scenes, boolean watch) {
        List<Sheet.Row> rows = new ArrayList<>();
        if (watch) {
            rows.add(Sheet.Row.link("Licht folgt Bild", apps.prefs.getString("hue.entName", ""), this::hueSyncSetup));
            rows.add(new Sheet.Row("Licht aus", () -> {
                apps.prefs.edit().putString(key, "off").apply();
                light();
            }));
        } else {
            rows.add(new Sheet.Row("Wie vorher", () -> {
                apps.prefs.edit().putString(key, Hue.RESTORE).apply();
                light();
            }));
            rows.add(new Sheet.Row("Kachelfarbe", () -> {
                apps.prefs.edit().putString(key, Hue.SYNC).apply();
                light();
                if (current != null) Hue.follow(this, current.app.color);
            }));
            rows.add(new Sheet.Row("Unverändert", () -> {
                apps.prefs.edit().putString(key, Hue.KEEP).apply();
                light();
            }));
        }
        rows.add(new Sheet.Row("Licht an", () -> {
            apps.prefs.edit().putString(key, "on").apply();
            light();
        }));
        if (scenes != null) {
            for (final Hue.Item sc : scenes) {
                rows.add(new Sheet.Row(sc.name, () -> {
                    apps.prefs.edit().putString(key, sc.id).putString(key + "Name", sc.name).apply();
                    light();
                }));
            }
        }
        sheet.open(watch ? "Beim Schauen" : "Startseite", watch ? "Wenn eine App startet" : "Zurück auf der Startseite", rows);
        sheet.back(this::light);
    }

    /**
     * "Licht folgt Bild": needs the entertainment key (pairings before this version lack it), an
     * entertainment area from the Hue app, and the permission to read the screen.
     */
    private void hueSyncSetup() {
        if (Hue.ha(this)) {
            // Home Assistant: the room's lamps take one colour; no entertainment area needed.
            apps.prefs.edit().putString("hue.watch", Hue.SCREEN).remove("hue.entName").apply();
            askCapture(true);
            light();
            return;
        }
        if (!Hue.canStream(this)) {
            List<Sheet.Row> rows = new ArrayList<>();
            rows.add(Sheet.Row.info("Einmal neu koppeln, dann geht es"));
            rows.add(new Sheet.Row("Neu koppeln", this::hueSetup));
            sheet.open("Licht folgt Bild", null, rows);
            sheet.back(this::light);
            return;
        }
        sheet.open("Licht folgt Bild", "Entertainment-Bereich", new ArrayList<Sheet.Row>());
        Hue.entertainment(this, areas -> {
            if (!sheet.isOpen()) return;
            List<Sheet.Row> rows = new ArrayList<>();
            if (areas == null) {
                rows.add(Sheet.Row.info("Bridge antwortet nicht"));
            } else if (areas.isEmpty()) {
                rows.add(Sheet.Row.info("In der Hue-App anlegen:"));
                rows.add(Sheet.Row.info("Einstellungen › Entertainment-Bereiche"));
            } else {
                for (final Hue.Item a : areas) {
                    rows.add(Sheet.Row.link(a.name, a.extra + (L.en ? " lights" : " Lampen"), () -> {
                        apps.prefs.edit().putString("hue.watch", Hue.SCREEN).putString("hue.ent", a.id)
                                .putString("hue.entName", a.name).apply();
                        askCapture(true);
                        light();
                    }));
                }
            }
            rows.add(Sheet.Row.info("Nicht bei Netflix, Prime & Co. (Kopierschutz)"));
            sheet.open("Licht folgt Bild", "Entertainment-Bereich", rows);
            sheet.back(this::light);
        });
    }

    private static final int CAPTURE = 7;
    private static boolean captureTried;

    /**
     * Gets the permission to read the screen for "Licht folgt Bild". foxtv.sh allows it once, so
     * the request then returns at once without a dialog; without that, Fire OS asks, and FoxTV
     * only asks when the user just chose the feature (asked), never by itself on every start.
     */
    private void askCapture(boolean asked) {
        if (!Hue.SCREEN.equals(apps.prefs.getString("hue.watch", "")) || HueSync.hasGrant()) return;
        if (!asked && (captureTried || !captureAllowed())) return;
        captureTried = true;                                  // automatically only once, never in a loop
        try {
            android.media.projection.MediaProjectionManager m = (android.media.projection.MediaProjectionManager)
                    getSystemService(MEDIA_PROJECTION_SERVICE);
            startActivityForResult(m.createScreenCaptureIntent(), CAPTURE);
        } catch (RuntimeException ignored) {
        }
    }

    private boolean captureAllowed() {
        try {
            android.app.AppOpsManager ops = (android.app.AppOpsManager) getSystemService(APP_OPS_SERVICE);
            return ops.checkOpNoThrow("android:project_media", android.os.Process.myUid(), getPackageName())
                    == android.app.AppOpsManager.MODE_ALLOWED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CAPTURE && result == RESULT_OK && data != null) HueSync.granted(result, data);
    }

    private void hueRooms() {
        final boolean ha = Hue.ha(this);
        sheet.open(ha ? "Bereich" : "Raum", null, new ArrayList<Sheet.Row>());
        Hue.rooms(this, rooms -> {
            if (!sheet.isOpen()) return;
            List<Sheet.Row> rows = new ArrayList<>();
            if (rooms == null || rooms.isEmpty()) {
                rows.add(Sheet.Row.info("Keine Räume gefunden"));
            } else {
                for (final Hue.Item r : rooms) {
                    rows.add(new Sheet.Row(r.name, () -> {
                        apps.prefs.edit().putString("hue.room", r.id).putString("hue.roomName", r.name)
                                .putString("hue.light", r.extra).apply();
                        light();
                    }));
                }
            }
            sheet.open(ha ? "Bereich" : "Raum", ha ? "Bereich mit Lampen" : "Raum oder Zone", rows);
        sheet.back(this::light);
        });
    }

    private void hueSetup() {
        sheet.open("Philips Hue", "Suche Bridge …", new ArrayList<Sheet.Row>());
        Hue.discover(this, ips -> {
            if (!sheet.isOpen()) return;
            List<Sheet.Row> rows = new ArrayList<>();
            for (final String ip : ips) rows.add(Sheet.Row.link("Hue Bridge", ip, () -> huePair(ip)));
                        rows.add(new Sheet.Row("IP-Adresse eingeben …", () -> sheet.input("Hue Bridge", "IP-Adresse", "", ip -> huePair(ip))));
            rows.add(Sheet.Row.info("Home Assistant: am PC ./foxtv.sh homeassistant"));
            sheet.open("Philips Hue", ips.isEmpty() ? "Keine Bridge gefunden" : null, rows);
        });
    }

    private void huePair(final String ip) {
        List<Sheet.Row> rows = new ArrayList<>();
        rows.add(Sheet.Row.info("Knopf auf der Bridge drücken, dann:"));
        rows.add(new Sheet.Row("Verbinden", () -> Hue.pair(this, ip, err -> {
            if (err == null) {
                Toast.makeText(this, L.s("Mit Hue verbunden"), Toast.LENGTH_SHORT).show();
                hueRooms();
            } else if (err.equals("link")) {
                Toast.makeText(this, L.s("Knopf noch nicht gedrückt"), Toast.LENGTH_SHORT).show();
                huePair(ip);
            } else {
                Toast.makeText(this, L.s(err), Toast.LENGTH_LONG).show();
                huePair(ip);
            }
        })));
        sheet.open("Koppeln", ip, rows);
    }

    // ---------------------------------------------------------------- weather, remote help

    private void weatherMenu() {
        List<Sheet.Row> rows = new ArrayList<>();
        rows.add(new Sheet.Row("Ort suchen …", () -> sheet.input("Wetter", "Stadt", "", name -> {
            sheet.open("Wetter", "Suche …", new ArrayList<Sheet.Row>());
            Weather.search(name, places -> {
                List<Sheet.Row> r = new ArrayList<>();
                if (places == null || places.isEmpty()) r.add(Sheet.Row.info("Nichts gefunden"));
                else for (final Hue.Item pl : places) r.add(new Sheet.Row(pl.name, () -> {
                    Weather.setPlace(this, pl);
                    weather.refresh(true);
                }));
                sheet.open("Wetter", "Ort wählen", r);
        sheet.back(this::weatherMenu);
            });
        })));
        if (apps.prefs.contains("w.lat")) rows.add(new Sheet.Row("Ausblenden", () -> {
            Weather.clear(this);
            weather.refresh(true);
        }));
        sheet.open("Wetter", apps.prefs.getString("w.name", "Kein Ort") + "  ·  Open-Meteo", rows);
        sheet.back(this::options);
    }

    private void remoteHelp() {
        List<Sheet.Row> rows = new ArrayList<>();
        rows.add(Sheet.Row.info("1.  App öffnen"));
        rows.add(Sheet.Row.info("2.  Taste 1 oder 2 gedrückt halten"));
        rows.add(Sheet.Row.info("Nur Apps aus dem Amazon Appstore"));
        rows.add(Sheet.Row.info("Verlegt? „Alexa, finde meine Fernbedienung“"));
        rows.add(new Sheet.Row("Fire TV-Einstellungen", this::fireSettings));
        sheet.open("Pro-Tasten", "Apps auf 1 & 2 legen", rows);
        sheet.back(this::options);
    }

    /**
     * Fire OS answers the generic settings action with a stub that reopens Amazon's home, which
     * Guard then replaces with FoxTV (found by dumbtv). The TV settings entry point opens the
     * real settings screen.
     */
    private void fireSettings() {
        Intent tv = new Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.LEANBACK_SETTINGS");
        open(tv.resolveActivity(getPackageManager()) != null ? tv : new Intent(Settings.ACTION_SETTINGS));
    }

    private void open(Intent i) {
        String target = i.getComponent() != null ? i.getComponent().getPackageName() : i.getPackage();
        if (AIRPLAY.equals(target)) Guard.openedByUser();   // stays open, even without a stream
        try {
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, L.s("Nicht verfügbar"), Toast.LENGTH_SHORT).show();
        }
    }
}

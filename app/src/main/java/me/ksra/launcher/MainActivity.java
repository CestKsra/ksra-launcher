package me.ksra.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Ksra Launcher, Niagara-shaped: the wallpaper is the page, the clock sits top-left,
 * favourites are an icon column down the left, the app list is a narrow column on the
 * right with the focused row in the middle and the alphabet rail hugging the edge.
 *
 * Framework APIs only. Nothing here can take the home screen down: every entry point
 * is guarded, the app never makes itself default and nothing runs at boot.
 */
public class MainActivity extends Activity implements LauncherList.Callback {

    private static final String PREFS = "launcher";
    private static final String K_FAVS = "favorites";
    private static final String K_THEME = "theme"; // 0 system, 1 light, 2 dark
    private static final String K_CLOCK = "clock";

    private static final int DARK_TEXT = 0xFFF4F4F7;
    private static final int DARK_DIM = 0xFF9C9CA8;
    private static final int LIGHT_TEXT = 0xFF14141A;
    private static final int LIGHT_DIM = 0xFF5F5F6B;
    private static final int ACCENT = 0xFF6C7CFF;

    private SharedPreferences prefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<String, Drawable> iconCache = new HashMap<>();

    /** Counters the off-device perf test reads. Never touched by the UI. */
    static int QUERY_COUNT = 0;
    static int REBUILD_COUNT = 0;
    static int BROADCAST_COUNT = 0;

    private static final long REFRESH_DEBOUNCE_MS = 1500L;

    private boolean dark;
    private boolean loading = true;
    private boolean searching;
    private volatile Index index = Index.EMPTY;

    private LauncherList list;
    private EditText search;
    private View clockBox;
    private View searchBox;
    private TextView clockView;
    private TextView dateView;
    private LinearLayout favColumn;
    private boolean receiverOn = false;

    /** Test-only seams, null in the shipped app. */
    static List<App> TEST_APPS = null;
    static Map<String, Drawable> TEST_ICONS = null;

    // ---------------------------------------------------------------- lifecycle

    @Override
    protected void onCreate(Bundle state) {
        try {
            prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
            dark = resolveDark();
            setTheme(dark ? R.style.Theme_Ksra : R.style.Theme_Ksra_Light);
        } catch (Throwable ignored) {
            prefs = null;
            dark = true;
        }
        super.onCreate(state);
        if (prefs == null) {
            prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        }
        try {
            buildUi();
        } catch (Throwable t) {
            showFallback();
            return;
        }
        loadApps();
    }

    @Override
    protected void onStart() {
        super.onStart();
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_PACKAGE_ADDED);
            f.addAction(Intent.ACTION_PACKAGE_REMOVED);
            f.addAction(Intent.ACTION_PACKAGE_REPLACED);
            f.addAction(Intent.ACTION_PACKAGE_CHANGED);
            f.addDataScheme("package");
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(pkgReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(pkgReceiver, f);
            }
            IntentFilter clock = new IntentFilter(Intent.ACTION_TIME_TICK);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(timeReceiver, clock, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(timeReceiver, clock);
            }
            receiverOn = true;
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (receiverOn) {
            try {
                unregisterReceiver(pkgReceiver);
            } catch (Throwable ignored) {
            }
            try {
                unregisterReceiver(timeReceiver);
            } catch (Throwable ignored) {
            }
            receiverOn = false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (searching) {
            closeSearch();
        }
        updateClock();
        rebuild();
    }

    @Override
    protected void onPause() {
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(refreshRunnable);
        try {
            io.shutdownNow();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onBackPressed() {
        if (searching) {
            closeSearch();
            return;
        }
        // Home screen: nothing to go back to.
    }

    // --------------------------------------------------------------------- ui

    private void buildUi() {
        int text = dark ? DARK_TEXT : LIGHT_TEXT;
        int dim = dark ? DARK_DIM : LIGHT_DIM;

        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setBackgroundDrawable(new ColorDrawable(0));
        w.setStatusBarColor(0);
        w.setNavigationBarColor(0);
        setBarIconsLight(!dark);

        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int listLeft = Math.round(screenWidth * 0.44f);

        FrameLayout root = new FrameLayout(this);

        View scrim = new View(this);
        scrim.setBackground(scrimDrawable());
        root.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        list = new LauncherList(this);
        list.setCallback(this);
        list.applyColors(text, dim, ACCENT);
        list.setEmptyText(getString(R.string.loading));
        FrameLayout.LayoutParams listParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        listParams.leftMargin = listLeft;
        root.addView(list, listParams);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setPadding(dp(32), dp(46), dp(8), dp(16));

        LinearLayout clockLayout = new LinearLayout(this);
        clockLayout.setOrientation(LinearLayout.VERTICAL);
        clockView = new TextView(this);
        clockView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        clockView.setTextColor(text);
        clockView.setIncludeFontPadding(false);
        clockView.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        clockView.setLetterSpacing(0.02f);
        dateView = new TextView(this);
        dateView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        dateView.setTextColor(dim);
        dateView.setLetterSpacing(0.06f);
        dateView.setPadding(0, dp(6), 0, 0);
        clockLayout.addView(clockView);
        clockLayout.addView(dateView);
        clockLayout.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openSearch();
            }
        });
        clockBox = clockLayout;
        left.addView(clockBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout searchLayout = new LinearLayout(this);
        searchLayout.setOrientation(LinearLayout.VERTICAL);
        search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        search.setHint(getString(R.string.search_hint));
        search.setTextColor(text);
        search.setHintTextColor(dim);
        search.setPadding(0, dp(6), 0, dp(8));
        search.setBackground(null);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_DONE);
        search.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                rebuild();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        search.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    hideKeyboard();
                    return true;
                }
                return false;
            }
        });
        searchLayout.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View underline = new View(this);
        underline.setBackgroundColor(dim);
        searchLayout.addView(underline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));
        searchBox = searchLayout;
        searchBox.setVisibility(View.GONE);
        left.addView(searchBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View spacer = new View(this);
        left.addView(spacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

        favColumn = new LinearLayout(this);
        favColumn.setOrientation(LinearLayout.VERTICAL);
        left.addView(favColumn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(left, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView menuBtn = new TextView(this);
        menuBtn.setText("⋮");
        menuBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        menuBtn.setTextColor(dim);
        menuBtn.setGravity(Gravity.CENTER);
        menuBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openMenu(v);
            }
        });
        FrameLayout.LayoutParams menuParams = new FrameLayout.LayoutParams(dp(40), dp(40));
        menuParams.gravity = Gravity.END | Gravity.TOP;
        menuParams.topMargin = dp(8);
        menuParams.rightMargin = dp(4);
        root.addView(menuBtn, menuParams);

        setContentView(root);
    }

    private Drawable scrimDrawable() {
        return new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                dark ? new int[]{0x99000000, 0xCC000000}
                        : new int[]{0xA6FFFFFF, 0xD9FFFFFF});
    }

    private void showFallback() {
        try {
            FrameLayout root = new FrameLayout(this);
            root.setBackgroundColor(dark ? 0xFF08080A : 0xFFFBFBFD);
            TextView tv = new TextView(this);
            tv.setText(getString(R.string.fallback));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            tv.setTextColor(dark ? DARK_TEXT : LIGHT_TEXT);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(32), dp(32), dp(32), dp(32));
            root.addView(tv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            root.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    recreate();
                }
            });
            setContentView(root);
        } catch (Throwable ignored) {
        }
    }

    private void setBarIconsLight(boolean lightIcons) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = getWindow().getInsetsController();
                if (c != null) {
                    int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(lightIcons ? mask : 0, mask);
                }
            } else {
                View dv = getWindow().getDecorView();
                int flags = dv.getSystemUiVisibility();
                if (lightIcons) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                } else {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                }
                dv.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ search

    private void openSearch() {
        try {
            searching = true;
            clockBox.setVisibility(View.GONE);
            searchBox.setVisibility(View.VISIBLE);
            search.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT);
            }
        } catch (Throwable ignored) {
        }
    }

    private void closeSearch() {
        try {
            searching = false;
            if (search != null) {
                search.setText("");
                search.clearFocus();
            }
            if (searchBox != null) {
                searchBox.setVisibility(View.GONE);
            }
            if (clockBox != null) {
                clockBox.setVisibility(prefs.getBoolean(K_CLOCK, true) ? View.VISIBLE : View.GONE);
            }
            hideKeyboard();
            rebuild();
        } catch (Throwable ignored) {
        }
    }

    private void hideKeyboard() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && search != null) {
                imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------ clock

    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final SimpleDateFormat dateFormat = new SimpleDateFormat("EEE, d MMM", Locale.getDefault());

    /** Driven by the system's once-a-minute tick, never by a timer of our own. */
    private void updateClock() {
        try {
            Date now = new Date();
            if (clockView != null) {
                String t = timeFormat.format(now);
                if (!t.contentEquals(clockView.getText())) {
                    clockView.setText(t);
                }
            }
            if (dateView != null) {
                String d = dateFormat.format(now);
                if (!d.contentEquals(dateView.getText())) {
                    dateView.setText(d);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------- apps

    /**
     * A package event only marks the cache dirty. Whatever the system is doing, we
     * rebuild the index at most once per debounce window, and never for our own package.
     */
    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            BROADCAST_COUNT++;
            try {
                if (intent != null && intent.getData() != null
                        && getPackageName().equals(intent.getData().getSchemeSpecificPart())) {
                    return;
                }
            } catch (Throwable ignored) {
            }
            scheduleRefresh();
        }
    };

    private final BroadcastReceiver timeReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateClock();
        }
    };

    private final Runnable refreshRunnable = new Runnable() {
        @Override
        public void run() {
            loadApps();
        }
    };

    private void scheduleRefresh() {
        ui.removeCallbacks(refreshRunnable);
        ui.postDelayed(refreshRunnable, REFRESH_DEBOUNCE_MS);
    }

    private void loadApps() {
        loading = true;
        try {
            io.execute(new Runnable() {
                @Override
                public void run() {
                    Index built;
                    try {
                        built = queryIndex();
                    } catch (Throwable t) {
                        built = Index.EMPTY;
                    }
                    final Index result = built;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            index = result;
                            loading = false;
                            rebuild();
                        }
                    });
                }
            });
        } catch (Throwable t) {
            loading = false;
            rebuild();
        }
    }

    /** Built once per package change, off the main thread. */
    static final class Index {
        static final Index EMPTY = new Index(new App[0], new String[0]);

        final App[] apps;
        final String[] norm;

        Index(App[] apps, String[] norm) {
            this.apps = apps;
            this.norm = norm;
        }

        int size() {
            return apps.length;
        }
    }

    private Index queryIndex() {
        QUERY_COUNT++;
        if (TEST_APPS != null) {
            App[] fixed = TEST_APPS.toArray(new App[0]);
            String[] normed = new String[fixed.length];
            for (int i = 0; i < fixed.length; i++) {
                normed[i] = norm(fixed[i].label);
            }
            return new Index(fixed, normed);
        }
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> resolved = pm.queryIntentActivities(main, 0);
        if (resolved == null) {
            return Index.EMPTY;
        }
        Map<String, App> seen = new LinkedHashMap<>();
        for (ResolveInfo ri : resolved) {
            if (ri == null || ri.activityInfo == null) {
                continue;
            }
            String pkg = ri.activityInfo.packageName;
            String cls = ri.activityInfo.name;
            if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(cls)) {
                continue;
            }
            if (pkg.equals(getPackageName()) || seen.containsKey(pkg)) {
                continue;
            }
            String label;
            try {
                CharSequence cs = ri.loadLabel(pm);
                label = cs == null ? pkg : cs.toString().trim();
            } catch (Throwable t) {
                label = pkg;
            }
            if (TextUtils.isEmpty(label)) {
                label = pkg;
            }
            seen.put(pkg, new App(label, pkg, new ComponentName(pkg, cls)));
        }
        List<App> list = new ArrayList<>(seen.values());
        final Collator collator = Collator.getInstance(Locale.getDefault());
        collator.setStrength(Collator.PRIMARY);
        Collections.sort(list, new Comparator<App>() {
            @Override
            public int compare(App a, App b) {
                int c = collator.compare(a.label, b.label);
                return c != 0 ? c : a.pkg.compareTo(b.pkg);
            }
        });
        App[] apps = list.toArray(new App[0]);
        String[] normed = new String[apps.length];
        for (int i = 0; i < apps.length; i++) {
            normed[i] = norm(apps[i].label);
        }
        return new Index(apps, normed);
    }

    private void rebuild() {
        if (list == null || search == null) {
            return;
        }
        REBUILD_COUNT++;
        String raw = search.getText().toString().trim();
        String q = norm(raw);
        Set<String> favs = favorites();
        Index idx = index;

        List<App> favApps = new ArrayList<>(4);
        List<LauncherList.Item> items = new ArrayList<>(idx.size());
        for (int i = 0; i < idx.size(); i++) {
            if (!q.isEmpty() && !idx.norm[i].contains(q) && !idx.apps[i].pkg.contains(q)) {
                continue;
            }
            App a = idx.apps[i];
            if (favs.contains(a.pkg)) {
                favApps.add(a);
            } else {
                items.add(new LauncherList.Item(a.label, a));
            }
        }

        list.setFavorites(favs);
        list.setRows(items);
        if (items.isEmpty()) {
            list.setEmptyText(q.isEmpty()
                    ? getString(loading ? R.string.loading : R.string.no_apps)
                    : getString(R.string.no_match, raw));
        } else {
            list.setEmptyText("");
        }
        rebuildFavorites(favApps);
    }

    private void rebuildFavorites(List<App> favApps) {
        if (favColumn == null) {
            return;
        }
        favColumn.removeAllViews();
        int limit = Math.min(favApps.size(), 6);
        for (int i = 0; i < limit; i++) {
            final App a = favApps.get(i);
            ImageView iv = new ImageView(this);
            Drawable icon = iconCache.get(a.pkg);
            if (icon == null && TEST_ICONS != null) {
                icon = TEST_ICONS.get(a.pkg);
            }
            if (icon != null) {
                iv.setImageDrawable(icon);
            }
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            iv.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    launch(a);
                }
            });
            iv.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    showAppMenu(a, v);
                    return true;
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(38), dp(38));
            lp.bottomMargin = dp(12);
            favColumn.addView(iv, lp);
            if (icon == null) {
                loadIcon(a.pkg);
            }
        }
    }

    private void loadIcon(final String pkg) {
        try {
            io.execute(new Runnable() {
                @Override
                public void run() {
                    Drawable d = null;
                    try {
                        d = getPackageManager().getApplicationIcon(pkg);
                    } catch (Throwable ignored) {
                    }
                    final Drawable icon = d;
                    if (icon != null) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                iconCache.put(pkg, icon);
                                rebuild();
                            }
                        });
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    // ---------------------------------------------------------------- actions

    @Override
    public void onAppTap(App app) {
        launch(app);
    }

    @Override
    public void onAppLongPress(App app) {
        showAppMenu(app, list);
    }

    @Override
    public void onToggleFavorite(App app) {
        toggleFavorite(app.pkg);
    }

    private void launch(App a) {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_LAUNCHER);
            i.setComponent(a.component);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(i);
        } catch (Throwable t) {
            try {
                Toast.makeText(this, getString(R.string.launch_failed, a.label), Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {
            }
        }
        if (searching) {
            closeSearch();
        }
    }

    private void showAppMenu(final App a, View anchor) {
        try {
            PopupMenu m = new PopupMenu(this, anchor);
            m.getMenu().add(0, 1, 0, getString(R.string.menu_open));
            boolean fav = favorites().contains(a.pkg);
            m.getMenu().add(0, 2, 1, getString(fav ? R.string.menu_remove_fav : R.string.menu_add_fav));
            m.getMenu().add(0, 3, 2, getString(R.string.menu_app_info));
            m.getMenu().add(0, 4, 3, getString(R.string.menu_uninstall));
            m.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
                @Override
                public boolean onMenuItemClick(android.view.MenuItem item) {
                    switch (item.getItemId()) {
                        case 1:
                            launch(a);
                            return true;
                        case 2:
                            toggleFavorite(a.pkg);
                            return true;
                        case 3:
                            openAppInfo(a.pkg);
                            return true;
                        case 4:
                            uninstall(a.pkg);
                            return true;
                        default:
                            return false;
                    }
                }
            });
            m.show();
        } catch (Throwable ignored) {
        }
    }

    private void openMenu(View anchor) {
        try {
            PopupMenu m = new PopupMenu(this, anchor);
            m.getMenu().add(0, 1, 0, getString(R.string.menu_search));
            m.getMenu().add(0, 2, 1, getString(R.string.menu_theme));
            boolean showClock = prefs.getBoolean(K_CLOCK, true);
            m.getMenu().add(0, 3, 2, getString(showClock ? R.string.menu_hide_clock : R.string.menu_show_clock));
            m.getMenu().add(0, 4, 3, getString(R.string.menu_default));
            m.getMenu().add(0, 5, 4, getString(R.string.menu_about));
            m.setOnMenuItemClickListener(new PopupMenu.OnMenuItemClickListener() {
                @Override
                public boolean onMenuItemClick(android.view.MenuItem item) {
                    switch (item.getItemId()) {
                        case 1:
                            openSearch();
                            return true;
                        case 2:
                            chooseTheme();
                            return true;
                        case 3:
                            prefs.edit().putBoolean(K_CLOCK, !prefs.getBoolean(K_CLOCK, true)).apply();
                            if (clockBox != null && !searching) {
                                clockBox.setVisibility(prefs.getBoolean(K_CLOCK, true)
                                        ? View.VISIBLE : View.GONE);
                            }
                            return true;
                        case 4:
                            openHomeSettings();
                            return true;
                        case 5:
                            showAbout();
                            return true;
                        default:
                            return false;
                    }
                }
            });
            m.show();
        } catch (Throwable ignored) {
        }
    }

    private void chooseTheme() {
        try {
            final String[] labels = {
                    getString(R.string.theme_system),
                    getString(R.string.theme_light),
                    getString(R.string.theme_dark)
            };
            int current = prefs.getInt(K_THEME, 0);
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.theme_title))
                    .setSingleChoiceItems(labels, current, new android.content.DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(android.content.DialogInterface dialog, int which) {
                            prefs.edit().putInt(K_THEME, which).apply();
                            dialog.dismiss();
                            recreate();
                        }
                    })
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private void showAbout() {
        try {
            new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.about_title))
                    .setMessage(getString(R.string.about_body))
                    .setPositiveButton("OK", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private void openHomeSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Throwable ignored) {
            }
        }
    }

    private void openAppInfo(String pkg) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.parse("package:" + pkg));
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void uninstall(String pkg) {
        try {
            Intent i = new Intent(Intent.ACTION_DELETE);
            i.setData(Uri.parse("package:" + pkg));
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    // -------------------------------------------------------------- favorites

    private Set<String> favorites() {
        Set<String> out = new LinkedHashSet<>();
        try {
            Set<String> stored = prefs.getStringSet(K_FAVS, null);
            if (stored != null) {
                out.addAll(stored);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private void toggleFavorite(String pkg) {
        Set<String> favs = favorites();
        if (!favs.remove(pkg)) {
            favs.add(pkg);
        }
        try {
            prefs.edit().putStringSet(K_FAVS, new LinkedHashSet<>(favs)).apply();
        } catch (Throwable ignored) {
        }
        rebuild();
    }

    // ----------------------------------------------------------------- helpers

    private boolean resolveDark() {
        int theme = prefs.getInt(K_THEME, 0);
        if (theme == 1) {
            return false;
        }
        if (theme == 2) {
            return true;
        }
        try {
            int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            return mode == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable t) {
            return true;
        }
    }

    private int dp(float value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    /** Lower-cases and folds Arabic letter variants so search matches how people type. */
    private static String norm(String s) {
        if (s == null) {
            return "";
        }
        String t = s.trim().toLowerCase(Locale.ROOT);
        StringBuilder b = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == 'أ' || c == 'إ' || c == 'آ' || c == 'ٱ') {
                c = 'ا';
            } else if (c == 'ى') {
                c = 'ي';
            } else if (c == 'ة') {
                c = 'ه';
            } else if (c == 'ـ') {
                continue;
            } else if (c >= 0x064B && c <= 0x0652) {
                continue;
            }
            b.append(c);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ models

    static final class App {
        final String label;
        final String pkg;
        final ComponentName component;

        App(String label, String pkg, ComponentName component) {
            this.label = label;
            this.pkg = pkg;
            this.component = component;
        }
    }
}

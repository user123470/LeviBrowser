package com.browsermod;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.ArrayMap;
import android.util.Log;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.*;
import android.widget.*;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;

/** Floating browser windows. C++ calls open(), newWindow() and closeAll(). */
public final class BrowserWindow {
    private static final String TAG = "LeviBrowser";
    private static final String HOME = "https://www.google.com";
    private static final int BAR = Color.rgb(42, 41, 50);
    private static final int PILL = Color.rgb(86, 85, 92);
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static final int MAX_WINDOWS = 3;
    private static final int MAX_TABS = 5;
    private static final int STRIP = Color.rgb(24, 23, 30);
    private static final ArrayList<BrowserWindow> windows = new ArrayList<BrowserWindow>();

    private final Activity activity;
    private final WindowManager wm;
    private final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    private final FrameLayout root;
    private final LinearLayout window;
    private final TextView bubble;
    private WebView web; // the active tab
    private final ArrayList<WebView> tabs = new ArrayList<WebView>();
    private final ArrayList<TextView> tabLabels = new ArrayList<TextView>();
    private final HashSet<WebView> desktopTabs = new HashSet<WebView>();
    private LinearLayout tabStrip, tabList;
    private ScrollView tabListScroll;
    private final EditText url;
    private final float density;
    private final int slot;
    private int x, y, w, h;
    private LinearLayout menu;
    private TextView grip;
    private FrameLayout page;
    private LinearLayout toolbar;
    private View videoView;
    private WebChromeClient.CustomViewCallback videoCallback;
    private boolean minimized, maximized;

    /** Opens a first window, or restores the existing ones. */
    public static void open() { request(false); }

    /** Always adds another window. */
    public static void newWindow() { request(true); }

    private static void request(final boolean addNew) {
        UI.post(new Runnable() {
            public void run() {
                try {
                    Activity a = findActivity();
                    if (a == null) { Log.e(TAG, "No activity found"); return; }
                    if (!windows.isEmpty() && windows.get(0).activity != a) destroyAll();
                    if (addNew || windows.isEmpty()) add(a);
                    else for (BrowserWindow b : windows) b.restore();
                } catch (Throwable t) {
                    Log.e(TAG, "Could not open the browser", t);
                }
            }
        });
    }

    private static void add(Activity a) {
        if (windows.size() >= MAX_WINDOWS) {
            Toast.makeText(a, "Maximum " + MAX_WINDOWS + " browser windows", Toast.LENGTH_SHORT).show();
            return;
        }
        int slot = 0;
        while (slotUsed(slot)) slot++;
        windows.add(new BrowserWindow(a, slot));
    }

    private static boolean slotUsed(int slot) {
        for (BrowserWindow b : windows) if (b.slot == slot) return true;
        return false;
    }

    public static void closeAll() {
        UI.post(new Runnable() { public void run() { destroyAll(); } });
    }

    private static void destroyAll() {
        for (BrowserWindow b : new ArrayList<BrowserWindow>(windows)) b.destroy();
    }

    private void destroy() {
        exitVideo();
        if (!windows.remove(this)) return;
        keyboard(false);
        try {
            wm.removeViewImmediate(root);
        } catch (Throwable t) {
            Log.w(TAG, "removeView", t);
        }
        for (WebView t : tabs) t.destroy();
        tabs.clear();
    }

    private void bringToFront() {
        if (!windows.contains(this) || windows.get(windows.size() - 1) == this) return;
        windows.remove(this);
        windows.add(this);
        wm.removeViewImmediate(root);
        wm.addView(root, lp);
        immersive();
    }

    private static Activity findActivity() throws Exception {
        Class<?> cls = Class.forName("android.app.ActivityThread");
        Object thread = cls.getMethod("currentActivityThread").invoke(null);
        Field list = cls.getDeclaredField("mActivities");
        list.setAccessible(true);
        Activity fallback = null;
        for (Object record : ((ArrayMap<?, ?>) list.get(thread)).values()) {
            Field f = record.getClass().getDeclaredField("activity");
            f.setAccessible(true);
            Activity a = (Activity) f.get(record);
            if (a == null || a.isFinishing()) continue;
            Field p = record.getClass().getDeclaredField("paused");
            p.setAccessible(true);
            if (!p.getBoolean(record)) return a;
            fallback = a;
        }
        return fallback;
    }

    private int dp(int v) { return (int) (v * density + 0.5f); }

    private BrowserWindow(Activity a, int index) {
        slot = index;
        activity = a;
        wm = a.getWindowManager();
        density = a.getResources().getDisplayMetrics().density;
        x = dp(40 + slot * 32); y = dp(24 + slot * 24); w = dp(420); h = dp(280);

        root = new FrameLayout(a) {
            @Override public boolean dispatchTouchEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) { setFocusable2(false); return false; }
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN && !minimized) setFocusable2(true);
                return super.dispatchTouchEvent(e);
            }
            @Override public boolean dispatchKeyEvent(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && videoView != null) {
                    if (e.getAction() == KeyEvent.ACTION_UP) exitVideo();
                    return true;
                }
                return super.dispatchKeyEvent(e);
            }
        };

        window = new LinearLayout(a);
        window.setOrientation(LinearLayout.VERTICAL);
        window.setBackgroundColor(BAR);
        window.setPadding(dp(1), dp(1), dp(1), dp(1));

        LinearLayout strip = new LinearLayout(a);
        strip.setGravity(Gravity.BOTTOM);
        strip.setBackgroundColor(STRIP);
        tabStrip = new LinearLayout(a);
        tabStrip.setGravity(Gravity.BOTTOM);
        strip.addView(tabStrip, new LinearLayout.LayoutParams(0, dp(26), 1));
        strip.addView(button("_", new Runnable() { public void run() { minimize(); } }));
        strip.addView(button("\u25A1", new Runnable() { public void run() { toggleMaximize(); } }));
        strip.addView(button("\u2715", new Runnable() { public void run() { destroy(); } }));
        window.addView(strip);

        LinearLayout bar = new LinearLayout(a);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(2), dp(1), dp(2), dp(2));
        bar.addView(icon(Icon.BACK, "Back", new Runnable() {
            public void run() { if (web.canGoBack()) web.goBack(); }
        }), new LinearLayout.LayoutParams(dp(36), dp(28)));

        LinearLayout pill = new LinearLayout(a);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(PILL);
        shape.setCornerRadius(dp(14));
        pill.setBackground(shape);
        pill.addView(icon(Icon.TUNE, "Site info", new Runnable() {
            public void run() {
                String u = web.getUrl();
                toast(u != null && u.startsWith("https://") && web.getCertificate() != null
                        ? "HTTPS connection" : "Connection is not verified as secure");
            }
        }), new LinearLayout.LayoutParams(dp(32), dp(28)));

        url = new EditText(a);
        url.setSingleLine(true);
        url.setBackground(null);
        url.setPadding(dp(4), 0, dp(4), 0);
        url.setGravity(Gravity.CENTER);
        url.setTextColor(Color.WHITE);
        url.setHintTextColor(Color.LTGRAY);
        url.setHint("Search or type URL");
        url.setTextSize(13);
        url.setIncludeFontPadding(false);
        url.setMinHeight(0);
        url.setMinimumHeight(0);
        url.setSelectAllOnFocus(true);
        url.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        url.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        url.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true;
                go(url.getText().toString());
                return true;
            }
        });
        url.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { keyboard(true); }
        });
        // Like Chrome: show only the host until the address bar is being edited.
        url.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            public void onFocusChange(View v, boolean focused) {
                url.setGravity(focused ? Gravity.CENTER_VERTICAL | Gravity.LEFT : Gravity.CENTER);
                showAddress(web.getUrl(), focused);
                if (focused) { url.selectAll(); keyboard(true); }
            }
        });
        pill.addView(url, new LinearLayout.LayoutParams(0, dp(28), 1));
        pill.addView(icon(Icon.SHARE, "Share", new Runnable() { public void run() { share(); } }),
                new LinearLayout.LayoutParams(dp(32), dp(28)));
        bar.addView(pill, new LinearLayout.LayoutParams(0, dp(28), 1));
        bar.addView(icon(Icon.MORE, "More options", new Runnable() {
            public void run() {
                menu.setVisibility(menu.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            }
        }), new LinearLayout.LayoutParams(dp(32), dp(28)));
        window.addView(bar);
        toolbar = bar;

        // The menu lives inside the window: popup menus cannot attach to a panel window.
        page = new FrameLayout(a);
        page.addView(buildMenu(), new FrameLayout.LayoutParams(dp(180), -2, Gravity.TOP | Gravity.RIGHT));
        page.addView(buildTabList(), new FrameLayout.LayoutParams(-1, -1));
        window.addView(page, new LinearLayout.LayoutParams(-1, 0, 1));

        grip = text("\u25E2");
        grip.setGravity(Gravity.RIGHT | Gravity.BOTTOM);
        grip.setShadowLayer(dp(2), 0, 0, Color.BLACK);
        grip.setOnTouchListener(new Drag(true));
        page.addView(grip, new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.BOTTOM | Gravity.RIGHT));

        bubble = text("WEB " + (slot + 1));
        bubble.setGravity(Gravity.CENTER);
        bubble.setBackgroundColor(Color.rgb(0, 120, 215));
        bubble.setVisibility(View.GONE);
        bubble.setOnTouchListener(new Drag(false));

        root.addView(window, new FrameLayout.LayoutParams(-1, -1));
        root.addView(bubble, new FrameLayout.LayoutParams(-1, -1));

        IBinder token = a.getWindow().getDecorView().getWindowToken();
        lp.token = token;
        lp.type = WindowManager.LayoutParams.TYPE_APPLICATION_PANEL;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_FULLSCREEN;
        // Also draw into the camera cutout area (Android 9+, value 1 = short edges).
        try {
            WindowManager.LayoutParams.class.getField("layoutInDisplayCutoutMode").setInt(lp, 1);
        } catch (Throwable ignored) {
        }
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN;
        applyBounds();
        wm.addView(root, lp);
        immersive();
        newTab();
    }

    private TextView text(String s) {
        TextView t = new TextView(activity);
        t.setText(s);
        t.setTextColor(Color.WHITE);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }

    private View button(String label, final Runnable action) {
        TextView t = text(label);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(13);
        t.setIncludeFontPadding(false);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(22)));
        return t;
    }

    private View icon(int type, String label, final Runnable action) {
        Icon v = new Icon(activity, type);
        v.setContentDescription(label);
        v.setOnClickListener(new View.OnClickListener() {
            public void onClick(View view) { action.run(); }
        });
        return v;
    }

    private View buildMenu() {
        menu = new LinearLayout(activity);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackgroundColor(PILL);
        menuItem("New tab", new Runnable() { public void run() { newTab(); } });
        menuItem("Change tab", new Runnable() { public void run() { showTabList(); } });
        menuItem("New window", new Runnable() { public void run() { add(activity); } });
        menuItem("Forward", new Runnable() { public void run() { if (web.canGoForward()) web.goForward(); } });
        menuItem("Reload", new Runnable() { public void run() { web.reload(); } });
        menuItem("Home", new Runnable() { public void run() { web.loadUrl(HOME); } });
        menuItem("Desktop / mobile site", new Runnable() { public void run() { toggleDesktop(); } });
        menuItem("Copy link", new Runnable() { public void run() { copyLink(); } });
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(menu);
        menu.setVisibility(View.GONE);
        return scroll;
    }

    private void menuItem(String label, final Runnable action) {
        TextView t = text(label);
        t.setPadding(dp(12), 0, dp(12), 0);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { menu.setVisibility(View.GONE); action.run(); }
        });
        menu.addView(t, new LinearLayout.LayoutParams(-1, dp(34)));
    }

    /** Called when a page (e.g. YouTube) asks for fullscreen video. */
    private void enterVideo(View view, WebChromeClient.CustomViewCallback callback) {
        if (videoView != null) { callback.onCustomViewHidden(); return; }
        videoView = view;
        videoCallback = callback;
        url.clearFocus();
        keyboard(false);
        menu.setVisibility(View.GONE);
        view.setBackgroundColor(Color.BLACK);
        toolbar.setVisibility(View.GONE);
        page.addView(view, new FrameLayout.LayoutParams(-1, -1));
        grip.bringToFront();
    }

    private void exitVideo() {
        if (videoView == null) return;
        page.removeView(videoView);
        videoView = null;
        WebChromeClient.CustomViewCallback callback = videoCallback;
        videoCallback = null;
        toolbar.setVisibility(View.VISIBLE);
        callback.onCustomViewHidden();
    }

    private WebView createTab() {
        WebView view = new WebView(activity);
        WebSettings s = view.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        view.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String u) {
                // http/https only. Other schemes (intent:, market:, etc.) are blocked.
                return !(u.startsWith("http://") || u.startsWith("https://"));
            }
            @Override public void onPageFinished(WebView v, String u) {
                if (v == web && !url.hasFocus()) showAddress(u, false);
            }
            @Override public void doUpdateVisitedHistory(WebView v, String u, boolean reload) {
                if (v == web && !url.hasFocus()) showAddress(u, false);
            }
        });
        view.setWebChromeClient(new WebChromeClient() {
            @Override public void onReceivedTitle(WebView v, String t) {
                int i = tabs.indexOf(v);
                if (i >= 0 && i < tabLabels.size()) tabLabels.get(i).setText(tabName(v));
            }
            @Override public void onShowCustomView(View v, CustomViewCallback callback) { enterVideo(v, callback); }
            @Override public void onHideCustomView() { exitVideo(); }
        });
        return view;
    }

    private void newTab() {
        if (tabs.size() >= MAX_TABS) {
            toast("Maximum " + MAX_TABS + " tabs per window");
            return;
        }
        WebView view = createTab();
        tabs.add(view);
        page.addView(view, 0, new FrameLayout.LayoutParams(-1, -1));
        view.loadUrl(HOME);
        selectTab(view);
    }

    /** Shows one tab and pauses the others to save CPU. */
    private void selectTab(WebView view) {
        exitVideo();
        url.clearFocus();
        keyboard(false);
        web = view;
        for (WebView t : tabs) {
            if (t == web) { t.setVisibility(View.VISIBLE); t.onResume(); }
            else { t.setVisibility(View.GONE); t.onPause(); }
        }
        tabListScroll.setVisibility(View.GONE);
        url.setText("");
        showAddress(web.getUrl() != null ? web.getUrl() : HOME, false);
        refreshTabs();
    }

    private void closeTab(WebView view) {
        int i = tabs.indexOf(view);
        if (i < 0) return;
        // Closing the last tab closes the window, like Chrome.
        if (tabs.size() == 1) { destroy(); return; }
        if (view == web) exitVideo();
        tabs.remove(i);
        desktopTabs.remove(view);
        page.removeView(view);
        view.destroy();
        boolean listOpen = tabListScroll.getVisibility() == View.VISIBLE;
        if (view == web) selectTab(tabs.get(Math.min(i, tabs.size() - 1)));
        else refreshTabs();
        if (listOpen) showTabList();
    }

    private String tabName(WebView view) {
        String t = view.getTitle();
        return t == null || t.length() == 0 ? "New Tab" : t;
    }

    private TextView singleLine(String value, int size) {
        TextView t = text(value);
        t.setTextSize(size);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    private void refreshTabs() {
        tabStrip.removeAllViews();
        tabLabels.clear();
        for (final WebView view : tabs) {
            LinearLayout tab = new LinearLayout(activity);
            tab.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable shape = new GradientDrawable();
            shape.setColor(view == web ? BAR : STRIP);
            float r = dp(9);
            shape.setCornerRadii(new float[] {r, r, r, r, 0, 0, 0, 0});
            tab.setBackground(shape);
            TextView label = singleLine(tabName(view), 11);
            label.setPadding(dp(8), 0, 0, 0);
            label.setGravity(Gravity.CENTER_VERTICAL);
            // Tap to switch, drag to move the window.
            label.setOnTouchListener(new Drag(false, new Runnable() {
                public void run() { if (view != web) selectTab(view); bringToFront(); }
            }));
            tabLabels.add(label);
            tab.addView(label, new LinearLayout.LayoutParams(0, dp(24), 1));
            TextView close = text("\u2715");
            close.setGravity(Gravity.CENTER);
            close.setTextSize(10);
            close.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { closeTab(view); }
            });
            tab.addView(close, new LinearLayout.LayoutParams(dp(22), dp(24)));
            tabStrip.addView(tab, new LinearLayout.LayoutParams(0, dp(24), 1));
        }
        tabStrip.addView(button("+", new Runnable() { public void run() { newTab(); } }),
                new LinearLayout.LayoutParams(dp(28), dp(24)));
        // Empty space: keeps few tabs narrow and gives a handle to drag the window.
        View space = new View(activity);
        space.setOnTouchListener(new Drag(false));
        tabStrip.addView(space, new LinearLayout.LayoutParams(0, dp(24), Math.max(0.3f, 3 - tabs.size())));
    }

    private View buildTabList() {
        tabList = new LinearLayout(activity);
        tabList.setOrientation(LinearLayout.VERTICAL);
        tabListScroll = new ScrollView(activity);
        tabListScroll.setBackgroundColor(BAR);
        tabListScroll.setFillViewport(true);
        tabListScroll.addView(tabList);
        tabListScroll.setVisibility(View.GONE);
        return tabListScroll;
    }

    private void showTabList() {
        url.clearFocus();
        keyboard(false);
        tabList.removeAllViews();
        listRow("+  New tab", null, new Runnable() { public void run() { newTab(); } });
        listRow("\u2190  Back to page", null, new Runnable() {
            public void run() { tabListScroll.setVisibility(View.GONE); }
        });
        for (final WebView view : tabs) {
            String host = view.getUrl() == null ? null : Uri.parse(view.getUrl()).getHost();
            String name = (view == web ? "\u25CF  " : "     ") + tabName(view) + (host == null ? "" : "  -  " + host);
            listRow(name, view, new Runnable() { public void run() { selectTab(view); } });
        }
        tabListScroll.setVisibility(View.VISIBLE);
    }

    private void listRow(String name, final WebView tab, final Runnable action) {
        LinearLayout row = new LinearLayout(activity);
        TextView label = singleLine(name, 13);
        label.setPadding(dp(12), 0, dp(4), 0);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        row.addView(label, new LinearLayout.LayoutParams(0, dp(36), 1));
        if (tab != null) {
            TextView close = text("\u2715");
            close.setGravity(Gravity.CENTER);
            close.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { closeTab(tab); }
            });
            row.addView(close, new LinearLayout.LayoutParams(dp(40), dp(36)));
        }
        tabList.addView(row);
    }

    private void showAddress(String u, boolean full) {
        if (u == null) return;
        String host = Uri.parse(u).getHost();
        url.setText(full || host == null ? u : host);
    }

    private void toast(String message) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
    }

    private void toggleDesktop() {
        boolean desktop = !desktopTabs.remove(web);
        if (desktop) desktopTabs.add(web);
        web.getSettings().setUserAgentString(desktop
                ? "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"
                : null);
        web.reload();
    }

    private void copyLink() {
        if (web.getUrl() == null) return;
        ClipboardManager c = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        c.setPrimaryClip(ClipData.newPlainText("URL", web.getUrl()));
        toast("Link copied");
    }

    private void share() {
        if (web.getUrl() == null) return;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, web.getUrl());
        try {
            activity.startActivity(Intent.createChooser(send, "Share link"));
        } catch (Throwable t) {
            copyLink();
        }
    }

    private void go(String input) {
        String s = input.trim();
        if (s.length() == 0) return;
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = s.contains(".") && !s.contains(" ")
                    ? "https://" + s
                    : "https://www.google.com/search?q=" + Uri.encode(s);
        }
        url.clearFocus();
        keyboard(false);
        web.loadUrl(s);
        web.requestFocus();
    }

    private void keyboard(final boolean visible) {
        UI.postDelayed(new Runnable() {
            public void run() {
                InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (visible) imm.showSoftInput(url, 0);
                else imm.hideSoftInputFromWindow(root.getWindowToken(), 0);
            }
        }, 150);
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    /** Take focus only while the window is touched, so game controls keep working. */
    private void setFocusable2(boolean on) {
        int flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        if (((lp.flags & flag) == 0) == on) return;
        if (on) lp.flags &= ~flag;
        else { lp.flags |= flag; keyboard(false); }
        wm.updateViewLayout(root, lp);
        immersive();
    }

    private void applyBounds() {
        boolean full = maximized && !minimized;
        if (full) { lp.width = -1; lp.height = -1; }
        else if (minimized) { lp.width = dp(56); lp.height = dp(40); }
        else { lp.width = w; lp.height = h; }
        lp.x = full ? 0 : x;
        lp.y = full ? 0 : y;
        if (grip != null) grip.setVisibility(full ? View.GONE : View.VISIBLE);
    }

    private void update() { applyBounds(); wm.updateViewLayout(root, lp); }

    private void minimize() {
        url.clearFocus();
        setFocusable2(false);
        minimized = true;
        web.onPause();
        window.setVisibility(View.GONE);
        bubble.setVisibility(View.VISIBLE);
        update();
    }

    private void restore() {
        minimized = false;
        web.onResume();
        bubble.setVisibility(View.GONE);
        window.setVisibility(View.VISIBLE);
        update();
        UI.post(new Runnable() { public void run() { bringToFront(); } });
    }

    private void toggleMaximize() { maximized = !maximized; update(); }

    private final class Drag implements View.OnTouchListener {
        private final boolean resize;
        private float downX, downY;
        private int startA, startB;
        private boolean moved, pending;
        private long lastUpdate;
        private final Runnable apply = new Runnable() {
            public void run() {
                pending = false;
                lastUpdate = android.os.SystemClock.uptimeMillis();
                if (windows.contains(BrowserWindow.this)) update();
            }
        };

        private Runnable tap;

        Drag(boolean resize) { this.resize = resize; }

        Drag(boolean resize, Runnable tap) { this.resize = resize; this.tap = tap; }

        public boolean onTouch(View v, MotionEvent e) {
            if (maximized && !minimized) {
                if (tap != null && e.getActionMasked() == MotionEvent.ACTION_UP) UI.post(tap);
                return true;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX(); downY = e.getRawY();
                    startA = resize ? w : x; startB = resize ? h : y;
                    moved = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    int dx = (int) (e.getRawX() - downX), dy = (int) (e.getRawY() - downY);
                    if (Math.abs(dx) + Math.abs(dy) > dp(6)) moved = true;
                    if (!moved) break;
                    android.util.DisplayMetrics m = activity.getResources().getDisplayMetrics();
                    if (resize) {
                        w = Math.max(dp(260), Math.min(m.widthPixels, startA + dx));
                        h = Math.max(dp(180), Math.min(m.heightPixels, startB + dy));
                    } else {
                        x = Math.max(0, Math.min(m.widthPixels - dp(56), startA + dx));
                        y = Math.max(0, Math.min(m.heightPixels - dp(40), startB + dy));
                    }
                    // Resizing re-lays out the whole page, so do it less often than moving.
                    if (!pending) {
                        pending = true;
                        long wait = (resize ? 100 : 16) - (android.os.SystemClock.uptimeMillis() - lastUpdate);
                        UI.postDelayed(apply, Math.max(0, wait));
                    }
                    break;
                case MotionEvent.ACTION_UP:
                    if (!moved && minimized) restore();
                    else if (!moved && !resize) UI.post(tap != null ? tap : new Runnable() { public void run() { bringToFront(); } });
                    break;
            }
            return true;
        }
    }

    /** Toolbar icons drawn in code, on a 24x24 grid. */
    private static final class Icon extends View {
        static final int BACK = 0, TUNE = 1, SHARE = 2, MORE = 3;
        private final int type;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Icon(Context c, int type) {
            super(c);
            this.type = type;
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(2);
        }

        @Override protected void onDraw(Canvas c) {
            float size = 16 * getResources().getDisplayMetrics().density;
            c.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
            c.scale(size / 24, size / 24);
            paint.setStyle(Paint.Style.STROKE);
            if (type == BACK) {
                c.drawLine(4, 12, 21, 12, paint);
                c.drawLine(4, 12, 12, 4, paint);
                c.drawLine(4, 12, 12, 20, paint);
            } else if (type == TUNE) {
                c.drawCircle(7, 7, 3, paint);
                c.drawLine(12, 7, 21, 7, paint);
                c.drawCircle(17, 17, 3, paint);
                c.drawLine(3, 17, 12, 17, paint);
            } else if (type == SHARE) {
                c.drawLine(6, 12, 18, 5, paint);
                c.drawLine(6, 12, 18, 19, paint);
                paint.setStyle(Paint.Style.FILL);
                c.drawCircle(6, 12, 3.2f, paint);
                c.drawCircle(18, 5, 3.2f, paint);
                c.drawCircle(18, 19, 3.2f, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                c.drawCircle(12, 5, 2.2f, paint);
                c.drawCircle(12, 12, 2.2f, paint);
                c.drawCircle(12, 19, 2.2f, paint);
            }
        }
    }
}

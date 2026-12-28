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

/** Jendela browser mengambang. Dipakai lewat show() dan close() dari C++. */
public final class BrowserWindow {
    private static final String TAG = "BrowserMod";
    private static final String HOME = "https://www.google.com";
    private static final Handler UI = new Handler(Looper.getMainLooper());
    private static BrowserWindow current;

    private final Activity activity;
    private final WindowManager wm;
    private final WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
    private final FrameLayout root;
    private final LinearLayout window;
    private final TextView bubble;
    private final WebView web;
    private final EditText url;
    private final float density;
    private int x, y, w, h;
    private boolean minimized, maximized;

    public static void show() {
        UI.post(new Runnable() {
            public void run() {
                try {
                    Activity a = findActivity();
                    if (a == null) { Log.e(TAG, "Activity tidak ketemu"); return; }
                    if (current != null && current.activity != a) destroy();
                    if (current == null) current = new BrowserWindow(a);
                    else current.restore();
                } catch (Throwable t) {
                    Log.e(TAG, "Gagal membuka browser", t);
                }
            }
        });
    }

    public static void close() {
        UI.post(new Runnable() { public void run() { destroy(); } });
    }

    private static void destroy() {
        if (current == null) return;
        try {
            current.wm.removeView(current.root);
        } catch (Throwable t) {
            Log.w(TAG, "removeView", t);
        }
        current.web.destroy();
        current = null;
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

    private BrowserWindow(Activity a) {
        activity = a;
        wm = a.getWindowManager();
        density = a.getResources().getDisplayMetrics().density;
        x = dp(40); y = dp(30); w = dp(420); h = dp(280);

        root = new FrameLayout(a) {
            @Override public boolean dispatchTouchEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) { setFocusable2(false); return false; }
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN && !minimized) setFocusable2(true);
                return super.dispatchTouchEvent(e);
            }
        };

        window = new LinearLayout(a);
        window.setOrientation(LinearLayout.VERTICAL);
        window.setBackgroundColor(Color.rgb(32, 32, 32));
        window.setPadding(dp(2), dp(2), dp(2), dp(2));

        LinearLayout title = new LinearLayout(a);
        title.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text("  Browser");
        title.addView(name, new LinearLayout.LayoutParams(0, dp(32), 1));
        title.addView(button("_", new Runnable() { public void run() { minimize(); } }));
        title.addView(button("\u25A1", new Runnable() { public void run() { toggleMaximize(); } }));
        title.addView(button("X", new Runnable() { public void run() { destroy(); } }));
        name.setOnTouchListener(new Drag(false));
        window.addView(title);

        web = new WebView(a);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);

        LinearLayout bar = new LinearLayout(a);
        bar.addView(button("<", new Runnable() { public void run() { if (web.canGoBack()) web.goBack(); } }));
        bar.addView(button("R", new Runnable() { public void run() { web.reload(); } }));
        url = new EditText(a);
        url.setSingleLine(true);
        url.setTextColor(Color.WHITE);
        url.setTextSize(13);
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
        bar.addView(url, new LinearLayout.LayoutParams(0, dp(40), 1));
        bar.addView(button("Go", new Runnable() { public void run() { go(url.getText().toString()); } }));
        window.addView(bar);

        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, String u) {
                // Hanya http/https. Skema lain (intent:, market:, dll.) diblokir.
                return !(u.startsWith("http://") || u.startsWith("https://"));
            }
            @Override public void onPageFinished(WebView v, String u) {
                if (!url.hasFocus()) url.setText(u);
            }
        });
        web.setWebChromeClient(new WebChromeClient());
        window.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView grip = text("\u25E2 ");
        grip.setGravity(Gravity.RIGHT);
        grip.setOnTouchListener(new Drag(true));
        window.addView(grip, new LinearLayout.LayoutParams(-1, dp(24)));

        bubble = text("WEB");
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
                | WindowManager.LayoutParams.FLAG_FULLSCREEN;
        lp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN;
        applyBounds();
        wm.addView(root, lp);
        immersive();
        web.loadUrl(HOME);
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
        t.setTextSize(16);
        t.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { action.run(); }
        });
        t.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(32)));
        return t;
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

    /** Fokus hanya diambil saat jendela disentuh, supaya kontrol game tetap jalan. */
    private void setFocusable2(boolean on) {
        int flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        if (((lp.flags & flag) == 0) == on) return;
        if (on) lp.flags &= ~flag;
        else { lp.flags |= flag; keyboard(false); }
        wm.updateViewLayout(root, lp);
        immersive();
    }

    private void applyBounds() {
        if (minimized) { lp.width = dp(56); lp.height = dp(40); }
        else if (maximized) { lp.width = -1; lp.height = -1; }
        else { lp.width = w; lp.height = h; }
        boolean full = maximized && !minimized;
        lp.x = full ? 0 : x;
        lp.y = full ? 0 : y;
    }

    private void update() { applyBounds(); wm.updateViewLayout(root, lp); }

    private void minimize() {
        url.clearFocus();
        setFocusable2(false);
        minimized = true;
        window.setVisibility(View.GONE);
        bubble.setVisibility(View.VISIBLE);
        update();
    }

    private void restore() {
        minimized = false;
        bubble.setVisibility(View.GONE);
        window.setVisibility(View.VISIBLE);
        update();
    }

    private void toggleMaximize() { maximized = !maximized; update(); }

    private final class Drag implements View.OnTouchListener {
        private final boolean resize;
        private float downX, downY;
        private int startA, startB;
        private boolean moved;

        Drag(boolean resize) { this.resize = resize; }

        public boolean onTouch(View v, MotionEvent e) {
            if (maximized && !minimized) return true;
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
                        w = Math.max(dp(240), Math.min(m.widthPixels, startA + dx));
                        h = Math.max(dp(160), Math.min(m.heightPixels, startB + dy));
                    } else {
                        x = Math.max(0, Math.min(m.widthPixels - dp(56), startA + dx));
                        y = Math.max(0, Math.min(m.heightPixels - dp(40), startB + dy));
                    }
                    update();
                    break;
                case MotionEvent.ACTION_UP:
                    if (!moved && minimized) restore();
                    break;
            }
            return true;
        }
    }
}

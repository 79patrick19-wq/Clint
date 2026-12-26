package fr.clint.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.MutableContextWrapper;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Garde l'unique page web de Clint et la déplace entre l'écran principal et la bulle flottante.
 * La page reste ainsi toujours visible, donc ni le micro ni la conversation ne sont mis en pause.
 */
@SuppressLint("StaticFieldLeak")
final class Hub {
    static final int FOND = Color.rgb(8, 20, 27);
    static final String TAG = "Clint";
    private static final String HOST = "79patrick19-wq.github.io", PATH = "/Clint/";
    private static final int P_SESSION = 1, P_CAMERA = 2, R_OVERLAY = 3, R_SCREEN = 4, R_FILE = 5, P_AGENDA = 6, R_TREE = 7, R_DOC = 8;
    private static final int PETITE = 112, LARGE = 320, HAUTE = 262;

    private static Hub hub;

    static Hub get(Context c) {
        if (hub == null) hub = new Hub(c.getApplicationContext());
        return hub;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final MutableContextWrapper ctx;
    private final WindowManager wm;
    private WebView web;
    private MainActivity act;
    private volatile ClintService svc;
    private volatile Drag bubble;
    private WindowManager.LayoutParams lp;
    private int posX = -1, posY = -1;
    private boolean active, askedOverlay, askedPerms;
    private String kind;
    private PermissionRequest camera;
    private ValueCallback<Uri[]> files;

    private Hub(Context app) {
        this.app = app;
        ctx = new MutableContextWrapper(app);
        wm = (WindowManager) app.getSystemService(Context.WINDOW_SERVICE);
    }

    // ---------------------------------------------------------------- page web

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    private void createWeb() {
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(ctx);
        web.setBackgroundColor(Color.TRANSPARENT);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setUseWideViewPort(true);
        s.setTextZoom(100);
        web.addJavascriptInterface(new Bridge(), "ClintApp");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (ours(u)) return false;
                // Waze, Amazon Music… : jamais chargés dans la page de Clint, qui a accès au téléphone.
                if ("https".equals(u.getScheme())) openOutside(u);
                return true;
            }

            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (!r.isForMainFrame()) return;
                Log.w(TAG, "page non chargée : " + e.getDescription());
                v.loadDataWithBaseURL(null, "<meta http-equiv='refresh' content='5;url=" + home() + "'><body style='background:#08141b;color:#f1f6f7;font:18px sans-serif;"
                        + "padding:40vh 24px 0;text-align:center'>Pas de connexion.<br><br><a style='color:#ff8a66' href='"
                        + home() + "'>Réessayer</a>", "text/html", "utf-8", null);
            }

            @Override public boolean onRenderProcessGone(WebView v, RenderProcessGoneDetail d) {
                Log.w(TAG, "page arrêtée par le système");
                detach();
                v.destroy();
                web = null;
                stopSession();
                if (act != null) attach(act);
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public void onPermissionRequest(PermissionRequest r) {
                main.post(() -> allow(r));
            }

            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (files != null) files.onReceiveValue(null);
                files = cb;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try {
                    act.startActivityForResult(i, R_FILE);
                } catch (ActivityNotFoundException | NullPointerException e) {
                    files = null;
                    return false;
                }
                return true;
            }
        });
        web.loadUrl(home());
    }

    private static String home() { return "https://" + HOST + PATH + "?appli=1"; }

    private static boolean ours(Uri u) {
        return "https".equals(u.getScheme()) && HOST.equals(u.getHost()) && u.getPath() != null && u.getPath().startsWith(PATH);
    }

    private boolean has(String p) { return app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED; }

    private void allow(PermissionRequest r) {
        if (!HOST.equals(r.getOrigin().getHost())) { r.deny(); return; }
        List<String> ok = new ArrayList<>(), missing = new ArrayList<>();
        for (String x : r.getResources()) {
            String p = PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(x) ? Manifest.permission.RECORD_AUDIO
                    : PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(x) ? Manifest.permission.CAMERA : null;
            if (p == null) continue;
            if (has(p)) ok.add(x); else missing.add(p);
        }
        if (!missing.isEmpty() && act != null && camera != r) {
            camera = r;
            act.requestPermissions(missing.toArray(new String[0]), P_CAMERA);
            return;
        }
        camera = null;
        if (ok.isEmpty() || !missing.isEmpty()) r.deny(); else r.grant(ok.toArray(new String[0]));
    }

    private void js(String code) { if (web != null) web.evaluateJavascript(code, null); }

    private void openOutside(Uri u) {
        try {
            app.startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException e) {
            toast("Aucune appli pour ouvrir ce lien.");
        }
    }

    private void toast(String t) { Toast.makeText(app, t, Toast.LENGTH_LONG).show(); }

    // ---------------------------------------------------------------- écran principal <-> bulle

    private void detach() {
        if (web != null && web.getParent() != null) ((ViewGroup) web.getParent()).removeView(web);
        if (bubble != null) {
            wm.removeView(bubble);
            bubble = null;
        }
    }

    void attach(MainActivity a) {
        act = a;
        boolean wasBubble = bubble != null;
        ctx.setBaseContext(a);
        if (web == null) createWeb();
        if (web.getParent() != a.root) {
            detach();
            a.root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        }
        if (wasBubble) js("clintBubble(false)");
    }

    void leaveActivity(MainActivity a) {
        if (a == act && active && kind == null && !a.isFinishing()) {
            if (bubble == null) Log.i(TAG, "départ de Clint");
            showBubble();
        }
    }

    /**
     * Réduit Clint pour laisser la place à la bulle. Juste après l'accord de partage, Android est encore en train de
     * rouvrir Clint et perd l'ordre : on attend que l'écran soit vraiment ouvert, puis on vérifie que la bulle est là.
     */
    private void goAway(int n) {
        if (!active || act == null || bubble != null) return;
        if (n == 20) { toast("Appuie sur le bouton Accueil : je passe en bulle."); return; }
        if (act.resumed) {
            Log.i(TAG, "réduction, essai " + n);
            if (n < 6) act.moveTaskToBack(true);
            else app.startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        main.postDelayed(() -> goAway(n + 1), 400);
    }

    void forget(MainActivity a) {
        if (a != act) return;
        act = null;
        if (web != null && web.getParent() == a.root) a.root.removeView(web);
        ctx.setBaseContext(app);
        if (active) showBubble();
    }

    /** Zone de la bulle à l'écran, ou null. Appelé depuis le fil de la page. */
    Rect bubbleArea() {
        Drag b = bubble;
        if (b == null) return null;
        int[] p = new int[2];
        b.getLocationOnScreen(p);
        return new Rect(p[0], p[1], p[0] + b.getWidth(), p[1] + b.getHeight());
    }

    int screenWidth() { return wm.getMaximumWindowMetrics().getBounds().width(); }

    private int dp(int v) { return Math.round(v * app.getResources().getDisplayMetrics().density); }

    private void showBubble() {
        if (bubble != null || web == null) return;
        if (!Settings.canDrawOverlays(app)) {
            Log.w(TAG, "bulle non autorisée");
            toast("Bulle bloquée : autorise Clint à s'afficher par-dessus les autres applis.");
            return;
        }
        detach();
        ctx.setBaseContext(app);
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        lp = new WindowManager.LayoutParams(dp(PETITE), dp(PETITE), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        Rect r = wm.getMaximumWindowMetrics().getBounds();
        if (posX < 0) { posX = r.width() - dp(PETITE) - dp(4); posY = r.height() / 2; }
        lp.x = posX;
        lp.y = posY;
        bubble = new Drag(app);
        bubble.addView(web, new FrameLayout.LayoutParams(-1, -1));
        try {
            wm.addView(bubble, lp);
        } catch (RuntimeException e) {
            Log.e(TAG, "bulle refusée", e);
            toast("Le téléphone a refusé la bulle. Dans Clint, touche « Bulle invisible ? ».");
            bubble.removeView(web);
            bubble = null;
            return;
        }
        long t = android.os.SystemClock.uptimeMillis();
        web.evaluateJavascript("clintBubble(true)", v -> Log.i(TAG, "bulle prête en " + (android.os.SystemClock.uptimeMillis() - t) + " ms"));
    }

    private void resize(boolean open) {
        if (bubble == null) return;
        Rect r = wm.getMaximumWindowMetrics().getBounds();
        lp.width = dp(open ? LARGE : PETITE);
        lp.height = dp(open ? HAUTE : PETITE);
        lp.x = Math.max(0, Math.min(posX, r.width() - lp.width));
        lp.y = Math.max(0, Math.min(posY, r.height() - lp.height - dp(48)));
        wm.updateViewLayout(bubble, lp);
    }

    /** Laisse passer les appuis vers la page, mais déplace la fenêtre dès que le doigt glisse. */
    private final class Drag extends FrameLayout {
        private final int slop;
        private float downX, downY;
        private int startX, startY;
        private boolean moved;

        Drag(Context c) {
            super(c);
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                downX = e.getRawX();
                downY = e.getRawY();
                startX = lp.x;
                startY = lp.y;
                moved = false;
                // Bulle repliée : l'appui est géré ici. La page prenait un appui un peu long pour un appui prolongé et l'ignorait.
                return lp.width == dp(PETITE);
            }
            return e.getActionMasked() == MotionEvent.ACTION_MOVE && Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > slop;
        }

        @Override public void requestDisallowInterceptTouchEvent(boolean b) { /* la fenêtre reste toujours déplaçable */ }

        @SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent e) {
            if (Math.hypot(e.getRawX() - downX, e.getRawY() - downY) > slop) moved = true;
            if (e.getActionMasked() == MotionEvent.ACTION_UP && !moved && lp.width == dp(PETITE)) js("document.getElementById('orb').click()");
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE && moved && bubble == this) {
                Rect r = wm.getMaximumWindowMetrics().getBounds();
                lp.x = posX = Math.max(0, Math.min(r.width() - lp.width, startX + Math.round(e.getRawX() - downX)));
                lp.y = posY = Math.max(0, Math.min(r.height() - lp.height, startY + Math.round(e.getRawY() - downY)));
                wm.updateViewLayout(this, lp);
            }
            return true;
        }
    }

    // ---------------------------------------------------------------- démarrage d'une session

    private void ready(boolean ok, String msg) {
        String k = kind;
        kind = null;
        if (!ok) stopSession();
        if (k != null) js("window.clintReady(" + JSONObject.quote(k) + "," + ok + "," + JSONObject.quote(msg == null ? "" : msg) + ")");
    }

    /** Enchaîne : micro et notifications, bulle, service, puis partage d'écran si besoin. */
    private void next() {
        if (act == null || kind == null) return;
        List<String> need = new ArrayList<>();
        if (!has(Manifest.permission.RECORD_AUDIO)) need.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33 && !has(Manifest.permission.POST_NOTIFICATIONS)) need.add(Manifest.permission.POST_NOTIFICATIONS);
        if (!need.isEmpty() && !askedPerms) {
            askedPerms = true;
            act.requestPermissions(need.toArray(new String[0]), P_SESSION);
            return;
        }
        if (!has(Manifest.permission.RECORD_AUDIO)) {
            askedPerms = false;
            ready(false, "Clint a besoin du micro. Autorise-le, puis réessaie.");
            return;
        }
        if (!Settings.canDrawOverlays(app)) {
            if (!askedOverlay) {
                askedOverlay = true;
                new AlertDialog.Builder(act)
                        .setTitle("Laisser Clint en bulle ?")
                        .setMessage("Pour rester avec toi dans Excel et ailleurs, Clint doit pouvoir s'afficher par-dessus les autres applis.\n\nSur l'écran suivant, choisis Clint et active l'autorisation, puis reviens en arrière.")
                        .setPositiveButton("Continuer", (d, w) -> act.startActivityForResult(
                                new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + app.getPackageName())), R_OVERLAY))
                        .setNegativeButton("Pas maintenant", (d, w) -> next())
                        .setOnCancelListener(d -> next())
                        .show();
                return;
            }
            if ("app".equals(kind)) {
                askedOverlay = false;
                ready(false, "Sans l'autorisation d'affichage par-dessus les autres applis, Clint ne peut pas te suivre.");
                return;
            }
        }
        // Lancé avant la demande de partage : Android interdit de démarrer le micro une fois l'appli en arrière-plan.
        app.startForegroundService(new Intent(app, ClintService.class));
    }

    void serviceReady(ClintService s) {
        svc = s;
        if (kind == null) { stopSession(); return; }
        active = true;
        if (web != null) web.setKeepScreenOn(true);
        if ("app".equals(kind)) {
            if (act == null) { ready(false, "Rouvre Clint, puis réessaie."); return; }
            MediaProjectionManager m = (MediaProjectionManager) app.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            // Écran entier d'office : le partage d'une seule appli ne suivrait pas l'utilisateur ailleurs.
            Intent ask = Build.VERSION.SDK_INT >= 34
                    ? m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) : m.createScreenCaptureIntent();
            act.startActivityForResult(ask, R_SCREEN);
        } else ready(true, null);
    }

    void serviceFailed(String msg) { ready(false, msg); }

    void screenLost() {
        main.post(() -> { if (active) js("window.clintStop('Partage d\\'écran arrêté.')"); });
    }

    void stopFromNotification() { js("window.clintStop('')"); stopSession(); }

    private void stopSession() {
        active = false;
        ClintService s = svc;
        svc = null;
        if (s != null) s.finish();
        if (web != null) web.setKeepScreenOn(false);
        if (bubble != null) detach();
    }

    void onPermissions(int code) {
        if (code == P_SESSION) next();
        if (code == P_CAMERA && camera != null) allow(camera);
        if (code == P_AGENDA) js("window.clintAgendaOk(" + has(Manifest.permission.READ_CALENDAR) + ")");
    }

    void onResult(int code, int result, Intent data) {
        if (code == R_OVERLAY) next();
        if (code == R_FILE && files != null) {
            Uri u = result == Activity.RESULT_OK && data != null ? data.getData() : null;
            files.onReceiveValue(u == null ? null : new Uri[]{u});
            files = null;
        }
        if ((code == R_TREE || code == R_DOC) && result == Activity.RESULT_OK && data != null && data.getData() != null) {
            js("window.clintDocs&&window.clintDocs(" + JSONObject.quote(docs().keep(data.getData(), code == R_TREE)) + ")");
        }
        if (code == R_SCREEN) {
            ClintService s = svc;
            if (result != Activity.RESULT_OK || data == null || s == null) {
                ready(false, "Partage d'écran annulé.");
                return;
            }
            try {
                s.startScreen(result, data);
                ready(true, null);
            } catch (RuntimeException e) {
                Log.e(TAG, "partage impossible", e);
                ready(false, "Partage d'écran impossible : " + e.getMessage());
            }
        }
    }

    // ---------------------------------------------------------------- fichier partagé vers Clint

    private final Map<Integer, String> results = new ConcurrentHashMap<>();
    private Dossier docs;

    private synchronized Dossier docs() {
        if (docs == null) docs = new Dossier(app);
        return docs;
    }

    private interface Work { String run() throws Exception; }

    /** Lecture hors du fil de la page : un fichier en ligne peut mettre plusieurs secondes à arriver. */
    private void work(int n, Work w) {
        new Thread(() -> {
            String r;
            try {
                r = w.run();
            } catch (Exception e) {
                Log.w(TAG, "tableaux", e);
                r = "{\"erreur\":\"Lecture impossible.\"}";
            }
            results.put(n, r);
            main.post(() -> js("window.clintDoc&&window.clintDoc(" + n + ")"));
        }).start();
    }

    private void choose(boolean folder) {
        if (act == null) return;
        Intent i = folder ? new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        if (folder) i.putExtra(DocumentsContract.EXTRA_INITIAL_URI, DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Documents"));
        try {
            act.startActivityForResult(i, folder ? R_TREE : R_DOC);
        } catch (ActivityNotFoundException e) {
            toast("Aucun sélecteur de fichiers sur ce téléphone.");
        }
    }

    private String shared;
    private volatile boolean wanted;

    /** Geste de lancement. Rend false s'il faut d'abord ouvrir l'écran de Clint. */
    boolean talk() {
        wanted = true;
        if (!active || web == null) return false;
        deliver();
        return true;
    }

    /** Appelé aussi quand l'écran est ouvert : Android refuse de démarrer le micro avant. */
    void deliver() { if (wanted) js("window.clintTalk&&window.clintTalk()"); }


    void receive(Intent i) {
        if (i == null) return;
        Uri u = Intent.ACTION_VIEW.equals(i.getAction()) ? i.getData()
                : Intent.ACTION_SEND.equals(i.getAction()) ? (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM) : null;
        if (u == null) return;
        new Thread(() -> {
            String r = Outils.read(app, u);
            synchronized (this) { shared = r; }
            // Si la page n'est pas encore prête, elle viendra le chercher à son ouverture.
            main.post(() -> js("window.clintFile&&window.clintFile()"));
        }).start();
    }

    private synchronized String takeShared() {
        String r = shared;
        shared = null;
        return r == null ? "" : r;
    }

    // ---------------------------------------------------------------- appelé par la page

    private final class Bridge {
        @JavascriptInterface public void prepare(String k) {
            main.post(() -> {
                if (active) stopSession();
                kind = "app".equals(k) ? "app" : "talk";
                next();
            });
        }

        @JavascriptInterface public void stop() { main.post(Hub.this::stopSession); }

        @JavascriptInterface public void leave() { main.post(() -> goAway(0)); }

        @JavascriptInterface public void open() {
            main.post(() -> app.startActivity(new Intent(app, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)));
        }

        @JavascriptInterface public void size(boolean open) { main.post(() -> resize(open)); }

        @JavascriptInterface public void toast(String t) { main.post(() -> Hub.this.toast(t)); }

        // Outils : chacun rend "" si tout va bien, sinon le message d'erreur. La page ne les appelle qu'après validation.
        @JavascriptInterface public String save(String name, String mime, String b64) { return Outils.save(app, name, mime, b64); }

        @JavascriptInterface public String mail(String uri) { return Outils.mail(app, uri); }

        @JavascriptInterface public String share(String text, String pkg) { return Outils.share(app, text, pkg); }

        @JavascriptInterface public String event(String title, double from, double to, String place, String notes) {
            return Outils.event(app, title, (long) from, (long) to, place, notes);
        }

        @JavascriptInterface public String docState() { return docs().state(); }

        @JavascriptInterface public void docFolder() { main.post(() -> choose(true)); }

        @JavascriptInterface public void docFile() { main.post(() -> choose(false)); }

        @JavascriptInterface public void docForget() { docs().forget(); }

        @JavascriptInterface public void docList(int n) { work(n, () -> docs().list()); }

        @JavascriptInterface public void docOpen(int n, int i) { work(n, () -> docs().open(i)); }

        @JavascriptInterface public String docResult(int n) {
            String r = results.remove(n);
            return r == null ? "" : r;
        }

        @JavascriptInterface public boolean wanted() {
            boolean w = wanted;
            wanted = false;
            return w;
        }

        @JavascriptInterface public void paused(boolean on) {
            main.post(() -> {
                if (svc != null) svc.paused(on);
                if (web != null) web.setKeepScreenOn(active && !on);
            });
        }

        @JavascriptInterface public void assistant() { Outils.assistant(app); }

        @JavascriptInterface public void tile() { main.post(() -> Outils.tile(app)); }

        @JavascriptInterface public String shared() { return takeShared(); }

        @JavascriptInterface public void permissions() { Outils.permissions(app); }

        @JavascriptInterface public String apps() { return Outils.apps(app); }

        @JavascriptInterface public String launch(String pkg) { return Outils.launch(app, pkg); }

        @JavascriptInterface public String agenda(double from, double to) { return Outils.agenda(app, (long) from, (long) to); }

        @JavascriptInterface public void agendaAllow() {
            main.post(() -> {
                if (has(Manifest.permission.READ_CALENDAR)) js("window.clintAgendaOk(true)");
                else if (act != null) act.requestPermissions(new String[]{Manifest.permission.READ_CALENDAR}, P_AGENDA);
            });
        }

        @JavascriptInterface public String frame() {
            ClintService s = svc;
            return s == null ? "" : s.frame();
        }
    }
}

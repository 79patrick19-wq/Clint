package fr.clint.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/** Garde le micro actif et capture l'écran pendant une session, avec une notification toujours visible. */
public class ClintService extends Service {
    private static final int ID = 1, MAX = 1600;
    private static final String CANAL = "session", STOP = "fr.clint.app.STOP";

    private final Object lock = new Object();
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private int w, h;
    private String last = "";
    private boolean finished;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int f, int id) {
        if (i != null && STOP.equals(i.getAction())) {
            Hub.get(this).stopFromNotification();
            finish();
            return START_NOT_STICKY;
        }
        try {
            foreground(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, "Clint t'écoute");
        } catch (RuntimeException e) {
            Log.e(Hub.TAG, "service refusé", e);
            Hub.get(this).serviceFailed("Android a refusé de garder Clint actif : " + e.getMessage());
            stopSelf();
            return START_NOT_STICKY;
        }
        Hub.get(this).serviceReady(this);
        return START_NOT_STICKY;
    }

    private String title;

    /** Tient la notification à jour. Un nouveau démarrage au premier plan serait refusé quand Clint est en bulle. */
    void paused(boolean on) {
        if (finished) return;
        String t = !on ? title : projection == null ? "Clint en pause, micro coupé" : "Micro coupé, Clint voit ton écran";
        getSystemService(NotificationManager.class).notify(ID, notification(t));
    }

    private void foreground(int types, String text) {
        title = text;
        startForeground(ID, notification(text), types);
    }

    private Notification notification(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CANAL, "Session en cours", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, ClintService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CANAL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(text)
                .setContentText("Touche pour ouvrir Clint")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_notif), "Arrêter", stop).build())
                .build();
    }

    void startScreen(int result, Intent data) {
        // Ordre imposé depuis Android 14 : service déclaré « projection », puis projection, puis écran virtuel.
        foreground(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION, "Clint t'écoute et voit ton écran");
        projection = getSystemService(MediaProjectionManager.class).getMediaProjection(result, data);
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() {
                if (!finished) Hub.get(ClintService.this).screenLost();
            }

            @Override public void onCapturedContentResize(int cw, int ch) { fit(cw, ch); }
        }, new Handler(Looper.getMainLooper()));
        Rect r = ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getMaximumWindowMetrics().getBounds();
        synchronized (lock) {
            scale(r.width(), r.height());
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            display = projection.createVirtualDisplay("Clint", w, h, getResources().getConfiguration().densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, null);
        }
    }

    private void scale(int cw, int ch) {
        float k = Math.min(1f, (float) MAX / Math.max(cw, ch));
        w = Math.max(2, Math.round(cw * k) & ~1);
        h = Math.max(2, Math.round(ch * k) & ~1);
    }

    /** Écran tourné, ou appli partagée redimensionnée. */
    private void fit(int cw, int ch) {
        if (cw <= 0 || ch <= 0) return;
        synchronized (lock) {
            if (display == null) return;
            int ow = w, oh = h;
            scale(cw, ch);
            if (w == ow && h == oh) return;
            ImageReader old = reader;
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            display.resize(w, h, getResources().getConfiguration().densityDpi);
            display.setSurface(reader.getSurface());
            old.close();
        }
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (Build.VERSION.SDK_INT >= 34) return; // onCapturedContentResize s'en charge
        Rect r = ((WindowManager) getSystemService(Context.WINDOW_SERVICE)).getMaximumWindowMetrics().getBounds();
        fit(r.width(), r.height());
    }

    /** Dernière image de l'écran en JPEG base64. Android n'en fournit une nouvelle que si l'écran a changé. */
    String frame() {
        synchronized (lock) {
            if (reader == null) return "";
            try (Image im = reader.acquireLatestImage()) {
                if (im == null) return last;
                Image.Plane p = im.getPlanes()[0];
                ByteBuffer b = p.getBuffer();
                int iw = im.getWidth(), ih = im.getHeight(), full = p.getRowStride() / p.getPixelStride();
                Bitmap bmp = Bitmap.createBitmap(full, ih, Bitmap.Config.ARGB_8888);
                bmp.copyPixelsFromBuffer(b);
                Bitmap cut = full == iw ? bmp : Bitmap.createBitmap(bmp, 0, 0, iw, ih);
                // La bulle est animée : sans ce carré uni, Clint croirait que l'écran change sans arrêt.
                Rect hide = Hub.get(this).bubbleArea();
                if (hide != null) {
                    float k = (float) iw / Hub.get(this).screenWidth();
                    Paint gray = new Paint();
                    gray.setColor(Color.GRAY);
                    new Canvas(cut).drawRect(hide.left * k, hide.top * k, hide.right * k, hide.bottom * k, gray);
                }
                ByteArrayOutputStream o = new ByteArrayOutputStream(200_000);
                cut.compress(Bitmap.CompressFormat.JPEG, 80, o);
                if (cut != bmp) cut.recycle();
                bmp.recycle();
                last = Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
            } catch (RuntimeException e) {
                Log.w(Hub.TAG, "image perdue", e);
            }
            return last;
        }
    }

    void finish() {
        if (finished) return;
        finished = true;
        synchronized (lock) {
            if (display != null) display.release();
            display = null;
            if (reader != null) reader.close();
            reader = null;
            last = "";
        }
        if (projection != null) projection.stop();
        projection = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        finish();
        super.onDestroy();
    }
}

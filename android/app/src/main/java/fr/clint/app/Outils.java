package fr.clint.app;

import android.app.StatusBarManager;
import android.content.ComponentName;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.widget.Toast;
import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.Cursor;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Passerelles vers le téléphone. Aucune n'envoie, n'efface ni ne modifie quoi que ce soit d'existant. */
final class Outils {
    private Outils() { }

    private static String start(Context c, Intent i, String missing) {
        try {
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return "";
        } catch (RuntimeException e) {
            Log.w(Hub.TAG, "ouverture impossible", e);
            return missing;
        }
    }

    /** Crée un nouveau fichier dans Téléchargements, puis propose de l'ouvrir. N'écrase jamais un fichier. */
    static String save(Context c, String name, String mime, String b64) {
        ContentResolver r = c.getContentResolver();
        Uri u = null;
        try {
            byte[] data = Base64.decode(b64, Base64.DEFAULT);
            ContentValues v = new ContentValues();
            v.put(MediaStore.MediaColumns.DISPLAY_NAME, name.replaceAll("[/\\\\]", " "));
            v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            v.put(MediaStore.MediaColumns.IS_PENDING, 1);
            u = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (u == null) return "Enregistrement refusé par le téléphone.";
            try (OutputStream o = r.openOutputStream(u)) {
                if (o == null) throw new IOException("écriture impossible");
                o.write(data);
            }
            v.clear();
            v.put(MediaStore.MediaColumns.IS_PENDING, 0);
            r.update(u, v, null, null);
        } catch (IOException | RuntimeException e) {
            Log.e(Hub.TAG, "enregistrement", e);
            if (u != null) r.delete(u, null, null); // seulement le fichier incomplet créé juste au-dessus
            return "Enregistrement impossible : " + e.getMessage();
        }
        // Le fichier est enregistré même si aucune appli ne sait l'ouvrir.
        start(c, new Intent(Intent.ACTION_VIEW).setDataAndType(u, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION), "");
        return "";
    }

    /** Lit un fichier que l'utilisateur vient de partager. Rend {nom, data} ou {erreur}. */
    static String read(Context c, Uri u) {
        JSONObject o = new JSONObject();
        try {
            if (!ContentResolver.SCHEME_CONTENT.equals(u.getScheme())) return o.put("erreur", "Fichier refusé.").toString();
            String name = "Tableau.xlsx";
            try (Cursor q = c.getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (q != null && q.moveToFirst() && !q.isNull(0)) name = q.getString(0);
            } catch (RuntimeException e) {
                Log.w(Hub.TAG, "nom inconnu", e);
            }
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            try (InputStream s = c.getContentResolver().openInputStream(u)) {
                if (s == null) throw new IOException("vide");
                byte[] t = new byte[65536];
                for (int n; (n = s.read(t)) > 0; ) {
                    b.write(t, 0, n);
                    if (b.size() > 10_000_000) return o.put("erreur", "Fichier trop gros : 10 Mo maximum.").toString();
                }
            }
            return o.put("nom", name).put("data", Base64.encodeToString(b.toByteArray(), Base64.NO_WRAP)).toString();
        } catch (IOException | JSONException | RuntimeException e) {
            Log.w(Hub.TAG, "fichier partagé illisible", e);
            return "{\"erreur\":\"Fichier illisible. Télécharge-le sur le téléphone, puis repartage-le.\"}";
        }
    }

    /** Page d'autorisations Xiaomi si elle existe, sinon la fiche de l'appli. */
    static void permissions(Context c) {
        if (!start(c, new Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", c.getPackageName()), "non").isEmpty())
            start(c, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.getPackageName())), "");
    }

    /** Android réserve ce choix à l'utilisateur : on ouvre seulement la bonne page de réglages. */
    static void assistant(Context c) {
        if (!start(c, new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS), "non").isEmpty())
            start(c, new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS), "");
    }

    static void tile(Context c) {
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(c, "Ouvre le volet du haut, touche Modifier et ajoute « Parler à Clint ».", Toast.LENGTH_LONG).show();
            return;
        }
        c.getSystemService(StatusBarManager.class).requestAddTileService(new ComponentName(c, Tuile.class), "Parler à Clint",
                Icon.createWithResource(c, R.drawable.ic_notif), c.getMainExecutor(), r -> {
                    if (r == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED)
                        Toast.makeText(c, "La tuile est déjà dans le volet.", Toast.LENGTH_LONG).show();
                });
    }

    static String mail(Context c, String uri) {
        if (!uri.startsWith("mailto:")) return "Lien refusé.";
        return start(c, new Intent(Intent.ACTION_SENDTO, Uri.parse(uri)), "Aucune messagerie trouvée sur ce téléphone.");
    }

    static String share(Context c, String text, String pkg) {
        return start(c, new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).setPackage(pkg),
                "L'appli Claude n'a pas été trouvée sur ce téléphone.");
    }

    static String event(Context c, String title, long from, long to, String place, String notes) {
        return start(c, new Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, from)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, to)
                .putExtra(CalendarContract.Events.TITLE, title)
                .putExtra(CalendarContract.Events.EVENT_LOCATION, place)
                .putExtra(CalendarContract.Events.DESCRIPTION, notes), "Aucune appli d'agenda trouvée sur ce téléphone.");
    }

    static String apps(Context c) {
        JSONArray a = new JSONArray();
        PackageManager pm = c.getPackageManager();
        try {
            for (ResolveInfo i : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0))
                a.put(new JSONObject().put("nom", i.loadLabel(pm).toString()).put("id", i.activityInfo.packageName));
        } catch (JSONException e) {
            Log.w(Hub.TAG, "applis", e);
        }
        return a.toString();
    }

    static String launch(Context c, String pkg) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage(pkg);
        return i == null ? "Cette appli ne peut pas être ouverte." : start(c, i, "Ouverture refusée par le téléphone.");
    }

    /** Rendez-vous des seuls comptes Google : les agendas professionnels Microsoft restent hors de portée. */
    static String agenda(Context c, long from, long to) {
        try {
            if (c.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED)
                return new JSONObject().put("erreur", "Accès à l'agenda non autorisé.").toString();
            Uri.Builder b = CalendarContract.Instances.CONTENT_URI.buildUpon();
            ContentUris.appendId(b, from);
            ContentUris.appendId(b, to);
            JSONArray a = new JSONArray();
            try (Cursor q = c.getContentResolver().query(b.build(),
                    new String[]{CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION},
                    CalendarContract.Calendars.ACCOUNT_TYPE + "=? AND " + CalendarContract.Calendars.VISIBLE + "=1",
                    new String[]{"com.google"}, CalendarContract.Instances.BEGIN + " ASC")) {
                while (q != null && q.moveToNext() && a.length() < 60)
                    a.put(new JSONObject().put("titre", q.isNull(0) ? "(sans titre)" : q.getString(0)).put("debut", q.getLong(1))
                            .put("fin", q.getLong(2)).put("journee", q.getInt(3) == 1).put("lieu", q.isNull(4) ? "" : q.getString(4)));
            }
            return a.toString();
        } catch (JSONException | RuntimeException e) {
            Log.w(Hub.TAG, "agenda", e);
            return "{\"erreur\":\"Agenda illisible.\"}";
        }
    }
}

package fr.clint.app;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Tableaux confiés à Clint : un dossier et des fichiers choisis par l'utilisateur dans le sélecteur d'Android.
 * Accès en lecture seule, limité à ces choix par le système. La page ne reçoit que des numéros, jamais d'adresse de fichier.
 */
final class Dossier {
    private static final String TREE = "dossier", DOCS = "fichiers";
    private static final int MAX = 400, PROFONDEUR = 3;

    private final Context c;
    private final SharedPreferences p;
    private List<Uri> listed = new ArrayList<>();

    Dossier(Context c) {
        this.c = c;
        p = c.getSharedPreferences("tableaux", Context.MODE_PRIVATE);
    }

    private Set<String> docs() { return new HashSet<>(p.getStringSet(DOCS, new HashSet<>())); }

    private boolean allowed(String u) {
        for (UriPermission x : c.getContentResolver().getPersistedUriPermissions())
            if (x.isReadPermission() && x.getUri().toString().equals(u)) return true;
        return false;
    }

    private void release(String u) {
        try {
            c.getContentResolver().releasePersistableUriPermission(Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) {
            Log.w(Hub.TAG, "accès déjà rendu");
        }
    }

    /** Rend "" si l'accès est gardé, sinon le message à afficher. */
    String keep(Uri u, boolean folder) {
        try {
            c.getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) {
            Log.w(Hub.TAG, "accès non durable", e);
            return "Cette application de stockage ne permet pas de garder l'accès. Copie le fichier dans un dossier du téléphone.";
        }
        String s = u.toString();
        if (folder) {
            String old = p.getString(TREE, null);
            if (old != null && !old.equals(s)) release(old);
            p.edit().putString(TREE, s).apply();
        } else {
            Set<String> d = docs();
            d.add(s);
            p.edit().putStringSet(DOCS, d).apply();
        }
        return "";
    }

    synchronized void forget() {
        String t = p.getString(TREE, null);
        if (t != null) release(t);
        for (String d : docs()) release(d);
        p.edit().clear().apply();
        listed = new ArrayList<>();
    }

    String state() {
        try {
            String t = p.getString(TREE, null), name = "";
            if (t != null && allowed(t)) {
                String id = DocumentsContract.getTreeDocumentId(Uri.parse(t));
                name = id.substring(Math.max(id.lastIndexOf('/'), id.lastIndexOf(':')) + 1);
                if (name.isEmpty()) name = "choisi";
            }
            int n = 0;
            for (String d : docs()) if (allowed(d)) n++;
            return new JSONObject().put("ok", !name.isEmpty() || n > 0).put("dossier", name).put("fichiers", n).toString();
        } catch (JSONException | RuntimeException e) {
            return "{\"ok\":false}";
        }
    }

    private static boolean table(String n) { return n != null && !n.startsWith("~$") && n.toLowerCase().matches(".*\\.(xlsx|xlsm|xls|csv)"); }

    synchronized String list() throws JSONException {
        List<Uri> found = new ArrayList<>();
        JSONArray out = new JSONArray();
        String t = p.getString(TREE, null), problem = "";
        if (t != null && allowed(t)) {
            Uri tree = Uri.parse(t);
            try {
                walk(tree, DocumentsContract.getTreeDocumentId(tree), "", 0, found, out);
            } catch (RuntimeException e) {
                Log.w(Hub.TAG, "dossier illisible", e);
                problem = "Le dossier choisi est introuvable ou inaccessible. Choisis-le à nouveau dans Réglages, Mes tableaux.";
            }
        }
        for (String d : docs()) {
            if (!allowed(d)) continue;
            Uri u = Uri.parse(d);
            try (Cursor q = c.getContentResolver().query(u, new String[]{Document.COLUMN_DISPLAY_NAME, Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
                if (q != null && q.moveToFirst()) add(u, q.getString(0), q.isNull(1) ? 0 : q.getLong(1), "", found, out);
            } catch (RuntimeException e) {
                Log.w(Hub.TAG, "fichier mémorisé introuvable", e);
            }
        }
        if (out.length() == 0 && !problem.isEmpty()) return new JSONObject().put("erreur", problem).toString();
        listed = found;
        return new JSONObject().put("fichiers", out).toString();
    }

    private void add(Uri u, String name, long date, String dir, List<Uri> found, JSONArray out) throws JSONException {
        if (!table(name) || found.size() >= MAX) return;
        out.put(new JSONObject().put("id", found.size()).put("nom", name).put("date", date).put("dossier", dir));
        found.add(u);
    }

    private void walk(Uri tree, String id, String dir, int depth, List<Uri> found, JSONArray out) throws JSONException {
        ContentResolver r = c.getContentResolver();
        List<String[]> sub = new ArrayList<>();
        try (Cursor q = r.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), new String[]{Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
            while (q != null && q.moveToNext()) {
                String k = q.getString(0), n = q.getString(1);
                if (Document.MIME_TYPE_DIR.equals(q.getString(2))) sub.add(new String[]{k, n});
                else add(DocumentsContract.buildDocumentUriUsingTree(tree, k), n, q.isNull(3) ? 0 : q.getLong(3), dir, found, out);
            }
        }
        if (depth < PROFONDEUR) for (String[] s : sub) if (found.size() < MAX) walk(tree, s[0], s[1], depth + 1, found, out);
    }

    /** Ouvre un fichier de la dernière liste : la page ne peut rien demander d'autre. */
    String open(int i) {
        Uri u;
        synchronized (this) {
            if (i < 0 || i >= listed.size()) return "{\"erreur\":\"Fichier inconnu.\"}";
            u = listed.get(i);
        }
        return Outils.read(c, u);
    }
}

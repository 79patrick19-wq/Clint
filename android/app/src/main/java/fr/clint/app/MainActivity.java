package fr.clint.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.FrameLayout;

/** Écran principal : affiche la page de Clint quand l'appli est au premier plan. */
public class MainActivity extends Activity {
    FrameLayout root;
    boolean resumed;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(Hub.FOND);
        setContentView(root);
        // Pas de second envoi quand Android recrée l'écran ou le rouvre depuis les applis récentes.
        if (b == null && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) Hub.get(this).receive(getIntent());
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        Hub.get(this).receive(i);
    }

    @Override protected void onStart() {
        super.onStart();
        Hub.get(this).attach(this);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        Hub.get(this).attach(this);
        Hub.get(this).deliver();
    }

    /** onStop arrive plusieurs secondes trop tard, car l'animation de la page occupe l'appli. */
    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        Hub.get(this).leaveActivity(this);
    }

    @Override protected void onStop() {
        super.onStop();
        Hub.get(this).leaveActivity(this);
    }

    @Override protected void onDestroy() {
        Hub.get(this).forget(this);
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        moveTaskToBack(true);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        Hub.get(this).onPermissions(code);
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        Hub.get(this).onResult(code, result, data);
    }
}

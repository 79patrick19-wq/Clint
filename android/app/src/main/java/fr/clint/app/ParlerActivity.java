package fr.clint.app;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/** Passage invisible : lance la discussion, ou réveille Clint sans quitter l'appli en cours. */
public class ParlerActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!Hub.get(this).talk()) startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish();
    }
}

package com.dropmerge.game;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;

/** Single-activity host for the DROP &amp; MERGE game surface. */
public class MainActivity extends Activity {
    private GameView view;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // The manifest theme is already NoActionBar, so no requestWindowFeature
        // is needed (calling it can conflict with some decor themes).
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        view = new GameView(this);
        setContentView(view);
        // Edge-to-edge look — best effort, never fatal.
        try {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        } catch (Throwable ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        if (view != null) view.onResume();           // restart the frame loop
    }

    @Override protected void onPause() {
        if (view != null) view.onPause();             // stop the loop + flush prefs
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (view != null) view.onDestroy();           // release audio thread
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        // Back returns to the menu from gameplay/overlays; only exits from menu.
        if (view != null && view.onBack()) return;
        super.onBackPressed();
    }
}

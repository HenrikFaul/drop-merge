package com.dropmerge.game;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

/** Single-activity host for the DROP &amp; MERGE game surface. */
public class MainActivity extends Activity {
    private GameView view;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        getWindow().setFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // Draw behind the status bar for an edge-to-edge look.
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        view = new GameView(this);
        setContentView(view);
    }

    @Override
    public void onBackPressed() {
        // Back returns to the menu from gameplay/game-over; only exits from menu.
        if (view != null && view.onBack()) return;
        super.onBackPressed();
    }
}

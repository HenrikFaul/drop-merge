package com.dropmerge.game;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.PrintWriter;
import java.io.StringWriter;

/** Single-activity host for the DROP &amp; MERGE game surface. */
public class MainActivity extends Activity {
    private GameView view;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            getWindow().setFlags(
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            view = new GameView(this);
            setContentView(view);
            try {
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
            } catch (Throwable ignored) { }
        } catch (Throwable t) {
            showError(t);            // surface the fault instead of force-closing
        }
    }

    /** Last-resort in-process error display (covers faults inside onCreate). */
    private void showError(Throwable t) {
        try {
            StringWriter sw = new StringWriter();
            t.printStackTrace(new PrintWriter(sw));
            ScrollView scroll = new ScrollView(this);
            scroll.setBackgroundColor(0xFF12152B);
            TextView tv = new TextView(this);
            tv.setText("DROP & MERGE — startup error\n\n" + t + "\n\n" + sw);
            tv.setTextColor(Color.WHITE);
            tv.setTextSize(11f);
            tv.setTextIsSelectable(true);
            int p = (int) (16 * getResources().getDisplayMetrics().density);
            tv.setPadding(p, p * 3, p, p);
            scroll.addView(tv);
            setContentView(scroll);
        } catch (Throwable ignored) {
            throw new RuntimeException(t);   // let the global handler take it
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (view != null) try { view.onResume(); } catch (Throwable ignored) { }
    }

    @Override protected void onPause() {
        if (view != null) try { view.onPause(); } catch (Throwable ignored) { }
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (view != null) try { view.onDestroy(); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (view != null && view.onBack()) return;
        super.onBackPressed();
    }
}

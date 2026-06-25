package com.dropmerge.game;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.ScrollView;
import android.widget.TextView;

/** Minimal, dependency-free screen that shows a crash stack trace on-device. */
public class CrashActivity extends Activity {
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String trace = null;
        try { if (getIntent() != null) trace = getIntent().getStringExtra("trace"); } catch (Throwable ignored) { }
        if (trace == null) trace = "No trace available.";

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF12152B);

        TextView tv = new TextView(this);
        tv.setText(trace);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(11f);
        tv.setTextIsSelectable(true);
        tv.setGravity(Gravity.TOP);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad * 3, pad, pad);

        scroll.addView(tv);
        setContentView(scroll);
    }
}

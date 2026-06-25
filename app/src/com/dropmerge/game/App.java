package com.dropmerge.game;

import android.app.Application;
import android.content.Intent;
import android.os.Build;

import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * Installs an app-wide uncaught-exception handler that shows the full stack
 * trace on screen (via {@link CrashActivity}) instead of the system
 * "keeps stopping" dialog. This makes startup crashes diagnosable on-device.
 * Runs before any Activity, so it also catches class-load/verify errors and
 * faults during theme application.
 */
public class App extends Application {

    @Override public void onCreate() {
        super.onCreate();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread thread, Throwable ex) {
                try {
                    StringWriter sw = new StringWriter();
                    ex.printStackTrace(new PrintWriter(sw));
                    String report = "DROP & MERGE crashed\n"
                            + "Device: " + Build.MANUFACTURER + " " + Build.MODEL
                            + "  Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                            + "Thread: " + thread.getName() + "\n\n"
                            + ex + "\n\n" + sw;
                    Intent i = new Intent(App.this, CrashActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    i.putExtra("trace", report);
                    startActivity(i);
                } catch (Throwable ignored) {
                    if (previous != null) { try { previous.uncaughtException(thread, ex); } catch (Throwable t2) { } }
                }
                try { android.os.Process.killProcess(android.os.Process.myPid()); } catch (Throwable ignored) { }
                System.exit(10);
            }
        });
    }
}

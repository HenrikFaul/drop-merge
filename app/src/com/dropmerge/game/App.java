package com.dropmerge.game;

import android.app.Application;
import android.content.Intent;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;

/**
 * App-wide crash reporting so a startup fault is diagnosable on-device instead
 * of the bare system "keeps stopping" dialog.
 *
 * The trace is first PERSISTED to a file (survives background-activity-launch
 * restrictions on Android 10+ and is shown by {@link MainActivity} on the next
 * launch), then we best-effort open {@link CrashActivity} for an immediate view.
 * The handler is installed only in the main process to avoid a crash-loop in the
 * separate :crash process.
 */
public class App extends Application {

    static final String CRASH_FILE = "last_crash.txt";

    @Override public void onCreate() {
        super.onCreate();
        if (isCrashProcess()) return;          // never install the handler in :crash

        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread thread, Throwable ex) {
                String report = format(thread, ex);
                try {                                                 // 1) persist (BAL-proof)
                    File f = new File(getFilesDir(), CRASH_FILE);
                    FileOutputStream os = new FileOutputStream(f);
                    os.write(report.getBytes("UTF-8"));
                    os.close();
                } catch (Throwable ignored) { }
                try {                                                 // 2) best-effort immediate view
                    Intent i = new Intent(App.this, CrashActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    i.putExtra("trace", report);
                    startActivity(i);
                } catch (Throwable ignored) { }
                try { android.os.Process.killProcess(android.os.Process.myPid()); } catch (Throwable ignored) { }
                System.exit(10);
            }
        });
    }

    private String format(Thread thread, Throwable ex) {
        StringWriter sw = new StringWriter();
        ex.printStackTrace(new PrintWriter(sw));
        return "DROP & MERGE crashed\n"
                + "Device: " + Build.MANUFACTURER + " " + Build.MODEL
                + "  Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "Thread: " + thread.getName() + "\n\n"
                + ex + "\n\n" + sw;
    }

    private boolean isCrashProcess() {
        String name = null;
        try {
            if (Build.VERSION.SDK_INT >= 28) name = getProcessName();
            else name = readCmdline();
        } catch (Throwable ignored) { }
        return name != null && name.endsWith(":crash");
    }

    private String readCmdline() {
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/self/cmdline"));
            String line = r.readLine();
            r.close();
            if (line != null) {
                int nul = line.indexOf('\0');
                return nul >= 0 ? line.substring(0, nul) : line.trim();
            }
        } catch (Throwable ignored) { }
        return null;
    }
}

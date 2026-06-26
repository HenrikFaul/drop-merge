package com.dropmerge.game;

import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import android.os.HandlerThread;

/**
 * Tiny, fully best-effort sound effects synthesized at runtime with AudioTrack —
 * no asset files, no resources. Every call is wrapped so audio can NEVER crash
 * or stall the UI: tones are generated and played on a dedicated background
 * thread, and any failure silently disables sound.
 */
final class Sfx {
    private static final int RATE = 22050;
    private final HandlerThread thread;
    private final Handler handler;
    private boolean enabled;

    Sfx() {
        HandlerThread t = null;
        Handler h = null;
        boolean ok = false;
        try {
            t = new HandlerThread("dropmerge-sfx");
            t.start();
            h = new Handler(t.getLooper());
            ok = true;
        } catch (Throwable ignored) {
            ok = false;
        }
        thread = t;
        handler = h;
        enabled = ok;
    }

    void setEnabled(boolean e) { enabled = e; }
    boolean isEnabled() { return enabled; }

    void drop()            { tone(196f, 60, 0.22f, 0); }
    void merge(int combo)  { tone(294f * (float) Math.pow(2.0, Math.min(combo, 14) / 12.0), 85, 0.3f, 0); }
    void levelComplete()   { tone(523f, 120, 0.35f, 0); tone(659f, 120, 0.35f, 110); tone(784f, 200, 0.35f, 220); }
    void gameOver()        { tone(392f, 160, 0.3f, 0); tone(294f, 200, 0.3f, 160); tone(196f, 320, 0.3f, 360); }
    void button()          { tone(440f, 45, 0.18f, 0); }

    private void tone(final float freq, final int ms, final float vol, int delayMs) {
        if (!enabled || handler == null) return;
        try {
            handler.postDelayed(new Runnable() {
                @Override public void run() { synth(freq, ms, vol); }
            }, delayMs);
        } catch (Throwable ignored) { }
    }

    private void synth(float freq, int ms, float vol) {
        AudioTrack track = null;
        try {
            int n = (int) (RATE * ms / 1000f);
            if (n < 1) return;
            short[] buf = new short[n];
            double w = 2 * Math.PI * freq / RATE;
            double attack = RATE * 0.005, release = RATE * 0.04;
            for (int i = 0; i < n; i++) {
                double env = Math.min(1.0, i / attack) * Math.min(1.0, (n - i) / release);
                buf[i] = (short) (Math.sin(w * i) * env * vol * Short.MAX_VALUE);
            }
            int bytes = n * 2;
            track = new AudioTrack(AudioManager.STREAM_MUSIC, RATE,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(bytes, 1024), AudioTrack.MODE_STATIC);
            track.write(buf, 0, n);
            track.play();
            Thread.sleep(ms + 50L);   // on the sfx thread only — serialises tones
        } catch (Throwable ignored) {
        } finally {
            try { if (track != null) { track.stop(); track.release(); } } catch (Throwable ignored) { }
        }
    }

    void release() {
        try { if (thread != null) thread.quit(); } catch (Throwable ignored) { }
    }
}

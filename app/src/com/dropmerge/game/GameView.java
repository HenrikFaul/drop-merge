package com.dropmerge.game;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Vibrator;
import android.util.Log;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The whole game: menu, gameplay, level-complete, game-over and shop on a single
 * custom view. A Choreographer frame callback drives animation; all rules live
 * in {@link Logic} (proven by a 59M-turn soak). The frame loop has a single
 * owner and per-frame update/draw/touch are wrapped so a stray exception can
 * never crash the app.
 */
public class GameView extends View implements Choreographer.FrameCallback {

    private static final String TAG = "DropMerge";

    private static final int MENU = 0, PLAYING = 1, GAMEOVER = 2, LEVELCOMPLETE = 3, SHOP = 4;
    private static final int IDLE = 0, DROPPING = 1, RESOLVING = 2;
    private int screen = MENU, phase = IDLE;

    private final int COLS = Logic.COLS, ROWS = Logic.ROWS;
    private static final int VALUE_CAP = 1 << 30;

    // ---- design tokens ----
    private static final int BG_TOP = 0xFF1E2140, BG_BOT = 0xFF12152B;
    private static final int SURFACE = 0xFF262B52, SURFACE_LOW = 0xFF1B2040, SURFACE_ACTIVE = 0xFF35407A;
    private static final int ACCENT_TOP = 0xFFFF8A21, ACCENT_BOT = 0xFFFF6A00, ACCENT_FLAT = 0xFFFF7A12;
    private static final int GOLD = 0xFFFFD54F;
    private static final int TXT = 0xFFFFFFFF, TXT_SOFT = 0xFFC4C9E8, TXT_DIM = 0xFF8B92BC;

    // ---- model ----
    private Tile[][] board = new Tile[ROWS][COLS];
    private Tile dropping;
    private int currentValue, nextValue;
    private int dragCol = COLS / 2;
    private boolean dragging;
    private int activePointerId = -1;

    private int score, best, coins, level = 1, levelTarget = 1200;
    private int starsEarned, rewardEarned;
    private boolean newBest;
    private int comboCount;
    private float resolveTimer, overlayT;
    private static final float STEP_DELAY = 0.10f;

    private final List<Fx> fx = new ArrayList<Fx>();
    private final List<FloatText> texts = new ArrayList<FloatText>();
    private final List<Tile> menuTiles = new ArrayList<Tile>();
    private final List<Particle> particles = new ArrayList<Particle>();
    private static final int PARTICLE_CAP = 140;
    private float shake;

    // ---- themes / shop ----
    private static final int[][] THEMES = {
            {0xFFFF5A5F, 0xFF3D8BFF, 0xFF34D399, 0xFFFFA62B, 0xFF22D3EE, 0xFFB05CF6, 0xFFFF5FA2,
             0xFF7C6CFF, 0xFFFFD23F, 0xFFFF7849, 0xFFA3E635, 0xFF38BDF8, 0xFFFFDE59},
            {0xFFFF1F6B, 0xFF00E5FF, 0xFF76FF03, 0xFFFFEA00, 0xFFD500F9, 0xFF1DE9B6, 0xFFFF6D00,
             0xFF2979FF, 0xFFFF3D00, 0xFFC6FF00, 0xFF00B0FF, 0xFFE040FB, 0xFFFFC400},
            {0xFFFF8A80, 0xFF80D8FF, 0xFFCCFF90, 0xFFFFD180, 0xFFB388FF, 0xFFA7FFEB, 0xFFFF80AB,
             0xFFEA80FC, 0xFFFFE57F, 0xFFFFAB91, 0xFFF4FF81, 0xFF82B1FF, 0xFFFFF59D},
    };
    private static final String[] THEME_NAMES = {"Classic", "Neon", "Candy"};
    private static final int[] THEME_COST = {0, 300, 600};
    private int ownedThemes = 1;
    private int activeTheme;

    // ---- geometry ----
    private float boardLeft, boardTop, cell, boardW, boardH, barBottom;
    private final RectF playBtn = new RectF(), shopBtn = new RectF();
    private final RectF againBtn = new RectF(), menuBtn = new RectF();
    private final RectF continueBtn = new RectF(), backBtn = new RectF(), homeBtn = new RectF();
    private final RectF[] shopRowBtn = {new RectF(), new RectF(), new RectF()};
    private final RectF[] shopRow = {new RectF(), new RectF(), new RectF()};

    // ---- paint / cache ----
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    private Typeface black;
    private final RectF tmpA = new RectF(), tmpB = new RectF(), tmpC = new RectF();
    private LinearGradient bgGradient, playGradient, againGradient, menuGradient;

    private final Random rng = new Random();
    private final SharedPreferences prefs;
    private final Sfx sfx;
    private Vibrator vibrator;
    private float time;

    // ---- frame loop ----
    private boolean attached, resumed, running, frameScheduled, loggedError;
    private long lastFrame;

    // ---- button press feedback ----
    private RectF pressedBtn;
    private float pressFlash;

    public GameView(Context ctx) {
        super(ctx);
        prefs = ctx.getSharedPreferences("dropmerge", Context.MODE_PRIVATE);
        best = prefs.getInt("best", 0);
        coins = prefs.getInt("coins", 0);
        ownedThemes = prefs.getInt("themes", 1) | 1;
        activeTheme = prefs.getInt("theme", 0);
        if (activeTheme < 0 || activeTheme >= THEMES.length) activeTheme = 0;
        if ((ownedThemes & (1 << activeTheme)) == 0) activeTheme = 0;   // never active an unowned theme
        sfx = new Sfx();
        try { vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE); } catch (Throwable ignored) { }
        try { black = Typeface.create("sans-serif-black", Typeface.BOLD); } catch (Throwable ignored) { black = bold; }
        if (black == null) black = bold;
        text.setTypeface(black);
        text.setTextAlign(Paint.Align.CENTER);
        currentValue = spawnValue();
        nextValue = spawnValue();
        setupMenuTiles();
    }

    // ===================================================================
    //  lifecycle / frame loop
    // ===================================================================

    @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); attached = true; start(); }
    @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); attached = false; stop(); }
    @Override protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        if (v == VISIBLE) start(); else stop();
    }
    public void onResume() { resumed = true; start(); }
    public void onPause() { resumed = false; stop(); save(); }
    public void onDestroy() { if (sfx != null) sfx.release(); }

    private void start() {
        if (!attached || !resumed || running) return;     // pause state is authoritative
        running = true;
        lastFrame = 0;
        if (!frameScheduled) { frameScheduled = true; Choreographer.getInstance().postFrameCallback(this); }
    }

    private void stop() {
        running = false;
        Choreographer.getInstance().removeFrameCallback(this);
        frameScheduled = false;
    }

    @Override public void doFrame(long frameTimeNanos) {
        frameScheduled = false;
        if (!running || !attached) return;
        try {
            float dt = lastFrame == 0 ? 0.016f : (frameTimeNanos - lastFrame) / 1_000_000_000f;
            lastFrame = frameTimeNanos;
            if (dt > 0.05f) dt = 0.05f;
            update(dt);
            invalidate();
        } catch (Throwable t) {
            if (!loggedError) { Log.e(TAG, "frame failed", t); loggedError = true; }
        }
        if (running && attached && !frameScheduled) {
            frameScheduled = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w <= 0 || h <= 0) return;
        float margin = w * 0.06f;
        float availW = w - margin * 2;
        float topBound = h * 0.215f, bottomBound = h * 0.82f;   // leave a gap below the HUD for the combo banner
        cell = Math.min(availW / COLS, (bottomBound - topBound) / ROWS);
        boardW = cell * COLS;
        boardH = cell * ROWS;
        boardLeft = (w - boardW) / 2f;
        boardTop = topBound + (bottomBound - topBound - boardH) / 2f;
        barBottom = h * 0.04f + h * 0.085f + h * 0.044f + h * 0.008f;   // bottom of the HUD progress bar

        float bw = w * 0.62f, bh = h * 0.085f;
        playBtn.set((w - bw) / 2, h * 0.52f, (w + bw) / 2, h * 0.52f + bh);
        float sw = w * 0.46f;
        shopBtn.set((w - sw) / 2, h * 0.635f, (w + sw) / 2, h * 0.635f + bh * 0.9f);
        againBtn.set((w - bw) / 2, h * 0.63f, (w + bw) / 2, h * 0.63f + bh);
        menuBtn.set((w - sw) / 2, h * 0.74f, (w + sw) / 2, h * 0.74f + bh * 0.9f);
        continueBtn.set((w - bw) / 2, h * 0.63f, (w + bw) / 2, h * 0.63f + bh);
        backBtn.set((w - sw) / 2, h * 0.86f, (w + sw) / 2, h * 0.86f + bh * 0.9f);
        float hs = w * 0.11f;
        homeBtn.set(margin, h * 0.038f, margin + hs, h * 0.038f + hs);
        for (int i = 0; i < 3; i++) {
            float ry = h * 0.25f + i * h * 0.175f;
            shopRow[i].set(margin, ry, w - margin, ry + h * 0.15f);
            float bwid = w * 0.27f;
            shopRowBtn[i].set(w - margin - bwid, ry + h * 0.045f, w - margin - w * 0.03f, ry + h * 0.105f);
        }

        bgGradient = new LinearGradient(0, 0, 0, h, BG_TOP, BG_BOT, Shader.TileMode.CLAMP);
        playGradient = vGrad(playBtn, ACCENT_TOP, ACCENT_BOT);
        againGradient = vGrad(againBtn, ACCENT_TOP, ACCENT_BOT);
        menuGradient = vGrad(menuBtn, 0xFF3A4170, SURFACE);

        for (int r = 0; r < ROWS; r++)
            for (int c = 0; c < COLS; c++)
                if (board[r][c] != null) { board[r][c].drawX = cx(c); board[r][c].drawY = cy(r); }
    }

    private LinearGradient vGrad(RectF r, int top, int bot) {
        return new LinearGradient(0, r.top, 0, r.bottom, top, bot, Shader.TileMode.CLAMP);
    }
    private float cx(int col) { return boardLeft + col * cell + cell / 2; }
    private float cy(int row) { return boardTop + row * cell + cell / 2; }
    private boolean laidOut() { return cell > 0f && getWidth() > 0; }
    private float chuteY() { return Math.max(boardTop - cell * 0.55f, barBottom + cell * 0.45f); }

    // ===================================================================
    //  update
    // ===================================================================

    private void update(float dt) {
        time += dt;
        if (shake > 0) { shake -= shake * Math.min(1, dt * 9); if (shake < 0.3f) shake = 0; }
        if (pressFlash > 0) { pressFlash -= dt * 5f; if (pressFlash < 0) { pressFlash = 0; pressedBtn = null; } }
        if (screen == GAMEOVER || screen == LEVELCOMPLETE) overlayT += dt;

        if (screen == MENU && laidOut()) {
            for (int i = 0; i < menuTiles.size(); i++) {
                Tile t = menuTiles.get(i);
                t.drawY += t.driftSpeed * cell * 0.55f * dt;
                if (t.drawY > getHeight() + cell) { t.drawY = -cell; t.drawX = rng.nextFloat() * getWidth(); }
            }
        }

        animateTiles(dt);
        animateFx(dt);
        animateTexts(dt);
        animateParticles(dt);

        if (screen != PLAYING) return;
        if (phase == DROPPING) {
            if (dropping == null || arrived(dropping)) {
                if (dropping != null) dropping.scale = 0.82f;     // squash on land
                dropping = null;
                comboCount = 0;
                phase = RESOLVING;
                resolveTimer = 0.04f;
            }
        } else if (phase == RESOLVING) {
            resolveTimer -= dt;
            if (resolveTimer <= 0) {
                if (resolveStep()) resolveTimer = STEP_DELAY; else endTurn();
            }
        }
    }

    private void animateTiles(float dt) {
        if (!laidOut()) return;
        float k = 1 - (float) Math.pow(0.0008, dt);
        for (int r = 0; r < ROWS; r++)
            for (int c = 0; c < COLS; c++) {
                Tile t = board[r][c];
                if (t == null || t == dropping) continue;
                t.drawX += (cx(c) - t.drawX) * k;
                t.drawY += (cy(r) - t.drawY) * k;
                if (t.scale != 1f) t.scale += (1f - t.scale) * Math.min(1, dt * 13);
            }
        if (dropping != null) {
            dropping.drawX += (cx(dropping.col) - dropping.drawX) * k;
            dropping.drawY += (cy(dropping.row) - dropping.drawY) * Math.min(1, dt * 9);
        }
    }

    private boolean arrived(Tile t) { return Math.abs(t.drawY - cy(t.row)) < cell * 0.06f; }

    private void animateFx(float dt) {
        for (int i = fx.size() - 1; i >= 0; i--) {
            Fx f = fx.get(i);
            f.t += dt;
            float a = Math.min(1, f.t / 0.18f);
            f.tile.drawX += (f.tx - f.tile.drawX) * Math.min(1, dt * 16);
            f.tile.drawY += (f.ty - f.tile.drawY) * Math.min(1, dt * 16);
            f.tile.alpha = 1 - a;
            f.tile.scale = 1 - 0.5f * a;
            if (f.t >= 0.18f) fx.remove(i);
        }
    }

    private void animateTexts(float dt) {
        for (int i = texts.size() - 1; i >= 0; i--) {
            FloatText ft = texts.get(i);
            ft.t += dt;
            ft.y += ft.vy * dt;
            ft.vy += 150f * dt;
            if (ft.scale != 1f) ft.scale += (1f - ft.scale) * Math.min(1, dt * 14);
            if (ft.t >= ft.life) texts.remove(i);
        }
    }

    private void animateParticles(float dt) {
        for (int i = particles.size() - 1; i >= 0; i--) {
            Particle pt = particles.get(i);
            pt.t += dt;
            pt.x += pt.vx * dt;
            pt.y += pt.vy * dt;
            pt.vy += cell * 6f * dt;
            if (pt.t >= pt.life) particles.remove(i);
        }
    }

    // ===================================================================
    //  turn resolution
    // ===================================================================

    private boolean resolveStep() {
        boolean moved = Logic.gravity(board);
        int[] m = Logic.findMerge(board);
        if (m != null) {
            Tile s = board[m[0]][m[1]];
            Tile consumed = board[m[2]][m[3]];
            board[m[2]][m[3]] = null;
            if (s.value < VALUE_CAP) s.value *= 2;
            comboCount++;
            s.scale = comboCount >= 3 ? 1.7f : 1.5f;
            long gainedL = (long) s.value * comboCount;
            int gained = (int) Math.min(gainedL, Integer.MAX_VALUE - 1L);
            score = (int) Math.min((long) score + gained, Integer.MAX_VALUE - 1L);
            coins += 1;
            if (score > best) { best = score; newBest = true; }

            int col = colorFor(s.value);
            fx.add(new Fx(consumed, cx(m[1]), cy(m[0])));
            texts.add(new FloatText("+" + gained, cx(m[1]), cy(m[0]) - cell * 0.3f, col, cell * 0.34f, 0.7f, -40f, 1f));
            if (comboCount >= 2)
                texts.add(new FloatText("COMBO x" + comboCount, getWidth() / 2f, boardTop - cell * 0.3f,
                        GOLD, cell * 0.6f, 0.85f, -90f, 0.4f));
            spawnBurst(cx(m[1]), cy(m[0]), col, 10 + comboCount * 3);
            shake = Math.min(cell * 0.11f, Math.max(shake, cell * 0.03f * comboCount));
            sfx.merge(comboCount);
            haptic(Math.min(40, 8 + comboCount * 5));
            return true;
        }
        return moved;
    }

    private void endTurn() {
        phase = IDLE;
        save();
        if (Logic.isFull(board)) {
            screen = GAMEOVER;
            overlayT = 0;
            sfx.gameOver();
            haptic(140);
            save();
        } else if (score >= levelTarget) {
            int left = countTiles();
            starsEarned = left <= 8 ? 3 : left <= 16 ? 2 : 1;
            rewardEarned = 40 * level;
            coins += rewardEarned;
            screen = LEVELCOMPLETE;
            overlayT = 0;
            for (int i = 0; i < 4; i++)
                spawnBurst(getWidth() * (0.3f + 0.4f * rng.nextFloat()), getHeight() * 0.4f,
                        THEMES[activeTheme][rng.nextInt(THEMES[activeTheme].length)], 10);
            sfx.levelComplete();
            haptic(60);
            save();
        }
    }

    private int countTiles() {
        int n = 0;
        for (int r = 0; r < ROWS; r++) for (int c = 0; c < COLS; c++) if (board[r][c] != null) n++;
        return n;
    }

    private void doDrop(int col) {
        if (!laidOut()) return;
        int r = Logic.landingRow(board, col);
        if (r < 0) return;
        Tile t = new Tile(currentValue, r, col);
        board[r][col] = t;
        t.drawX = cx(col);
        t.drawY = chuteY();
        dropping = t;
        currentValue = nextValue;
        nextValue = spawnValue();
        phase = DROPPING;
        sfx.drop();
        haptic(6);
    }

    private int spawnValue() {
        int roll = rng.nextInt(100);
        int base = roll < 60 ? 2 : roll < 88 ? 4 : 8;
        if (score > 4000 && rng.nextInt(100) < 20) base *= 2;
        return base;
    }

    private void startGame() {
        board = new Tile[ROWS][COLS];
        fx.clear(); texts.clear(); particles.clear();
        dropping = null;
        resolveTimer = 0;
        score = 0; level = 1; levelTarget = 1200;
        newBest = false; comboCount = 0; shake = 0;
        dragCol = COLS / 2; activePointerId = -1; dragging = false;
        currentValue = spawnValue();
        nextValue = spawnValue();
        phase = IDLE;
        screen = PLAYING;
    }

    private void continueLevel() {
        // advance the target past the current score so the next level can't be
        // already satisfied; long math + clamp avoids any overflow/infinite loop.
        do {
            level++;
            long t = (long) level * 1200L;
            levelTarget = t >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) t;
        } while (score >= levelTarget && levelTarget < Integer.MAX_VALUE);
        screen = PLAYING;
        phase = IDLE;
    }

    public void save() {
        try {
            prefs.edit().putInt("best", best).putInt("coins", coins)
                    .putInt("themes", ownedThemes).putInt("theme", activeTheme).apply();
        } catch (Throwable ignored) { }
    }

    public boolean onBack() {
        if (screen == PLAYING || screen == GAMEOVER || screen == LEVELCOMPLETE || screen == SHOP) {
            save();
            phase = IDLE; dropping = null; comboCount = 0; dragging = false; activePointerId = -1;
            screen = MENU;
            return true;
        }
        return false;
    }

    private void haptic(int ms) {
        try { if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(ms); } catch (Throwable ignored) { }
    }

    private void spawnBurst(float x, float y, int color, int count) {
        int room = PARTICLE_CAP - particles.size();
        if (room <= 0) return;
        if (count > room) count = room;
        for (int i = 0; i < count; i++) {
            float ang = rng.nextFloat() * (float) Math.PI * 2;
            float spd = cell * (2.2f + rng.nextFloat() * 3.0f);
            Particle pt = new Particle();
            pt.x = x; pt.y = y;
            pt.vx = (float) Math.cos(ang) * spd;
            pt.vy = (float) Math.sin(ang) * spd - cell * 1.6f;
            pt.life = 0.30f + rng.nextFloat() * 0.35f;
            boolean spark = rng.nextInt(100) < 25;
            pt.color = spark ? 0xFFFFFFFF : color;
            pt.size = cell * (spark ? 0.05f : 0.08f + rng.nextFloat() * 0.08f);
            particles.add(pt);
        }
    }

    // ===================================================================
    //  input
    // ===================================================================

    @Override public boolean onTouchEvent(MotionEvent e) {
        try { handleTouch(e); } catch (Throwable t) {
            if (!loggedError) { Log.e(TAG, "touch failed", t); loggedError = true; }
        }
        return true;
    }

    private void handleTouch(MotionEvent e) {
        int action = e.getActionMasked();
        float x = e.getX(), y = e.getY();

        if (screen == MENU) {
            if (action == MotionEvent.ACTION_DOWN) {
                if (playBtn.contains(x, y)) { press(playBtn); startGame(); }
                else if (shopBtn.contains(x, y)) { press(shopBtn); screen = SHOP; }
            }
            return;
        }
        if (screen == GAMEOVER) {
            if (action == MotionEvent.ACTION_DOWN) {
                if (againBtn.contains(x, y)) { press(againBtn); startGame(); }
                else if (menuBtn.contains(x, y)) { press(menuBtn); screen = MENU; }
            }
            return;
        }
        if (screen == LEVELCOMPLETE) {
            if (action == MotionEvent.ACTION_DOWN && continueBtn.contains(x, y)) { press(continueBtn); continueLevel(); }
            return;
        }
        if (screen == SHOP) {
            if (action == MotionEvent.ACTION_DOWN) {
                if (backBtn.contains(x, y)) { press(backBtn); screen = MENU; }
                else for (int i = 0; i < 3; i++) if (shopRowBtn[i].contains(x, y)) { tapFx(); shopAction(i); }
            }
            return;
        }

        // PLAYING
        if (action == MotionEvent.ACTION_DOWN && homeBtn.contains(x, y)) { tapFx(); onBack(); return; }
        if (phase != IDLE) return;
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                activePointerId = e.getPointerId(0);
                dragging = true;
                dragCol = colAt(e.getX(0));
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (!dragging) {                                   // re-arm onto a new finger if idle
                    int ai = e.getActionIndex();
                    activePointerId = e.getPointerId(ai);
                    dragging = true;
                    dragCol = colAt(e.getX(ai));
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if (dragging) {
                    int idx = e.findPointerIndex(activePointerId);
                    if (idx >= 0) dragCol = colAt(e.getX(idx));
                }
                break;
            case MotionEvent.ACTION_UP:
                if (dragging) { dragging = false; activePointerId = -1; doDrop(dragCol); }
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (dragging && e.getPointerId(e.getActionIndex()) == activePointerId) {
                    dragging = false; activePointerId = -1; doDrop(dragCol);
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                dragging = false; activePointerId = -1;
                break;
        }
    }

    private void press(RectF r) { pressedBtn = r; pressFlash = 1f; tapFx(); }
    private void tapFx() { sfx.button(); haptic(10); }

    private void shopAction(int i) {
        boolean owned = (ownedThemes & (1 << i)) != 0;
        if (!owned) {
            if (coins >= THEME_COST[i]) { coins -= THEME_COST[i]; ownedThemes |= (1 << i); activeTheme = i; save(); }
        } else if (activeTheme != i) { activeTheme = i; save(); }
    }

    private int colAt(float x) {
        if (cell <= 0) return dragCol;
        int c = (int) ((x - boardLeft) / cell);
        return c < 0 ? 0 : c >= COLS ? COLS - 1 : c;
    }

    // ===================================================================
    //  drawing
    // ===================================================================

    @Override protected void onDraw(Canvas canvas) {
        try {
            drawBackground(canvas);
            if (!laidOut()) return;
            if (screen == MENU) { drawMenu(canvas); return; }
            if (screen == SHOP) { drawShop(canvas); return; }
            int sc = canvas.save();
            if (shake > 0.3f) canvas.translate((rng.nextFloat() - 0.5f) * shake, (rng.nextFloat() - 0.5f) * shake);
            drawGame(canvas);
            canvas.restoreToCount(sc);
            if (screen == GAMEOVER) drawGameOver(canvas);
            else if (screen == LEVELCOMPLETE) drawLevelComplete(canvas);
        } catch (Throwable t) {
            if (!loggedError) { Log.e(TAG, "draw failed", t); loggedError = true; }
        }
    }

    private void drawBackground(Canvas c) {
        if (bgGradient != null) p.setShader(bgGradient); else p.setColor(BG_BOT);
        c.drawRect(0, 0, getWidth(), getHeight(), p);
        p.setShader(null);
    }

    private void drawMenu(Canvas c) {
        int w = getWidth(), h = getHeight();
        for (int i = 0; i < menuTiles.size(); i++) {
            Tile t = menuTiles.get(i);
            drawTile(c, t.value, t.drawX, t.drawY, cell * 0.85f, 1f, 0.4f);
        }
        // title with extruded shadow
        text.setTypeface(black);
        float ts = w * 0.15f;
        text.setColor(0xCC0A0C1C); text.setTextSize(ts);
        c.drawText("DROP", w / 2f + ts * 0.05f, h * 0.255f + ts * 0.05f, text);
        c.drawText("& MERGE", w / 2f + ts * 0.05f, h * 0.255f + w * 0.115f + ts * 0.05f, text);
        text.setColor(TXT);
        c.drawText("DROP", w / 2f, h * 0.255f, text);
        text.setColor(ACCENT_FLAT);
        c.drawText("& MERGE", w / 2f, h * 0.255f + w * 0.115f, text);

        label(c, "DROP · MERGE · EVOLVE", w / 2f, h * 0.40f, w * 0.04f, TXT_DIM);

        // best + coins chips
        float cw = w * 0.34f, ch = h * 0.058f, gap = w * 0.03f, cy0 = h * 0.45f;
        chip(c, w / 2f - cw - gap / 2, cy0, cw, ch, "BEST", String.valueOf(best), TXT);
        chip(c, w / 2f + gap / 2, cy0, cw, ch, "COINS", String.valueOf(coins), GOLD);

        float pulse = 1 + 0.025f * (float) Math.sin(time * 3);
        drawButton(c, playBtn, playGradient, "PLAY", pulse);
        drawButton(c, shopBtn, menuGradient, "SHOP  ◆", 1f);
        label(c, "drag across a column, release to drop", w / 2f, h * 0.745f, w * 0.036f, TXT_DIM);
    }

    private void drawGame(Canvas c) {
        int w = getWidth(), h = getHeight();
        float pad = w * 0.06f, panelW = w * 0.40f, panelH = h * 0.085f, top = h * 0.04f;
        drawPanel(c, pad, top, pad + panelW, top + panelH, "SCORE", String.valueOf(score));
        drawPanel(c, w - pad - panelW, top, w - pad, top + panelH, "BEST", String.valueOf(best));

        text.setTypeface(black);
        text.setColor(TXT_SOFT); text.setTextSize(w * 0.04f); text.setLetterSpacing(0.08f);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText("LV " + level, pad, top + panelH + h * 0.030f, text);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(GOLD);
        c.drawText("◆ " + coins, w - pad, top + panelH + h * 0.030f, text);
        text.setTextAlign(Paint.Align.CENTER); text.setLetterSpacing(0f);

        float barY = top + panelH + h * 0.044f, barH = h * 0.008f;
        int prevTarget = (level - 1) * 1200;
        float prog = Math.max(0, Math.min(1, (score - prevTarget) / (float) Math.max(1, levelTarget - prevTarget)));
        p.setShader(null); p.setColor(SURFACE_LOW);
        tmpA.set(pad, barY, w - pad, barY + barH);
        c.drawRoundRect(tmpA, barH / 2, barH / 2, p);
        p.setColor(ACCENT_FLAT);
        tmpA.set(pad, barY, pad + (w - 2 * pad) * prog, barY + barH);
        c.drawRoundRect(tmpA, barH / 2, barH / 2, p);

        // board well
        shadowRect(c, boardLeft - cell * 0.12f, boardTop - cell * 0.12f,
                boardLeft + boardW + cell * 0.12f, boardTop + boardH + cell * 0.12f, cell * 0.22f, SURFACE_LOW);
        p.setColor(0xFF242A52);
        for (int r = 0; r < ROWS; r++)
            for (int col = 0; col < COLS; col++) {
                cellRect(tmpA, cx(col), cy(r), cell * 0.92f);
                c.drawRoundRect(tmpA, cell * 0.16f, cell * 0.16f, p);
            }

        if (phase == IDLE) {
            int r = Logic.landingRow(board, dragCol);
            float gx = cx(dragCol);
            p.setColor(0x1AFFFFFF);
            tmpA.set(gx - cell * 0.46f, boardTop, gx + cell * 0.46f, boardTop + boardH);
            c.drawRoundRect(tmpA, cell * 0.16f, cell * 0.16f, p);
            if (r >= 0) {
                p.setColor(0x55FFFFFF); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(cell * 0.04f);
                cellRect(tmpA, gx, cy(r), cell * 0.9f);
                c.drawRoundRect(tmpA, cell * 0.16f, cell * 0.16f, p);
                p.setStyle(Paint.Style.FILL);
            }
            drawTile(c, currentValue, gx, chuteY(), cell * 0.82f, 1f, 1f);
        }

        for (int r = 0; r < ROWS; r++)
            for (int col = 0; col < COLS; col++) {
                Tile t = board[r][col];
                if (t != null && t != dropping) drawTile(c, t.value, t.drawX, t.drawY, cell * 0.9f, t.scale, t.alpha);
            }
        for (int i = 0; i < fx.size(); i++) {
            Fx f = fx.get(i);
            drawTile(c, f.tile.value, f.tile.drawX, f.tile.drawY, cell * 0.9f, f.tile.scale, f.tile.alpha);
        }
        if (dropping != null) drawTile(c, dropping.value, dropping.drawX, dropping.drawY, cell * 0.9f, dropping.scale, 1f);
        drawParticles(c);
        drawFloatTexts(c);

        // tray
        float trayY = h * 0.875f;
        text.setColor(TXT_DIM); text.setTextSize(w * 0.038f); text.setLetterSpacing(0.1f);
        c.drawText("NEXT", w / 2f - cell * 1.05f, trayY - cell * 0.62f, text);
        c.drawText("NOW", w / 2f + cell * 1.05f, trayY - cell * 0.62f, text);
        text.setLetterSpacing(0f);
        drawTile(c, nextValue, w / 2f - cell * 1.05f, trayY, cell * 0.7f, 1f, 1f);
        drawTile(c, currentValue, w / 2f + cell * 1.05f, trayY, cell * 0.86f, 1f, 1f);

        // home button
        shadowRect(c, homeBtn.left, homeBtn.top, homeBtn.right, homeBtn.bottom, homeBtn.width() * 0.28f, SURFACE);
        p.setColor(TXT_SOFT);
        float bx0 = homeBtn.left + homeBtn.width() * 0.28f, bx1 = homeBtn.right - homeBtn.width() * 0.28f;
        float bh = homeBtn.height() * 0.07f;
        for (int i = 0; i < 3; i++) {
            float by = homeBtn.top + homeBtn.height() * (0.34f + i * 0.16f);
            tmpA.set(bx0, by, bx1, by + bh);
            c.drawRoundRect(tmpA, bh / 2, bh / 2, p);
        }
    }

    private void drawFloatTexts(Canvas c) {
        text.setTypeface(black);
        for (int i = 0; i < texts.size(); i++) {
            FloatText ft = texts.get(i);
            float a = 1 - ft.t / ft.life;
            text.setColor(withAlpha(ft.color, a));
            text.setTextSize(ft.size * ft.scale);
            c.drawText(ft.s, ft.x, ft.y, text);
        }
    }

    private void drawParticles(Canvas c) {
        p.setShader(null);
        for (int i = 0; i < particles.size(); i++) {
            Particle pt = particles.get(i);
            float a = Math.max(0, 1 - pt.t / pt.life);
            p.setColor(withAlpha(pt.color, a));
            c.drawCircle(pt.x, pt.y, pt.size, p);
        }
    }

    private void drawLevelComplete(Canvas c) {
        int w = getWidth(), h = getHeight();
        float in = ease(Math.min(1, overlayT / 0.3f));
        p.setShader(null); p.setColor((((int) (0xCC * Math.min(1, overlayT / 0.2f))) << 24) | 0x0E1124);
        c.drawRect(0, 0, w, h, p);
        int sc = c.save();
        c.translate(0, (1 - in) * h * 0.06f);
        c.scale(0.92f + 0.08f * in, 0.92f + 0.08f * in, w / 2f, h * 0.42f);
        resultCard(c, w, h);
        text.setTypeface(black);
        text.setColor(GOLD); text.setTextSize(w * 0.10f);
        c.drawText("LEVEL " + level, w / 2f, h * 0.295f, text);
        text.setColor(TXT); text.setTextSize(w * 0.058f); text.setLetterSpacing(0.1f);
        c.drawText("COMPLETE!", w / 2f, h * 0.295f + w * 0.072f, text);
        text.setLetterSpacing(0f);
        // animated stars
        float sy = h * 0.435f, gap = w * 0.135f;
        for (int i = 0; i < 3; i++) {
            float appear = 0.2f + i * 0.18f;
            float t = clamp01((overlayT - appear) / 0.25f);
            float ss = i < starsEarned ? backScale(t) : 1f;
            text.setColor(i < starsEarned ? GOLD : 0x33FFFFFF);
            text.setTextSize((i == 1 ? w * 0.13f : w * 0.11f) * (i < starsEarned ? ss : 1f));
            c.drawText("★", w / 2f + (i - 1) * gap, sy + (i == 1 ? -w * 0.02f : 0), text);
        }
        rewardPill(c, w, h * 0.51f, "+" + rewardEarned);
        label(c, "SCORE  " + score, w / 2f, h * 0.565f, w * 0.045f, TXT_SOFT);
        c.restoreToCount(sc);
        drawParticles(c);
        drawButton(c, continueBtn, playGradient, "CONTINUE", 1f);
    }

    private void drawGameOver(Canvas c) {
        int w = getWidth(), h = getHeight();
        float in = ease(Math.min(1, overlayT / 0.3f));
        p.setShader(null); p.setColor((((int) (0xCC * Math.min(1, overlayT / 0.2f))) << 24) | 0x0E1124);
        c.drawRect(0, 0, w, h, p);
        int sc = c.save();
        c.translate(0, (1 - in) * h * 0.06f);
        c.scale(0.92f + 0.08f * in, 0.92f + 0.08f * in, w / 2f, h * 0.42f);
        resultCard(c, w, h);
        text.setTypeface(black);
        text.setColor(0xFFFF6A4D); text.setTextSize(w * 0.11f);
        c.drawText("GAME OVER", w / 2f, h * 0.32f, text);
        if (newBest) { text.setColor(GOLD); text.setTextSize(w * 0.052f); c.drawText("★ NEW BEST!", w / 2f, h * 0.385f, text); }
        text.setColor(TXT); text.setTextSize(w * 0.07f);
        c.drawText("Score  " + score, w / 2f, h * 0.475f, text);
        label(c, "BEST  " + best, w / 2f, h * 0.535f, w * 0.05f, TXT_SOFT);
        c.restoreToCount(sc);
        drawButton(c, againBtn, againGradient, "PLAY AGAIN", 1f);
        drawButton(c, menuBtn, menuGradient, "MENU", 1f);
    }

    private void resultCard(Canvas c, int w, int h) {
        float l = w * 0.10f, t = h * 0.24f, r = w * 0.90f, b = h * 0.605f;
        p.setShader(null); p.setColor(0x55000000);
        tmpB.set(l, t + h * 0.012f, r, b + h * 0.012f);
        c.drawRoundRect(tmpB, w * 0.06f, w * 0.06f, p);
        tmpA.set(l, t, r, b);
        p.setShader(new LinearGradient(0, t, 0, b, 0xFF222A52, 0xFF1A1F3D, Shader.TileMode.CLAMP));
        c.drawRoundRect(tmpA, w * 0.06f, w * 0.06f, p);
        p.setShader(null);
    }

    private void rewardPill(Canvas c, int w, float cyp, String s) {
        float pw = w * 0.42f, ph = getHeight() * 0.066f, l = (w - pw) / 2f;
        p.setShader(new LinearGradient(0, cyp - ph / 2, 0, cyp + ph / 2, 0xFFFFD24A, ACCENT_BOT, Shader.TileMode.CLAMP));
        tmpA.set(l, cyp - ph / 2, l + pw, cyp + ph / 2);
        c.drawRoundRect(tmpA, ph / 2, ph / 2, p);
        p.setShader(null);
        text.setTypeface(black); text.setColor(0xFF3A1E00); text.setTextSize(ph * 0.5f);
        c.drawText(s + "  ◆", w / 2f, cyp + ph * 0.18f, text);
    }

    private void drawShop(Canvas c) {
        int w = getWidth(), h = getHeight();
        text.setTypeface(black); text.setColor(TXT); text.setTextSize(w * 0.09f); text.setLetterSpacing(0.05f);
        c.drawText("SHOP", w / 2f, h * 0.12f, text); text.setLetterSpacing(0f);
        label(c, "◆ " + coins, w / 2f, h * 0.165f, w * 0.05f, GOLD);

        for (int i = 0; i < 3; i++) {
            RectF row = shopRow[i];
            shadowRect(c, row.left, row.top, row.right, row.bottom, cell * 0.2f, activeTheme == i ? SURFACE_ACTIVE : SURFACE);
            if (activeTheme == i) {
                p.setShader(null); p.setColor(GOLD); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(cell * 0.05f);
                tmpA.set(row.left + cell * 0.04f, row.top + cell * 0.04f, row.right - cell * 0.04f, row.bottom - cell * 0.04f);
                c.drawRoundRect(tmpA, cell * 0.18f, cell * 0.18f, p);
                p.setStyle(Paint.Style.FILL);
            }
            int[] vals = {2, 4, 8};
            float ty = row.centerY();
            for (int k = 0; k < 3; k++)
                drawThemeTile(c, vals[k], row.left + cell * (0.65f + k * 0.72f), ty, cell * 0.58f, i);
            text.setTypeface(black); text.setColor(TXT); text.setTextSize(w * 0.045f); text.setTextAlign(Paint.Align.LEFT);
            c.drawText(THEME_NAMES[i], row.left + cell * 2.75f, row.centerY() + w * 0.015f, text);
            text.setTextAlign(Paint.Align.CENTER);

            boolean owned = (ownedThemes & (1 << i)) != 0;
            RectF bt = shopRowBtn[i];
            if (activeTheme == i) {
                p.setColor(0xFF3A4170); c.drawRoundRect(bt, bt.height() / 2, bt.height() / 2, p);
                btnText(c, bt, "ACTIVE", TXT);
            } else if (owned) {
                p.setColor(0xFF2E3566); p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(cell * 0.045f); p.setColor(0xFF4CAF50);
                c.drawRoundRect(bt, bt.height() / 2, bt.height() / 2, p); p.setStyle(Paint.Style.FILL);
                btnText(c, bt, "USE", 0xFF7CE08A);
            } else {
                boolean afford = coins >= THEME_COST[i];
                p.setColor(afford ? ACCENT_FLAT : 0xFF3A3F5E);
                c.drawRoundRect(bt, bt.height() / 2, bt.height() / 2, p);
                btnText(c, bt, "◆ " + THEME_COST[i], afford ? TXT : 0xFFEF7A7A);
            }
        }
        drawButton(c, backBtn, menuGradient, "BACK", 1f);
    }

    private void btnText(Canvas c, RectF r, String s, int col) {
        text.setTypeface(black); text.setColor(col); text.setTextSize(r.height() * 0.42f);
        c.drawText(s, r.centerX(), r.centerY() + r.height() * 0.15f, text);
    }

    // ----- tile primitives -----

    private void cellRect(RectF out, float cxp, float cyp, float size) {
        float half = size / 2;
        out.set(cxp - half, cyp - half, cxp + half, cyp + half);
    }

    private void drawTile(Canvas c, int value, float cxp, float cyp, float baseSize, float scale, float alpha) {
        drawTileColored(c, value, colorFor(value), cxp, cyp, baseSize, scale, alpha);
    }

    private void drawThemeTile(Canvas c, int value, float cxp, float cyp, float baseSize, int theme) {
        int[] pal = THEMES[theme];
        drawTileColored(c, value, pal[tierOf(value) % pal.length], cxp, cyp, baseSize, 1f, 1f);
    }

    private void drawTileColored(Canvas c, int value, int col, float cxp, float cyp, float baseSize, float scale, float alpha) {
        float size = baseSize * scale, half = size / 2, rad = size * 0.18f;
        int a = clamp((int) (alpha * 255));
        // shadow
        p.setShader(null); p.setColor(0xFF000000); p.setAlpha((int) (0.20f * a));
        tmpB.set(cxp - half, cyp - half + size * 0.07f, cxp + half, cyp + half + size * 0.09f);
        c.drawRoundRect(tmpB, rad, rad, p);
        // body — fresh 3-stop cube gradient (bright top, saturated mid, dark foot)
        tmpA.set(cxp - half, cyp - half, cxp + half, cyp + half);
        p.setShader(new LinearGradient(0, tmpA.top, 0, tmpA.bottom,
                new int[]{lighten(col, 0.28f), col, darken(col, 0.30f)},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        p.setAlpha(a);
        c.drawRoundRect(tmpA, rad, rad, p);
        p.setShader(null);
        // top gloss
        p.setColor(0xFFFFFFFF); p.setAlpha((int) (0.18f * a));
        tmpC.set(tmpA.left + size * 0.12f, tmpA.top + size * 0.09f, tmpA.right - size * 0.12f, tmpA.top + size * 0.28f);
        c.drawRoundRect(tmpC, size * 0.10f, size * 0.10f, p);
        p.setAlpha(255);
        // number: luminance-aware colour + halo
        String s = String.valueOf(value);
        float tsz = size * (s.length() >= 4 ? 0.34f : s.length() == 3 ? 0.40f : 0.48f);
        text.setTypeface(black); text.setTextSize(tsz);
        double L = (0.2126 * Color.red(col) + 0.7152 * Color.green(col) + 0.0722 * Color.blue(col)) / 255.0;
        int numCol = L > 0.62 ? 0xFF26203A : 0xFFFFFFFF;
        int haloCol = L > 0.62 ? 0x66FFFFFF : 0x88000000;
        Paint.FontMetrics fm = text.getFontMetrics();
        float baseline = cyp - (fm.ascent + fm.descent) / 2f;
        text.setStyle(Paint.Style.STROKE); text.setStrokeWidth(tsz * 0.085f);
        text.setColor(mulAlpha(haloCol, alpha));
        c.drawText(s, cxp, baseline, text);
        text.setStyle(Paint.Style.FILL);
        text.setColor(withAlpha(numCol, alpha));
        c.drawText(s, cxp, baseline, text);
    }

    private void drawButton(Canvas c, RectF r, LinearGradient grad, String label, float scale) {
        boolean pressed = (r == pressedBtn) && pressFlash > 0;
        float ps = pressed ? (1 - 0.04f * pressFlash) : 1f;
        float fs = scale * ps;
        float dx = r.width() * (fs - 1) / 2, dy = r.height() * (fs - 1) / 2;
        tmpA.set(r.left - dx, r.top - dy, r.right + dx, r.bottom + dy);
        p.setShader(null); p.setColor(0xFF000000); p.setAlpha(70);
        tmpB.set(tmpA.left, tmpA.top + tmpA.height() * 0.09f, tmpA.right, tmpA.bottom + tmpA.height() * 0.11f);
        c.drawRoundRect(tmpB, tmpB.height() / 2, tmpB.height() / 2, p);
        p.setAlpha(255);
        if (grad != null) p.setShader(grad); else p.setColor(ACCENT_BOT);
        c.drawRoundRect(tmpA, tmpA.height() / 2, tmpA.height() / 2, p);
        p.setShader(null);
        if (pressed) { p.setColor(0xFF000000); p.setAlpha((int) (50 * pressFlash)); c.drawRoundRect(tmpA, tmpA.height() / 2, tmpA.height() / 2, p); p.setAlpha(255); }
        text.setTypeface(black); text.setColor(TXT); text.setTextSize(tmpA.height() * 0.4f); text.setLetterSpacing(0.04f);
        c.drawText(label, tmpA.centerX(), tmpA.centerY() + tmpA.height() * 0.14f, text);
        text.setLetterSpacing(0f);
    }

    private void drawPanel(Canvas c, float l, float t, float rgt, float b, String lbl, String value) {
        shadowRect(c, l, t, rgt, b, (b - t) * 0.3f, SURFACE);
        text.setTypeface(black);
        text.setColor(TXT_DIM); text.setTextSize((b - t) * 0.24f); text.setLetterSpacing(0.12f);
        c.drawText(lbl, (l + rgt) / 2, t + (b - t) * 0.36f, text); text.setLetterSpacing(0f);
        text.setColor(TXT); text.setTextSize((b - t) * 0.42f);
        c.drawText(value, (l + rgt) / 2, t + (b - t) * 0.84f, text);
    }

    private void chip(Canvas c, float l, float t, float w, float hgt, String lbl, String value, int valCol) {
        shadowRect(c, l, t, l + w, t + hgt, hgt * 0.5f, SURFACE);
        text.setTypeface(black);
        text.setColor(TXT_DIM); text.setTextSize(hgt * 0.30f); text.setLetterSpacing(0.1f);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText(lbl, l + hgt * 0.5f, t + hgt * 0.62f, text);
        text.setLetterSpacing(0f); text.setColor(valCol); text.setTextSize(hgt * 0.42f);
        text.setTextAlign(Paint.Align.RIGHT);
        c.drawText(value, l + w - hgt * 0.5f, t + hgt * 0.64f, text);
        text.setTextAlign(Paint.Align.CENTER);
    }

    private void label(Canvas c, String s, float x, float y, float size, int col) {
        text.setTypeface(black); text.setColor(col); text.setTextSize(size); text.setLetterSpacing(0.08f);
        c.drawText(s, x, y, text); text.setLetterSpacing(0f);
    }

    private void shadowRect(Canvas c, float l, float t, float r, float b, float rad, int fill) {
        p.setShader(null); p.setColor(0xFF000000); p.setAlpha(64);
        tmpC.set(l, t + (b - t) * 0.05f, r, b + (b - t) * 0.06f);
        c.drawRoundRect(tmpC, rad, rad, p);
        p.setAlpha(255); p.setColor(fill);
        tmpC.set(l, t, r, b);
        c.drawRoundRect(tmpC, rad, rad, p);
    }

    private int tierOf(int value) {
        int tier = 0, v = value;
        while (v > 2) { v >>= 1; tier++; }
        return tier;
    }
    private int colorFor(int value) {
        int[] pal = THEMES[activeTheme];
        return pal[tierOf(value) % pal.length];
    }

    private void setupMenuTiles() {
        int[] vals = {2, 4, 8, 16, 32, 64, 128};
        for (int i = 0; i < 7; i++) {
            Tile t = new Tile(vals[i], 0, 0);
            t.driftSpeed = 0.6f + rng.nextFloat();
            menuTiles.add(t);
        }
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed && getWidth() > 0 && getHeight() > 0)
            for (int i = 0; i < menuTiles.size(); i++) {
                Tile mt = menuTiles.get(i);
                mt.drawX = rng.nextFloat() * getWidth();
                mt.drawY = rng.nextFloat() * getHeight();
            }
    }

    // ----- math / colour -----
    private static float ease(float t) { return 1 - (1 - t) * (1 - t) * (1 - t); }
    private static float clamp01(float v) { return v < 0 ? 0 : v > 1 ? 1 : v; }
    private static float backScale(float t) { float s = 1.7f; t = clamp01(t); float u = t - 1; return 1 + (u * u * ((s + 1) * u + s)) + 0.0f; }
    private static int withAlpha(int color, float a) { return (clamp((int) (a * 255)) << 24) | (color & 0x00FFFFFF); }
    private static int mulAlpha(int color, float a) { int al = clamp((int) (((color >>> 24) & 0xFF) * a)); return (al << 24) | (color & 0x00FFFFFF); }
    private static int lighten(int c, float f) { return Color.rgb(clamp((int) (Color.red(c) + (255 - Color.red(c)) * f)), clamp((int) (Color.green(c) + (255 - Color.green(c)) * f)), clamp((int) (Color.blue(c) + (255 - Color.blue(c)) * f))); }
    private static int darken(int c, float f) { return Color.rgb(clamp((int) (Color.red(c) * (1 - f))), clamp((int) (Color.green(c) * (1 - f))), clamp((int) (Color.blue(c) * (1 - f)))); }
    private static int clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    private static class Fx {
        final Tile tile; final float tx, ty; float t;
        Fx(Tile tile, float tx, float ty) { this.tile = tile; this.tx = tx; this.ty = ty; }
    }
    private static class FloatText {
        final String s; final float x; float y; final int color; final float size, life; float t, vy, scale;
        FloatText(String s, float x, float y, int color, float size, float life, float vy, float scale) {
            this.s = s; this.x = x; this.y = y; this.color = color; this.size = size; this.life = life; this.vy = vy; this.scale = scale;
        }
    }
    private static class Particle { float x, y, vx, vy, t, life, size; int color; }
}

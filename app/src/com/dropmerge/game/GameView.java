package com.dropmerge.game;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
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
import java.util.HashMap;
import java.util.List;
import java.util.Random;

/**
 * The whole game: menu, gameplay, level-complete, game-over and shop rendered on
 * a single custom view. A Choreographer frame callback drives animation; all
 * rules live in {@link Logic} so they stay testable off-device.
 *
 * Stability is engineered in: the frame loop has a single owner (no parallel
 * loops, removed on detach, stopped while backgrounded), the hot draw paths
 * allocate nothing per frame, and the per-frame update/draw/touch are wrapped so
 * an unexpected exception can never take the app down.
 */
public class GameView extends View implements Choreographer.FrameCallback {

    private static final String TAG = "DropMerge";

    // ---- screens & turn phases ----
    private static final int MENU = 0, PLAYING = 1, GAMEOVER = 2, LEVELCOMPLETE = 3, SHOP = 4;
    private static final int IDLE = 0, DROPPING = 1, RESOLVING = 2;
    private int screen = MENU;
    private int phase = IDLE;

    private final int COLS = Logic.COLS;
    private final int ROWS = Logic.ROWS;
    private static final int VALUE_CAP = 1 << 30;   // guard against 2^31 overflow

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
    private float resolveTimer;
    private static final float STEP_DELAY = 0.10f;

    private final List<Fx> fx = new ArrayList<Fx>();
    private final List<FloatText> texts = new ArrayList<FloatText>();
    private final List<Tile> menuTiles = new ArrayList<Tile>();
    private final List<Particle> particles = new ArrayList<Particle>();
    private float shake;

    // ---- themes / shop ----
    private static final int[][] THEMES = {
            {0xFFEF5350, 0xFF42A5F5, 0xFF66BB6A, 0xFFFF9800, 0xFF26C6DA, 0xFFAB47BC, 0xFFEC407A,
             0xFF7E57C2, 0xFFFFCA28, 0xFFFF7043, 0xFF9CCC65, 0xFF29B6F6, 0xFFFFD54F},
            {0xFFFF1F6B, 0xFF00E5FF, 0xFF76FF03, 0xFFFFEA00, 0xFFD500F9, 0xFF1DE9B6, 0xFFFF6D00,
             0xFF2979FF, 0xFFFF3D00, 0xFFC6FF00, 0xFF00B0FF, 0xFFE040FB, 0xFFFFC400},
            {0xFFFF8A80, 0xFF80D8FF, 0xFFCCFF90, 0xFFFFD180, 0xFFB388FF, 0xFFA7FFEB, 0xFFFF80AB,
             0xFFEA80FC, 0xFFFFE57F, 0xFFFFAB91, 0xFFF4FF81, 0xFF82B1FF, 0xFFFFF59D},
    };
    private static final String[] THEME_NAMES = {"Classic", "Neon", "Candy"};
    private static final int[] THEME_COST = {0, 300, 600};
    private int ownedThemes = 1;     // bit 0 (Classic) always owned
    private int activeTheme;

    // ---- geometry ----
    private float boardLeft, boardTop, cell, boardW, boardH;
    private final RectF playBtn = new RectF(), shopBtn = new RectF();
    private final RectF againBtn = new RectF(), menuBtn = new RectF();
    private final RectF continueBtn = new RectF(), backBtn = new RectF(), homeBtn = new RectF();
    private final RectF[] shopRowBtn = {new RectF(), new RectF(), new RectF()};
    private final RectF[] shopRow = {new RectF(), new RectF(), new RectF()};

    // ---- cached render state (no per-frame allocation) ----
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    private final RectF tmpA = new RectF(), tmpB = new RectF(), tmpC = new RectF();
    private final Matrix gradMatrix = new Matrix();
    private final HashMap<Integer, LinearGradient> gradCache = new HashMap<Integer, LinearGradient>();
    private LinearGradient bgGradient, playGradient, againGradient, menuGradient;

    private final Random rng = new Random();
    private final SharedPreferences prefs;
    private final Sfx sfx;
    private Vibrator vibrator;
    private float time;

    // ---- frame loop ownership ----
    private boolean attached, running, frameScheduled;
    private long lastFrame;
    private boolean loggedError;

    public GameView(Context ctx) {
        super(ctx);
        prefs = ctx.getSharedPreferences("dropmerge", Context.MODE_PRIVATE);
        best = prefs.getInt("best", 0);
        coins = prefs.getInt("coins", 0);
        ownedThemes = prefs.getInt("themes", 1) | 1;
        activeTheme = prefs.getInt("theme", 0);
        if (activeTheme < 0 || activeTheme >= THEMES.length) activeTheme = 0;
        sfx = new Sfx();
        try { vibrator = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE); } catch (Throwable ignored) { }
        text.setTypeface(bold);
        text.setTextAlign(Paint.Align.CENTER);
        currentValue = spawnValue();
        nextValue = spawnValue();
        setupMenuTiles();
    }

    // ===================================================================
    //  lifecycle / frame loop  (single owner; never double-posts)
    // ===================================================================

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        start();
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        attached = false;
        stop();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) start(); else stop();
    }

    /** Activity onResume hook. */
    public void onResume() { start(); }

    /** Activity onPause hook — halt the loop and persist progress. */
    public void onPause() { stop(); save(); }

    /** Activity onDestroy hook. */
    public void onDestroy() { if (sfx != null) sfx.release(); }

    private void start() {
        if (!attached || running) return;
        running = true;
        lastFrame = 0;
        if (!frameScheduled) {
            frameScheduled = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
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
            if (!loggedError) { Log.e(TAG, "frame update failed", t); loggedError = true; }
        }
        if (running && attached && !frameScheduled) {
            frameScheduled = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w <= 0 || h <= 0) return;

        // Fit the board by BOTH width and the available vertical band so it can
        // never run off-screen or under the HUD on any aspect ratio.
        float margin = w * 0.06f;
        float availW = w - margin * 2;
        float topBound = h * 0.20f, bottomBound = h * 0.82f;
        cell = Math.min(availW / COLS, (bottomBound - topBound) / ROWS);
        boardW = cell * COLS;
        boardH = cell * ROWS;
        boardLeft = (w - boardW) / 2f;
        boardTop = topBound + (bottomBound - topBound - boardH) / 2f;

        float bw = w * 0.62f, bh = h * 0.085f;
        playBtn.set((w - bw) / 2, h * 0.58f, (w + bw) / 2, h * 0.58f + bh);
        float sw = w * 0.46f;
        shopBtn.set((w - sw) / 2, h * 0.69f, (w + sw) / 2, h * 0.69f + bh * 0.9f);
        againBtn.set((w - bw) / 2, h * 0.60f, (w + bw) / 2, h * 0.60f + bh);
        menuBtn.set((w - sw) / 2, h * 0.72f, (w + sw) / 2, h * 0.72f + bh * 0.9f);
        continueBtn.set((w - bw) / 2, h * 0.62f, (w + bw) / 2, h * 0.62f + bh);
        backBtn.set((w - sw) / 2, h * 0.86f, (w + sw) / 2, h * 0.86f + bh * 0.9f);
        float hs = w * 0.11f;
        homeBtn.set(margin, h * 0.045f, margin + hs, h * 0.045f + hs);
        for (int i = 0; i < 3; i++) {
            float ry = h * 0.24f + i * h * 0.17f;
            shopRow[i].set(margin, ry, w - margin, ry + h * 0.14f);
            float bwid = w * 0.26f;
            shopRowBtn[i].set(w - margin - bwid, ry + h * 0.04f, w - margin - w * 0.03f, ry + h * 0.10f);
        }

        // rebuild size-dependent cached shaders
        gradCache.clear();
        bgGradient = new LinearGradient(0, 0, 0, h, 0xFF1E2140, 0xFF12152B, Shader.TileMode.CLAMP);
        playGradient = vGrad(playBtn, 0xFFFF8A21, 0xFFFF6A00);
        againGradient = vGrad(againBtn, 0xFFFF8A21, 0xFFFF6A00);
        menuGradient = vGrad(menuBtn, 0xFF3A4170, 0xFF2A2F55);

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

    // ===================================================================
    //  update
    // ===================================================================

    private void update(float dt) {
        time += dt;
        if (shake > 0) { shake -= shake * Math.min(1, dt * 9); if (shake < 0.3f) shake = 0; }

        if (screen == MENU && laidOut()) {
            for (int i = 0; i < menuTiles.size(); i++) {
                Tile t = menuTiles.get(i);
                t.drawY += t.driftSpeed * cell * 0.6f * dt;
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
                if (t.scale != 1f) t.scale += (1f - t.scale) * Math.min(1, dt * 12);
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
            ft.y -= 42 * dt;
            if (ft.t >= ft.life) texts.remove(i);
        }
    }

    private void animateParticles(float dt) {
        for (int i = particles.size() - 1; i >= 0; i--) {
            Particle pt = particles.get(i);
            pt.t += dt;
            pt.x += pt.vx * dt;
            pt.y += pt.vy * dt;
            pt.vy += cell * 6f * dt;          // gravity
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
            if (s.value < VALUE_CAP) s.value *= 2;     // overflow guard
            s.scale = 1.4f;
            comboCount++;
            int gained = s.value * comboCount;
            score += gained;
            coins += 1;
            if (score > best) { best = score; newBest = true; }

            int col = colorFor(s.value);
            fx.add(new Fx(consumed, cx(m[1]), cy(m[0])));
            texts.add(new FloatText("+" + gained, cx(m[1]), cy(m[0]) - cell * 0.3f, col, cell * 0.34f, 0.7f));
            if (comboCount >= 2)
                texts.add(new FloatText("COMBO x" + comboCount, getWidth() / 2f, boardTop - cell * 0.55f,
                        0xFFFFD54F, cell * 0.5f, 0.8f));
            spawnBurst(cx(m[1]), cy(m[0]), col, 5 + comboCount);
            shake = Math.min(cell * 0.10f, Math.max(shake, cell * 0.025f * comboCount));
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
            sfx.gameOver();
            haptic(140);
            save();
        } else if (score >= levelTarget) {
            int left = countTiles();
            starsEarned = left <= 8 ? 3 : left <= 16 ? 2 : 1;
            rewardEarned = 40 * level;
            coins += rewardEarned;
            screen = LEVELCOMPLETE;
            sfx.levelComplete();
            haptic(60);
            save();
        }
    }

    private int countTiles() {
        int n = 0;
        for (int r = 0; r < ROWS; r++)
            for (int c = 0; c < COLS; c++) if (board[r][c] != null) n++;
        return n;
    }

    private void doDrop(int col) {
        if (!laidOut()) return;
        int r = Logic.landingRow(board, col);
        if (r < 0) return;
        Tile t = new Tile(currentValue, r, col);
        board[r][col] = t;
        t.drawX = cx(col);
        t.drawY = boardTop - cell * 0.55f;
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
        fx.clear();
        texts.clear();
        particles.clear();
        dropping = null;
        resolveTimer = 0;
        score = 0;
        level = 1;
        levelTarget = 1200;
        newBest = false;
        comboCount = 0;
        shake = 0;
        dragCol = COLS / 2;
        activePointerId = -1;
        dragging = false;
        currentValue = spawnValue();
        nextValue = spawnValue();
        phase = IDLE;
        screen = PLAYING;
    }

    private void continueLevel() {
        level++;
        levelTarget = level * 1200;
        screen = PLAYING;
        phase = IDLE;
    }

    /** Persist all progress. Public so the Activity can flush on pause. */
    public void save() {
        try {
            prefs.edit()
                    .putInt("best", best).putInt("coins", coins)
                    .putInt("themes", ownedThemes).putInt("theme", activeTheme)
                    .apply();
        } catch (Throwable ignored) { }
    }

    /** Activity back button: overlays/gameplay return to menu; menu exits. */
    public boolean onBack() {
        if (screen == PLAYING || screen == GAMEOVER || screen == LEVELCOMPLETE || screen == SHOP) {
            save();
            phase = IDLE;
            dropping = null;
            comboCount = 0;
            dragging = false;
            activePointerId = -1;
            screen = MENU;
            return true;
        }
        return false;
    }

    private void haptic(int ms) {
        try { if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(ms); } catch (Throwable ignored) { }
    }

    private void spawnBurst(float x, float y, int color, int count) {
        if (particles.size() > 120) return;
        for (int i = 0; i < count; i++) {
            float ang = rng.nextFloat() * (float) Math.PI * 2;
            float spd = cell * (1.5f + rng.nextFloat() * 2.5f);
            Particle pt = new Particle();
            pt.x = x; pt.y = y;
            pt.vx = (float) Math.cos(ang) * spd;
            pt.vy = (float) Math.sin(ang) * spd - cell * 1.5f;
            pt.life = 0.4f + rng.nextFloat() * 0.3f;
            pt.color = color;
            pt.size = cell * (0.06f + rng.nextFloat() * 0.06f);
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
                if (playBtn.contains(x, y)) { tapFx(); startGame(); }
                else if (shopBtn.contains(x, y)) { tapFx(); screen = SHOP; }
            }
            return;
        }
        if (screen == GAMEOVER) {
            if (action == MotionEvent.ACTION_DOWN) {
                if (againBtn.contains(x, y)) { tapFx(); startGame(); }
                else if (menuBtn.contains(x, y)) { tapFx(); screen = MENU; }
            }
            return;
        }
        if (screen == LEVELCOMPLETE) {
            if (action == MotionEvent.ACTION_DOWN && continueBtn.contains(x, y)) { tapFx(); continueLevel(); }
            return;
        }
        if (screen == SHOP) {
            if (action == MotionEvent.ACTION_DOWN) {
                if (backBtn.contains(x, y)) { tapFx(); screen = MENU; }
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
                if (e.getPointerId(e.getActionIndex()) == activePointerId) {
                    dragging = false; activePointerId = -1; doDrop(dragCol);
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                dragging = false; activePointerId = -1;
                break;
        }
    }

    private void tapFx() { sfx.button(); haptic(10); }

    private void shopAction(int i) {
        boolean owned = (ownedThemes & (1 << i)) != 0;
        if (!owned) {
            if (coins >= THEME_COST[i]) { coins -= THEME_COST[i]; ownedThemes |= (1 << i); activeTheme = i; gradCache.clear(); save(); }
        } else if (activeTheme != i) {
            activeTheme = i; gradCache.clear(); save();
        }
    }

    private int colAt(float x) {
        if (cell <= 0) return dragCol;
        int c = (int) ((x - boardLeft) / cell);
        if (c < 0) c = 0;
        if (c >= COLS) c = COLS - 1;
        return c;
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

            int save = canvas.save();
            if (shake > 0.3f)
                canvas.translate((rng.nextFloat() - 0.5f) * shake, (rng.nextFloat() - 0.5f) * shake);
            drawGame(canvas);
            canvas.restoreToCount(save);

            if (screen == GAMEOVER) drawGameOver(canvas);
            else if (screen == LEVELCOMPLETE) drawLevelComplete(canvas);
        } catch (Throwable t) {
            if (!loggedError) { Log.e(TAG, "draw failed", t); loggedError = true; }
        }
    }

    private void drawBackground(Canvas c) {
        int h = getHeight(), w = getWidth();
        if (bgGradient != null) p.setShader(bgGradient); else p.setColor(0xFF161A30);
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    private void drawMenu(Canvas c) {
        int w = getWidth(), h = getHeight();
        for (int i = 0; i < menuTiles.size(); i++) {
            Tile t = menuTiles.get(i);
            drawTile(c, t.value, t.drawX, t.drawY, cell * 0.85f, 1f, 0.45f);
        }
        text.setColor(Color.WHITE);
        text.setTextSize(w * 0.135f);
        c.drawText("DROP", w / 2f, h * 0.27f, text);
        text.setColor(0xFFFF9800);
        c.drawText("& MERGE", w / 2f, h * 0.27f + w * 0.135f, text);

        text.setColor(0xFFBFC4E0);
        text.setTextSize(w * 0.045f);
        c.drawText("Drop · Merge · Evolve", w / 2f, h * 0.40f, text);
        text.setColor(0xFFFFD54F);
        text.setTextSize(w * 0.05f);
        c.drawText("BEST  " + best + "       ◆ " + coins, w / 2f, h * 0.475f, text);

        float pulse = 1 + 0.03f * (float) Math.sin(time * 3);
        drawButton(c, playBtn, playGradient, "PLAY", pulse);
        drawButton(c, shopBtn, menuGradient, "SHOP  ◆", 1f);

        text.setColor(0xFF8890B8);
        text.setTextSize(w * 0.036f);
        c.drawText("Endless mode — drag across a column, release to drop", w / 2f, h * 0.80f, text);
    }

    private void drawGame(Canvas c) {
        int w = getWidth();
        float pad = w * 0.06f, panelW = w * 0.40f, panelH = getHeight() * 0.085f, top = getHeight() * 0.05f;
        drawPanel(c, pad, top, pad + panelW, top + panelH, "SCORE", String.valueOf(score));
        drawPanel(c, w - pad - panelW, top, w - pad, top + panelH, "BEST", String.valueOf(best));

        text.setColor(0xFFBFC4E0);
        text.setTextSize(w * 0.04f);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText("LV " + level, pad, top + panelH + getHeight() * 0.034f, text);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(0xFFFFD54F);
        c.drawText("◆ " + coins, w - pad, top + panelH + getHeight() * 0.034f, text);
        text.setTextAlign(Paint.Align.CENTER);
        // level progress bar
        float barY = top + panelH + getHeight() * 0.05f, barH = getHeight() * 0.008f;
        int prevTarget = (level - 1) * 1200;
        float prog = Math.max(0, Math.min(1, (score - prevTarget) / (float) Math.max(1, levelTarget - prevTarget)));
        p.setColor(0xFF2B2F58);
        tmpA.set(pad, barY, w - pad, barY + barH);
        c.drawRoundRect(tmpA, barH / 2, barH / 2, p);
        p.setColor(0xFFFFB300);
        tmpA.set(pad, barY, pad + (w - 2 * pad) * prog, barY + barH);
        c.drawRoundRect(tmpA, barH / 2, barH / 2, p);

        // board panel + empty cells
        p.setColor(0xFF20244A);
        tmpA.set(boardLeft - cell * 0.12f, boardTop - cell * 0.12f,
                boardLeft + boardW + cell * 0.12f, boardTop + boardH + cell * 0.12f);
        c.drawRoundRect(tmpA, cell * 0.22f, cell * 0.22f, p);
        p.setColor(0xFF2B2F58);
        for (int r = 0; r < ROWS; r++)
            for (int col = 0; col < COLS; col++) {
                cellRect(tmpA, cx(col), cy(r), cell * 0.92f);
                c.drawRoundRect(tmpA, cell * 0.16f, cell * 0.16f, p);
            }

        // drop guide
        if (phase == IDLE) {
            int r = Logic.landingRow(board, dragCol);
            float gx = cx(dragCol);
            p.setColor(0x22FFFFFF);
            tmpA.set(gx - cell * 0.46f, boardTop, gx + cell * 0.46f, boardTop + boardH);
            c.drawRoundRect(tmpA, cell * 0.16f, cell * 0.16f, p);
            if (r >= 0) {
                p.setColor(0x55FFFFFF);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(cell * 0.04f);
                cellRect(tmpA, gx, cy(r), cell * 0.9f);
                c.drawRoundRect(tmpA, cell * 0.16f, cell * 0.16f, p);
                p.setStyle(Paint.Style.FILL);
            }
            drawTile(c, currentValue, gx, boardTop - cell * 0.55f, cell * 0.82f, 1f, 1f);
        }

        // tiles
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

        for (int i = 0; i < texts.size(); i++) {
            FloatText ft = texts.get(i);
            float a = 1 - ft.t / ft.life;
            text.setColor(withAlpha(ft.color, a));
            text.setTextSize(ft.size);
            c.drawText(ft.s, ft.x, ft.y, text);
        }

        // tray: NEXT / NOW
        float trayY = boardTop + boardH + cell * 0.7f;
        if (trayY + cell * 0.5f < getHeight()) {
            text.setColor(0xFF8890B8);
            text.setTextSize(w * 0.04f);
            c.drawText("NEXT", w / 2f - cell * 1.0f, trayY - cell * 0.55f, text);
            drawTile(c, nextValue, w / 2f - cell * 1.0f, trayY, cell * 0.7f, 1f, 1f);
            c.drawText("NOW", w / 2f + cell * 1.0f, trayY - cell * 0.62f, text);
            drawTile(c, currentValue, w / 2f + cell * 1.0f, trayY, cell * 0.86f, 1f, 1f);
        }

        // home button
        p.setColor(0xFF2A2F55);
        c.drawRoundRect(homeBtn, homeBtn.width() * 0.28f, homeBtn.width() * 0.28f, p);
        p.setColor(0xFFBFC4E0);
        float bx0 = homeBtn.left + homeBtn.width() * 0.28f, bx1 = homeBtn.right - homeBtn.width() * 0.28f;
        float bh = homeBtn.height() * 0.07f;
        for (int i = 0; i < 3; i++) {
            float by = homeBtn.top + homeBtn.height() * (0.34f + i * 0.16f);
            tmpA.set(bx0, by, bx1, by + bh);
            c.drawRoundRect(tmpA, bh / 2, bh / 2, p);
        }
    }

    private void drawParticles(Canvas c) {
        for (int i = 0; i < particles.size(); i++) {
            Particle pt = particles.get(i);
            float a = Math.max(0, 1 - pt.t / pt.life);
            p.setColor(withAlpha(pt.color, a));
            c.drawCircle(pt.x, pt.y, pt.size, p);
        }
    }

    private void drawLevelComplete(Canvas c) {
        int w = getWidth(), h = getHeight();
        p.setShader(null); p.setColor(0xCC0E1124);
        c.drawRect(0, 0, w, h, p);
        text.setColor(0xFFFFD54F);
        text.setTextSize(w * 0.10f);
        c.drawText("LEVEL " + level, w / 2f, h * 0.30f, text);
        text.setColor(Color.WHITE);
        text.setTextSize(w * 0.07f);
        c.drawText("COMPLETE!", w / 2f, h * 0.30f + w * 0.085f, text);
        // stars
        float sy = h * 0.44f, sx = w * 0.5f, gap = w * 0.12f;
        for (int i = 0; i < 3; i++) {
            text.setColor(i < starsEarned ? 0xFFFFD54F : 0x33FFFFFF);
            text.setTextSize(i == 1 ? w * 0.12f : w * 0.10f);
            c.drawText("★", sx + (i - 1) * gap, sy + (i == 1 ? -w * 0.015f : 0), text);
        }
        text.setColor(0xFFFFD54F);
        text.setTextSize(w * 0.06f);
        c.drawText("+" + rewardEarned + " ◆", w / 2f, h * 0.54f, text);
        text.setColor(0xFFBFC4E0);
        text.setTextSize(w * 0.045f);
        c.drawText("Score  " + score, w / 2f, h * 0.575f, text);
        drawButton(c, continueBtn, playGradient, "CONTINUE", 1f);
    }

    private void drawGameOver(Canvas c) {
        int w = getWidth(), h = getHeight();
        p.setShader(null); p.setColor(0xCC0E1124);
        c.drawRect(0, 0, w, h, p);
        text.setColor(0xFFFF7043);
        text.setTextSize(w * 0.11f);
        c.drawText("GAME OVER", w / 2f, h * 0.34f, text);
        if (newBest) {
            text.setColor(0xFFFFD54F);
            text.setTextSize(w * 0.055f);
            c.drawText("★ NEW BEST!", w / 2f, h * 0.42f, text);
        }
        text.setColor(Color.WHITE);
        text.setTextSize(w * 0.07f);
        c.drawText("Score  " + score, w / 2f, h * 0.50f, text);
        text.setColor(0xFFBFC4E0);
        text.setTextSize(w * 0.05f);
        c.drawText("Best  " + best, w / 2f, h * 0.555f, text);
        drawButton(c, againBtn, againGradient, "PLAY AGAIN", 1f);
        drawButton(c, menuBtn, menuGradient, "MENU", 1f);
    }

    private void drawShop(Canvas c) {
        int w = getWidth(), h = getHeight();
        text.setColor(Color.WHITE);
        text.setTextSize(w * 0.09f);
        c.drawText("SHOP", w / 2f, h * 0.13f, text);
        text.setColor(0xFFFFD54F);
        text.setTextSize(w * 0.05f);
        c.drawText("◆ " + coins, w / 2f, h * 0.175f, text);

        for (int i = 0; i < 3; i++) {
            RectF row = shopRow[i];
            p.setShader(null);
            p.setColor(activeTheme == i ? 0xFF2E3566 : 0xFF20244A);
            c.drawRoundRect(row, cell * 0.18f, cell * 0.18f, p);
            // sample tiles
            int[] vals = {2, 4, 8};
            float ty = row.centerY();
            for (int k = 0; k < 3; k++)
                drawThemeTile(c, vals[k], row.left + cell * (0.6f + k * 0.75f), ty, cell * 0.6f, i);
            text.setColor(Color.WHITE);
            text.setTextSize(w * 0.045f);
            text.setTextAlign(Paint.Align.LEFT);
            c.drawText(THEME_NAMES[i], row.left + cell * 2.7f, row.top + row.height() * 0.4f, text);
            text.setTextAlign(Paint.Align.CENTER);

            boolean owned = (ownedThemes & (1 << i)) != 0;
            String label = activeTheme == i ? "ACTIVE" : owned ? "USE" : (THEME_COST[i] + " ◆");
            int g = activeTheme == i ? 0xFF3A4170 : owned ? 0xFF2E7D32 : (coins >= THEME_COST[i] ? 0xFFFF6A00 : 0xFF555B7A);
            p.setColor(g);
            c.drawRoundRect(shopRowBtn[i], shopRowBtn[i].height() / 2, shopRowBtn[i].height() / 2, p);
            text.setColor(Color.WHITE);
            text.setTextSize(shopRowBtn[i].height() * 0.42f);
            c.drawText(label, shopRowBtn[i].centerX(), shopRowBtn[i].centerY() + shopRowBtn[i].height() * 0.15f, text);
        }
        drawButton(c, backBtn, menuGradient, "BACK", 1f);
    }

    // ----- tile / button / panel primitives (allocation-free) -----

    private void cellRect(RectF out, float cxp, float cyp, float size) {
        float half = size / 2;
        out.set(cxp - half, cyp - half, cxp + half, cyp + half);
    }

    private void drawTile(Canvas c, int value, float cxp, float cyp, float baseSize, float scale, float alpha) {
        drawTileColored(c, value, colorFor(value), cxp, cyp, baseSize, scale, alpha);
    }

    private void drawThemeTile(Canvas c, int value, float cxp, float cyp, float baseSize, int theme) {
        int tier = tierOf(value);
        int[] pal = THEMES[theme];
        drawTileColored(c, value, pal[tier % pal.length], cxp, cyp, baseSize, 1f, 1f);
    }

    private void drawTileColored(Canvas c, int value, int col, float cxp, float cyp, float baseSize, float scale, float alpha) {
        float size = baseSize * scale;
        float half = size / 2;
        int a = clamp((int) (alpha * 255));
        // shadow
        p.setShader(null);
        p.setColor(0x000000); p.setAlpha((int) (0.22f * a));
        tmpB.set(cxp - half, cyp - half + size * 0.06f, cxp + half, cyp + half + size * 0.08f);
        c.drawRoundRect(tmpB, size * 0.18f, size * 0.18f, p);
        // body (cached gradient repositioned via matrix — no per-frame allocation)
        tmpA.set(cxp - half, cyp - half, cxp + half, cyp + half);
        LinearGradient g = tileGradient(col);
        gradMatrix.setScale(1f, size / cell);
        gradMatrix.postTranslate(0, tmpA.top);
        g.setLocalMatrix(gradMatrix);
        p.setShader(g); p.setAlpha(a);
        c.drawRoundRect(tmpA, size * 0.18f, size * 0.18f, p);
        p.setShader(null);
        // gloss
        p.setColor(0xFFFFFF); p.setAlpha((int) (0.16f * a));
        tmpC.set(tmpA.left + size * 0.12f, tmpA.top + size * 0.10f, tmpA.right - size * 0.12f, tmpA.top + size * 0.30f);
        c.drawRoundRect(tmpC, size * 0.10f, size * 0.10f, p);
        p.setAlpha(255);
        // number
        String s = String.valueOf(value);
        float ts = size * (s.length() >= 4 ? 0.30f : s.length() == 3 ? 0.36f : 0.46f);
        text.setColor(withAlpha(0xFFFFFF, alpha));
        text.setTextSize(ts);
        c.drawText(s, cxp, cyp + ts * 0.35f, text);
    }

    private LinearGradient tileGradient(int color) {
        LinearGradient g = gradCache.get(color);
        if (g == null) {
            g = new LinearGradient(0, 0, 0, Math.max(1f, cell),
                    lighten(color, 0.18f), darken(color, 0.16f), Shader.TileMode.CLAMP);
            gradCache.put(color, g);
        }
        return g;
    }

    private void drawButton(Canvas c, RectF r, LinearGradient grad, String label, float scale) {
        float dx = r.width() * (scale - 1) / 2, dy = r.height() * (scale - 1) / 2;
        tmpA.set(r.left - dx, r.top - dy, r.right + dx, r.bottom + dy);
        p.setShader(null);
        p.setColor(0x000000); p.setAlpha(64);
        tmpB.set(tmpA.left, tmpA.top + tmpA.height() * 0.08f, tmpA.right, tmpA.bottom + tmpA.height() * 0.10f);
        c.drawRoundRect(tmpB, tmpB.height() / 2, tmpB.height() / 2, p);
        p.setAlpha(255);
        if (grad != null) p.setShader(grad); else p.setColor(0xFFFF6A00);
        c.drawRoundRect(tmpA, tmpA.height() / 2, tmpA.height() / 2, p);
        p.setShader(null);
        text.setColor(Color.WHITE);
        text.setTextSize(tmpA.height() * 0.42f);
        c.drawText(label, tmpA.centerX(), tmpA.centerY() + tmpA.height() * 0.15f, text);
    }

    private void drawPanel(Canvas c, float l, float t, float rgt, float b, String label, String value) {
        p.setShader(null);
        p.setColor(0xFF2A2F55);
        tmpA.set(l, t, rgt, b);
        c.drawRoundRect(tmpA, (b - t) * 0.3f, (b - t) * 0.3f, p);
        text.setColor(0xFF8890B8);
        text.setTextSize((b - t) * 0.26f);
        c.drawText(label, tmpA.centerX(), t + (b - t) * 0.36f, text);
        text.setColor(Color.WHITE);
        text.setTextSize((b - t) * 0.42f);
        c.drawText(value, tmpA.centerX(), t + (b - t) * 0.82f, text);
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
        if (changed && getWidth() > 0 && getHeight() > 0) {
            for (int i = 0; i < menuTiles.size(); i++) {
                Tile mt = menuTiles.get(i);
                mt.drawX = rng.nextFloat() * getWidth();
                mt.drawY = rng.nextFloat() * getHeight();
            }
        }
    }

    // ----- colour utilities -----
    private static int withAlpha(int color, float a) {
        return (clamp((int) (a * 255)) << 24) | (color & 0x00FFFFFF);
    }
    private static int lighten(int c, float f) {
        return Color.rgb(clamp((int) (Color.red(c) + 255 * f)), clamp((int) (Color.green(c) + 255 * f)), clamp((int) (Color.blue(c) + 255 * f)));
    }
    private static int darken(int c, float f) {
        return Color.rgb(clamp((int) (Color.red(c) * (1 - f))), clamp((int) (Color.green(c) * (1 - f))), clamp((int) (Color.blue(c) * (1 - f))));
    }
    private static int clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    // ----- render-only structs -----
    private static class Fx {
        final Tile tile; final float tx, ty; float t;
        Fx(Tile tile, float tx, float ty) { this.tile = tile; this.tx = tx; this.ty = ty; }
    }
    private static class FloatText {
        final String s; final float x; float y; final int color; final float size, life; float t;
        FloatText(String s, float x, float y, int color, float size, float life) {
            this.s = s; this.x = x; this.y = y; this.color = color; this.size = size; this.life = life;
        }
    }
    private static class Particle {
        float x, y, vx, vy, t, life, size; int color;
    }
}

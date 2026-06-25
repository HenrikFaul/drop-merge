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
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The whole game: menu, gameplay and game-over rendered onto a single custom
 * view. A Choreographer frame callback drives animation; all rules live in
 * {@link Logic} so they stay testable off-device.
 */
public class GameView extends View implements Choreographer.FrameCallback {

    // ---- screens & turn phases ----
    private static final int MENU = 0, PLAYING = 1, GAMEOVER = 2;
    private static final int IDLE = 0, DROPPING = 1, RESOLVING = 2;
    private int screen = MENU;
    private int phase = IDLE;

    private final int COLS = Logic.COLS;
    private final int ROWS = Logic.ROWS;

    // ---- model ----
    private Tile[][] board = new Tile[ROWS][COLS];
    private Tile dropping;                 // tile currently falling into place
    private int currentValue, nextValue;
    private int dragCol = COLS / 2;
    private boolean dragging;

    private int score, best, coins, level = 1;
    private boolean newBest;
    private int comboCount;
    private float resolveTimer;
    private static final float STEP_DELAY = 0.10f;

    private final List<Fx> fx = new ArrayList<Fx>();
    private final List<FloatText> texts = new ArrayList<FloatText>();
    private final List<Tile> menuTiles = new ArrayList<Tile>();

    private float levelFlash;              // >0 shows a "LEVEL UP" banner

    // ---- geometry (computed in onSizeChanged) ----
    private float boardLeft, boardTop, cell, boardW, boardH;
    private final RectF playBtn = new RectF();
    private final RectF againBtn = new RectF();
    private final RectF menuBtn = new RectF();
    private final RectF homeBtn = new RectF();

    // ---- paint ----
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Typeface bold = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);

    private final Random rng = new Random();
    private final SharedPreferences prefs;
    private boolean attached;
    private long lastFrame;
    private float time;

    // Vibrant per-tier palette (index = log2(value)-1, i.e. 2 -> 0).
    private static final int[] PALETTE = {
            0xFFEF5350, // 2    red
            0xFF42A5F5, // 4    blue
            0xFF66BB6A, // 8    green
            0xFFFF9800, // 16   orange
            0xFF26C6DA, // 32   cyan
            0xFFAB47BC, // 64   purple
            0xFFEC407A, // 128  pink
            0xFF7E57C2, // 256  indigo
            0xFFFFCA28, // 512  amber
            0xFFFF7043, // 1024 deep orange
            0xFF9CCC65, // 2048 lime
            0xFF29B6F6, // 4096 light blue
            0xFFFFD54F, // 8192 gold
    };

    public GameView(Context ctx) {
        super(ctx);
        prefs = ctx.getSharedPreferences("dropmerge", Context.MODE_PRIVATE);
        best = prefs.getInt("best", 0);
        coins = prefs.getInt("coins", 0);
        text.setTypeface(bold);
        text.setTextAlign(Paint.Align.CENTER);
        currentValue = spawnValue();
        nextValue = spawnValue();
        setupMenuTiles();
    }

    // ===================================================================
    //  lifecycle / frame loop
    // ===================================================================

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        lastFrame = 0;
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        attached = false;
    }

    @Override public void doFrame(long frameTimeNanos) {
        if (!attached) return;
        float dt = lastFrame == 0 ? 0.016f : (frameTimeNanos - lastFrame) / 1_000_000_000f;
        lastFrame = frameTimeNanos;
        if (dt > 0.05f) dt = 0.05f;       // clamp after pauses
        update(dt);
        invalidate();
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        float margin = w * 0.06f;
        boardW = w - margin * 2;
        cell = boardW / COLS;
        boardH = cell * ROWS;
        boardLeft = margin;
        boardTop = h * 0.30f;
        if (boardTop + boardH > h * 0.82f) boardTop = h * 0.82f - boardH;

        float bw = w * 0.62f, bh = h * 0.085f;
        playBtn.set((w - bw) / 2, h * 0.62f, (w + bw) / 2, h * 0.62f + bh);
        againBtn.set((w - bw) / 2, h * 0.60f, (w + bw) / 2, h * 0.60f + bh);
        float mw = w * 0.46f;
        menuBtn.set((w - mw) / 2, h * 0.72f, (w + mw) / 2, h * 0.72f + bh * 0.9f);
        float hs = w * 0.11f;
        homeBtn.set(margin, h * 0.045f, margin + hs, h * 0.045f + hs);

        // place any existing tiles at their cells
        for (int r = 0; r < ROWS; r++)
            for (int c = 0; c < COLS; c++)
                if (board[r][c] != null) { board[r][c].drawX = cx(c); board[r][c].drawY = cy(r); }
    }

    private float cx(int col) { return boardLeft + col * cell + cell / 2; }
    private float cy(int row) { return boardTop + row * cell + cell / 2; }

    // ===================================================================
    //  update
    // ===================================================================

    private void update(float dt) {
        time += dt;
        if (levelFlash > 0) levelFlash -= dt;

        if (screen == MENU) {
            for (Tile t : menuTiles) {
                t.drawY += t.scale * 18 * dt;     // scale doubles as drift speed
                if (t.drawY > getHeight() + cell) { t.drawY = -cell; t.drawX = rng.nextFloat() * getWidth(); }
            }
        }

        animateTiles(dt);
        animateFx(dt);
        animateTexts(dt);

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
                if (resolveStep()) {
                    resolveTimer = STEP_DELAY;
                } else {
                    endTurn();
                }
            }
        }
    }

    private void animateTiles(float dt) {
        float k = 1 - (float) Math.pow(0.0008, dt);   // smoothing toward target
        for (int r = 0; r < ROWS; r++)
            for (int c = 0; c < COLS; c++) {
                Tile t = board[r][c];
                if (t == null || t == dropping) continue;   // dropping tile animated separately
                t.drawX += (cx(c) - t.drawX) * k;
                t.drawY += (cy(r) - t.drawY) * k;
                if (t.scale != 1f) t.scale += (1f - t.scale) * Math.min(1, dt * 12);
            }
        if (dropping != null) {
            dropping.drawX += (cx(dropping.col) - dropping.drawX) * k;
            dropping.drawY += (cy(dropping.row) - dropping.drawY) * Math.min(1, dt * 9);
        }
    }

    private boolean arrived(Tile t) {
        return Math.abs(t.drawY - cy(t.row)) < cell * 0.06f;
    }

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

    // ===================================================================
    //  turn resolution
    // ===================================================================

    /** One settle step. Returns true if more work remains. */
    private boolean resolveStep() {
        boolean moved = Logic.gravity(board);
        int[] m = Logic.findMerge(board);
        if (m != null) {
            Tile s = board[m[0]][m[1]];
            Tile consumed = board[m[2]][m[3]];
            board[m[2]][m[3]] = null;
            s.value *= 2;
            s.scale = 1.4f;
            comboCount++;
            int gained = s.value * comboCount;
            score += gained;
            coins += 1;
            if (score > best) { best = score; newBest = true; }

            fx.add(new Fx(consumed, cx(m[1]), cy(m[0])));
            texts.add(new FloatText("+" + gained, cx(m[1]), cy(m[0]) - cell * 0.3f,
                    colorFor(s.value), cell * 0.34f, 0.7f));
            if (comboCount >= 2) {
                texts.add(new FloatText("COMBO x" + comboCount, getWidth() / 2f, boardTop - cell * 0.55f,
                        0xFFFFD54F, cell * 0.5f, 0.8f));
            }
            checkLevel();
            return true;
        }
        return moved;
    }

    private void endTurn() {
        phase = IDLE;
        save();
        if (Logic.isFull(board)) {
            screen = GAMEOVER;
            save();
        }
    }

    private void checkLevel() {
        int lv = score / 1000 + 1;
        if (lv > level) {
            level = lv;
            levelFlash = 1.4f;
        }
    }

    private void doDrop(int col) {
        int r = Logic.landingRow(board, col);
        if (r < 0) return;                       // column full — ignore
        Tile t = new Tile(currentValue, r, col);
        board[r][col] = t;
        t.drawX = cx(col);
        t.drawY = boardTop - cell * 0.55f;       // start above the chute
        dropping = t;
        currentValue = nextValue;
        nextValue = spawnValue();
        phase = DROPPING;
    }

    private int spawnValue() {
        int roll = rng.nextInt(100);
        int base = roll < 60 ? 2 : roll < 88 ? 4 : 8;
        // occasionally seed a larger tile as the board grows
        if (score > 4000 && rng.nextInt(100) < 20) base *= 2;
        return base;
    }

    private void startGame() {
        board = new Tile[ROWS][COLS];
        fx.clear();
        texts.clear();
        score = 0;
        level = 1;
        newBest = false;
        comboCount = 0;
        currentValue = spawnValue();
        nextValue = spawnValue();
        dragCol = COLS / 2;
        phase = IDLE;
        screen = PLAYING;
    }

    private void save() {
        prefs.edit().putInt("best", best).putInt("coins", coins).apply();
    }

    /** Called by the activity's back button. */
    public boolean onBack() {
        if (screen == PLAYING || screen == GAMEOVER) {
            save();
            screen = MENU;
            return true;
        }
        return false;
    }

    // ===================================================================
    //  input
    // ===================================================================

    @Override public boolean onTouchEvent(MotionEvent e) {
        float x = e.getX(), y = e.getY();
        int action = e.getActionMasked();

        if (screen == MENU) {
            if (action == MotionEvent.ACTION_DOWN && playBtn.contains(x, y)) startGame();
            return true;
        }
        if (screen == GAMEOVER) {
            if (action == MotionEvent.ACTION_DOWN) {
                if (againBtn.contains(x, y)) startGame();
                else if (menuBtn.contains(x, y)) { screen = MENU; }
            }
            return true;
        }

        // PLAYING
        if (action == MotionEvent.ACTION_DOWN && homeBtn.contains(x, y)) { onBack(); return true; }
        if (phase != IDLE) return true;

        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_MOVE:
                dragging = true;
                dragCol = colAt(x);
                break;
            case MotionEvent.ACTION_UP:
                if (dragging) { dragging = false; doDrop(colAt(x)); }
                break;
        }
        return true;
    }

    private int colAt(float x) {
        int c = (int) ((x - boardLeft) / cell);
        if (c < 0) c = 0;
        if (c >= COLS) c = COLS - 1;
        return c;
    }

    // ===================================================================
    //  drawing
    // ===================================================================

    @Override protected void onDraw(Canvas canvas) {
        drawBackground(canvas);
        if (screen == MENU) drawMenu(canvas);
        else { drawGame(canvas); if (screen == GAMEOVER) drawGameOver(canvas); }
    }

    private void drawBackground(Canvas c) {
        int h = getHeight(), w = getWidth();
        p.setShader(new LinearGradient(0, 0, 0, h, 0xFF1E2140, 0xFF12152B, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(null);
    }

    private void drawMenu(Canvas c) {
        int w = getWidth(), h = getHeight();
        for (Tile t : menuTiles) drawTile(c, t, t.drawX, t.drawY, cell * 0.9f, 0.5f);

        text.setColor(Color.WHITE);
        text.setTextSize(w * 0.135f);
        c.drawText("DROP", w / 2f, h * 0.27f, text);
        text.setColor(0xFFFF9800);
        c.drawText("& MERGE", w / 2f, h * 0.27f + w * 0.135f, text);

        text.setColor(0xFFBFC4E0);
        text.setTextSize(w * 0.045f);
        c.drawText("Drop · Merge · Evolve", w / 2f, h * 0.40f, text);

        // best + coins pill
        text.setColor(0xFFFFD54F);
        text.setTextSize(w * 0.05f);
        c.drawText("BEST  " + best + "      ● " + coins, w / 2f, h * 0.50f, text);

        float pulse = 1 + 0.03f * (float) Math.sin(time * 3);
        drawButton(c, playBtn, 0xFFFF8A21, 0xFFFF6A00, "PLAY", pulse);

        text.setColor(0xFF8890B8);
        text.setTextSize(w * 0.038f);
        c.drawText("Endless mode — tap a column to drop", w / 2f, h * 0.74f, text);
    }

    private void drawGame(Canvas c) {
        int w = getWidth();
        // HUD: score + best panels
        float pad = w * 0.06f, panelW = w * 0.40f, panelH = getHeight() * 0.085f, top = getHeight() * 0.05f;
        drawPanel(c, pad, top, pad + panelW, top + panelH, "SCORE", String.valueOf(score), 0xFF2A2F55);
        drawPanel(c, w - pad - panelW, top, w - pad, top + panelH, "BEST", String.valueOf(best), 0xFF2A2F55);

        // level + coins strip
        text.setColor(0xFFBFC4E0);
        text.setTextSize(w * 0.04f);
        text.setTextAlign(Paint.Align.LEFT);
        c.drawText("LV " + level, pad, top + panelH + getHeight() * 0.035f, text);
        text.setTextAlign(Paint.Align.RIGHT);
        text.setColor(0xFFFFD54F);
        c.drawText("● " + coins, w - pad, top + panelH + getHeight() * 0.035f, text);
        text.setTextAlign(Paint.Align.CENTER);

        // board panel
        p.setColor(0xFF20244A);
        RectF bp = new RectF(boardLeft - cell * 0.12f, boardTop - cell * 0.12f,
                boardLeft + boardW + cell * 0.12f, boardTop + boardH + cell * 0.12f);
        c.drawRoundRect(bp, cell * 0.22f, cell * 0.22f, p);

        // empty cells
        p.setColor(0xFF2B2F58);
        for (int r = 0; r < ROWS; r++)
            for (int col = 0; col < COLS; col++) {
                RectF cellR = cellRect(cx(col), cy(r), cell * 0.92f);
                c.drawRoundRect(cellR, cell * 0.16f, cell * 0.16f, p);
            }

        // drop guide while choosing a column
        if (phase == IDLE) {
            int r = Logic.landingRow(board, dragCol);
            float gx = cx(dragCol);
            p.setColor(0x22FFFFFF);
            c.drawRoundRect(new RectF(gx - cell * 0.46f, boardTop, gx + cell * 0.46f, boardTop + boardH),
                    cell * 0.16f, cell * 0.16f, p);
            if (r >= 0) {
                p.setColor(0x55FFFFFF);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(cell * 0.04f);
                c.drawRoundRect(cellRect(gx, cy(r), cell * 0.9f), cell * 0.16f, cell * 0.16f, p);
                p.setStyle(Paint.Style.FILL);
            }
            // the tile waiting at the chute
            drawTile(c, ghost(currentValue), gx, boardTop - cell * 0.55f, cell * 0.82f, 1f);
        }

        // settled tiles
        for (int r = 0; r < ROWS; r++)
            for (int col = 0; col < COLS; col++) {
                Tile t = board[r][col];
                if (t != null && t != dropping) drawTile(c, t, t.drawX, t.drawY, cell * 0.9f, t.alpha);
            }
        for (Fx f : fx) drawTile(c, f.tile, f.tile.drawX, f.tile.drawY, cell * 0.9f, f.tile.alpha);
        if (dropping != null) drawTile(c, dropping, dropping.drawX, dropping.drawY, cell * 0.9f, 1f);

        // floating texts
        for (FloatText ft : texts) {
            float a = 1 - ft.t / ft.life;
            text.setColor(withAlpha(ft.color, a));
            text.setTextSize(ft.size);
            c.drawText(ft.s, ft.x, ft.y, text);
        }

        // bottom tray: NEXT preview
        float trayY = boardTop + boardH + cell * 0.65f;
        text.setColor(0xFF8890B8);
        text.setTextSize(w * 0.04f);
        c.drawText("NEXT", w / 2f - cell * 1.0f, trayY - cell * 0.55f, text);
        drawTile(c, ghost(nextValue), w / 2f - cell * 1.0f, trayY, cell * 0.7f, 1f);
        text.setColor(0xFF8890B8);
        c.drawText("NOW", w / 2f + cell * 1.0f, trayY - cell * 0.62f, text);
        drawTile(c, ghost(currentValue), w / 2f + cell * 1.0f, trayY, cell * 0.86f, 1f);

        // home button (drawn hamburger — avoids font glyph fallback)
        p.setColor(0xFF2A2F55);
        c.drawRoundRect(homeBtn, homeBtn.width() * 0.28f, homeBtn.width() * 0.28f, p);
        p.setColor(0xFFBFC4E0);
        float bx0 = homeBtn.left + homeBtn.width() * 0.28f, bx1 = homeBtn.right - homeBtn.width() * 0.28f;
        float bh = homeBtn.height() * 0.07f;
        for (int i = 0; i < 3; i++) {
            float by = homeBtn.top + homeBtn.height() * (0.34f + i * 0.16f);
            c.drawRoundRect(new RectF(bx0, by, bx1, by + bh), bh / 2, bh / 2, p);
        }

        if (levelFlash > 0) {
            float a = Math.min(1, levelFlash);
            text.setColor(withAlpha(0xFFFFD54F, a));
            text.setTextSize(w * 0.09f);
            c.drawText("LEVEL " + level + "!", w / 2f, getHeight() * 0.45f, text);
        }
    }

    private void drawGameOver(Canvas c) {
        int w = getWidth(), h = getHeight();
        p.setColor(0xCC0E1124);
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

        drawButton(c, againBtn, 0xFFFF8A21, 0xFFFF6A00, "PLAY AGAIN", 1f);
        drawButton(c, menuBtn, 0xFF3A4170, 0xFF2A2F55, "MENU", 1f);
    }

    // ----- drawing helpers -----

    private RectF cellRect(float cxp, float cyp, float size) {
        float half = size / 2;
        return new RectF(cxp - half, cyp - half, cxp + half, cyp + half);
    }

    private Tile ghostTile = new Tile(2, 0, 0);
    private Tile ghost(int value) { ghostTile.value = value; ghostTile.scale = 1f; ghostTile.alpha = 1f; return ghostTile; }

    private void drawTile(Canvas c, Tile t, float cxp, float cyp, float baseSize, float alpha) {
        float size = baseSize * t.scale;
        RectF r = cellRect(cxp, cyp, size);
        int col = colorFor(t.value);
        // soft drop shadow
        p.setColor(withAlpha(0xFF000000, 0.22f * alpha));
        RectF sh = new RectF(r.left, r.top + size * 0.06f, r.right, r.bottom + size * 0.08f);
        c.drawRoundRect(sh, size * 0.18f, size * 0.18f, p);
        // body gradient (lighter top -> darker bottom = 3D cube feel)
        p.setShader(new LinearGradient(0, r.top, 0, r.bottom,
                withAlpha(lighten(col, 0.18f), alpha), withAlpha(darken(col, 0.16f), alpha), Shader.TileMode.CLAMP));
        c.drawRoundRect(r, size * 0.18f, size * 0.18f, p);
        p.setShader(null);
        // top gloss
        p.setColor(withAlpha(0xFFFFFFFF, 0.16f * alpha));
        c.drawRoundRect(new RectF(r.left + size * 0.12f, r.top + size * 0.10f, r.right - size * 0.12f, r.top + size * 0.30f),
                size * 0.10f, size * 0.10f, p);
        // number
        String s = String.valueOf(t.value);
        float ts = size * (s.length() >= 4 ? 0.30f : s.length() == 3 ? 0.36f : 0.46f);
        text.setColor(withAlpha(0xFFFFFFFF, alpha));
        text.setTextSize(ts);
        c.drawText(s, cxp, cyp + ts * 0.35f, text);
    }

    private void drawButton(Canvas c, RectF r, int top, int bottom, String label, float scale) {
        float dx = r.width() * (scale - 1) / 2, dy = r.height() * (scale - 1) / 2;
        RectF rr = new RectF(r.left - dx, r.top - dy, r.right + dx, r.bottom + dy);
        p.setColor(withAlpha(0xFF000000, 0.25f));
        c.drawRoundRect(new RectF(rr.left, rr.top + rr.height() * 0.08f, rr.right, rr.bottom + rr.height() * 0.10f),
                rr.height() / 2, rr.height() / 2, p);
        p.setShader(new LinearGradient(0, rr.top, 0, rr.bottom, top, bottom, Shader.TileMode.CLAMP));
        c.drawRoundRect(rr, rr.height() / 2, rr.height() / 2, p);
        p.setShader(null);
        text.setColor(Color.WHITE);
        text.setTextSize(rr.height() * 0.42f);
        c.drawText(label, rr.centerX(), rr.centerY() + rr.height() * 0.15f, text);
    }

    private void drawPanel(Canvas c, float l, float t, float rgt, float b, String label, String value, int bg) {
        p.setColor(bg);
        RectF r = new RectF(l, t, rgt, b);
        c.drawRoundRect(r, (b - t) * 0.3f, (b - t) * 0.3f, p);
        text.setColor(0xFF8890B8);
        text.setTextSize((b - t) * 0.26f);
        c.drawText(label, r.centerX(), t + (b - t) * 0.36f, text);
        text.setColor(Color.WHITE);
        text.setTextSize((b - t) * 0.42f);
        c.drawText(value, r.centerX(), t + (b - t) * 0.82f, text);
    }

    private int colorFor(int value) {
        int tier = 0, v = value;
        while (v > 2) { v >>= 1; tier++; }
        if (tier < PALETTE.length) return PALETTE[tier];
        return PALETTE[tier % PALETTE.length];
    }

    private void setupMenuTiles() {
        int[] vals = {2, 4, 8, 16, 32, 64, 128};
        for (int i = 0; i < 7; i++) {
            Tile t = new Tile(vals[i], 0, 0);
            t.scale = 0.6f + rng.nextFloat();     // reused as drift speed on menu
            menuTiles.add(t);
        }
    }

    // place menu tiles once we know the size
    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        if (changed && getWidth() > 0 && menuTiles.size() > 0 && menuTiles.get(0).drawX == 0) {
            for (Tile mt : menuTiles) {
                mt.drawX = rng.nextFloat() * getWidth();
                mt.drawY = rng.nextFloat() * getHeight();
            }
        }
    }

    // ----- colour utilities -----
    /** Returns the RGB of {@code color} with alpha set to {@code a} (0..1). */
    private static int withAlpha(int color, float a) {
        int al = clamp((int) (a * 255));
        return (al << 24) | (color & 0x00FFFFFF);
    }
    private static int lighten(int c, float f) {
        return Color.rgb(clamp((int) (Color.red(c) + 255 * f)), clamp((int) (Color.green(c) + 255 * f)), clamp((int) (Color.blue(c) + 255 * f)));
    }
    private static int darken(int c, float f) {
        return Color.rgb(clamp((int) (Color.red(c) * (1 - f))), clamp((int) (Color.green(c) * (1 - f))), clamp((int) (Color.blue(c) * (1 - f))));
    }
    private static int clamp(int v) { return v < 0 ? 0 : v > 255 ? 255 : v; }

    // ----- small render-only structs -----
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
}

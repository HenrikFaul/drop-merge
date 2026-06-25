package com.dropmerge.game;

/**
 * A single numbered block on the board.
 *
 * The class keeps both the logical grid position (row, col) and the visual
 * render state (drawX, drawY, scale, alpha). Logic mutates row/col; the view
 * smoothly animates the render state toward the cell those coordinates map to.
 *
 * Deliberately free of any Android imports so the game rules can be exercised
 * with a plain JVM test harness (see Logic.selfTest).
 */
public class Tile {
    public int value;
    public int row;
    public int col;

    // Render state (pixels / unit-less), animated by GameView.
    public float drawX;
    public float drawY;
    public float scale = 1f;
    public float alpha = 1f;

    // Decorative drift speed for the menu background tiles (kept separate from
    // scale so a fast tile is not also drawn oversized).
    public float driftSpeed = 1f;

    // True while this tile is sliding/falling and should ignore taps.
    public boolean spawning;

    public Tile(int value, int row, int col) {
        this.value = value;
        this.row = row;
        this.col = col;
    }

    /** log2(value) used to pick a colour. value is always a power of two. */
    public int tier() {
        int t = 0;
        int v = value;
        while (v > 1) { v >>= 1; t++; }
        return t;
    }
}

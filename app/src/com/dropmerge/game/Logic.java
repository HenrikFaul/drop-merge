package com.dropmerge.game;

/**
 * Pure, Android-free game rules for DROP &amp; MERGE.
 *
 * The board is a {@code Tile[ROWS][COLS]} grid. Row 0 is the top, row ROWS-1 is
 * the floor; gravity pulls tiles toward the floor. Dropping a tile into a column
 * lands it on top of that column's stack, then identical neighbours merge into
 * the next power of two, chaining for combos.
 *
 * All methods are static and operate only on the grid + Tile objects, so the
 * rules can be verified on a plain JVM (see {@link #selfTest()} / main).
 */
public final class Logic {
    public static final int COLS = 5;
    public static final int ROWS = 7;

    private Logic() {}

    /** Row a tile would rest in when dropped into {@code col}, or -1 if full. */
    public static int landingRow(Tile[][] b, int col) {
        for (int r = ROWS - 1; r >= 0; r--) {
            if (b[r][col] == null) return r;
        }
        return -1;
    }

    /** True when no column can accept a new tile. */
    public static boolean isFull(Tile[][] b) {
        for (int c = 0; c < COLS; c++) {
            if (landingRow(b, c) != -1) return false;
        }
        return true;
    }

    /**
     * Compact every column toward the floor so there are no gaps. Updates each
     * moved tile's {@code row}. Returns true if anything moved.
     */
    public static boolean gravity(Tile[][] b) {
        boolean moved = false;
        for (int c = 0; c < COLS; c++) {
            int write = ROWS - 1;
            for (int r = ROWS - 1; r >= 0; r--) {
                Tile t = b[r][c];
                if (t == null) continue;
                if (write != r) {
                    b[write][c] = t;
                    b[r][c] = null;
                    t.row = write;
                    moved = true;
                }
                write--;
            }
        }
        return moved;
    }

    /**
     * Find one mergeable pair, scanning bottom-to-top, left-to-right. Vertical
     * matches (tile above) take priority over horizontal (tile to the right).
     * The lower/left tile is the survivor.
     *
     * @return {@code int[]{survivorRow, survivorCol, consumedRow, consumedCol}}
     *         or {@code null} when nothing can merge.
     */
    public static int[] findMerge(Tile[][] b) {
        for (int r = ROWS - 1; r >= 0; r--) {
            for (int c = 0; c < COLS; c++) {
                Tile t = b[r][c];
                if (t == null) continue;
                // vertical: the tile sitting directly on top of this one
                if (r - 1 >= 0 && b[r - 1][c] != null && b[r - 1][c].value == t.value) {
                    return new int[]{r, c, r - 1, c};
                }
                // horizontal: the tile to the right
                if (c + 1 < COLS && b[r][c + 1] != null && b[r][c + 1].value == t.value) {
                    return new int[]{r, c, r, c + 1};
                }
            }
        }
        return null;
    }

    // ----- below: only used by the JVM self-test, never by the app -----

    /** Fully resolves the board (gravity + merges) and returns score gained. */
    static int settleForTest(Tile[][] b) {
        int score = 0;
        while (true) {
            gravity(b);
            int[] m = findMerge(b);
            if (m == null) break;
            Tile survivor = b[m[0]][m[1]];
            b[m[2]][m[3]] = null;        // remove consumed
            survivor.value *= 2;
            score += survivor.value;
        }
        return score;
    }

    static Tile drop(Tile[][] b, int col, int value) {
        int r = landingRow(b, col);
        if (r < 0) return null;
        Tile t = new Tile(value, r, col);
        b[r][col] = t;
        return t;
    }

    static int countTiles(Tile[][] b) {
        int n = 0;
        for (int r = 0; r < ROWS; r++)
            for (int c = 0; c < COLS; c++)
                if (b[r][c] != null) n++;
        return n;
    }

    /** Lightweight assertions covering the core rules. */
    public static boolean selfTest() {
        int pass = 0, fail = 0;

        // 1. Two 2s stacked in a column merge to a 4 at the floor.
        Tile[][] b = new Tile[ROWS][COLS];
        drop(b, 2, 2);
        drop(b, 2, 2);
        int sc = settleForTest(b);
        if (b[ROWS - 1][2] != null && b[ROWS - 1][2].value == 4 && countTiles(b) == 1 && sc == 4) {
            pass++; } else { fail++; System.out.println("FAIL test1 vertical merge"); }

        // 2. Chain: 4 on the floor, drop 2, drop 2 -> 4 -> 8.
        b = new Tile[ROWS][COLS];
        b[ROWS - 1][0] = new Tile(4, ROWS - 1, 0);
        drop(b, 0, 2);
        drop(b, 0, 2);
        sc = settleForTest(b);
        if (countTiles(b) == 1 && b[ROWS - 1][0].value == 8 && sc == (4 + 8)) {
            pass++; } else { fail++; System.out.println("FAIL test2 chain merge"); }

        // 3. Horizontal merge: two 8s side by side collapse to one 16.
        b = new Tile[ROWS][COLS];
        b[ROWS - 1][1] = new Tile(8, ROWS - 1, 1);
        b[ROWS - 1][2] = new Tile(8, ROWS - 1, 2);
        sc = settleForTest(b);
        if (countTiles(b) == 1 && sc == 16) {
            pass++; } else { fail++; System.out.println("FAIL test3 horizontal merge"); }

        // 4. landingRow / isFull.
        b = new Tile[ROWS][COLS];
        if (landingRow(b, 0) != ROWS - 1) { fail++; System.out.println("FAIL test4a"); } else pass++;
        for (int r = 0; r < ROWS; r++) b[r][0] = new Tile(2, r, 0);
        if (landingRow(b, 0) != -1) { fail++; System.out.println("FAIL test4b"); } else pass++;
        if (isFull(b)) { fail++; System.out.println("FAIL test4c (other cols free)"); } else pass++;

        // 5. Gravity pulls a floating tile to the floor.
        b = new Tile[ROWS][COLS];
        b[0][3] = new Tile(2, 0, 3);
        gravity(b);
        if (b[ROWS - 1][3] != null && b[0][3] == null) pass++;
        else { fail++; System.out.println("FAIL test5 gravity"); }

        System.out.println("Logic self-test: " + pass + " passed, " + fail + " failed");
        return fail == 0;
    }

    public static void main(String[] args) {
        if (!selfTest()) System.exit(1);
    }
}

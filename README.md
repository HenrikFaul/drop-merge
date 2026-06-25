# DROP & MERGE — native Android game

A fully playable, **native Android** game built from the concept in
[`drop-merge.png`](drop-merge.png): drop numbered blocks into a column, merge
identical ones into the next power of two, and chain combos for a high score.

> *Drop · Merge · Evolve.*

**Download / install:** [`DropAndMerge.apk`](DropAndMerge.apk) — sideload onto
any Android 5.0+ (API 21) device.

![Game screens](preview.png)

---

## What it is

| | |
|---|---|
| **Name** | Drop & Merge |
| **Package** | `com.dropmerge.game` |
| **Type** | Native Android (Java + custom `Canvas` rendering — no game engine, no WebView) |
| **Min / Target SDK** | 21 (Android 5.0) / 33 (Android 13) |
| **Size** | ~33 KB |
| **Signing** | APK Signature Scheme v1 + v2 + v3 |

## Gameplay

- **Drag across a column and release to drop** the current block. It falls onto
  the column's stack.
- Two blocks with the **same number merge** into double the value — vertically
  or horizontally — and merges **chain** for **combos** (`COMBO x3` etc.) worth
  escalating points.
- **Endless mode:** survive as long as you can; the game ends when the board
  fills up.
- **Best score & coins** persist between sessions (`SharedPreferences`).
- Level milestones, a **NEXT** preview, animated drops/merges, and a colourful
  per-value tile palette — matching the source design sheet.

This maps directly onto the design brief in `drop-merge.png` (genre *Merge +
Idle*, easy drag-and-drop controls, endless mode, combos, unlockable-style
colour themes, offline best score).

## Project layout

```
app/
├── AndroidManifest.xml
├── res/
│   ├── values/strings.xml          # app_name = "Drop & Merge"
│   └── mipmap-*/ic_launcher.png    # launcher icon, all densities
├── src/com/dropmerge/game/
│   ├── MainActivity.java           # single-activity host
│   ├── GameView.java               # menu + gameplay + game-over, frame loop, input, drawing
│   ├── Logic.java                  # pure game rules (gravity, merges) — JVM-testable
│   └── Tile.java                   # a block (logic + render state)
└── build.sh                        # one-command build, no Android Studio / Gradle
DropAndMerge.apk                    # the built, signed APK
```

## Building it yourself

No Android Studio or Gradle required — just a JDK and the Debian/Ubuntu Android
command-line tools:

```bash
sudo apt-get install -y aapt zipalign apksigner default-jdk
cd app
./build.sh          # -> ../DropAndMerge.apk
```

On first run `build.sh` fetches two cached helpers into `app/.build/`:

- `android.jar` — compile-time framework stubs (API 33).
- `dalvik-dx.jar` — a pure-Java `.class → .dex` dexer
  (`com.jakewharton.android.repackaged:dalvik-dx`, from Maven Central).

If you already have an Android SDK, it is used automatically
(`$ANDROID_HOME/platforms/*/android.jar`), or override with
`ANDROID_JAR=… DX_JAR=… ./build.sh`.

The build pipeline is the classic pre-Gradle flow:
`aapt` (resources + manifest) → `javac` → `dalvik-dx` (dex) → `aapt add` →
`zipalign` → `apksigner`.

## Tests

The game rules are isolated in `Logic.java` (no Android imports) and ship with a
self-test that runs on a plain JVM:

```bash
cd app
javac -d /tmp/lt src/com/dropmerge/game/Tile.java src/com/dropmerge/game/Logic.java
java -cp /tmp/lt com.dropmerge.game.Logic     # -> "Logic self-test: 7 passed, 0 failed"
```

## Verification status

Built and verified in this environment:

- ✅ Logic self-tests pass (vertical/horizontal/chain merges, gravity, fill).
- ✅ Compiles cleanly against the Android API 33 stubs.
- ✅ Valid, `zipalign`-ed APK with a correct binary manifest and `classes.dex`.
- ✅ Signature verifies under schemes v1, v2 and v3.
- ✅ Every Android API used is available at the declared `minSdkVersion` 21.

The APK was assembled and validated structurally; it was not launched on a
physical device inside the build sandbox (no emulator/Google image access here),
so give it a quick play after installing.

---

### Magyar összefoglaló

Ez a **DROP & MERGE** — egy teljesen natív Android játék, amit a repóban lévő
`drop-merge.png` terv alapján készítettem. Számozott blokkokat ejtesz az
oszlopokba, az azonos számúak összeolvadnak a következő kettőhatvánnyá, a
láncolatok pedig **kombókat** adnak. Végtelen mód, legjobb pontszám mentése,
színes blokkok, animációk.

A kész, aláírt alkalmazás: **[`DropAndMerge.apk`](DropAndMerge.apk)** — telepítsd
bármilyen Android 5.0+ készülékre (ismeretlen forrás engedélyezése szükséges).
Újraépíteni az `app/build.sh` paranccsal lehet (Android Studio nélkül).

# Smooth Saves

Incremental, memory-mapped background saves for Project Zomboid B42 on huge maps such as RealUSA.
Same save format; removes the multi-second freezes caused by the game's hot save.

- Why and how: [docs/design.md](docs/design.md) (written so it can be proposed to RealUSA)
- Implementation spec: [docs/specs/smooth-saves.md](docs/specs/smooth-saves.md)
- Writers of the saved state, and how each is tracked: [docs/specs/writers.md](docs/specs/writers.md)
- Deviations from the spec: [docs/specs/deviations.md](docs/specs/deviations.md)
- Test report: [docs/specs/test-report.md](docs/specs/test-report.md)

Requires Project Zomboid build 42.22 or later (developed against 42.23.0), ZombieBuddy 2.3.0 or
later, single player. In multiplayer it does nothing. **Only macOS has been run.** On other systems
it uses positional writes instead of memory mapping by default (see Portability in
[docs/design.md](docs/design.md)); none of that has been run on Windows or Linux yet.

## Windows and Linux

Smooth Saves is not tied to macOS. Everything it uses is standard Java (`FileChannel`, the
`java.lang.foreign` memory API for mapping, `Files.move`), and the speedup comes from writing
incrementally, not from memory mapping: on every platform a hot save rewrites only the changed
cells and zones (about 23 KB on the RealUSA save) instead of all 37 MB.

- **How the bytes are written.** With the default `mapping=auto`, macOS writes through a memory map
  and Windows and Linux use positional writes (`FileChannel.write` at the record's offset).
  Positional writes measured offline on the same RealUSA files: about 1 ms for the largest
  `map_meta.bin` area window, 0.8 ms for the largest zone window, p99 up to 4 ms for 100 scattered
  zones. In the game, expect a few milliseconds per hot save on Windows rather than the 2.86 ms
  median measured on macOS (an estimate; not measured on Windows).
- **Why mapping is off by default on Windows.** This is operating-system behaviour, not a Java
  limit: Windows does not allow a file to be truncated or replaced while it is mapped, and the
  game's own full save (sleep, quit) truncates these files. Smooth Saves closes its mappings before
  that save, but if that hook ever failed to apply, the game's full save of those two files would
  fail on Windows. Positional writes hold nothing open between hot saves, so that cannot happen.
  `mapping=on` forces mapping on any platform; only use it on Windows after a run has shown the
  hook works there.
- **Other Windows differences, handled in the code.** Windows has no file identity key
  (`fileKey()` is null), so the guard compares the file's length and modification time instead;
  the atomic rename uses `MOVEFILE_REPLACE_EXISTING`. Details: Portability in
  [docs/design.md](docs/design.md).

**Not yet run on Windows or Linux.** All tests and both in-game sessions so far were on macOS. To
verify on Windows:

1. Build and test against the installed jars:
   `gradlew test -PpzGameJar=<path>\projectzomboid.jar -PpzZbJar=<path>\ZombieBuddy.jar`.
   The fixture-based tests need a `map_meta.bin` and `map_zone.bin` from a save copied into
   `.fixtures/` (they are not in the repository); without them those tests are skipped.
2. Install the mod, play a session with `check=on` and confirm every `[SmoothSaves] save #` line
   ends with `check=meta ok(...) zones ok(...)`.
3. Set `check=off`, play again, and compare the `metagrid=` times with the tables below.

Reports from a Windows or Linux run are welcome.

## Measurements

All numbers are from one RealUSA single-player save on an Apple M1 Pro with 16 GB of RAM, game
build 42.23.0, ZombieBuddy 2.3.4, a 6 GB Java heap and about 35 mods (Viewpoint, MooGL and
others). The player's report from the check-off session: **"The stutter was completely gone once
the game warmed up."**

### The world

| | |
|---|---|
| Map grid | 461 x 294 = 135,534 cells, 23,032 of them with rooms or buildings |
| Rooms / buildings | 882,622 / 137,907 (865,031 / 127,738 in the live world at the in-game runs) |
| Zones | 445,635 |
| `map_meta.bin` / `map_zone.bin` | 13 MB / 24 MB, both rewritten in full by every vanilla hot save |

### Before: vanilla hot saves (Java Flight Recorder, 31 minutes of play)

| | |
|---|---|
| Hot saves | 137, one every 12 to 20 s on average |
| Main-thread time serializing the map metadata | about 108 s (5,387 samples at 20 ms); `map_meta.bin` 77%, `map_zone.bin` 23% |
| Main-thread pauses of at least 1 s / 5 s / 10 s | 62 / 19 / 9; longest 24 s |
| World Streamer time writing those buffers byte by byte | about 26 s (1,282 samples); chunk loading waits meanwhile |
| Chunk saves (all loot, containers, objects) | 68 samples in total: already cheap, untouched by this mod |

The pause lengths are spans of consecutive profiler samples in the save code, so a few may be
back-to-back saves merged into one.

### After: in game, check mode off (139 incremental hot saves)

Main-thread time of the whole metagrid step of each hot save (our two files plus the game's own
small `map_animals.bin` and metacell files), from the mod's log:

| | min | median | p90 | max |
|---|---|---|---|---|
| Whole metagrid step | 0.42 ms | 2.86 ms | 5.41 ms | 12 ms |
| `map_meta.bin` incremental write | 0.11 ms | 0.38 ms | 0.78 ms | 5.38 ms |
| `map_zone.bin` incremental write | 0.13 ms | 1.82 ms | 3.49 ms | 7.70 ms |
| Cells rewritten per save | 9 | 16 | 16 | 16 |
| Zones rewritten per save | 129 | 218 | 218 | 218 |
| Bytes written per save (both files) | 14.1 KB | 22.8 KB | 22.8 KB | 22.8 KB |

So a hot save went from a median pause well over a second (and up to 24 s) to a median of about
3 ms, and from rewriting 37 MB to rewriting about 23 KB. The remaining cost is one full write after
loading a world (2.5 s in this session: 1.4 s for `map_meta.bin`, 0.8 s for `map_zone.bin`) and
after each game full save (sleeping, quitting); it builds the layout tables and checks our
serializer against the game's.

### Correctness: in game, check mode on (55 incremental hot saves)

Every incremental save was followed by the game's own full serialization of both files and a
comparison. All 55 matched (`check=meta ok zones ok`), with no warnings or errors. The same session
measured what the check costs, which is roughly what vanilla pays per save in that part of the map:

| | min | median | p90 | max |
|---|---|---|---|---|
| Check of `map_meta.bin` | 34 ms | 60 ms | 680 ms | 1,172 ms |
| Check of `map_zone.bin` | 96 ms | 112 ms | 267 ms | 463 ms |
| Our incremental `map_meta.bin` write | 0.10 ms | 0.26 ms | 0.67 ms | 1.97 ms |
| Our incremental `map_zone.bin` write | 0.18 ms | 0.44 ms | 3.04 ms | 8.47 ms |

### Offline: the format engines on copies of the save files

From the test suite ([docs/specs/test-report.md](docs/specs/test-report.md)), same machine:

| | memory-mapped (macOS) | positional writes (elsewhere) |
|---|---|---|
| `map_meta.bin`, 10 largest cells (447 KB) | median 0.07 ms, p99 0.10 ms | median 0.19 ms, p99 0.33 ms |
| `map_meta.bin`, largest 4x4 area window (500 KB) | median 0.12 ms | median 0.95 ms |
| `map_zone.bin`, 100 random dirty zones | median 0.04 ms, p99 0.10 ms | median 0.90 ms, p99 4.25 ms |
| `map_zone.bin`, largest area window (272 zones) | median 0.05 ms | median 0.78 ms |
| Full write, `map_meta.bin` (with self-check) | 17 ms warm | 15-17 ms warm |
| Full write, `map_zone.bin` (with self-check) | 147-150 ms warm | 117 ms warm |
| Fast writer for the other files, 8 files / 1.4 MB (streamer thread) | 47 ms flushed, 2 ms unflushed | same |

The in-game numbers are higher than these because the live game's memory is cold, under pressure
and shared with rendering; they are the ones to trust.

### Tests

121 tests, all passing: byte-identical round trips of both real files, randomized incremental
saves compared with full rewrites, the game's own loaders reading our padded files back, every
engine test in both memory-mapped and positional modes, and a forked JVM that runs ZombieBuddy's
real loader to check all 44 hooks are injected and fire. An independent review with mutation
testing found no remaining blockers. Details: [docs/specs/test-report.md](docs/specs/test-report.md).

## Build and install

```sh
./gradlew test          # needs the game installed (the build compiles against its jar)
./gradlew assembleMod   # -> build/mod/SmoothSaves/{42/mod.info, 42/poster.png, 42/icon.png, 42/media/java/SmoothSaves.jar, common/.keep}
./install-local.sh      # copies build/mod/SmoothSaves to ~/Zomboid/mods/SmoothSaves
```

The game and ZombieBuddy jars default to the Steam install on macOS; elsewhere pass
`-PpzGameJar=/path/projectzomboid.jar -PpzZbJar=/path/ZombieBuddy.jar`.

Then enable **Smooth Saves** (it requires ZombieBuddy) in the mod list of your save. ZombieBuddy
asks you to approve Java mods by jar hash; expect to approve this jar on first load and after every
rebuild (the jar is not signed; not verified in a game run).

Put Smooth Saves **last** in the mod list, after every mod that changes how the game saves. Its
`mod.info` already says `loadModAfter=\RealUSA`, so the game orders it after Real USA when Real USA
is enabled and ignores the rule when it is not; any other save-touching mod you have to order by hand.

## Configuration

`~/Zomboid/smoothsaves.properties`, created with these defaults on first start:

| Key | Default | Meaning |
|---|---|---|
| `meta` | `on` | incremental map_meta.bin (rooms and buildings) |
| `zones` | `on` | incremental map_zone.bin (zones) |
| `fastWrites` | `on` | every other hot-save file is written in one bulk write to a temporary file and renamed into place (vanilla writes byte by byte into the truncated file) |
| `check` | `off` | after each incremental save, also run the game's own full serialization and compare (see below) |
| `checkEvery` | `1` | verify every Nth incremental save |
| `padBytes` | `1048576` | zero padding kept after the data of the two mapped files (room to grow without remapping) |
| `logEvery` | `1` | log a timing line every Nth save; `0` logs only problems |
| `mapping` | `auto` | how the two files are patched: `auto` = memory-mapped on macOS, positional writes elsewhere; `on`; `off` |
| `flush` | `on` | flush hot-save writes to storage (fsync/msync) on the World Streamer thread, never the main thread; `off` behaves like the game, which never flushes |

Changes take effect at the next game start. **Check mode costs about as much as the freeze it
removes** (it runs the game's full serialization to compare against), so it is off by default. Turn
it on for a session to verify a world, a new mod list or a game update, then turn it off again (or
use `checkEvery=20`) to get the speed back.

## Reading the log

Lines start with `[SmoothSaves]` in `~/Zomboid/console.txt`.

At startup:
```
[SmoothSaves] Smooth Saves 0.1.0 loaded; config: meta=on zones=on fastWrites=on check=off checkEvery=1 padBytes=1048576 logEvery=1 mapping=auto flush=on; files: mapped
[SmoothSaves] 44 patch targets present in this game build
```
If a target is missing (a game update renamed something) the second line says which; check mode
will report anything that hook would have caught. With `check=on` a warning between the two lines
says saves are not faster while it is on.

First hot save after loading a world is a full write (it costs about two vanilla saves):
```
[SmoothSaves] map_meta.bin full write (first save): 13.1MB in 2300ms; 882622 rooms, 137907 buildings, 0 outside their cell's bounds (indexed in 40ms); hooks so far: ...
[SmoothSaves] map_zone.bin full write (first save): 445635 zones, 41 strings, 23.1MB in 1100ms
```
(timings illustrative). Then one line per hot save:
```
[SmoothSaves] save #12 metagrid=1.20ms meta=0.07ms(4 cells,6.2KB) zones=0.04ms(57 zones,0 appended,3.4KB) check=meta ok(812ms) zones ok(430ms)
```
- `metagrid`: main-thread time of the whole metagrid part of the hot save (our two files plus the
  game's small map_animals.bin and metacell files).
- `meta` / `zones`: our time for each file and what was rewritten. `FULL ...(reason)` means a full
  write and why (first save, the game's own full save happened, a record changed length, a new zone
  name, zones removed, ...). `vanilla(reason)` means the game saved that file itself this time.
- `check=`: the result and cost of check mode. Without check mode the line ends after `zones=`.

Warnings start with `[SmoothSaves] WARN`. The ones that matter:
- `map_meta.bin check: DIFF(...)` / `map_zone.bin check: DIFF(...)`, followed by one line per
  differing cell or zone and `[was marked]` / `[NOT marked]`: an incremental save missed a change.
  The file is rewritten in full immediately (`healed by full write`), so nothing is lost, but please
  report these lines: a `[NOT marked]` entry means a writer that Smooth Saves does not track.
- `incremental saving disabled for this session: self-check failed ...`: our serializer no longer
  matches the game's (likely a game update). The game saves that file itself from then on.
- `error, the game saves this file instead`: an unexpected error; three in a row disable that file.
- `hook ... failed; the next save of the affected file is a full write`: a marking hook threw;
  nothing is lost (the next save rewrites that file in full), but please report it. After 1,000
  such failures the file is handed to the game for the session.
- `map_meta.bin: the game saves this file instead` (or `map_zone.bin: ...`) after a
  `check: DIFF ... heal failed`: check mode found a difference and could not rewrite the file, so
  the game saved it in that same hot save. If the reason was a self-check failure or the game's
  read-buffer limit, the game keeps saving that file for the session (a `disabled` warning says
  so); after an I/O error the next hot save tries a full write again.
- `game full save ...: our files closed`: informational (sleep, quit or a Lua `save()`); the next
  hot save rewrites both files in full.

## Verifying with check mode

1. Set `check=on` (with the default `checkEvery=1`) in `~/Zomboid/smoothsaves.properties`,
   restart the game and play normally for a while: move around, enter buildings, trip an alarm,
   sleep, drive.
2. `grep SmoothSaves ~/Zomboid/console.txt`: every `save #` line should end with
   `check=meta ok(...) zones ok(...)`. Any `DIFF` is logged as a warning with the cell or zone.
3. Compare `meta=`/`zones=` (the incremental cost) with the `check=` times (roughly what vanilla
   pays per hot save).
4. Then set `check=off` in `~/Zomboid/smoothsaves.properties` and restart the game.

## Removing it

Disable the mod in the mod list (or delete `~/Zomboid/mods/SmoothSaves`). Saves need no
conversion: the two files keep the game's format, with up to `padBytes` of zero padding after the
data, which the game's loader ignores, and map_zone.bin's string table carries about 5 KB of
entries no zone uses yet (also ignored by the loader); the next save without the mod rewrites both
files in the game's own way.
`~/Zomboid/smoothsaves.properties` can be deleted.

## Publishing to the Steam Workshop

```sh
./gradlew assembleMod
workshop/stage.sh "change note"   # -> build/workshop/content/mods/SmoothSaves and build/workshop/item.vdf
steamcmd +login <steam user> +workshop_build_item "$PWD/build/workshop/item.vdf" +quit
```

- `workshop/description.bbcode` is the Workshop page text; every upload replaces the page's
  description and title with it, so edit it here, not on the web.
- `workshop/preview.png` (512 px) is the Workshop image; `mod/SmoothSaves/42/poster.png` (256 px) and
  `icon.png` (64 px) are the in-game mod list images. All three are resized from one square image
  (`sips -Z <size> source.png --out ...`). Steam rejects a preview of 1 MB or more.
- `workshop/publishedfileid` holds the Workshop item id. Without it `stage.sh` creates a new, private
  item; with it, uploads update that item and leave its visibility alone.
- steamcmd cannot set tags. `workshop/set-tags.py 3857456007 "Build 42" QoL` sets them, and nothing
  else, through the running Steam client. It replaces all existing tags; the allowed ones are in the
  game's `media/WorkshopTags.txt`.
- Set by hand on the Workshop page, because steamcmd cannot: **ZombieBuddy as a Required Item**, and
  visibility.

## Upstreaming to Real USA

These changes have been offered to the Real USA author (the design write-up is
[docs/design.md](docs/design.md)); no answer yet. If Real USA adopts them:

- Smooth Saves must not run alongside Real USA's version: both would patch the same game methods
  and keep their own layout of `map_meta.bin`/`map_zone.bin`. Either add Real USA's version as
  `incompatible=` in `mod.info` (if it is a separate mod) or have `Main` stand down when it detects
  Real USA's own incremental saver (if it is built into Real USA), and log that it did.
- Then `loadModAfter=\RealUSA` no longer matters for Real USA players; keep Smooth Saves for other
  large maps only if it still helps there.
- Update `workshop/description.bbcode` (its "Future" section) to say which Real USA version makes
  Smooth Saves unnecessary, and upload.

## Layout

- `src/main/java/com/fulcrologic/smoothsaves/core/`: game-independent code (formats, engines,
  mapped file, dirty sets, fast writer, config). Unit-tested without the game.
- `src/main/java/com/fulcrologic/smoothsaves/`: `Main` (ZombieBuddy entry), `Hooks` (what the
  inlined advice calls), `SmoothSaves` (state and logic), `GameMetaSource`/`GameZoneSource`
  (read the live world), `AreaTracker`, and the 44 `Patch_*` classes.
- `mod/SmoothSaves/`: `mod.info`, `poster.png`, `icon.png` and the `common/` folder.
- `workshop/`: Workshop description, preview image and `stage.sh` (see Publishing).
- `tools/WriterScan.java`: the scanner behind `docs/specs/writers.md`.

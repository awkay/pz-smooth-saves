# Test report

Run: `./gradlew clean test assembleMod` on 2026-12-16 (after the review and re-review fixes, and the
patch-target loading fix, deviations item 37), Apple M1 Pro,
macOS, Corretto 25.0.5, Gradle 9.9.4, JUnit 5.13.4, game build 42.23.0 (installed
`projectzomboid.jar`), ZombieBuddy 2.3.4, fixtures from the user's RealUSA save
(`.fixtures/map_meta.bin` 13,085,610 bytes, `.fixtures/map_zone.bin` 24,188,105 bytes).

**Result: 121 tests, 121 passed, 0 failed, 0 skipped.** Whole run about 67 s (the two zone engine
suites take most of it: they parse and compare 445,635 zones after every save). The forked
ZombieBuddy run takes about 1.6 s.

Every engine test runs twice: once with the memory-mapped file (the macOS default) and once with
positional writes (the default on every other system), through `MetaEnginePositionalTest` and
`ZoneEnginePositionalTest`.

All timings are from the tests, on parsed copies of the real files (flat arrays and plain
objects), not from the running game. Reading the live game objects is slower: the game's own
serialization is about 0.8 s per hot save on RealUSA against about 15 ms for the same bytes from
the parsed copies. Applying that factor of about 50 suggests 2 to 5 ms per file per hot save in the
game; **that is an estimate, nothing has been timed in the game.**

## Key numbers

| What | Mapped (macOS) | Positional |
|---|---|---|
| map_meta.bin incremental, 10 largest cells (447 KB) + part 1 | median 0.07 ms, p99 0.10 ms | median 0.19 ms, p99 0.33 ms |
| map_meta.bin, largest 4x4 area window (500 KB), with a flush between saves | median 0.12 ms | median 0.95 ms (1.3 ms in another run) |
| Flush of that window (World Streamer thread) | median 0.15 ms | median 4.3 ms |
| map_zone.bin incremental, 100 random dirty zones + spawned section | median 0.04 ms, p99 0.10 ms | median 0.90 ms, p99 4.25 ms |
| map_zone.bin, largest 2x2 area window (272 zones) | median 0.05 ms | median 0.78 ms |
| map_meta.bin full write (reference, ours, compare, temp file, flush, rename, map) | 17 ms warm, 23 ms cold | 15-17 ms warm |
| map_zone.bin full write (reference, ours, normalized compare, 445,635-entry identity map, file, flush) | 147-150 ms warm, 208 ms cold | 117 ms warm |
| map_meta.bin check (reference + compare) | 4.1 ms | 6.5 ms |
| map_zone.bin check (reference + normalized compare) | 99 ms | 79 ms |
| Fast writer, 8 files / 1.4 MB, flushed and renamed (streamer thread) | median 47 ms (2 ms without the flush) | same |

Per-save write sizes on the fixture (every window position):

| Window | Largest | p90 | Median (windows with data) |
|---|---|---|---|
| map_meta.bin 3 x 3 cells (area inside one cell, plus margin) | 396 KB | 2.3 KB | 333 B |
| map_meta.bin 4 x 4 cells (area on a cell corner, plus margin) | 500 KB | 4.0 KB | 621 B |
| map_zone.bin zones in a 2 x 2 cell window | 272 zones | 57 | 23 |

Spec test 10 asks for "10 dirty cells and 100 dirty zones well under 5 ms": met in both modes at
the median. The 5 ms p99 is asserted for the memory-mapped design; the positional suites assert
p99 under 20 ms (one system call per record; measured p99 up to 4.25 ms, with OS write-back
jitter).

## Mutation checks

The review's 19 mutants left 6 survivors; all are now killed, as are mutants of the new code.
Each was applied to a copy of the source, the named test classes run, and the source restored.

| Mutant | Killed by |
|---|---|
| M2: no per-save re-mark of the loaded area (map_meta.bin) | `whileThePlayerStandsStillTheLoadedAreaIsSavedEverySave`, `theMetaMarginCoversRecordsInTheNeighbouringCells` |
| M2z: no per-save re-mark (map_zone.bin) | `whileThePlayerStandsStillTheLoadedAreaIsSavedEverySave` |
| M3: margin 0 | `theMetaMarginCoversRecordsInTheNeighbouringCells` |
| M4: old area not marked when the area moves | `changesInTheAreaThePlayerLeftAreSaved` |
| M9: sampled-reference reorder check off | `aSwapOfTwoZonesAtSampledPositionsForcesAFullWrite` |
| M10: duplicate zone indices ignored | `aZoneListedTwiceIsRewrittenAtEveryIndex` |
| M12: room hook does not mark its building's owner cell | `aBuildingReachableOnlyThroughTheOwnerIndexIsSavedFromARoomHook` |
| M18: snapshot reads then clears in two steps | `aMarkLandingDuringASnapshotIsNeverLost` |
| N1: hook error does not request a full write | `aFailingMarkingHookForcesAFullWriteOfItsFile` |
| N2: failed heal still returns true (map_meta.bin) | `whenCheckModeCannotHealTheGameSavesTheFileInTheSameSave` |
| N12: failed heal still returns true (map_zone.bin; survived the re-review) | `whenCheckModeCannotHealAZoneDifferenceTheGameSavesTheZoneFileInTheSameSave` |
| N3: error cap does not hand the file to the game | `hooksThatKeepFailingHandTheirFileBackToTheGame` |
| N4: streamer flush does not flush | `ourWritesAreFlushedOnTheStreamerThreadAfterAHotSave` |
| N5: unused strings dropped at full writes | `newStringsForceAFullWriteAndKeepTheTableStable`, `stringsAreNeverDroppedDuringASessionSoANewOneCostsOneFullWrite` |
| N6: scratch size hint ignored | `releaseFreesTheBuffersButRemembersTheirSize` |
| N7: positional guard ignores modification time | `anExternalWriteOfTheSameLengthIsDetectedByTheModificationTime` |
| No zone-string seeds | `aFishingSessionCausesNoFullWritesAfterTheFirst` (48 full writes instead of 0) |
| Original `Main` (before item 37) with a startup failure injected before its target report | `zombieBuddyTransformsEveryTargetClassAndTheHooksFire`: "target classes ZombieBuddy never transformed: [zombie.randomizedWorld.randomizedZoneStory.RandomizedZoneStoryBase]" |

Earlier claim corrected: the first report said disabling the meta area marks made
`hotSavesTrackHookedAreaAndAppendedChangesAndMatchTheGame` fail. That was true only for disabling
the whole tracker: that test moves the area every iteration, so the per-save re-mark (M2), the
margin (M3) and the old-area mark (M4) were not exercised by it. The three area tests above now
cover each piece separately.

## Tests, by spec item

### 1. Meta round trip on the real fixture: `MetaFormatTest` (2)
Parse and re-write map_meta.bin: byte-identical; writer offsets equal parser offsets; every cell
length is `8 + 10*rooms + 23*buildings`. Fixture: version 253, 461 x 294 cells, 23,032 with data,
882,622 rooms, 137,907 buildings, part 1 = 3,233 bytes. Comparison reports the one changed cell
and part 1.

### 2 and 3. Meta engine: `MetaEngineTest` and `MetaEnginePositionalTest` (11 each)
- 80 incremental saves with 1,644 random changes (fixed seed), part 1 resized 20 times: every
  save byte-identical to a full re-serialization, padding zero, cells written = cells marked.
- An unmarked change is reported by check with its cell and healed; the marked set is reported.
- **New:** a check difference whose heal fails (our writer drifts from the game's, so the heal's
  self-check fails twice) sets `healFailed`, disables the engine and leaves nothing open.
- A one-off self-check mismatch is retried; a repeatable one disables the engine and writes nothing.
- Structure changes force a full write: bounds, a marked cell's record length, the game's
  truncate-and-rewrite, a different world, a deleted file, a different save path.
- The file never exceeds the game's read buffer.
- **New:** `windowSizesAndTimesOnTheFixture` (numbers above).
- Performance on the fixture (numbers above).

### 4. Zone round trip on the real fixture: `ZoneFormatTest` (3)
Byte-identical with the file's own string order; normalized-equal with our stable and shuffled
orders; field-level differences reported. Fixture: 41 strings, 445,635 zones (123,766 polylines),
312,187 with an empty name.

### 5. Zone engine: `ZoneEngineTest` and `ZoneEnginePositionalTest` (18 each)
- 60 incremental saves of random changes (792 field changes, 152 renames to existing strings, 169
  same-length geometry changes, 158 appends, 148 spawned-section changes, 168 duplicate/foreign
  marks): all normalized-equal to a full write.
- New strings force one full write and keep existing indices; removals, a remove-plus-append, the
  removal hook and a replaced list force full writes; record length changes force full writes; the
  guard and identity changes force full writes; an unmarked change is reported `[NOT marked]` and
  healed; self-check retry and disable; marks before the first full write are ignored; read-buffer
  limit.
- **New:**
  - `aFishingSessionCausesNoFullWritesAfterTheFirst`: 300 saves, 38 fishing zones registered as
    ("0", "Fishing"), 665 catches renaming zones to "1", "2", ... (up to 52), 21 resets to "0", and
    41 ("", "GrassRegrowth") zones: 0 full writes after the first.
  - `stringsAreNeverDroppedDuringASessionSoANewOneCostsOneFullWrite`: "1500" (beyond the seeds)
    costs one full write. It survives a later full write while unused, and using it again stays
    incremental.
  - `aCheckDifferenceWhoseHealFailsIsReportedSoTheGameSaves`.
  - `aSwapOfTwoZonesAtSampledPositionsForcesAFullWrite` (M9).
  - `aZoneListedTwiceIsRewrittenAtEveryIndex` (M10).
  - `appendsAreWrittenInOneBlockWithTheCountLast`: 2,000 appends that grow the file.
  - `areaWindowZoneCountsAndTimeOnTheFixture`.

### 6. Save files: `MappedSaveFileTest` (12) and `ChannelSaveFileTest` (6, new)
Mapped: padding zero, growth within and beyond the padding, shrink zeroing, out-of-range writes
refused, external truncate-and-rewrite (shorter or longer) detected and never touched afterwards,
replacement by rename and deletion detected, 300 map/close cycles released. In a separate JVM, a
deliberate write into a truncated mapping raised `java.lang.InternalError`; the JVM did not crash
(informational).

Positional, new:
- create writes data plus zero padding, and nothing is held open afterwards;
- 50 saves of writes, growth and shrink keep the invariants, the channel is held only during a
  save, and our own writes never trip the guard;
- external truncate-and-rewrite is detected;
- an external write of the same length is detected by the modification time;
- replacement and deletion are detected;
- platform selection (`mapping=auto` maps only on macOS).

### 7. Fast writer: `FastWriterTest` (6) and the game-class test
Byte-identical to the game's byte loop for 27 random buffers and through a real
`ByteBufferPooledObject`; atomic replacement with a new inode; failures leave the original intact.
**New:** timing of a typical batch with the flush (numbers above).

### 8. Concurrency: `ConcurrencyTest` (8)
- `DirtyCells`: 8 threads x 400,000 marks against continuous snapshots; none lost.
- **New:** `aMarkLandingDuringASnapshotIsNeverLost`. One mark at a time on a single 64-bit word,
  each waiting until a concurrent snapshot has seen it: 17.7 million marks, none lost. The
  two-step snapshot mutant (M18) fails it.
- `DirtySet`: 6 threads x 200,000 marks with concurrent drains; none lost; overflow reported.
- `IdentityIntMap`: 1,000,000 random operations against `IdentityHashMap`; 445,635 entries in about
  8 MiB.

### 9. Game-class integration: `GameIntegrationTest` (18)
Real game classes on synthetic worlds, hooks called as the inlined advice calls them:
- our cell writer equals `IsoMetaGrid.save` on 25 random worlds;
- 41 hot saves with setter hooks, an owner-indexed stray room, a moving area, and appended zones:
  every save matches the game, and check reports ok;
- an unhooked change outside any area is caught by check and healed;
- the game's full save, a zone removal, and world unload;
- multiplayer, a non-main thread, and other files all leave the save to the game;
- the fast writer through a real pooled buffer;
- `Main` finds all 44 targets.

**New:**
- `whileThePlayerStandsStillTheLoadedAreaIsSavedEverySave`: area set once, unhooked writes inside
  it on every save (lightsActive, explored, zone hourLastSeen); check ok on all 6 saves.
- `theMetaMarginCoversRecordsInTheNeighbouringCells`: unhooked changes to rooms stored in the eight
  cells around an area that lies inside one cell; check ok.
- `changesInTheAreaThePlayerLeftAreSaved`: unhooked changes in an area, then the area moves far away
  before the next save; check ok.
- `aBuildingReachableOnlyThroughTheOwnerIndexIsSavedFromARoomHook`: what `doAlarm(room)` does.
- `aFailingMarkingHookForcesAFullWriteOfItsFile`: an injected failure in a room hook makes the next
  map_meta.bin save full (map_zone.bin stays incremental), and the same for a zone hook.
- `hooksThatKeepFailingHandTheirFileBackToTheGame`: after 1,000 failures, map_meta.bin returns to
  the game for the session; map_zone.bin is unaffected.
- `whenCheckModeCannotHealTheGameSavesTheFileInTheSameSave`: an unmarked room added to a cell plus
  a read limit the corrected file would exceed. The hook returns false in that same save, so the
  game writes the file.
- `whenCheckModeCannotHealAZoneDifferenceTheGameSavesTheZoneFileInTheSameSave`: the zone twin. A
  polyline zone gains two points without a mark and the read limit forbids the longer file. Check
  finds the difference, the heal fails, the hook returns false, and the zone engine stays disabled.
- `theGamesOwnLoadersReadOurFilesIncludingPaddingAndUnusedStrings`: after 10 incremental saves with
  hooks, appends and catch-count renames, a fresh copy of the world is loaded with the game's own
  `IsoMetaGrid.load` and `IsoMetaGrid.loadZone`, given our padded files with more than 1,000 table
  entries. Saving it again equals the original world byte for byte (meta) and normalized (zones).
  `StashSystem`'s Lua-based initialisation is skipped by pre-setting its list; everything else is
  the game's code.
- `ourWritesAreFlushedOnTheStreamerThreadAfterAHotSave`: the first streamer file write after a hot
  save flushes both files, once.
- `positionalWritesWorkEndToEnd`: 10 incremental saves plus the game's full save, with
  `mapping=off`.

`StringCodecTest` (2) compares our string codec with `GameWindow.WriteString`/`ReadString` on 2,012
inputs.

### 10. Performance
See the tables above.

### 11. Patch wiring: `PatchWiringTest` (3)
All 44 patches bind the intended declared methods (ZombieBuddy 2.3.4 matching re-implemented) with
compatible advice; the patch list equals the `@Patch` classes in the package.

**New: `zombieBuddyTransformsEveryTargetClassAndTheHooksFire`** runs ZombieBuddy's real engine in
a forked JVM: the game's JRE (Zulu 25.0.5.1, `PlugIns/jre-aarch64`; the build JDK if absent),
`-javaagent:ZombieBuddy.jar`, the game jar and our classes, and a temporary `user.home` (nothing
touches `~/.zombie_buddy` or `~/Zomboid`). It calls ZombieBuddy's own
`Loader.ApplyPatchesFromPackage(pkg, null, MAIN)` (by reflection, with our classes in
`g_known_jars` standing in for the mod jar), so the order is ZombieBuddy's: `Main.main`, then
`PatchEngine.applyPatches`. If those internals change, it falls back to `Main.main` followed by the
public `applyPatches`. It asserts:
- (a) every one of the 19 target classes named by the `@Patch` annotations has a
  `[ZB] Transformed:` line (at install or at first load);
- (b) no ZombieBuddy or ByteBuddy line with `ERROR`, `IGNORED` or `not found` after `Main.main`;
- (c) `Class.forName(target, true, ...)` raises no `VerifyError`, `ClassFormatError` or
  `IncompatibleClassChangeError` (all 19 also initialized without error);
- (d) every one of the 44 advices is inlined into its named method (an observer transformer
  registered after ByteBuddy's captures each target's bytes on a second retransformation, and ASM
  finds a call to `Hooks` in that method), and calling `RoomDef.setExplored`,
  `BuildingDef.setAlarmed` and `Zone.setX` fires the `room.setExplored`, `building.setAlarmed`
  and `zone.geometry` hooks (counters 0 -> 1). `doRandomStory` cannot be called there: it reads
  `SandboxOptions`, whose initialization runs Lua and fails without the game. It is covered by
  (a) and the bytecode check.
It is skipped with a message if the game jar or ZombieBuddy jar is absent.

Before and after (each run of this test alone):

| `Main` | Result |
|---|---|
| original | passes: its report of which target methods exist already loads every target with `Class.forName(t, false, ...)`, so all 19 are retransformed at install |
| original, startup failure injected (the report loop is skipped) | **fails**: `RandomizedZoneStoryBase` never transformed (the bug) |
| fixed | passes |
| fixed, startup failure injected | passes (targets are loaded first, outside the `try`) |

The lead's probe, which skips `Main.main`, also leaves `RandomizedZoneStoryBase` untransformed; the
JVM's class-loading-cause log there shows it loaded by `Class.getDeclaredFields` inside ByteBuddy's
`ExecutingTransformer.doTransform` during the install-time retransformation (deviations item 37).

### Other
- `ConfigTest` (2): defaults (including the new `mapping` and `flush` keys); bad values reported.
- `ScratchTest` (1, new): released buffers come back at their previous size in one serialization
  pass.

## Not tested (and why)

- **The mod inside the game.** Not run (instruction). Untested as a result:
  - ZombieBuddy applying the 44 patches in the game itself (ZombieBuddy's engine applying them in a
    forked JVM is tested, see 11);
  - in-game timings, including the 2 to 5 ms estimate;
  - RealUSA alongside;
  - the jar approval prompt.
- **Windows and Linux.** Not run. Positional mode was exercised on macOS only: same code, but a
  different file system. `fileKey()` being null was not exercised (macOS has keys).
- **Real `IsoChunkMap` objects.** The area hook is exercised through `SmoothSaves.chunkMapUpdated`.
- **Polyline/polygon zones registered into metachunks** (they need the native clipper). They are
  saved and compared in the tests but are not in metachunks there. The loader test uses rectangle
  and point-free worlds for the same reason.
- **Crash consistency** of a partly applied incremental save (process killed inside a copy), and
  actual power-loss durability, are not tested.

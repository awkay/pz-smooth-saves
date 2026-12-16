# Deviations from the spec, and verified facts

Each item: what the spec said, what was done, why. Verifications the spec asked for are listed
first.

## Verified against the game and ZombieBuddy

1. **`GameWindow.WriteString(ByteBuffer, String)` encoding.** `GameWindow.StringUTF.save`: `short`
   byte length, then UTF-8 from a `CharsetEncoder` with `CodingErrorAction.REPLACE` (a lone
   surrogate becomes `?`); `null` and `""` both write `short 0`; `ReadString` returns `""` for any
   length `<= 0`. `StringCodec` reproduces it; `StringCodecTest` compares it byte for byte with the
   game's own `GameWindow.WriteString`/`ReadString` on 2,011 strings (random BMP text, lone
   surrogates, emoji, NUL, 5,000-character strings) and `null`. As the spec says.
2. **Zone string table and `Zone.save` layout** match the spec's section 7.1, byte for byte, on the
   real 24 MB fixture (`ZoneFormatTest`: parse and re-write with the file's own string order is
   byte-identical). Details the spec did not state: the geometry type byte is the
   `ZoneGeometryType` ordinal (`INVALID`=0 is a rectangle, `Point`=1, `Polyline`=2, `Polygon`=3);
   points are written whenever the type is not `INVALID` (including `Point`); the loader treats an
   out-of-range ordinal as 0 and `polylineWidth` is read back clamped to 0..255 from a signed byte;
   `z` is written as a byte. Fixture: 41 strings, 445,635 zones (123,766 polylines, no polygons or
   points), 312,187 zones with an empty name, no spawned-zombie entries. `loadZone` also drops
   zones of type `WorldGen` on load (saving them is harmless; we write what the game writes).
3. **map_meta.bin layout** matches spec 6.1 byte for byte on the 13 MB fixture (`MetaFormatTest`):
   version 253, grid 461 x 294 = 135,534 cells, 23,032 with data, 882,622 rooms, 137,907
   buildings, part 0 ends at 13,082,377, part 1 is 3,233 bytes. The loader iterates
   `minX..maxX, minY..maxY`, so the file's grid is `(maxX-minX+1) x (maxY-minY+1)`; the engine
   requires `gridX()`/`gridY()` to equal that (otherwise it disables itself for the session).
4. **ZombieBuddy scans only the exact package.** In the installed ZombieBuddy 2.3.4
   (`PatchEngine.collectPatches`, decompiled from the installed jar, same logic as the reference
   copy) ClassGraph scans the package and subpackages, but a `@Patch` class is used only if
   `patchClass.getPackage().getName().equals(packageName)`. All 44 patch classes are directly in
   `com.fulcrologic.smoothsaves`; the game-independent code is in `com.fulcrologic.smoothsaves.core`
   (it holds no patches). `Main.main` runs before the patches are applied
   (`Loader.ApplyPatchesFromPackage` calls `main`, then `PatchEngine.applyPatches`, for a mod jar
   loaded in the `MAIN` phase; `PreMain` is used only for jars whose manifest has `ZB-Preload`, which
   ours does not). Re-checked by decompiling the installed jar, and exercised in a forked JVM (item 37).
   The jar is added with `Instrumentation.appendToSystemClassLoaderSearch`, so the inlined advice
   in game classes can call `Hooks`.
5. **Method matching.** ZombieBuddy matches `methodName` among the target class's *declared*
   methods only (ByteBuddy `getDeclaredMethods().filter(...)`), so every patch names the declaring
   class. Overloads are filtered by the advice's `@Argument` types; an advice with no plain
   arguments matches every overload unless `strictMatch = true` restricts it to no-argument
   methods. `PatchWiringTest` re-implements that rule and checks, against the installed game jar
   loaded without initialization, which overloads each patch binds to and that `@This`,
   `@Argument(n)` and skipOn return types are compatible. Five patches bind two overloads on
   purpose (`AmbientStreamManager.doAlarm`, `AmbientSoundManager.doAlarm`,
   `VirtualZombieManager.addZombiesToMap`, `addIndoorZombiesToChunk`, `IsoBuilding.setAllExplored`:
   one overload delegates to the other, a double mark is harmless). `IsoMetaGrid.save` uses
   `strictMatch` so it binds `save()` only, not `save(ByteBuffer)` (which we call ourselves).
6. **Main thread detection.** `zombie.MainThread.mainThread` (public static, the thread
   `MainThread.init` starts; `GameWindow.gameThread` is the same object). The hot save runs there
   through `MainThread.invokeOnMainThread`. If the current thread is not it, the file is left to
   the game (logged once).
7. **Who calls the game's full save.** `IsoMetaGrid.save()` is called by `IsoCell.save` (from
   `GameWindow.save`, whose callers are `GameWindow.exit`, Lua `save()`, `SleepingEvent.wakeUp`,
   `IngameState.updateInternal`, `ModalDialog.Clicked` on the main thread, and
   `GameLoadingState$1.runInner` on the loading thread before the world runs) and
   `ServerMap.SaveAll` (server). Besides the file-identity guard, Smooth Saves hooks it (OnEnter)
   and closes both mappings under its lock first (see item 14).
8. **Zone geometry after load.** Only `DebugStoryPacket.processServer` (multiplayer server) calls
   `Zone.setX/setY/setW/setH`; `Zone.Dispose()` clears `points` (called on zone reload and world
   unload). `Zone.difference` builds new zones. All four setters and `Dispose` are hooked anyway
   (see item 10 for why same-length geometry changes are safe).
9. **`RoomDef.copyFrom` callers.** Only `BRERoom.copyFrom` (Building Rooms Editor, a debug tool),
   which copies into a new editor room. It never modifies a saved room. Listed as not covered in
   `writers.md` (debug tool).

## Deviations

10. **Zones: whole-record rewrite instead of patching 13 mutable bytes (spec 7.3, 7.5.3).** A dirty
    zone is re-serialized with the game's own `Zone.save(ByteBuffer, Map)` against our string
    table; if the record keeps its length it is copied over the old one, otherwise a full write
    follows. Why: the record code is then always the game's (a future field is picked up, and
    caught by the self-check if the framing changes), same-length geometry changes are handled,
    and no per-zone mutable-block offsets need to be stored (only `int[] zoneOffset`, 1.8 MB).
    Cost: about 50 bytes per dirty zone instead of 13.
11. **Full writes are atomic (spec 6.3 said truncate + write).** The data plus zero padding is
    written to `<file>.smoothsaves.tmp`, flushed to storage (`force`), and renamed over the target,
    then mapped (or kept for positional writes). A crash or power loss during a full write leaves the
    previous complete file instead of a truncated one. The flush costs about 6 ms on the main thread
    for map_meta.bin (measured full write: 17 ms instead of 11 ms on the parsed fixture).
12. **Guard condition is stricter (spec 5 said `size < mappedSize`).** The mapping is dropped if the
    file key differs, the file is missing, or its length differs from `mappedSize` in either
    direction (we always keep the file exactly as long as the mapping). A game rewrite longer than
    our mapping is therefore also detected.
13. **Mapped size rounding.** Rounded up to 64 KiB (a multiple of the 4 KiB and 16 KiB pages) rather
    than querying the page size, which the JDK does not expose publicly.
14. **Extra lifecycle hooks (not in the spec):** `IsoMetaGrid.save()` OnEnter (close mappings before
    the game truncates), `IsoMetaGrid.Dispose()` OnEnter (world unload), `IsoMetaGrid.loadZone`
    OnEnter (zones are reloaded: forget the layout; also stops `Zone.load` -> `setOriginalName`
    from filling the dirty set with 445,635 zones), `IsoMetaGrid.removeZone` OnExit (flags a zone
    full write), `IsoMetaGrid.saveToBufferMap` OnEnter/OnExit (timing and the per-save log line).
    `ChunkSaveWorker.writeBufferToDisk` closes our mapping first even when `fastWrites=off`.
15. **Extra marking hooks (not in the spec), from the writer scan:**
    `AmbientSoundManager.doAlarm` (declares its own `doAlarm`, like `AmbientStreamManager`;
    `BaseAmbientStreamManager.doAlarm` is abstract), `VirtualZombieManager.addIndoorZombies`
    (private) and `addIndoorZombiesToChunk`, `RBBasic.checkForTableSpawn`,
    `addRandomDeadSurvivorStory`, `doRandomDeadSurvivorStory` (the only callers of
    `randomizeBuilding`/`randomizeDeadSurvivor` besides `ChunkLoaded`; 14 `RB*` and 22 `RDS*` classes
    write `alarmed` directly), `IsoBuilding.setAllExplored` (writes `alarmed`),
    `IsoLightSwitch.switchLight` (writes `lightsActive`), `WorldRegionToMetaGrid.removeFromMetaGrid`
    (private), `RandomizedRanchBase.doRandomRanch` (private, writes `hourLastSeen`),
    `IsoChunk.updateVehicleStory` (writes `hourLastSeen` of a zone it looks up; marks the chunk's
    cell for the zone area fallback), `Zone.setX/setY/setW/setH/Dispose`.
16. **Spec hooks that do not exist:** `Zone.checkStreamed`, `Zone.unloading`, `Zone.discard` are not
    declared by `Zone` or any subclass in 42.23 (`AnimalZone`, `IsoMannequin$MannequinZone`,
    `VehicleZone`, `WorldGenZone`). Not hooked.
17. **Area marks.** Implemented as: when a chunk map's area changes, mark both the old and the new
    area (the old one may hold changes made while it was loaded); at every save, mark every
    current area. For map_meta.bin the marked rectangle is the area plus a 256-square margin on
    each side, so rooms and buildings near the area whose record lives in a neighbouring cell are
    included (measured cost: the 10 largest cells of the fixture, 447 KB, rewrite in 0.07 ms). The
    zone fallback (spec 8.2.3) uses only the area cells (no margin, not the hook-marked cells):
    every zone in those cells' metachunks is rewritten. RealUSA patches
    `IsoChunkMap.CalcChunkWidth` (view distance), so the area can be larger than the vanilla 152
    squares; nothing assumes a size (an area spanning more than 4,096 cells is treated as garbage
    and ignored).
18. **Owner index (not in the spec).** Rooms and buildings are marked through their bounding
    rectangle. After each map_meta.bin full write, every room/building whose bounds do not
    overlap the cell whose record stores it is put in an identity map (object -> cell), consulted
    on every mark. The count is logged at each full write; the reviewer should look at it in a
    real RealUSA log (expected 0 or small).
19. **`IdentityIntMap` is not concurrent (spec 8 / test 8).** It is built and read only on the save
    thread. Marks from other threads go into `DirtySet` (a locked identity set, allocation-free
    once sized) and are resolved to indices on the save thread. Test 8 covers `DirtyCells` and
    `DirtySet` under concurrency and `IdentityIntMap` with a 1,000,000-operation randomized
    comparison against `IdentityHashMap`. Memory for 445,635 zones: 1,048,576 slots x 8 bytes = 8 MiB
    (at the target, not under it).
20. **Self-check retried once.** A full-write self-check mismatch is retried (both serializations
    again) before the file is disabled for the session, so another thread changing a flag between
    the game's serialization and ours does not switch the mod off. A repeatable difference still
    disables it.
21. **Marks before the first full write are ignored** (no layout yet), and both engines are disarmed
    on world unload and zone reload.
22. **Files larger than the game can read back are never written by us.** The game reads these files
    into `SliceY.SliceBuffer` (10 MB vanilla, 64 MB with RealUSA). Padding is capped so data plus
    padding stays within that capacity (when data alone fits); if the data itself would not fit,
    the engine disables itself for the session and the game saves as it always did (it overflows
    and keeps the old file, as in vanilla).
23. **Errors.** Any exception in our save path makes that file fall back to the game for this save
    (mapping closed, layout dropped); three consecutive errors disable that file for the session.
    The spec did not set a limit.
24. **String table.** `null` names are normalized to `""` (both encode to an empty string and read
    back as `""`; the game's HashSet can hold both, giving two empty entries). The table only grows
    during a session: each full write keeps every previous string at its index (used or not), then
    appends strings in use that are new (first-seen order: zone order; name, type, original name),
    then the seeds below. If that exceeded 32,767 entries, unused strings are dropped first; over
    32,767 strings in use disables the zone engine (the game throws in that case too).
    Seeds (`StringTable.DEFAULT_SEEDS`, 1,004 strings, about 5 KB): `""`, `Fishing`, `GrassRegrowth`,
    `Nav` and `"0"` to `"999"`. Why: `FishSchoolManager.catchFish` renames a fishing zone to
    `String.valueOf(catches + 1)` (name and original name), `updateFishingData` resets it to `"0"`,
    `getOrCreateFishingZone` registers `("0", "Fishing")`, `IsoGridSquare.removeGrass` registers
    `("", "GrassRegrowth")`, `WorldMapStreet.registerNavZone2` registers `("", "Nav")`. Without
    seeds every catch count not in use forced a full zone write (48 in a simulated 300-save fishing
    session; 0 with seeds). A zone's count grows by one per fish caught in its 40 x 40 area and
    resets to "0" after 7,200 game minutes without a catch; staying under 1,000 is an assumption
    about ordinary play, not verified. A higher count costs one full write and then stays in the table.
    Biome foraging zone types (`ZoneGenerator.genForaging`, from map data) cannot be listed in
    advance; each new one costs one full write per session. Unused entries are harmless to the
    loader (`loadStringMap` maps index to string; verified by loading our file with the game's own
    `IsoMetaGrid.loadZone` in `GameIntegrationTest`). Placeholder entries overwritten in place were
    considered and rejected: a table entry can only be replaced by a string of exactly the same
    byte length.
25. **Check mode** also writes `[was marked]` / `[NOT marked]` on every differing cell or zone line,
    and heals with a full write. For zones the comparison is normalized (strings resolved), by
    field.
26. **Logging.** One line per save, e.g.
    `[SmoothSaves] save #12 metagrid=1.20ms meta=0.07ms(4 cells,6.2KB) zones=0.04ms(57 zones,0 appended,3.4KB) check=meta ok(812ms) zones ok(430ms)`.
    `metagrid` is the whole `IsoMetaGrid.saveToBufferMap` call on the main thread (both files plus
    the game's own map_animals.bin and metacell files). "Which patches applied" cannot be known in
    `Main` (ZombieBuddy applies them afterwards); `Main` logs whether every target method exists in
    the running game, and every full write logs how often each hook has fired so far.
27. **Configuration file.** `java.util.Properties` keeps an inline `# comment` as part of the value,
    so the generated default file puts comments on their own lines, and the parser strips inline
    comments anyway. Unknown keys and bad values are reported and ignored.
28. **Durability (not in the spec).** The fast writer flushes each temporary file before the rename
    (World Streamer thread; measured about 44 ms for a batch of 8 files / 1.4 MB, against about 2 ms
    without the flush and about 190 ms for the game's byte-by-byte writes per hot save). After each
    hot save, our in-place writes to the two files are flushed (`msync`/`fsync`) on the World
    Streamer thread, at its first file write of that save (0.15 ms mapped / 4.3 ms positional for
    the largest 500 KB window). Nothing is flushed on the main thread except inside full writes.
    New config key `flush=on|off` (default on) turns the streamer-side flushes off (the game never
    flushes). On macOS `force()` is `msync`/`fsync`, not `F_FULLFSYNC`.
29. **Test 9 (game-class integration) is feasible and implemented.** `RoomDef`, `BuildingDef`,
    `IsoMetaCell`, `IsoMetaGrid`, `LotHeader`, `MapFiles`, `Zone`, `SaveBufferMap`, `IsoWorld.instance`
    and the game's `savePart`/`saveZone`/`Zone.save`/`GameWindow.WriteString` all work in a plain JVM
    with the game jar on the classpath. One limit: registering polyline or polygon zones into
    metachunks (`IsoMetaGrid.addZone` -> `Zone.intersects`) needs the native Clipper library, so the
    test adds those zones to the list directly (rectangles go through `addZone`).
30. **ZombieBuddy is exercised in a forked JVM (was: not exercised in tests).** Test 11 still
    re-implements its matching rules (item 5), and now also runs ZombieBuddy's real engine as a
    `-javaagent` in a separate JVM (item 37): every target class is transformed, every advice is
    inlined into its method, no target fails verification, and three hooks fire. Whether the hooks
    fire in the running game is still only proven by a game run.

31. **Positional writes on every platform except macOS (portability, not in the spec).** A
    `SaveFile` interface with two implementations: `MappedSaveFile` (the spec's design, used on
    macOS) and `ChannelSaveFile` (positional writes through a channel opened at the first write of a
    save and closed at its end, so nothing is held open between saves). New config key
    `mapping=auto|on|off`; `auto` maps only on macOS, the only platform that has been run. Reason: on
    Windows a mapped file cannot be truncated or replaced, which conflicts with the game's own full
    save if the hook that closes our mappings ever failed, and `fileKey()` is null there. The
    positional guard compares the file key (when there is one), the exact length and the
    last-modified time recorded after our own last write. The modification-time check is the third
    layer, after the full-save hook (which closes our file before the game writes) and the length
    check (the game writes no padding, so its file is shorter than ours unless its data length
    happens to equal our padded size). It misses a write of exactly our length that lands within the
    file system's timestamp update granularity of our last write. That granularity is not the stored
    resolution (NTFS stores 100 ns units, APFS 1 ns): on APFS consecutive writes got distinct times
    in the reviewer's probe (smallest step 26 µs); on NTFS and ext4 they probably come from a coarser
    clock (milliseconds), but their update granularity is unverified. Every engine test runs in both
    modes (`MetaEnginePositionalTest`, `ZoneEnginePositionalTest`), plus `ChannelSaveFileTest` and
    an end-to-end game-class test.
32. **Hook errors force a full write (review I-1).** Every hook is assigned to the file(s) it
    marks for. When a hook throws, the next save of those files is a full write
    (`requestFull`). After 1,000 failures for a file, that file is handed to the game for the rest of
    the session (incremental saving and marking stop). Previously the mark was dropped and saves
    stayed incremental.
33. **A failed check-mode heal lets the game save (review I-2).** If check finds a difference and
    the healing full write does not happen (self-check fails twice, the file would exceed the
    game's read buffer, or an I/O error), the hook returns false so the game's own code writes the
    file in the same hot save. After a self-check failure or the read-buffer limit the engine is
    disabled and the game saves that file for the rest of the session; after an I/O error the engine
    is only invalidated, and the next hot save retries with a full write.
34. **Zone appends are one block, count last (review m-1).** New zone records and the regenerated
    spawned section are assembled in memory, the file is grown once, the block is written with a
    single copy, and the zone count is updated last. A process crash inside that window (one copy and
    one 4-byte store) can still leave the old count in front of new bytes; before, the window also
    spanned per-record copies and possible remaps.
35. **Scratch buffers keep their size hint (review m-2).** With check mode off they are released
    after a full write; the next full write allocates the remembered size at once instead of
    re-running the serialization after each 1, 2, 4 ... MB overflow. The zone buffer is also
    pre-sized for our (larger, seeded) string table, which removed one overflow re-run per full write.
36. **Check-mode warning at startup.** With `check=on` the startup line is a warning that saves are
    not faster until it is turned off.

37. **Every patch target class is loaded before ZombieBuddy installs its transformer (found by
    running ZombieBuddy's engine).** If a target class is not loaded when ZombieBuddy installs its
    ByteBuddy transformer (right after `Main.main`), it can be loaded *during* the retransformation
    of another target: ByteBuddy describes the loaded class, and `Class.getDeclaredFields` loads
    the types of its fields. ByteBuddy does not transform classes loaded during a transformation
    (its circularity lock), and the class was not loaded when the retransformation set was taken, so
    it is never transformed, and nothing is logged (no error, no "ignored"). Seen in a forked JVM with
    ZombieBuddy 2.3.4 and the game's JRE when the targets were not loaded first: `Patch_Zone*` load
    `Zone`; retransforming `Zone` loaded `RandomizedZoneStoryBase` (field `Zone.pickedRzStory`;
    the JVM's class-loading-cause log shows `Class.getDeclaredFields` inside
    `AgentBuilder$Default$ExecutingTransformer.doTransform`, called from
    `RedefinitionStrategy.apply` in `PatchEngine.applyPatches`), so `Patch_DoRandomStory` was
    silently not applied; the other 18 target classes were transformed.
    Before this change `Main.main` happened to load every target already (its report of which target
    methods exist calls `Class.forName(target, false, ...)`), so in ZombieBuddy's real order all 19
    classes were transformed. But that loop sits after the configuration load in the same `try`, so
    any startup failure skipped it and reproduced the bug (shown by injecting one). Now `Main.main`
    first, outside that `try`, calls `Class.forName(target, false, loader)` for every class named by
    the `@Patch` annotations (`Main.targetClasses()`) and warns about any that fail to load. Loading
    without initializing runs no game code. `@Patch(warmUp = true)` was not used: it runs after
    `installOn`, too late for this, and it initializes the class. With every target loaded first,
    all 19 are retransformed at install and no other target is skipped (checked by the test). Test:
    `PatchWiringTest.zombieBuddyTransformsEveryTargetClassAndTheHooksFire`.

## Changes to docs/design.md

- "at most four cells" for the area: no longer claimed (RealUSA's view distance patch; plus the
  256-square margin for map_meta.bin).
- "a few MB for zones": now stated as about 10 MB (8 MiB identity map + 1.8 MB offsets) plus the
  scratch buffers (about twice the zone file size while check mode is on; released after full
  writes when it is off).
- "Every writer acts on something near the player": `FishSchoolManager.updateFishingData` may
  set `lastActionTimestamp`/`name` on any fishing zone; it goes through the hooked setters, so it
  is covered regardless of distance. Stated in the design now.
- How RealUSA could adopt this: the lesson of item 37 (a ByteBuddy hook can be silently not applied
  when its class is loaded during another class's retransformation).
- Safety section: added the full-save hook, atomic full writes, the read-buffer size limit, the
  self-check retry, the error limit, and what an unguarded access would do (a forked-JVM
  experiment on JDK 25/macOS: `java.lang.InternalError: a fault occurred in an unsafe memory
  access operation`, not a crash; never relied on).
- Fix list item 3: dirty zones are rewritten whole (item 10).
- After the review: "a few kilobytes" replaced by measured window sizes (3x3: up to 396 KB,
  p90 2.3 KB; 4x4: up to 500 KB, p90 4.0 KB; up to 272 zones per area window); an in-game estimate
  of 2 to 5 ms per file, labelled as an extrapolation; exactly what the lock covers and which threads
  run the game's full save (main thread and `GameLoadingState`'s loading thread) and why they do not
  overlap a hot save; what happens when check mode cannot heal; hook errors; durability (item 28);
  a Portability section (item 31); the zone-string seeds (item 24).

38. **Check mode is off by default.** The spec defaults to `check=on`. With it on, saves cost about
    what vanilla pays, which defeats the mod for anyone who installs it and does not read the
    configuration notes, so the default is `check=off`. The self-check against the game's
    serialization at every full write still runs. An existing `smoothsaves.properties` keeps its
    value.

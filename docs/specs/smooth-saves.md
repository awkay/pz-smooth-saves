# SmoothSaves: incremental, memory-mapped hot saves for Project Zomboid B42

Goal: a hyperfast save that works. Remove the multi-second main-thread freezes caused by the
game's background "hot save" on huge maps (RealUSA), without changing the on-disk save format.

Status: spec for implementation. Owner of the spec: the conductor. Implementor: follow this
document; where it is wrong or incomplete, verify against the game code, fix the
implementation, and record the deviation in `docs/specs/deviations.md`.

---

## 1. Background (measured, build 42.23.0)

- Every 1 s, `IsoChunkMap.update()` queues changed nearby chunks for saving
  (`hotSaveFrequency = UpdateLimit(1000)`, `ChunkSaveWorker.AddHotSave`).
- The `World Streamer` thread writes queued chunks (`ChunkSaveWorker.Update`). Each time the queue
  empties it calls the private `ChunkSaveWorker.HotsaveAncilliarySystems()`, which calls
  `MainThread.invokeOnMainThread(...)` (synchronous: the streamer blocks until the main thread has
  run it). On the main thread it calls `IsoWorld.instance.metaGrid.saveToBufferMap(saveBufferMap)`
  and five small savers, then `PlayerDB.savePlayers()`, then on the streamer thread
  `saveBufferMap.save(ChunkSaveWorker::writeBufferToDisk)`.
- `IsoMetaGrid.saveToBufferMap(SaveBufferMap)` calls
  `saveToSaveBufferMap(bufferMap, <abs path>/map_meta.bin, this::save)`, then the same for
  `map_zone.bin` (`this::saveZone`) and `map_animals.bin`, then `saveCellsToSaveBufferMap`.
  `saveToSaveBufferMap` serializes into `SliceY.SliceBuffer` under `SliceY.SliceBufferLock`, copies
  into a pooled buffer and `bufferMap.put(fileName, buffer)`.
- `map_meta.bin` re-serializes every room and building in the world; `map_zone.bin` every zone.
  On the user's RealUSA save: 135,534 grid cells (461 x 294), 23,032 with data, 882,622 rooms,
  137,907 buildings, 445,635 zones; files 13 MB and 24 MB. Profile: about 5,400 main-thread samples
  in this serialization over 31 min (77% meta, 23% zones), pauses of 1 to 24 s every 12 to 20 s;
  plus about 1,300 streamer samples in `writeBufferToDisk`, which writes byte by byte.
- `SliceY.SliceBuffer` is a fixed 10 MB in vanilla. RealUSA's Java code replaces it via `Unsafe`
  with a 64 MB buffer (`io.github.maqari.rusa.SaveBuffer`). Do not depend on `SliceBuffer`: use
  our own buffers. Our files (data plus padding) must stay below the size the game can read back.
- The game's full save (sleep via `SleepingEvent.wakeUp`, quit via `IngameState`, Lua `save()`,
  `GameLoadingState`) is `GameWindow.save` -> `IsoCell.save` -> `IsoMetaGrid.save()`, which
  rewrites `map_meta.bin` and `map_zone.bin` with `FileOutputStream` (truncate then write, same
  inode) from the main thread. Loaders read the whole file into `SliceBuffer` and parse
  sequentially; they never check for leftover bytes, so trailing padding is ignored.
- Everything physically in the world (loot, containers, doors) is in per-chunk files under
  `map/`, already incremental. This mod does not touch them.

Reference material (local only, gitignored, do not commit):
- `.reference/decompiled/` : Vineflower output of the relevant game classes (`zombie/iso/IsoMetaGrid.java`,
  `ChunkSaveWorker.java`, `IsoMetaCell.java`, `RoomDef.java`, `BuildingDef.java`, `zones/Zone.java`,
  `IsoChunk.java`, `IsoChunkMap.java`, `IsoCell.java`, `MainThread.java`, `GameWindow.java`,
  `SaveBufferMap`, `ByteBufferPooledObject`, ZombieBuddy's `me/zed_0xff/zombie_buddy/*`, an example
  ZombieBuddy mod `vprightclick/*`, RealUSA `io/github/maqari/rusa/*`).
- `.reference/vineflower.jar` : decompile anything else you need:
  `java -jar .reference/vineflower.jar -dgs=1 <classes-dir> <out-dir>` after unzipping classes from
  the game jar.
- Game jar: `~/Library/Application Support/Steam/steamapps/common/ProjectZomboid/Project Zomboid.app/Contents/Java/projectzomboid.jar`
- ZombieBuddy jar: same folder, `ZombieBuddy.jar`.
- `javap` is on PATH (JDK 25). Game classes are class-file major version 69 (Java 25).
- Fixtures: `.fixtures/map_meta.bin`, `.fixtures/map_zone.bin` from the user's real RealUSA save.

## 2. Hard constraints

1. On-disk format stays readable by the unmodified game. A save written with the mod must load
   with the mod removed. Trailing zero padding after the real data is allowed (loaders ignore it).
2. Never change behaviour in multiplayer: if `GameClient.client || GameServer.server`, the mod does
   nothing (vanilla paths run).
3. Any error, unexpected state or failed self-check makes the affected file fall back to the vanilla
   path (do not skip the vanilla method) and logs why. The game must never lose a save because of
   this mod.
4. No crash risk from memory mapping: never touch a mapped address beyond the current file length
   (see section 5).
5. Do not modify the user's game install, Steam folders or `~/Zomboid`. Do not run the game. Do not
   commit to git. Do not upload anything.
6. Compile against the installed game jar and ZombieBuddy jar (compileOnly), Java release 25.

## 3. ZombieBuddy integration

- `mod.info` (folder `mods/SmoothSaves/42/`):
  ```
  name=Smooth Saves
  id=SmoothSaves
  require=\ZombieBuddy
  modversion=0.1.0
  versionMin=42.22
  javaJarFile=media/java/SmoothSaves.jar
  javaPkgName=com.fulcrologic.smoothsaves
  ZBVersionMin=2.3.0
  description=Incremental, memory-mapped background saves for big maps. Same save format.
  ```
  plus an empty `mods/SmoothSaves/common/` folder (keep a `.keep` file). No `javaPreload`.
- ZombieBuddy calls `com.fulcrologic.smoothsaves.Main.main(String[])` and scans the package for
  classes annotated `@me.zed_0xff.zombie_buddy.Patch(className=..., methodName=...)`. Put all patch
  classes directly in package `com.fulcrologic.smoothsaves` (not a subpackage) unless you verify
  ZombieBuddy scans subpackages.
- Advice methods are static. Parameter annotations: `@Patch.This`, `@Patch.Argument(n)`,
  `@Patch.Return(readOnly=false)`. `@Patch.OnEnter(skipOn = true)` on a method returning `boolean`:
  returning `true` skips the original method (ZombieBuddy maps it to ByteBuddy
  `OnNonDefaultValue`). `@Patch.OnExit` for after. Example: `.reference/decompiled/vprightclick/`.
  Advice code is inlined into game classes: keep it tiny and delegate to our static methods; wrap
  everything in try/catch so an exception never escapes into the game.
- Log with `System.out.println("[SmoothSaves] ...")` (appears in `~/Zomboid/console.txt`).

## 4. Configuration

File `~/Zomboid/smoothsaves.properties`, read at startup (create with defaults if missing):

```
meta=on          # incremental map_meta.bin
zones=on         # incremental map_zone.bin
fastWrites=on    # bulk + atomic writeBufferToDisk
check=on         # verification mode, see section 9
checkEvery=1     # verify every Nth incremental save
padBytes=1048576 # trailing padding for mapped files
logEvery=1       # log a timing line every Nth save (0 = only problems)
```

## 5. Memory-mapped file manager (shared by both files)

`MappedSaveFile` owns one mapping of one absolute path.

- Map with `FileChannel.map(READ_WRITE, 0, mappedSize, Arena.ofShared())` (JDK 25 FFM;
  deterministic unmap by closing the arena). `mappedSize = dataLength + padBytes`, rounded up to
  the page size. Mapping READ_WRITE beyond EOF extends the file; that padding is zeros and is
  harmless to the game's loader.
- Before every use (start of each incremental save): `Files.readAttributes(path)` to get `size` and
  `fileKey`. If the file key differs from the mapped one (file replaced by rename), or
  `size < mappedSize`, or the file is missing: close the mapping and treat the layout as unknown
  (do a full write, section 6.3/7.4). This is the guard against the game's own full save
  truncating and rewriting the file. All saves happen on the main thread, so nothing can truncate
  the file between this check and our writes; assert we are on the main thread
  (`MainThread`/`GameWindow` thread check; find the right API) and otherwise fall back to vanilla.
- Data growth within the padding: just write. Growth beyond `mappedSize`: remap larger
  (grow padding geometrically).
- Track `dataLength` (real end of data). Bytes between `dataLength` and EOF must be zero after
  every save (zero what the previous save had used beyond the new end).
- Never `force()` on the main thread. Optional: none needed; the kernel owns dirty pages and they
  survive a game crash.
- When a file falls back to vanilla, or the save path changes (another save loaded, new game),
  close the mapping first.

## 6. map_meta.bin

### 6.1 Format (from `IsoMetaGrid.savePart`, big-endian ByteBuffer defaults)

Part 0:
```
'M' 'E' 'T' 'A' (4 bytes)   int version (253 in 42.23; copy whatever vanilla writes)
int minX, int minY, int maxX, int maxY
for x in 0..gridX-1:            (grid = IsoMetaGrid.grid, private IsoMetaCell[][]; gridX()=grid.length)
  for y in 0..gridY-1:
    cell = grid[x][y]; has = cell != null && cell.info != null
    int numRooms = has ? cell.getRoomCount(true) : 0
    if has: for roomDef in cell.roomList where !roomDef.userDefined:
        long metaId; short flags = explored|1, lightsActive|2, doneSpawn|4, isRoofFixed()|8
    int numBuildings = has ? cell.getBuildingCount(true) : 0
    if has: for b in cell.buildings where !b.isUserDefined():
        long metaId; byte alarmed; int getKeyId(); byte seen; byte isHasBeenVisited();
        int lootRespawnHour; int alarmDecay
```
Part 1 (variable, about 3 KB): `IsoMetaGrid.savePart(buf, 1, false)` (safehouses, non-PvP zones,
factions, designation zones, stash system, RBBasic unique list). Always regenerate it by calling
the public vanilla `savePart(buf, 1, false)` into our own buffer.

### 6.2 Layout table

Because counts per cell come only from map data (user-defined rooms/buildings are excluded),
each cell's record length is fixed for a loaded world. Keep `int[] cellOffset` of length
`gridX*gridY+1` (cell index `i = x*gridY + y`), plus `part0End`, `gridX`, `gridY`, bounds.

### 6.3 Full write

Used for the first save after a world loads, after any fallback, layout change or guard trip.
Serialize part 0 with our own writer while recording offsets, then part 1 via vanilla, into our
own heap `ByteBuffer` (grow as needed). Self-check before trusting our writer: also run vanilla
`IsoMetaGrid.save(ByteBuffer)` into a second buffer and require byte equality of the whole
output; on mismatch, disable meta for this session, log, and let vanilla run. (This doubles the
cost of the rare full write; acceptable.) Then write the bytes to the file (truncate + write via
`FileChannel`, then padding) and map it.

### 6.4 Incremental write

At hot save, on the main thread:
1. Guard (section 5) and structure check: same save path, same `minX/minY/maxX/maxY`, same
   `gridX/gridY`. Otherwise full write.
2. Snapshot and clear the dirty-cell set (section 8).
3. For each dirty cell: serialize it into a small reusable buffer with our writer. If the length
   differs from `cellOffset[i+1]-cellOffset[i]`, do a full write instead. Otherwise copy the
   bytes into the mapped segment at `cellOffset[i]`.
4. Regenerate part 1 into a buffer, write it at `part0End`, update `dataLength`, zero any
   leftover bytes from the previous tail.
5. Skip the vanilla `saveToSaveBufferMap` for this file (return `true` from the OnEnter advice),
   so the vanilla 13 MB serialization and its write never happen.

## 7. map_zone.bin

### 7.1 Format (from `IsoMetaGrid.saveZone`, `saveStringMap`, `Zone.save(ByteBuffer, Map)`)

```
'Z' 'O' 'N' 'E'   int version
int nStrings; nStrings x WriteString   (GameWindow.WriteString(ByteBuffer): short byteLen + UTF-8 bytes
                                         via StringUTF.save; empty/null -> short 0; verify encoding)
int nZones; per zone (IsoMetaGrid.zones order):
  short nameIdx; short typeIdx;
  saveData: int x; int y; byte z; int w; int h; byte geometryType.ordinal();
            if !isRectangle(): [if isPolyline(): byte polylineWidth]; short nPoints; nPoints x int
            int hourLastSeen; byte haveConstruction; int lastActionTimestamp
  short originalNameIdx; long uuidMsb; long uuidLsb      (GameWindow.WriteUUID)
int nSpawned; per entry of IsoWorld.instance.getSpawnedZombieZone() (HashMap<String,ArrayList<UUID>>):
  WriteString(name); int n; n x UUID
```
The string table is a HashSet of every zone's name, originalName and type; vanilla's order is
whatever the HashSet iterates. The loader maps index -> string, so any order is valid.

### 7.2 Stable string table

Our full writes emit the table in a stable order: start from the order found at the last full
write (first-seen order for a fresh world), append new strings at the end. Index changes then
happen only when strings are added.

### 7.3 Per-zone layout

Keep `int[] zoneOffset` (index = position in `zones` list, plus end), and for each zone the offset
of its mutable block. Mutable bytes per zone: nameIdx (2), typeIdx (2), hourLastSeen (4),
haveConstruction (1), lastActionTimestamp (4), originalNameIdx (2). Geometry and UUID are treated
as immutable; if they change, the record length check or the check mode must catch it (verify
whether any code mutates zone geometry after load: `setW`, `setH`, points, `x`, `y`; if so, hook
it and mark the zone structurally dirty, forcing a full write).

Zone -> index lookup: an identity-based primitive map (open addressing over
`System.identityHashCode`, int[] keys/values, with collision handling by comparing references held
in a parallel `Zone[]` or `Object[]`), built at full write. Target under 8 MB for 445,635 zones.

### 7.4 Full write

As 6.3, using our writer with the stable table, then self-check by parsing both our bytes and
vanilla `saveZone` bytes into a normalized model (strings resolved) and requiring equality. On
mismatch disable zones for the session and let vanilla run.

### 7.5 Incremental write

1. Guard and structure check: the zones list is the same object, `zones.size()` is unchanged or
   larger, and the zone at each previously known last index is the same reference. If zones were
   removed or reordered: full write.
2. Appended zones (size grew, earlier entries unchanged): serialize them after the last zone
   record (their strings must already be in the table, otherwise full write), then rewrite the
   spawned-zombie-zone section after them.
3. Dirty zones (section 8): for each, re-resolve name/type/originalName to indices (if any string
   is not in the table: full write), then patch the 13 mutable bytes at the recorded offsets.
4. Rewrite the spawned-zombie-zone section (variable) after the last zone record, update
   `dataLength`, zero leftovers.
5. Skip the vanilla `saveToSaveBufferMap` for `map_zone.bin`.

## 8. Dirty tracking

All marking must be thread-safe (callers may be the main thread, the World Streamer or loader
threads) and allocation-free in the steady state.

### 8.1 Cells (map_meta.bin)

Dirty set: a bitset over `gridX*gridY` cells (`AtomicLongArray` or synchronized `long[]`). Cell of
a tile `(tx, ty)`: `cx = floorDiv(tx, 256) - minX`, `cy = floorDiv(ty, 256) - minY`
(`IsoCell.CELL_SIZE_IN_SQUARES = 256`); ignore out-of-range.

Mark sources:
1. Area: OnExit of `zombie.iso.IsoChunkMap.update()` (@This chunk map): mark all cells overlapping
   `[getWorldXMinTiles(), getWorldXMaxTiles()] x [getWorldYMinTiles(), getWorldYMaxTiles()]`.
   Cache the last bounds per chunk map and only mark when they change, plus once after each save
   (the loaded area itself stays dirty while the player is there).
2. Setter hooks (OnExit, mark the cell of the object's coordinates):
   `RoomDef.setExplored`, `RoomDef.setRoofFixed` (@This RoomDef: use `x`,`y`);
   `BuildingDef.setAlarmed`, `setHasBeenVisited`, `setKeyId`, `setAllExplored` (@This BuildingDef:
   mark every cell overlapping `x..x2, y..y2`).
3. Method hooks with a RoomDef/BuildingDef argument (OnExit, mark it):
   `zombie.AmbientStreamManager.doAlarm(RoomDef, boolean)` (and `BaseAmbientStreamManager` if it is
   the declaring class), `zombie.VirtualZombieManager.addZombiesToMap(int, RoomDef, boolean)`,
   `zombie.core.stash.StashSystem.doBuildingStash(BuildingDef)`,
   `zombie.randomizedWorld.randomizedBuilding.RandomizedBuildingBase.ChunkLoaded(IsoBuilding)`
   (use `getDef()`), `zombie.LootRespawn.respawnInChunk(IsoChunk)` (chunk `wx*8, wy*8`).
4. Re-verify the writer list: scan every class in the game jar for `putfield` to
   `RoomDef.{explored,doneSpawn,lightsActive,roofFixed}` and
   `BuildingDef.{alarmed,seen,hasBeenVisited,lootRespawnHour,alarmDecay,keyId}` and calls to their
   setters (note: `javap` omits the class name for a class's own fields). The conductor's scan found
   only local writers plus load-time and multiplayer paths; `RoomDef.copyFrom` was not placed:
   find its callers and handle it. Record the final list in `docs/specs/writers.md`.

### 8.2 Zones (map_zone.bin)

Dirty set: identity set of `Zone` objects (concurrent, small). Mark sources:
1. `zombie.iso.zones.Zone` methods (@This, OnExit): `setHourSeenToCurrent`,
   `setLastActionTimestamp`, `setHaveConstruction`, `setName`, `setOriginalName`, `setType`,
   `checkStreamed`, `unloading`, `discard`. (Find the declaring classes; some may be in subclasses.)
2. Methods with a Zone argument (OnExit): `zombie.iso.IsoChunk.addSurvivorInHorde(Zone)` (private),
   `zombie.randomizedWorld.randomizedRanch.RandomizedRanchBase.checkRanchStory(Zone, boolean)`,
   `zombie.randomizedWorld.randomizedZoneStory.RandomizedZoneStoryBase.doRandomStory(Zone)`.
3. Area fallback at save time: for each dirty cell from 8.1, every metachunk in it
   (`IsoWorld.instance.getMetaChunk(wx, wy)`, 32x32 chunks per cell; `getZonesSize()`, `getZone(i)`)
   contributes its zones. Cap the work: if more than N cells are dirty, still fine (measure).
4. Re-verify the writer list as in 8.1 for `Zone.{hourLastSeen,haveConstruction,lastActionTimestamp,
   name,type,originalName}` and geometry fields. Record it in `docs/specs/writers.md`.

## 9. Check mode

When `check=on`, every `checkEvery`-th incremental save, after writing:
- Meta: run vanilla `IsoMetaGrid.save(ByteBuffer)` into a scratch buffer and compare with the mapped
  bytes `[0, dataLength)`. Report: identical, or each differing cell (grid x,y, world cell
  coordinates, byte count) and whether it was in the dirty set; the tail separately.
- Zones: parse vanilla `saveZone` output and our mapped bytes into normalized models and compare;
  report differing zones (index, name, type, x, y, which field) and whether each was marked.
- On any difference: log it, then immediately do a full write (self-heal).
- Log the cost of the check separately from the incremental save time, so the user can see both.

## 10. Fast writer for the other files

OnEnter (skipOn) of private static
`zombie.iso.ChunkSaveWorker.writeBufferToDisk(String, zombie.util.ByteBufferPooledObject)`:
- If `Core.getInstance().isNoSave()`: return `true` (vanilla writes nothing either).
- Else write `buffer.slice()` (absolute slice of `capacity()` bytes; vanilla writes `get(0..capacity-1)`)
  to `path + ".smoothsaves.tmp"` with a `FileChannel` (loop until fully written), then
  `Files.move(tmp, path, ATOMIC_MOVE, REPLACE_EXISTING)`; return `true`.
- On any exception: delete the temp file if present, return `false` (vanilla runs).
- If the target path is one of our mapped files (fallback case), close that mapping first.

## 11. Logging

At startup: version, config, and which patches applied. Per save (`logEvery`): total time on the
main thread, meta (cells written, bytes), zones (zones patched, appended), full-write reason if any,
check result and check time. Warnings for every fallback with the reason. Keep lines greppable:
`[SmoothSaves] save meta=0.4ms(3 cells,2.1KB) zones=0.2ms(41 zones) check=ok(812ms)`.

## 12. Code structure and testability

Keep game-dependent code thin. Suggested split (adjust as you see fit, document it):
- Pure, unit-testable (no game classes needed at runtime):
  - `MetaFormat`: cell/record model, writer, parser, layout table, incremental patcher over a
    `MemorySegment`/`ByteBuffer`.
  - `ZoneFormat`: string table (stable order), zone record writer/parser, normalized model,
    per-zone mutable-block offsets, appender, spawned section writer.
  - `MappedSaveFile`: mapping lifecycle, guard, padding, zeroing.
  - `DirtyCells` (bitset), `DirtyZones` (identity set), `IdentityIntMap`.
  - `Config`.
- Game adapters: read game objects into the format writers (`MetaSource`, `ZoneSource`
  interfaces), patch classes, `Main`.

## 13. Tests (heavy)

JUnit 5. `./gradlew test` must pass. Fixture-based tests read `.fixtures/` (skip with a clear
message if absent). Required:

1. Meta round trip on the real fixture: parse `map_meta.bin` into the model, write it back,
   byte-identical; layout table offsets match the parse.
2. Meta incremental property test: from the fixture model, apply random flag/state changes to
   random rooms/buildings in random cells, mark those cells, run the incremental patcher on a
   mapped temp copy, compare with a full re-serialization: identical. Also: a change in an unmarked
   cell is detected by the check comparator and reported with the right cell.
3. Meta structure changes: different bounds or record length force a full write.
4. Zone round trip on the real fixture: parse `map_zone.bin`, write with the file's own string
   order, byte-identical; write with stable order, normalized-equal.
5. Zone incremental property tests: random hourLastSeen / lastActionTimestamp / haveConstruction
   changes; renames to existing strings; appended zones; spawned-section changes; new strings and
   removals force full writes; all normalized-equal to a full write.
6. MappedSaveFile: padding is zeros; data growth within padding; growth beyond it remaps;
   external truncate + rewrite of the same inode (simulate vanilla `FileOutputStream`) is detected
   and never causes SIGBUS; replacement by rename is detected; closed mappings are released.
7. Fast writer: output byte-identical to the vanilla byte loop for random buffers, atomic replace,
   failure leaves the original intact.
8. IdentityIntMap and DirtyCells under concurrency (multiple threads marking while a snapshot is
   taken: no lost marks).
9. Game-class integration, if feasible: try constructing `RoomDef`, `BuildingDef`, `IsoMetaCell`,
   `IsoMetaGrid`, `Zone` in a test (game jar on the test classpath) and compare our writers with
   vanilla `IsoMetaGrid.savePart` / `saveZone` on a synthetic grid. If static initialisers make this
   impossible, document what blocked it in `docs/specs/deviations.md`.
10. Performance test on the fixture: incremental save of 10 dirty cells and 100 dirty zones well
    under 5 ms; full write timing recorded.
11. Patch wiring test: every `@Patch` class names a class and method that exist in the installed
    game jar with a compatible signature (load the game jar with a classloader and check by
    reflection, without initializing classes).

## 14. Build and packaging

- Project root: this repository. Gradle wrapper (copied from the MooGL loader build in
  `awkay/project-zomboid-viewpoint-macos`, `workshop/loader`), Java toolchain/release 25.
- `compileOnly files(gameJar, zbJar)`, paths from Gradle properties `pzGameJar` and `pzZbJar`
  with the Steam paths above as defaults. Tests may add the game jar to the test runtime classpath.
- Jar name `SmoothSaves.jar`. Task `assembleMod` produces
  `build/mod/SmoothSaves/{42/mod.info, 42/media/java/SmoothSaves.jar, common/.keep}`.
- Script `install-local.sh` that copies `build/mod/SmoothSaves` to `~/Zomboid/mods/SmoothSaves`
  (the user runs it; do not run it yourself).
- `README.md`: already started by the conductor with links to `docs/design.md` and this spec; keep
  those links. Add: how to install, config, how to read the log, how to verify with check mode, how
  to remove it.
- `docs/design.md` is the rationale written for proposing this to the RealUSA authors. Keep it
  accurate: if the implementation changes any claim in it (sizes, mechanisms, hooks, safety
  measures), update it and note the change in `deviations.md`.

## 15. Definition of done

- All tests pass; test report summary in `docs/specs/test-report.md` (what each covers, counts,
  timings, anything skipped and why).
- `docs/specs/writers.md` and `docs/specs/deviations.md` written.
- `README.md` and `docs/design.md` complete and consistent with the code.
- No changes outside this repository.

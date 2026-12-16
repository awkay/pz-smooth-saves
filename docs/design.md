# Smooth Saves: why big-map saves stutter, and an incremental fix

This document explains the problem, the measurements, the fix and why it is built the way it is.
It is written so it can be proposed to the RealUSA authors as a change to RealUSA itself.
The implementation spec is [specs/smooth-saves.md](specs/smooth-saves.md).

## Summary

On a huge map such as RealUSA, Project Zomboid B42 freezes for 1 to 24 seconds every 10 to 20
seconds during normal play. The cause is the game's background "hot save": every time it finishes
writing changed chunks, it re-serializes the map-wide metadata, every room, building and zone in
the whole world, on the main thread. On RealUSA that is about 880,000 rooms, 138,000 buildings and
446,000 zones, 37 MB of output, rebuilt from scratch each time even though only a few cells near
the player have changed.

Smooth Saves keeps the exact same file format, but after the first save it rewrites only the
records that can have changed, in place (through a memory-mapped view of the file on macOS,
positional writes elsewhere). A hot save then rewrites typically a few kilobytes, and at most
about 500 KB in the densest part of RealUSA, instead of 37 MB (measured on a real RealUSA save,
see below).

## The problem in detail (build 42.23.0)

1. Every second, `IsoChunkMap.update()` queues nearby chunks that changed for saving. Almost
   anything flags a chunk: zombies moving, doors, containers.
2. The World Streamer thread writes those chunks. Whenever its queue empties, it calls
   `ChunkSaveWorker.HotsaveAncilliarySystems()`.
3. That method runs `IsoMetaGrid.saveToBufferMap` on the **main thread**, synchronously
   (`MainThread.invokeOnMainThread` waits). The streamer is blocked too, so chunk loading stalls.
4. `saveToBufferMap` writes `map_meta.bin` (room and building flags for every cell in the world)
   and `map_zone.bin` (every zone) in full, every time.
5. The streamer then writes those buffers to disk one byte at a time
   (`ChunkSaveWorker.writeBufferToDisk` loops over `ByteBufferPooledObject.get(i)`).

Measured on a RealUSA save over 31 minutes of play (Java Flight Recorder, Apple M1 Pro):

| | |
|---|---|
| Hot saves | 137, one every 12 to 20 s |
| Main-thread time in the metadata serialization | about 108 s (5,387 samples) |
| Split | `map_meta.bin` 77%, `map_zone.bin` 23% |
| Pauses of at least 1 s / 5 s / 10 s | 62 / 19 / 9, longest 24 s |
| Streamer time writing the buffers byte by byte | about 26 s (1,282 samples) |
| Chunk saves (all loot and objects) | 68 samples in total: already cheap and incremental |

For comparison, vanilla's save buffer (`SliceY.SliceBuffer`) is 10 MB, smaller than RealUSA's
13 MB `map_meta.bin`, which is why RealUSA already swaps in a 64 MB buffer
(`io.github.maqari.rusa.SaveBuffer`). The size of these files is a RealUSA-scale problem.

## Why only a few records change

`map_meta.bin` is a grid of fixed-length cell records. A cell's record length depends only on how
many map-defined rooms and buildings it has (player-built ones are excluded), so in a loaded world
every room's 2 flag bytes and every building's 15 state bytes sit at a fixed byte offset.

We scanned every class in the game for code that writes those fields (room explored, lights,
zombies spawned, roof fixed; building alarmed, key id, seen, visited, loot respawn hour, alarm
decay). Every writer acts on something near the player:

- something seen (visibility code),
- a chunk loading near the player (zombie spawning, randomized stories, stash buildings, loot
  respawn),
- something the player does (light switches, roof repair, entering an alarmed building, visiting
  a building),
- or world load and multiplayer paths.

No game system loops over the whole map changing these fields. Zones are nearly the same: every
writer of a zone's saved state (last seen hour, last action time, construction flag, names) is a
setter or a method that receives the zone, and almost all run for zones near the player. The one
exception found, the fishing system (`FishSchoolManager.updateFishingData`), may touch any fishing
zone, but only through setters, which are hooked, so distance does not matter. The full list, with
the few writers that are not covered (debug editors, direct field writes by other Java mods), is
in [specs/writers.md](specs/writers.md).

## The fix

1. **Dirty tracking.** Mark the cells under the player's loaded area (in vanilla about 152 squares
   across, a cell is 256; RealUSA's view distance setting can make it larger), plus a one-cell
   margin for map_meta.bin, whenever the area moves and at every save; plus every cell or zone
   touched by the writers above (hooked directly, so a mod calling them for a distant building is
   still covered). For zones, every zone registered in the loaded cells is rewritten too, which
   covers the one zone writer that looks its zone up itself.
2. **Layout table.** At the first save after loading, write the files in full and record where each
   cell's record and each zone's record starts. About 540 KB for the cell table, and about 10 MB for
   zones on RealUSA (an 8 MiB zone-to-index map and 1.8 MB of offsets).
3. **Incremental save.** At each hot save, re-serialize only the dirty cells and zones (zones through
   the game's own `Zone.save`), check that each record has the same length as before, and write
   them in place. New zones are appended. Regenerate the small variable sections (about 3 KB) at
   the end of each file.
4. **In-place writes.** On macOS the two files are memory-mapped once; a hot save is a few memory
   copies plus one file-status check per file on the main thread. On other systems (see
   Portability) the same records are written with a handful of positional writes to a file
   opened only for the duration of the save. Either way the written pages are in the OS file
   cache when the main thread continues, so they survive a game crash.
5. **Fast writes for the remaining files.** Replace the byte-by-byte write with a single bulk write
   to a temporary file, flushed to storage, and an atomic rename, which also means a crash or a
   power loss can no longer leave a half-written file.
6. **Zone strings.** Zone names and types are stored as indices into a string table at the start
   of map_zone.bin, so a zone renamed to a string not in the table forces a full write. The table
   therefore never loses a string during a session and is pre-seeded with what the game creates at
   run time: fishing zones are named with their catch count ("0", "1", ... set by
   `FishSchoolManager.catchFish`), and fishing, grass-regrowth and street-navigation zones use the
   names "Fishing", "GrassRegrowth", "Nav" and "". The seeds are about 5 KB of unused entries,
   which the game's loader ignores (tested by loading our files with the game's own
   `IsoMetaGrid.loadZone`). A simulated fishing session (300 saves, 665 catches, 38 new fishing
   zones, 41 grass zones) causes no full write; without the seeds it caused 48.

Everything else, chunks, players, vehicles, populations, keeps saving exactly as before, on the
same schedule. Autosave is not disabled; it just stops costing seconds.

### What a hot save writes (measured on a real RealUSA save)

The marked map_meta.bin cells are the loaded area plus a 256-square margin: a window of 3x3 cells
when the vanilla 152-square area sits inside one cell, up to 4x4 when it straddles a cell corner
(larger with RealUSA's longer view distances). Over every such window of the RealUSA grid:

| Window | Largest | 90th percentile | Median (windows with any data) |
|---|---|---|---|
| 3 x 3 cells | 396 KB | 2.3 KB | 333 B |
| 4 x 4 cells | 500 KB | 4.0 KB | 621 B |

For map_zone.bin, every zone registered in the 1x1 to 2x2 cells under the area is rewritten, plus
the hooked ones: at most 272 zones per 2x2 window on RealUSA (90th percentile 57, median 23), about
50 bytes each. Both files also rewrite their small variable tail (about 3 KB for map_meta.bin).

Timings, measured in the tests on parsed copies of the files (Apple M1 Pro, macOS):

| Operation | Memory-mapped (macOS) | Positional writes |
|---|---|---|
| Largest 4x4 map_meta.bin window (500 KB), with the flush between saves | 0.12 ms | about 1 ms (0.95 to 1.3 ms across runs) |
| Flush of that window (World Streamer thread) | 0.15 ms | 4.3 ms |
| Largest zone window (272 zones) | 0.05 ms | 0.8 ms |
| 100 random dirty zones | 0.04 ms | 0.9 ms (p99 up to 4 ms: one system call per record) |
| Full write, map_meta.bin (with reference serialization, comparison, flush, rename) | 17 ms | 17 ms |
| Full write, map_zone.bin | 117 to 150 ms | 117 to 121 ms |

In the game, reading the live `RoomDef`, `BuildingDef` and `Zone` objects is slower than reading
the parsed copies. **Measured in game** on the same RealUSA save (139 incremental hot saves,
check mode off; full tables in the README's Measurements section): the whole metagrid step of a
hot save took a median of 2.86 ms on the main thread (p90 5.41 ms, max 12 ms), with
`map_meta.bin` at a median of 0.38 ms and `map_zone.bin` at 1.82 ms, writing about 23 KB per save.
Vanilla's pauses on that save were 1 to 24 s. In a separate session with check mode on, all 55
incremental saves matched the game's own full serialization. A full write cost 2.5 s at the first
hot save of a session (1.4 s for `map_meta.bin`, 0.8 s for `map_zone.bin`); it also happens after
each sleep, quit or Lua `save()` (the game's full save) and after the rare events listed under
Fallbacks.

## Safety

- **Same format.** The files stay byte-compatible with the vanilla loader, so a save written with
  the mod loads without it. The only difference is optional zero padding after the real data,
  which the game's loaders ignore.
- **Self-checks.** Every full write compares our serializer's output with the game's own; a mismatch
  that repeats (for example after a game update changes the format) disables the incremental path
  for that file and lets vanilla run.
- **Check mode.** After an incremental save, the game's full serialization is run as well and
  compared; any difference is logged with the cell or zone and whether it was marked, and the
  file is immediately rewritten in full. If that rewrite cannot be done (our serializer no longer
  agrees with the game's, the file would exceed what the game can read back, or an I/O error), the
  hook lets the game's own code save the file in the same hot save: the game's buffer for it is
  written by the World Streamer thread right after, replacing our known-wrong bytes (a process
  crash in between would leave them, the same window as the game's own write). In the first two
  cases the engine has disabled itself and the game saves that file for the rest of the session;
  after an I/O error the engine only resets, and the next hot save tries again with a full write.
  Check mode is on in the
  default configuration so a first session proves the incremental path on the player's own world;
  it costs about as much as the vanilla serialization it checks, so it is meant to be turned off
  (or run every Nth save) afterwards.
- **Fallbacks.** Any unexpected state (changed grid bounds, a record that changed length, removed
  or reordered zones, a zone string not in the table) triggers a full write instead.
- **Hook errors.** If a marking hook throws, the change it was recording may be lost, so the next
  save of the affected file is a full write. If the hooks for a file fail 1,000 times, that file
  is saved by the game for the rest of the session.
- **The game's own full save and our open files.** The game's full save (`IsoMetaGrid.save()`)
  truncates and rewrites both files with a `FileOutputStream`. It runs on the main thread (sleep,
  quit, Lua `save()`, the in-game save menu) and, when a new game is created or a world converted,
  on the game's loading thread (`GameLoadingState`). It is hooked: on entry it takes our lock,
  which waits for any hot save of ours still writing, and closes our files; the game then writes
  without the lock. Our writes happen only inside a hot save, on the main thread, under the same
  lock. A hot save cannot start during the main-thread full saves (the main thread is busy in
  them) and none is triggered while the game is loading (hot saves follow chunk saves queued by
  the in-game update loop). Independently, before every hot save we check that the file is still
  the one we wrote (file identity, exact length, and on positional files the modification time);
  if not, we rewrite it in full, so we never touch a mapped page beyond the end of the file. (On
  JDK 25/macOS an access to a truncated mapping raises a Java `InternalError` rather than crashing,
  measured in a separate JVM; it would be caught and the game would save the file. The design does
  not rely on it.)
- **Atomic full writes.** A full write goes to a temporary file, flushed to storage, that is renamed
  over the old one, so a crash or power loss leaves the previous complete file, not a half-written
  one.
- **Durability.** The game never flushes its saves to storage; after a power loss the OS may have
  lost the last seconds of writes. Smooth Saves flushes on the World Streamer thread, never on the
  main thread in the steady state: right after each hot save, its in-place writes are flushed
  (`msync`/`fsync`: 0.15 ms mapped, 4.3 ms positional for the largest 500 KB window), and every
  fast-written file is flushed
  before its rename (about 5 ms per file on an Apple SSD: about 40 ms per hot save on the streamer,
  against about 190 ms the vanilla byte-by-byte writes took there). Full writes flush before their
  rename on the main thread, as part of an operation that already costs about a vanilla hot save.
  `flush=off` restores the game's behaviour (no flushing). A process crash loses nothing either
  way: written pages are in the OS cache. Java's `force()` is `msync`/`fsync`; on macOS that hands
  the data to the drive but does not ask the drive to empty its own cache (`F_FULLFSYNC`), so a
  power loss can still lose what the drive had cached.
- **Never larger than the game can read.** The game reads these files into a fixed buffer (10 MB
  vanilla, 64 MB with RealUSA). Padding stays within it, and a file whose data would not fit is
  left to the game.
- **Errors.** Any error makes that file fall back to the vanilla path for that save; three in a row
  disable it for the session.
- **Multiplayer.** Disabled; vanilla paths run.

## Portability

Only macOS (Apple Silicon, JDK 25, APFS) has been run. Windows and Linux have not.

- **Memory mapping is used only on macOS by default** (`mapping=auto`). On Windows a file that is
  mapped cannot be truncated, replaced or renamed over. The game's full save truncates these files,
  so if the hook that closes our mappings first ever failed to apply, that save would fail on
  Windows (the game logs the error; the file keeps our last hot save, so it is stale, not corrupt).
  Rather than depend on that, other systems use **positional writes**: during a hot save the file is
  opened, the changed records are written at their offsets, and it is closed again, so between saves
  Smooth Saves holds nothing open on any platform. The cost is a few system calls per changed record
  run (about 1 ms for the largest map_meta.bin window, 0.8 ms for the largest zone window, measured
  on macOS). Linux could use the mapping as well (`mapping=on`), but that has not been run.
- **File identity.** On Windows `BasicFileAttributes.fileKey()` is null, so the "replaced by rename"
  check cannot compare file keys. Positional files also compare the exact length and the
  last-modified time recorded after our own last write. The modification-time check is the third
  layer, after the full-save hook (which closes our file before the game writes) and the length
  check (the game writes no padding, so its file is shorter than ours unless its data length happens
  to equal our padded size). It misses a write of exactly our length that lands within the file
  system's timestamp update granularity of our last write. That granularity is not the stored
  resolution (NTFS stores 100 ns units, APFS 1 ns): on APFS consecutive writes got distinct times in
  the reviewer's probe (smallest step 26 µs); on NTFS and ext4 they probably come from a coarser
  clock (milliseconds), but their update granularity is unverified.
- **Atomic rename** uses `Files.move(..., ATOMIC_MOVE, REPLACE_EXISTING)`, which maps to
  `MoveFileEx` with `MOVEFILE_REPLACE_EXISTING` on Windows; it fails if another process holds the
  target open without sharing delete access. The game does not keep these files open. Not run on
  Windows.

## Alternatives considered

- **Disable or throttle the hot save.** Removes the stutter but leaves the map metadata and the
  player stale until sleep or quit; after a crash, chunk files would be newer than the metadata
  (items gone from the world but missing from the inventory, rooms respawning zombies).
- **Move the serialization to another thread.** Unsafe: it reads state the main thread mutates.
- **Reduce garbage (flyweights).** The hot save allocates little; the freeze is CPU and memory
  traffic from walking the whole world, not garbage collection.
- **A new file format.** Would make saves unreadable without the mod and break on game updates.
- **A separate mapped file instead of the real one.** Avoids the truncation guard, but leaves the
  real file stale between full saves and needs crash-recovery code; a save loaded without the mod
  would roll back further than vanilla.

## How RealUSA could adopt this

RealUSA already ships Java code that patches the game's saving (the 64 MB save buffer). The same
approach fits there: the patches are method hooks (`IsoMetaGrid.saveToSaveBufferMap` for the two
files, `ChunkSaveWorker.writeBufferToDisk`, a few lifecycle hooks such as `IsoMetaGrid.save()`, and
the dirty-tracking hooks listed in [specs/writers.md](specs/writers.md); 44 in all, most of them a
one-line mark), and the format code is self-contained and covered by tests against a real RealUSA
save and against the game's own classes, including loading our files back with the game's own
loaders. Only macOS has been run so far (see Portability). Smooth Saves is written as a standalone ZombieBuddy mod so it can be
tried alongside RealUSA without changes to it.

**A lesson for any ByteBuddy/ZombieBuddy patch set: a hook can be silently not applied.** When the
transformer is installed, ByteBuddy retransforms the target classes that are already loaded, and
describing such a class (`Class.getDeclaredFields`) loads the types of its fields. If one of those
is itself a target that was not loaded yet, it is loaded *inside* that transformation. ByteBuddy
does not transform classes loaded while a transformation is running (its circularity lock), and
the class was not in the set being retransformed, so it is never transformed, and nothing is
logged: no error, no "ignored". Running ZombieBuddy's real engine showed exactly that: our
`Zone` patches load `Zone`, retransforming `Zone` loads `RandomizedZoneStoryBase` (the type of
`Zone.pickedRzStory`), and the `doRandomStory` hook was missing. The fix is to load every target
class, without initializing it, before the transformer is installed: ZombieBuddy calls the mod's
`Main.main` first, so `Main` does that, with the list read from the `@Patch` annotations. A test
runs ZombieBuddy in a separate JVM with the game's JRE and checks that every target class is
transformed and that the advice is inlined into every patched method; a check like that is worth
having for any set of patches, because this failure shows up nowhere else.

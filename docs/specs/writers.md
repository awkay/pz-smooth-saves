# Writers of the saved state, and how each is tracked

Game build 42.23.0 (`projectzomboid.jar`, sha256 prefix `88987df194761512`). Scan tool:
`java tools/WriterScan.java <projectzomboid.jar>` (JDK 25 class-file API over every class in the jar;
field owners are resolved through subclasses, so a write through a subclass-typed reference is
found too). `java tools/WriterScan.java <jar> callers pkg/Class.method ...` lists call sites.

## Not covered by any hook or area mark (read this first)

These writers can change a saved byte without Smooth Saves noticing. Each such change stays
stale in the file until the next full write (the next game full save on sleep or quit rewrites
both files completely, and check mode, which is on by default, finds and heals it at the next
hot save). None of them runs in normal single-player play as far as the scan shows:

1. **Debug and editor tools**: `zombie.buildingRooms.*` (Building Rooms Editor: `BRERoom.<init>`,
   `BRERoom.copyFrom` -> `RoomDef.copyFrom`, `BREBuilding.addToLotHeaders`/`mergeRoomsOntoMetaCell`/
   `removeFromMetaCell`, `BuildingRoomsEditor.applyChanges`) and `NewMapBinaryFile.SpawnBasement`
   (debug basement spawner at the player's position; it does not touch the saved room lists, see below).
   `RoomDef.copyFrom` (asked about in the spec) is only called by `BRERoom.copyFrom`, which copies
   into a new editor room; it never modifies a room of the saved world.
2. **Lua or Java code that mutates `IsoMetaGrid.getZones()` directly** (no Java caller of
   `getZones()` exists; a mod could insert or remove list elements). Removals and reorders are
   still caught by the size and sampled-reference checks in most cases; an exact swap of two
   zones would not be.
3. **Other Java mods that write these fields directly** (field writes do not go through setters).
   Lua cannot write fields, only call methods, so Lua calls to the hooked setters are covered.
4. **Building and dead-survivor stories started by any path other than the hooked ones**
   (`RandomizedBuildingBase.ChunkLoaded`, `RBBasic.checkForTableSpawn`,
   `addRandomDeadSurvivorStory`, `doRandomDeadSurvivorStory`). The scan found no other Java
   caller of `randomizeBuilding`/`randomizeDeadSurvivor`; a Lua debug menu calling one directly
   would normally act on a building inside the loaded area (covered by area marks).

Writers that are covered only by area marks (not by a hook) are listed as such below; they act
on squares the player can see or chunks that are loading, which are inside the loaded area.

## Legend

- **local**: acts on things inside the loaded area (seen squares, loading chunks, the player's
  actions) and is covered by the area marks (`IsoChunkMap.update` OnExit; map_meta.bin marks the
  cells under each chunk map's area plus a 256-square margin, map_zone.bin re-writes every zone
  registered in the metachunks of the cells under the area).
- **hook X**: an OnExit hook on X marks the cell(s) or zone.
- **load**: world load or world creation, before our first full write (nothing to track: the
  first hot save of a session writes both files in full).
- **MP**: multiplayer client or server path; Smooth Saves is inactive in multiplayer.
- **new object**: writes a field of an object that is being created and is not yet in the saved
  lists (it reaches the file only through a structure change that forces a full write, or is
  user-defined and excluded from the file).

## map_meta.bin

The file stores, per cell record, for each non-user-defined room: `metaId`, flags (explored,
lightsActive, doneSpawn, roofFixed); for each non-user-defined building: `metaId`, alarmed, keyId,
seen, hasBeenVisited, lootRespawnHour, alarmDecay. Then part 1 (safehouses, non-PvP zones,
factions, designation zones, stash system, RBBasic unique list), which is regenerated on every
hot save through the game's own `savePart(buf, 1, false)`, so it needs no tracking.

A room or building is marked through its own bounds (`x..x2-1, y..y2-1`, every cell overlapped).
At each full write Smooth Saves also indexes every room/building whose bounds do not overlap the
cell whose record stores it ("owner index", logged with the count), so a mark always reaches the
storing cell.

### RoomDef

| Field | Writer | Kind | Coverage |
|---|---|---|---|
| explored | `RoomDef.setExplored` | setter | **hook** (OnExit, @This) |
| explored | `IsoGridSquare.CalcVisibility`, `IsoGridSquare.checkRoomSeen`, `IsoRoom.onSee`, `FBORenderCell.checkSeenRooms` | local (visibility; hot paths, deliberately not hooked) | area |
| explored | `BuildingDef.setAllExplored` -> `setExplored` | setter | **hook** (both) |
| explored | `IsoBuilding.setAllExplored(boolean, IsoRoom)` -> `setExplored` | local / load (`IsoWorld.init`, `AddCoopPlayer.update`) | **hook** (`IsoBuilding.setAllExplored`, both overloads) + setter hook |
| explored | `IsoMetaGrid.load`, `IsoWorld.init`, `PlayerRoomsFile.load` | load | n/a |
| explored | `WorldRegionToMetaGrid.regionToRoomDef` | new object, user-defined (excluded from the file) | n/a |
| explored | `BRERoom.<init>`, `RoomDef.copyFrom` (only from `BRERoom.copyFrom`) | debug editor, new object | **not covered** (see top) |
| doneSpawn | `IsoCell.ProcessSpottedRooms` | local (rooms the player spotted) | area |
| doneSpawn | `IsoMetaGrid.load` | load | n/a |
| doneSpawn | `BRERoom.<init>`, `RoomDef.copyFrom` | debug editor | **not covered** |
| lightsActive | `IsoLightSwitch.switchLight` | local (player toggles a switch) | **hook** (marks the switch square's room) + area |
| lightsActive | `IsoLightSwitch.<init>` | local (chunk loading) | area |
| lightsActive | `IsoMetaGrid$MetaGridLoaderThread.loadCell`, `IsoMetaGrid.load` | load | n/a |
| lightsActive | `NewMapBinaryFile.loadHeaderInternal` | template rooms of a basement file (not in the saved lists) | n/a |
| lightsActive | `MetaGridPacket.processClient` | MP | n/a |
| lightsActive | `RoomDef.copyFrom` | debug editor | **not covered** |
| roofFixed | `RoomDef.setRoofFixed` (callers `IsoRoofFixer.FixRoofsPerRoomAt`, `IsoMetaGrid.load`) | setter | **hook** |
| roofFixed | `RoomDef.copyFrom` | debug editor | **not covered** |
| metaId | `MetaGridLoaderThread.loadCell`, `Basements.mergeRoomsOntoMetaCell` | load | n/a |
| metaId | `WorldRegionToMetaGrid.mergeRoomsOntoMetaCell` | user-defined rooms (excluded) | n/a |
| metaId | `BREBuilding.mergeRoomsOntoMetaCell` | debug editor | **not covered** |
| userDefined | `WorldRegionToMetaGrid.regionToRoomDef` | new object | n/a |

### BuildingDef

| Field | Writer | Kind | Coverage |
|---|---|---|---|
| alarmed | `BuildingDef.setAlarmed` (callers include `GameServer.preventIndoorZombies` (MP)) | setter | **hook** |
| alarmed | `AmbientStreamManager.doAlarm(RoomDef, boolean)`, `AmbientSoundManager.doAlarm(RoomDef, boolean)` (both declare it; `BaseAmbientStreamManager.doAlarm` is abstract) | local (window, character, `IsoRoom.forceAlarm`) | **hook** on each declaring class, both `doAlarm` overloads (marks the room and its building) |
| alarmed | `VirtualZombieManager.addZombiesToMap(int, RoomDef[, boolean])`, `addIndoorZombies(int, RoomDef, boolean)` (private), `addIndoorZombiesToChunk(IsoChunk, IsoRoom[, int, ArrayList])` | local (zombie spawning in spotted rooms / loading chunks; also `StashSystem.doSpecificBuildingProperties`) | **hook** (each) |
| alarmed | `RandomizedBuildingBase.randomizeBuilding` and its overrides in 14 `RB*` classes, `randomizeDeadSurvivor` overrides in 22 `RDS*` classes (direct field writes) | local (stories on chunk load) | **hook** on their only Java callers: `RandomizedBuildingBase.ChunkLoaded(IsoBuilding)`, `RBBasic.checkForTableSpawn`, `RBBasic.addRandomDeadSurvivorStory`, `RBBasic.doRandomDeadSurvivorStory` |
| alarmed | `IsoBuilding.setAllExplored(boolean, IsoRoom)` | load (`IsoWorld.init`) / local | **hook** |
| alarmed | `IsoMetaGrid.CreateStep2`, `IsoMetaGrid.load` | load | n/a |
| alarmed | `AlarmCommand.Command`, `GameClient.receiveAddAlarm` | MP | n/a |
| keyId | `BuildingDef.setKeyId` (callers `BuildingDef.<init>`, `IsoMetaGrid.load`; Lua) | setter | **hook** |
| seen | `RandomizedBuildingBase.ChunkLoaded` | local (chunk load) | **hook** |
| seen | `IsoMetaGrid.load` | load | n/a |
| hasBeenVisited | `BuildingDef.setHasBeenVisited` (callers `IsoPlayer.updateInternal2`, `RB*` stories) | setter | **hook** |
| hasBeenVisited | `IsoMetaGrid.load` | load | n/a |
| explored (all rooms) | `BuildingDef.setAllExplored` (callers `doAlarm`, `StashSystem.doBuildingStash`, `RB*`, `RDSBanditRaid`, `IsoWorld.setBasementAllExplored`, `GameServer.preventIndoorZombies`) | setter | **hook** (+ `StashSystem.doBuildingStash` hook) |
| lootRespawnHour | `LootRespawn.respawnInChunk(IsoChunk)` (private; from `LootRespawn.checkChunk`) | local (buildings of a loaded chunk) | **hook** (marks the chunk's cell) + area |
| lootRespawnHour | `BuildingDef.<init>`, `IsoMetaGrid.load` | new object / load | n/a |
| alarmDecay | `BuildingDef.<init>`, `IsoMetaGrid.CreateStep2`, `IsoMetaGrid.load` | load | n/a (no runtime writer) |
| metaId | `MetaGridLoaderThread.loadCell`, `Basements.*` | load | n/a |
| metaId | `IsoMetaGrid.getRoomByID` | new `BuildingDef` for a room without one; not added to any cell's list | n/a |
| metaId | `WorldRegionToMetaGrid.addToMetaGrid` | user-defined (excluded) | n/a |
| metaId | `BREBuilding.addToLotHeaders`, `BuildingRoomsEditor.applyChanges` | debug editor | **not covered** |
| userDefined | `BuildingDef.<init>(boolean)`, `setUserDefined` (from `WorldRegionToMetaGrid.regionToBuildingDef`) | new object | n/a |

### Structure of a cell record (which rooms/buildings a cell lists)

| Writer | Kind | Coverage |
|---|---|---|
| `MetaGridLoaderThread.loadCell`, `IsoMetaGrid.consolidateBuildings` (`CreateStep2`), `Basements.*` | load | n/a |
| `WorldRegionToMetaGrid` add/remove (player-built buildings) | adds/removes user-defined entries only, which the file excludes; `recalculateBuildingAndRoomIDs` changes `id`, not `metaId` | **hook** `WorldRegionToMetaGrid.removeFromMetaGrid` (private) marks the building's cells anyway |
| `NewMapBinaryFile.addBasementRoomsToMetaGrid` (debug `SpawnBasement`) | adds to chunk lists and `rooms` map, not to `roomList` | n/a |
| `NewMapBinaryFile.mergeBuildingsIntoMetaGrid` | no callers in 42.23 | n/a |
| `BREBuilding.*`, `BuildingRoomsEditor.*` | debug editor | **not covered** |
| `MetaGridPacket.processClient` | MP | n/a |

A structure change in a marked cell changes the record length, which forces a full write. In an
unmarked cell the record keeps its old length and content until the next full write or check.

## map_zone.bin

The file stores the zones of `IsoMetaGrid.zones` in list order: name, type, original name (as
string-table indices), x, y, z, w, h, geometry (type, polyline width, points), hourLastSeen,
haveConstruction, lastActionTimestamp, UUID; then the spawned-zombie-zone map, which is
regenerated on every hot save.

`Zone` subclasses in 42.23: `AnimalZone` (overrides `save`/`load`; lives in map_animals.bin, not
in `zones`), `IsoMannequin$MannequinZone`, `VehicleZone`, `WorldGenZone` (none overrides a setter).
The spec's `Zone.checkStreamed`, `unloading` and `discard` do not exist in 42.23 (not in `Zone` nor
any subclass).

| Field | Writer | Kind | Coverage |
|---|---|---|---|
| hourLastSeen | `Zone.setHourSeenToCurrent` (caller `Meta.dealWithSquareSeenActual`) | setter, local | **hook** |
| hourLastSeen | `IsoChunk.addSurvivorInHorde(Zone)` (private) | local | **hook** |
| hourLastSeen | `IsoChunk.updateVehicleStory()` (zone looked up internally) | local (chunk update) | **hook** on `updateVehicleStory` marks the chunk's cell for the zone area fallback + area |
| hourLastSeen | `RandomizedRanchBase.checkRanchStory(Zone, boolean)`, `doRandomRanch(Zone, boolean, DesignationZoneAnimal)` (private) | local | **hook** (each) |
| hourLastSeen | `RandomizedZoneStoryBase.doRandomStory(Zone)` (private) | local | **hook** |
| hourLastSeen | `Zone.loadData` | load | n/a |
| lastActionTimestamp | `Zone.setLastActionTimestamp` (callers `FishSchoolManager.catchFish`/`getOrCreateFishingZone`/`updateFishingData` (the last may touch any fishing zone: covered because the setter is hooked), `IsoChunk.CheckGrassRegrowth`, `IsoGridSquare.removeGrass`; MP packets) | setter | **hook** |
| haveConstruction | `Zone.setHaveConstruction` (Java callers are MP packets; Lua) | setter | **hook** |
| name | `Zone.setName` (`FishSchoolManager.*`, MP packets) | setter | **hook** |
| originalName | `Zone.setOriginalName` (`FishSchoolManager.catchFish`, `Zone.load`) | setter | **hook** |
| type | `Zone.setType` (no Java caller; Lua) | setter | **hook** |
| x, y, w, h | `Zone.setX/setY/setW/setH` (only caller: `DebugStoryPacket.processServer`, MP server) | setter | **hook** (the whole record is rewritten; same length) |
| x..h, geometryType, polylineWidth, points, id | `Zone.<init>`, `Zone.loadData`/`load`, `IsoMetaGrid.registerZone`/`registerGeometryZone`, `Zone.difference` (new zones for `removeZonesForCell`) | new object / load | n/a (new zones are appended) |
| points | `Zone.Dispose()` clears them (callers `IsoMetaGrid.loadZone`, `IsoMetaGrid.Dispose`, `AnimalZone.Dispose`) | lifecycle | **hook** (marks the zone; a cleared non-rectangle record changes length, forcing a full write) |
| geometryType, polylineWidth, points | `ZoneGenerator.*` | `AnimalZone` (map_animals.bin) | n/a |
| (list) `IsoMetaGrid.zones` add | `IsoMetaGrid.addZone` (from `registerZone`, `removeZonesForCell`) | append | appended zones are detected by the size check and written after the last record |
| (list) remove | `IsoMetaGrid.removeZone` (from `removeZonesForCell` <- `removeZonesForLotDirectory` <- `IsoWorld.removeZonesForLotDirectory`) | structure | **hook** `removeZone` (flags a full write) + size / last-reference / 64 sampled-reference checks |
| (list) clear and reload | `IsoMetaGrid.loadZone`, `IsoMetaGrid.Dispose` | load / unload | **hook** (forget the layout) |
| (list) any | `IsoMetaGrid.getZones()` (returns the live list; no Java caller) | Lua/mods | **not covered** except by the structure checks (see top) |

## Save-path hooks

| Hook | Purpose |
|---|---|
| `IsoMetaGrid.saveToSaveBufferMap(SaveBufferMap, String, Consumer)` OnEnter skipOn | write map_meta.bin / map_zone.bin ourselves; `true` skips the game's serialization |
| `IsoMetaGrid.saveToBufferMap(SaveBufferMap)` OnEnter + OnExit | time the metagrid part of the hot save, log one line |
| `ChunkSaveWorker.writeBufferToDisk(String, ByteBufferPooledObject)` OnEnter skipOn (private static) | bulk atomic write of every other hot-save file; drops our mapping first if the game writes one of our files |
| `IsoMetaGrid.save()` OnEnter (strictMatch: only the no-argument overload; callers `IsoCell.save`, `ServerMap.SaveAll`) | the game's full save truncates and rewrites both files: close mappings first |
| `IsoMetaGrid.Dispose()` OnEnter (strictMatch) | world unload: close mappings, forget everything |
| `IsoMetaGrid.loadZone(ByteBuffer, int)` OnEnter | zones reload: forget the zone layout (and stop collecting marks from `Zone.load` -> `setOriginalName`) |
| `IsoMetaGrid.removeZone(Zone)` OnExit | flag a zone-file full write |
| `IsoChunkMap.update()` OnExit (strictMatch) | area marks |

## Appendix: raw scan (writes and setter calls)

`PUTFIELD Class.field <- writer:line` and `CALL Class.setter <- caller:line`, from
`java tools/WriterScan.java projectzomboid.jar` on build 42.23.0 (line numbers are the class
files' line tables).

```
CALL      BuildingDef.setAlarmed  <-  zombie.network.GameServer.preventIndoorZombies:2656
CALL      BuildingDef.setAllExplored  <-  zombie.AmbientSoundManager.doAlarm:259
CALL      BuildingDef.setAllExplored  <-  zombie.AmbientStreamManager.doAlarm:637
CALL      BuildingDef.setAllExplored  <-  zombie.core.stash.StashSystem.doBuildingStash:270
CALL      BuildingDef.setAllExplored  <-  zombie.iso.IsoWorld.setBasementAllExplored:2846
CALL      BuildingDef.setAllExplored  <-  zombie.network.GameServer.preventIndoorZombies:2655
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBBasic.randomizeBuilding:294
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBBurnt.randomizeBuilding:35
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBBurntCorpse.randomizeBuilding:41
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBBurntFireman.randomizeBuilding:42
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBKateAndBaldspot.randomizeBuilding:30
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBLooted.randomizeBuilding:58
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBOther.randomizeBuilding:24
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBSafehouse.randomizeBuilding:115
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBShopLooted.randomizeBuilding:27
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBStripclub.randomizeBuilding:25
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedBuilding.RBTrashed.trashHouse:386
CALL      BuildingDef.setAllExplored  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSBanditRaid.randomizeDeadSurvivor:100
CALL      BuildingDef.setHasBeenVisited  <-  zombie.characters.IsoPlayer.updateInternal2:2330
CALL      BuildingDef.setHasBeenVisited  <-  zombie.randomizedWorld.randomizedBuilding.RBBurnt.randomizeBuilding:21
CALL      BuildingDef.setHasBeenVisited  <-  zombie.randomizedWorld.randomizedBuilding.RBBurntCorpse.randomizeBuilding:27
CALL      BuildingDef.setHasBeenVisited  <-  zombie.randomizedWorld.randomizedBuilding.RBBurntFireman.randomizeBuilding:27
CALL      BuildingDef.setHasBeenVisited  <-  zombie.randomizedWorld.randomizedBuilding.RBKateAndBaldspot.randomizeBuilding:29
CALL      BuildingDef.setHasBeenVisited  <-  zombie.randomizedWorld.randomizedBuilding.RBOther.randomizeBuilding:23
CALL      BuildingDef.setHasBeenVisited  <-  zombie.randomizedWorld.randomizedBuilding.RBSafehouse.randomizeBuilding:27
CALL      BuildingDef.setHasBeenVisited  <-  zombie.randomizedWorld.randomizedBuilding.RBStripclub.randomizeBuilding:24
CALL      BuildingDef.setKeyId  <-  zombie.iso.BuildingDef.<init>:60
CALL      BuildingDef.setKeyId  <-  zombie.iso.IsoMetaGrid.load:1190
CALL      BuildingDef.setUserDefined  <-  zombie.iso.areas.isoregion.metagrid.WorldRegionToMetaGrid.regionToBuildingDef:253
CALL      RoomDef.copyFrom  <-  zombie.buildingRooms.BRERoom.copyFrom:80
CALL      RoomDef.setExplored  <-  zombie.iso.BuildingDef.setAllExplored:129
CALL      RoomDef.setExplored  <-  zombie.iso.IsoMetaGrid.load:1161
CALL      RoomDef.setExplored  <-  zombie.iso.IsoWorld.init:2646
CALL      RoomDef.setExplored  <-  zombie.iso.IsoWorld.init:2760
CALL      RoomDef.setExplored  <-  zombie.iso.areas.IsoBuilding.setAllExplored(ZLzombie/iso/areas/IsoRoom;)V:382
CALL      RoomDef.setExplored  <-  zombie.iso.areas.IsoBuilding.setAllExplored(ZLzombie/iso/areas/IsoRoom;)V:384
CALL      RoomDef.setExplored  <-  zombie.util.AddCoopPlayer.update:140
CALL      RoomDef.setRoofFixed  <-  zombie.iso.IsoMetaGrid.load:1164
CALL      RoomDef.setRoofFixed  <-  zombie.iso.IsoRoofFixer.FixRoofsPerRoomAt:145
CALL      Zone.Dispose  <-  zombie.characters.animals.AnimalZone.Dispose:94
CALL      Zone.Dispose  <-  zombie.iso.IsoMetaGrid.Dispose:1617
CALL      Zone.Dispose  <-  zombie.iso.IsoMetaGrid.loadZone:1800
CALL      Zone.Dispose (via AnimalZone)  <-  zombie.iso.IsoMetaGrid.loadAnimalZones:1865
CALL      Zone.setH  <-  zombie.network.packets.world.DebugStoryPacket.processServer:79
CALL      Zone.setHaveConstruction  <-  zombie.network.GameClient.receiveConstructedZone:694
CALL      Zone.setHaveConstruction  <-  zombie.network.GameServer.receiveConstructedZone:1800
CALL      Zone.setHourSeenToCurrent  <-  zombie.meta.Meta.dealWithSquareSeenActual:40
CALL      Zone.setLastActionTimestamp  <-  zombie.iso.FishSchoolManager.catchFish:398
CALL      Zone.setLastActionTimestamp  <-  zombie.iso.FishSchoolManager.getOrCreateFishingZone:426
CALL      Zone.setLastActionTimestamp  <-  zombie.iso.FishSchoolManager.updateFishingData:157
CALL      Zone.setLastActionTimestamp  <-  zombie.iso.IsoChunk.CheckGrassRegrowth:4271
CALL      Zone.setLastActionTimestamp  <-  zombie.iso.IsoGridSquare.removeGrass:10080
CALL      Zone.setLastActionTimestamp  <-  zombie.iso.IsoGridSquare.removeGrass:10083
CALL      Zone.setLastActionTimestamp  <-  zombie.network.packets.RegisterZonePacket.processClient:64
CALL      Zone.setLastActionTimestamp  <-  zombie.network.packets.RegisterZonePacket.processServer:81
CALL      Zone.setLastActionTimestamp  <-  zombie.network.packets.SyncZonePacket.processClient:98
CALL      Zone.setName  <-  zombie.iso.FishSchoolManager.catchFish:396
CALL      Zone.setName  <-  zombie.iso.FishSchoolManager.updateFishingData:156
CALL      Zone.setName  <-  zombie.network.packets.RegisterZonePacket.processClient:63
CALL      Zone.setName  <-  zombie.network.packets.RegisterZonePacket.processServer:80
CALL      Zone.setOriginalName  <-  zombie.iso.FishSchoolManager.catchFish:397
CALL      Zone.setOriginalName  <-  zombie.iso.zones.Zone.load:133
CALL      Zone.setOriginalName  <-  zombie.iso.zones.Zone.load:116
CALL      Zone.setW  <-  zombie.network.packets.world.DebugStoryPacket.processServer:78
CALL      Zone.setX  <-  zombie.network.packets.world.DebugStoryPacket.processServer:76
CALL      Zone.setY  <-  zombie.network.packets.world.DebugStoryPacket.processServer:77
PUTFIELD  BuildingDef.alarmDecay  <-  zombie.iso.BuildingDef.<init>:39
PUTFIELD  BuildingDef.alarmDecay  <-  zombie.iso.IsoMetaGrid.CreateStep2:1546
PUTFIELD  BuildingDef.alarmDecay  <-  zombie.iso.IsoMetaGrid.load:1194
PUTFIELD  BuildingDef.alarmed  <-  zombie.AmbientSoundManager.doAlarm:258
PUTFIELD  BuildingDef.alarmed  <-  zombie.AmbientStreamManager.doAlarm:636
PUTFIELD  BuildingDef.alarmed  <-  zombie.VirtualZombieManager.addIndoorZombies(ILzombie/iso/RoomDef;Z)V:672
PUTFIELD  BuildingDef.alarmed  <-  zombie.VirtualZombieManager.addIndoorZombiesToChunk:729
PUTFIELD  BuildingDef.alarmed  <-  zombie.VirtualZombieManager.addZombiesToMap(ILzombie/iso/RoomDef;Z)Ljava/util/ArrayList;:560
PUTFIELD  BuildingDef.alarmed  <-  zombie.commands.serverCommands.AlarmCommand.Command:26
PUTFIELD  BuildingDef.alarmed  <-  zombie.iso.BuildingDef.setAlarmed:468
PUTFIELD  BuildingDef.alarmed  <-  zombie.iso.IsoMetaGrid.CreateStep2:1543
PUTFIELD  BuildingDef.alarmed  <-  zombie.iso.IsoMetaGrid.load:1189
PUTFIELD  BuildingDef.alarmed  <-  zombie.iso.areas.IsoBuilding.setAllExplored(ZLzombie/iso/areas/IsoRoom;)V:378
PUTFIELD  BuildingDef.alarmed  <-  zombie.network.GameClient.receiveAddAlarm:667
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBBasic.randomizeBuilding:204
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBBasic.randomizeBuilding:295
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBBurnt.randomizeBuilding:20
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBBurnt.randomizeBuilding:36
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBBurntCorpse.randomizeBuilding:26
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBBurntCorpse.randomizeBuilding:42
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBBurntFireman.randomizeBuilding:25
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBGunstoreSiege.randomizeBuilding:31
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBGunstoreSiege.randomizeBuilding:92
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBHeatBreakAfternoon.randomizeBuilding:24
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBKateAndBaldspot.randomizeBuilding:28
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBLooted.randomizeBuilding:59
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBOther.randomizeBuilding:22
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBPoliceSiege.randomizeBuilding:31
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBPoliceSiege.randomizeBuilding:92
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBSafehouse.randomizeBuilding:116
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBSafehouse.randomizeBuilding:26
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBShopLooted.randomizeBuilding:26
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBStripclub.randomizeBuilding:23
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RBTrashed.trashHouse:387
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedBuilding.RandomizedBuildingBase.randomizeBuilding:73
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSBandPractice.randomizeDeadSurvivor:74
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSBanditRaid.randomizeDeadSurvivor:101
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSBanditRaid.randomizeDeadSurvivor:48
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSBleach.randomizeDeadSurvivor:59
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSCorpsePsycho.randomizeDeadSurvivor:60
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSDeadDrunk.randomizeDeadSurvivor:46
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSDevouredByRats.randomizeDeadSurvivor:103
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSFootballNight.randomizeDeadSurvivor:69
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSGrouchos.randomizeDeadSurvivor:66
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSHenDo.randomizeDeadSurvivor:72
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSHockeyPsycho.randomizeDeadSurvivor:48
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSHouseParty.randomizeDeadSurvivor:65
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSPokerNight.randomizeDeadSurvivor:83
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSPoliceAtHouse.randomizeDeadSurvivor:52
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSPrisonEscape.randomizeDeadSurvivor:26
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSPrisonEscapeWithPolice.randomizeDeadSurvivor:56
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSRPGNight.randomizeDeadSurvivor:118
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSRatInfested.randomizeDeadSurvivor:46
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSRatWar.randomizeDeadSurvivor:29
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSSkeletonPsycho.randomizeDeadSurvivor:62
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSStagDo.randomizeDeadSurvivor:99
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSStudentNight.randomizeDeadSurvivor:84
PUTFIELD  BuildingDef.alarmed  <-  zombie.randomizedWorld.randomizedDeadSurvivor.RDSZombiesEating.randomizeDeadSurvivor:61
PUTFIELD  BuildingDef.hasBeenVisited  <-  zombie.iso.BuildingDef.setHasBeenVisited:460
PUTFIELD  BuildingDef.hasBeenVisited  <-  zombie.iso.IsoMetaGrid.load:1192
PUTFIELD  BuildingDef.keyId  <-  zombie.iso.BuildingDef.<init>:51
PUTFIELD  BuildingDef.keyId  <-  zombie.iso.BuildingDef.setKeyId:441
PUTFIELD  BuildingDef.lootRespawnHour  <-  zombie.LootRespawn.respawnInChunk:154
PUTFIELD  BuildingDef.lootRespawnHour  <-  zombie.LootRespawn.respawnInChunk:157
PUTFIELD  BuildingDef.lootRespawnHour  <-  zombie.iso.BuildingDef.<init>:36
PUTFIELD  BuildingDef.lootRespawnHour  <-  zombie.iso.IsoMetaGrid.load:1193
PUTFIELD  BuildingDef.metaId  <-  zombie.basements.Basements.addBasementBuildingDefsToLotHeaders:704
PUTFIELD  BuildingDef.metaId  <-  zombie.basements.Basements.mergeBuildings:672
PUTFIELD  BuildingDef.metaId  <-  zombie.buildingRooms.BREBuilding.addToLotHeaders:142
PUTFIELD  BuildingDef.metaId  <-  zombie.buildingRooms.BuildingRoomsEditor.applyChanges:245
PUTFIELD  BuildingDef.metaId  <-  zombie.iso.IsoMetaGrid$MetaGridLoaderThread.loadCell:2308
PUTFIELD  BuildingDef.metaId  <-  zombie.iso.IsoMetaGrid.getRoomByID:412
PUTFIELD  BuildingDef.metaId  <-  zombie.iso.areas.isoregion.metagrid.WorldRegionToMetaGrid.addToMetaGrid:384
PUTFIELD  BuildingDef.seen  <-  zombie.iso.IsoMetaGrid.load:1191
PUTFIELD  BuildingDef.seen  <-  zombie.randomizedWorld.randomizedBuilding.RandomizedBuildingBase.ChunkLoaded:187
PUTFIELD  BuildingDef.userDefined  <-  zombie.iso.BuildingDef.<init>:65
PUTFIELD  BuildingDef.userDefined  <-  zombie.iso.BuildingDef.setUserDefined:151
PUTFIELD  RoomDef.doneSpawn  <-  zombie.buildingRooms.BRERoom.<init>:14
PUTFIELD  RoomDef.doneSpawn  <-  zombie.iso.IsoCell.ProcessSpottedRooms:2477
PUTFIELD  RoomDef.doneSpawn  <-  zombie.iso.IsoMetaGrid.load:1163
PUTFIELD  RoomDef.doneSpawn  <-  zombie.iso.RoomDef.copyFrom:571
PUTFIELD  RoomDef.explored  <-  zombie.buildingRooms.BRERoom.<init>:13
PUTFIELD  RoomDef.explored  <-  zombie.buildingRooms.PlayerRoomsFile.load:143
PUTFIELD  RoomDef.explored  <-  zombie.iso.IsoGridSquare.CalcVisibility(ILzombie/characters/IsoGameCharacter;Lzombie/characters/VisibilityData;)V:8493
PUTFIELD  RoomDef.explored  <-  zombie.iso.IsoGridSquare.checkRoomSeen:9952
PUTFIELD  RoomDef.explored  <-  zombie.iso.RoomDef.copyFrom:570
PUTFIELD  RoomDef.explored  <-  zombie.iso.RoomDef.setExplored:315
PUTFIELD  RoomDef.explored  <-  zombie.iso.areas.IsoRoom.onSee:329
PUTFIELD  RoomDef.explored  <-  zombie.iso.areas.isoregion.metagrid.WorldRegionToMetaGrid.regionToRoomDef:289
PUTFIELD  RoomDef.explored  <-  zombie.iso.fboRenderChunk.FBORenderCell.checkSeenRooms:4694
PUTFIELD  RoomDef.lightsActive  <-  zombie.iso.IsoMetaGrid$MetaGridLoaderThread.loadCell:2270
PUTFIELD  RoomDef.lightsActive  <-  zombie.iso.IsoMetaGrid.load:1162
PUTFIELD  RoomDef.lightsActive  <-  zombie.iso.NewMapBinaryFile.loadHeaderInternal$Header;:320
PUTFIELD  RoomDef.lightsActive  <-  zombie.iso.RoomDef.copyFrom:574
PUTFIELD  RoomDef.lightsActive  <-  zombie.iso.objects.IsoLightSwitch.<init>:95
PUTFIELD  RoomDef.lightsActive  <-  zombie.iso.objects.IsoLightSwitch.switchLight:531
PUTFIELD  RoomDef.lightsActive  <-  zombie.network.packets.MetaGridPacket.processClient:55
PUTFIELD  RoomDef.metaId  <-  zombie.basements.Basements.mergeRoomsOntoMetaCell:612
PUTFIELD  RoomDef.metaId  <-  zombie.buildingRooms.BREBuilding.mergeRoomsOntoMetaCell:125
PUTFIELD  RoomDef.metaId  <-  zombie.iso.IsoMetaGrid$MetaGridLoaderThread.loadCell:2277
PUTFIELD  RoomDef.metaId  <-  zombie.iso.areas.isoregion.metagrid.WorldRegionToMetaGrid.mergeRoomsOntoMetaCell:475
PUTFIELD  RoomDef.roofFixed  <-  zombie.iso.RoomDef.copyFrom:579
PUTFIELD  RoomDef.roofFixed  <-  zombie.iso.RoomDef.setRoofFixed:472
PUTFIELD  RoomDef.userDefined  <-  zombie.iso.areas.isoregion.metagrid.WorldRegionToMetaGrid.regionToRoomDef:290
PUTFIELD  Zone.geometryType  <-  zombie.iso.IsoMetaGrid.registerGeometryZone:629
PUTFIELD  Zone.geometryType  <-  zombie.iso.IsoMetaGrid.registerGeometryZone:639
PUTFIELD  Zone.geometryType  <-  zombie.iso.IsoMetaGrid.registerGeometryZone:649
PUTFIELD  Zone.geometryType  <-  zombie.iso.IsoMetaGrid.registerZone:548
PUTFIELD  Zone.geometryType  <-  zombie.iso.zones.Zone.<init>:70
PUTFIELD  Zone.geometryType  <-  zombie.iso.zones.Zone.<init>:70
PUTFIELD  Zone.geometryType  <-  zombie.iso.zones.Zone.<init>:101
PUTFIELD  Zone.geometryType  <-  zombie.iso.zones.Zone.difference(IIIIILjava/util/ArrayList;)Z:403
PUTFIELD  Zone.geometryType  <-  zombie.iso.zones.Zone.loadData:159
PUTFIELD  Zone.geometryType (via AnimalZone)  <-  zombie.iso.worldgen.zones.ZoneGenerator.genAnimalsPath:305
PUTFIELD  Zone.geometryType (via AnimalZone)  <-  zombie.iso.worldgen.zones.ZoneGenerator.getExtensionZone:358
PUTFIELD  Zone.geometryType (via AnimalZone)  <-  zombie.iso.worldgen.zones.ZoneGenerator.getLoopingZone:333
PUTFIELD  Zone.h  <-  zombie.iso.zones.Zone.<init>:95
PUTFIELD  Zone.h  <-  zombie.iso.zones.Zone.loadData:149
PUTFIELD  Zone.h  <-  zombie.iso.zones.Zone.setH:233
PUTFIELD  Zone.haveConstruction  <-  zombie.iso.zones.Zone.loadData:175
PUTFIELD  Zone.haveConstruction  <-  zombie.iso.zones.Zone.setHaveConstruction:271
PUTFIELD  Zone.hourLastSeen  <-  zombie.iso.IsoChunk.addSurvivorInHorde:1855
PUTFIELD  Zone.hourLastSeen  <-  zombie.iso.IsoChunk.updateVehicleStory:3163
PUTFIELD  Zone.hourLastSeen  <-  zombie.iso.zones.Zone.loadData:174
PUTFIELD  Zone.hourLastSeen  <-  zombie.iso.zones.Zone.setHourSeenToCurrent:266
PUTFIELD  Zone.hourLastSeen  <-  zombie.randomizedWorld.randomizedRanch.RandomizedRanchBase.checkRanchStory:48
PUTFIELD  Zone.hourLastSeen  <-  zombie.randomizedWorld.randomizedRanch.RandomizedRanchBase.doRandomRanch:58
PUTFIELD  Zone.hourLastSeen  <-  zombie.randomizedWorld.randomizedZoneStory.RandomizedZoneStoryBase.doRandomStory:106
PUTFIELD  Zone.id  <-  zombie.iso.zones.Zone.<init>:87
PUTFIELD  Zone.id  <-  zombie.iso.zones.Zone.load:135
PUTFIELD  Zone.id  <-  zombie.iso.zones.Zone.load:138
PUTFIELD  Zone.id  <-  zombie.iso.zones.Zone.load:118
PUTFIELD  Zone.id  <-  zombie.iso.zones.Zone.load:121
PUTFIELD  Zone.lastActionTimestamp  <-  zombie.iso.zones.Zone.loadData:176
PUTFIELD  Zone.lastActionTimestamp  <-  zombie.iso.zones.Zone.setLastActionTimestamp:545
PUTFIELD  Zone.name  <-  zombie.iso.zones.Zone.<init>:89
PUTFIELD  Zone.name  <-  zombie.iso.zones.Zone.load:128
PUTFIELD  Zone.name  <-  zombie.iso.zones.Zone.load:111
PUTFIELD  Zone.name  <-  zombie.iso.zones.Zone.setName:529
PUTFIELD  Zone.originalName  <-  zombie.iso.zones.Zone.<init>:88
PUTFIELD  Zone.originalName  <-  zombie.iso.zones.Zone.setOriginalName:596
PUTFIELD  Zone.polylineWidth  <-  zombie.iso.IsoMetaGrid.registerGeometryZone:631
PUTFIELD  Zone.polylineWidth  <-  zombie.iso.IsoMetaGrid.registerGeometryZone:641
PUTFIELD  Zone.polylineWidth  <-  zombie.iso.IsoMetaGrid.registerGeometryZone:651
PUTFIELD  Zone.polylineWidth  <-  zombie.iso.IsoMetaGrid.registerZone:551
PUTFIELD  Zone.polylineWidth  <-  zombie.iso.zones.Zone.<init>:104
PUTFIELD  Zone.polylineWidth  <-  zombie.iso.zones.Zone.loadData:170
PUTFIELD  Zone.polylineWidth (via AnimalZone)  <-  zombie.iso.worldgen.zones.ZoneGenerator.genAnimalsPath:307
PUTFIELD  Zone.polylineWidth (via AnimalZone)  <-  zombie.iso.worldgen.zones.ZoneGenerator.getExtensionZone:360
PUTFIELD  Zone.polylineWidth (via AnimalZone)  <-  zombie.iso.worldgen.zones.ZoneGenerator.getLoopingZone:335
PUTFIELD  Zone.type  <-  zombie.iso.zones.Zone.<init>:90
PUTFIELD  Zone.type  <-  zombie.iso.zones.Zone.load:129
PUTFIELD  Zone.type  <-  zombie.iso.zones.Zone.load:112
PUTFIELD  Zone.type  <-  zombie.iso.zones.Zone.setType:537
PUTFIELD  Zone.w  <-  zombie.iso.zones.Zone.<init>:94
PUTFIELD  Zone.w  <-  zombie.iso.zones.Zone.loadData:148
PUTFIELD  Zone.w  <-  zombie.iso.zones.Zone.setW:229
PUTFIELD  Zone.x  <-  zombie.iso.zones.Zone.<init>:91
PUTFIELD  Zone.x  <-  zombie.iso.zones.Zone.loadData:145
PUTFIELD  Zone.x  <-  zombie.iso.zones.Zone.setX:553
PUTFIELD  Zone.y  <-  zombie.iso.zones.Zone.<init>:92
PUTFIELD  Zone.y  <-  zombie.iso.zones.Zone.loadData:146
PUTFIELD  Zone.y  <-  zombie.iso.zones.Zone.setY:561
PUTFIELD  Zone.z  <-  zombie.iso.zones.Zone.<init>:93
PUTFIELD  Zone.z  <-  zombie.iso.zones.Zone.loadData:147
```

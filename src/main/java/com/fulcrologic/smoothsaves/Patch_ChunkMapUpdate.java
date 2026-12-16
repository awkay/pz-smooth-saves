package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.IsoChunkMap;

/** Area marks: the loaded area of each chunk map, every frame (only acts when it moves). */
@Patch(className = "zombie.iso.IsoChunkMap", methodName = "update", strictMatch = true)
public final class Patch_ChunkMapUpdate {
    private Patch_ChunkMapUpdate() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This IsoChunkMap self) {
        Hooks.chunkMapUpdated(self);
    }
}

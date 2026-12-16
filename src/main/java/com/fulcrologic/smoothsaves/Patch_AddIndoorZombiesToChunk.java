package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.areas.IsoRoom;

/** Writes BuildingDef.alarmed directly (both overloads match). */
@Patch(className = "zombie.VirtualZombieManager", methodName = "addIndoorZombiesToChunk")
public final class Patch_AddIndoorZombiesToChunk {
    private Patch_AddIndoorZombiesToChunk() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(1) IsoRoom room) {
        Hooks.isoRoom(room, Hooks.ZOMBIES);
    }
}

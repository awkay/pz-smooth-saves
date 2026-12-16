package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.IsoChunk;

/** Private; writes BuildingDef.lootRespawnHour for buildings in the chunk. */
@Patch(className = "zombie.LootRespawn", methodName = "respawnInChunk")
public final class Patch_LootRespawn {
    private Patch_LootRespawn() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) IsoChunk chunk) {
        Hooks.chunk(chunk, Hooks.LOOT_RESPAWN);
    }
}

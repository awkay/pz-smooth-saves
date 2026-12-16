package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.areas.IsoBuilding;

/** Building stories on chunk load: writes seen, alarmed, hasBeenVisited, explored. */
@Patch(className = "zombie.randomizedWorld.randomizedBuilding.RandomizedBuildingBase", methodName = "ChunkLoaded")
public final class Patch_RbChunkLoaded {
    private Patch_RbChunkLoaded() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) IsoBuilding building) {
        Hooks.isoBuilding(building, Hooks.RANDOMIZE);
    }
}

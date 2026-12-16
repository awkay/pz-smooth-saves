package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.areas.IsoBuilding;

/** Writes BuildingDef.alarmed directly (both overloads match). */
@Patch(className = "zombie.iso.areas.IsoBuilding", methodName = "setAllExplored")
public final class Patch_IsoBuildingSetAllExplored {
    private Patch_IsoBuildingSetAllExplored() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This IsoBuilding self, @Patch.Argument(0) boolean b) {
        Hooks.isoBuilding(self, Hooks.ISO_BUILDING_EXPLORED);
    }
}

package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** BuildingDef.hasBeenVisited setter. */
@Patch(className = "zombie.iso.BuildingDef", methodName = "setHasBeenVisited")
public final class Patch_BuildingSetHasBeenVisited {
    private Patch_BuildingSetHasBeenVisited() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This BuildingDef self, @Patch.Argument(0) boolean b) {
        Hooks.building(self, Hooks.BUILDING_SET_VISITED);
    }
}

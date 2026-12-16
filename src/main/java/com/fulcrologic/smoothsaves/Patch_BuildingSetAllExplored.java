package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** BuildingDef.setAllExplored (explored of every room). */
@Patch(className = "zombie.iso.BuildingDef", methodName = "setAllExplored")
public final class Patch_BuildingSetAllExplored {
    private Patch_BuildingSetAllExplored() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This BuildingDef self, @Patch.Argument(0) boolean b) {
        Hooks.building(self, Hooks.BUILDING_SET_ALL_EXPLORED);
    }
}

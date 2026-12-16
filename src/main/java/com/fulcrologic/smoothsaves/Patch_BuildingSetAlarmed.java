package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** BuildingDef.alarmed setter. */
@Patch(className = "zombie.iso.BuildingDef", methodName = "setAlarmed")
public final class Patch_BuildingSetAlarmed {
    private Patch_BuildingSetAlarmed() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This BuildingDef self, @Patch.Argument(0) boolean b) {
        Hooks.building(self, Hooks.BUILDING_SET_ALARMED);
    }
}

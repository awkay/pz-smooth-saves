package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** BuildingDef.keyId setter. */
@Patch(className = "zombie.iso.BuildingDef", methodName = "setKeyId")
public final class Patch_BuildingSetKeyId {
    private Patch_BuildingSetKeyId() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This BuildingDef self, @Patch.Argument(0) int id) {
        Hooks.building(self, Hooks.BUILDING_SET_KEY_ID);
    }
}

package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** Private; calls randomizeBuilding (alarmed, explored, visited). */
@Patch(className = "zombie.randomizedWorld.randomizedBuilding.RBBasic", methodName = "checkForTableSpawn")
public final class Patch_RbBasicTableSpawn {
    private Patch_RbBasicTableSpawn() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) BuildingDef def) {
        Hooks.building(def, Hooks.RANDOMIZE);
    }
}

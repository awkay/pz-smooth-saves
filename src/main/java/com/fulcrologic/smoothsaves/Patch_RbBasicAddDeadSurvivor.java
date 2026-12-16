package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** Private; calls randomizeDeadSurvivor (alarmed, explored). */
@Patch(className = "zombie.randomizedWorld.randomizedBuilding.RBBasic", methodName = "addRandomDeadSurvivorStory")
public final class Patch_RbBasicAddDeadSurvivor {
    private Patch_RbBasicAddDeadSurvivor() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) BuildingDef def) {
        Hooks.building(def, Hooks.RANDOMIZE);
    }
}

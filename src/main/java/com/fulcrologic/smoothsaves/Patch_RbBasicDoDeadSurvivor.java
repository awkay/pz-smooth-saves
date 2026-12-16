package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** Calls randomizeDeadSurvivor (alarmed, explored). */
@Patch(className = "zombie.randomizedWorld.randomizedBuilding.RBBasic", methodName = "doRandomDeadSurvivorStory")
public final class Patch_RbBasicDoDeadSurvivor {
    private Patch_RbBasicDoDeadSurvivor() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) BuildingDef def) {
        Hooks.building(def, Hooks.RANDOMIZE);
    }
}

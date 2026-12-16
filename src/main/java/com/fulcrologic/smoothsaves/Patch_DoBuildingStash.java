package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** Stash buildings (setAllExplored and others). */
@Patch(className = "zombie.core.stash.StashSystem", methodName = "doBuildingStash")
public final class Patch_DoBuildingStash {
    private Patch_DoBuildingStash() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) BuildingDef def) {
        Hooks.building(def, Hooks.RANDOMIZE);
    }
}

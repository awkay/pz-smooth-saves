package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.BuildingDef;

/** Private; removes a player-built building from its cell (structure). */
@Patch(className = "zombie.iso.areas.isoregion.metagrid.WorldRegionToMetaGrid", methodName = "removeFromMetaGrid")
public final class Patch_RegionRemoveFromMetaGrid {
    private Patch_RegionRemoveFromMetaGrid() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) BuildingDef def) {
        Hooks.building(def, Hooks.REGION_REMOVE);
    }
}

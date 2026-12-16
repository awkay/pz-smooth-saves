package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Zone.haveConstruction. */
@Patch(className = "zombie.iso.zones.Zone", methodName = "setHaveConstruction")
public final class Patch_ZoneSetHaveConstruction {
    private Patch_ZoneSetHaveConstruction() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This Zone self, @Patch.Argument(0) boolean b) {
        Hooks.zone(self, Hooks.ZONE_CONSTRUCTION);
    }
}

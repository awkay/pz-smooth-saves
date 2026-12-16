package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Zone.name. */
@Patch(className = "zombie.iso.zones.Zone", methodName = "setName")
public final class Patch_ZoneSetName {
    private Patch_ZoneSetName() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This Zone self, @Patch.Argument(0) String s) {
        Hooks.zone(self, Hooks.ZONE_NAMES);
    }
}

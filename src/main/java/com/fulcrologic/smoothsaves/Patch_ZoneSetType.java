package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Zone.type. */
@Patch(className = "zombie.iso.zones.Zone", methodName = "setType")
public final class Patch_ZoneSetType {
    private Patch_ZoneSetType() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This Zone self, @Patch.Argument(0) String s) {
        Hooks.zone(self, Hooks.ZONE_NAMES);
    }
}

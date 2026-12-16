package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Zone.originalName. */
@Patch(className = "zombie.iso.zones.Zone", methodName = "setOriginalName")
public final class Patch_ZoneSetOriginalName {
    private Patch_ZoneSetOriginalName() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This Zone self, @Patch.Argument(0) String s) {
        Hooks.zone(self, Hooks.ZONE_NAMES);
    }
}

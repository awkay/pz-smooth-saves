package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Zone geometry (only multiplayer code calls it in 42.23; the record is rewritten whole). */
@Patch(className = "zombie.iso.zones.Zone", methodName = "setW")
public final class Patch_ZoneSetW {
    private Patch_ZoneSetW() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This Zone self, @Patch.Argument(0) int v) {
        Hooks.zone(self, Hooks.ZONE_GEOMETRY);
    }
}

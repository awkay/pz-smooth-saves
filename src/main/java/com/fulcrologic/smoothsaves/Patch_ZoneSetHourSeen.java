package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Zone.hourLastSeen. */
@Patch(className = "zombie.iso.zones.Zone", methodName = "setHourSeenToCurrent", strictMatch = true)
public final class Patch_ZoneSetHourSeen {
    private Patch_ZoneSetHourSeen() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This Zone self) {
        Hooks.zone(self, Hooks.ZONE_HOUR_SEEN);
    }
}

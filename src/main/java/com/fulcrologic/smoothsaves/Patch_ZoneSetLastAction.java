package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Zone.lastActionTimestamp. */
@Patch(className = "zombie.iso.zones.Zone", methodName = "setLastActionTimestamp")
public final class Patch_ZoneSetLastAction {
    private Patch_ZoneSetLastAction() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This Zone self, @Patch.Argument(0) int t) {
        Hooks.zone(self, Hooks.ZONE_LAST_ACTION);
    }
}

package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Dispose clears the points: the record length changes, so the next save notices. */
@Patch(className = "zombie.iso.zones.Zone", methodName = "Dispose", strictMatch = true)
public final class Patch_ZoneDispose {
    private Patch_ZoneDispose() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This Zone self) {
        Hooks.zone(self, Hooks.ZONE_DISPOSE);
    }
}

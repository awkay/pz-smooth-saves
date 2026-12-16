package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Private addSurvivorInHorde(Zone) only (the boolean overload does not match a Zone argument); writes hourLastSeen. */
@Patch(className = "zombie.iso.IsoChunk", methodName = "addSurvivorInHorde")
public final class Patch_AddSurvivorInHorde {
    private Patch_AddSurvivorInHorde() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) Zone zone) {
        Hooks.zone(zone, Hooks.ZONE_STORY);
    }
}

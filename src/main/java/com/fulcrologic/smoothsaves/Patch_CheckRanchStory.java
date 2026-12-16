package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Writes hourLastSeen. */
@Patch(className = "zombie.randomizedWorld.randomizedRanch.RandomizedRanchBase", methodName = "checkRanchStory")
public final class Patch_CheckRanchStory {
    private Patch_CheckRanchStory() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) Zone zone) {
        Hooks.zone(zone, Hooks.ZONE_STORY);
    }
}

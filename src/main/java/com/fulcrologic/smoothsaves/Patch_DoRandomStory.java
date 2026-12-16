package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** Private; writes hourLastSeen. */
@Patch(className = "zombie.randomizedWorld.randomizedZoneStory.RandomizedZoneStoryBase", methodName = "doRandomStory")
public final class Patch_DoRandomStory {
    private Patch_DoRandomStory() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) Zone zone) {
        Hooks.zone(zone, Hooks.ZONE_STORY);
    }
}

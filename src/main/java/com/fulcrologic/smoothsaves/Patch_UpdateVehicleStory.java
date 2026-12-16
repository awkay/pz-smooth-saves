package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.IsoChunk;

/** Writes hourLastSeen of a zone it looks up itself: mark the chunk's cell for the zone area fallback. */
@Patch(className = "zombie.iso.IsoChunk", methodName = "updateVehicleStory", strictMatch = true)
public final class Patch_UpdateVehicleStory {
    private Patch_UpdateVehicleStory() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This IsoChunk self) {
        Hooks.zoneChunk(self);
    }
}

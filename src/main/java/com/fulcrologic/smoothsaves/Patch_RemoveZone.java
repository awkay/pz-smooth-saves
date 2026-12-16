package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.zones.Zone;

/** A zone left the zones list: the next save of map_zone.bin is a full write. */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "removeZone")
public final class Patch_RemoveZone {
    private Patch_RemoveZone() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) Zone zone) {
        Hooks.zoneRemoved();
    }
}

package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.RoomDef;

/** Private; writes BuildingDef.alarmed directly. */
@Patch(className = "zombie.VirtualZombieManager", methodName = "addIndoorZombies")
public final class Patch_AddIndoorZombies {
    private Patch_AddIndoorZombies() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(1) RoomDef room) {
        Hooks.room(room, Hooks.ZOMBIES);
    }
}

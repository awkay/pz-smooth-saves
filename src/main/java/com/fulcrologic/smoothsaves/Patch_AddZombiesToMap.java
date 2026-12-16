package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.RoomDef;

/** Writes BuildingDef.alarmed directly (both overloads match). */
@Patch(className = "zombie.VirtualZombieManager", methodName = "addZombiesToMap")
public final class Patch_AddZombiesToMap {
    private Patch_AddZombiesToMap() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(1) RoomDef room) {
        Hooks.room(room, Hooks.ZOMBIES);
    }
}

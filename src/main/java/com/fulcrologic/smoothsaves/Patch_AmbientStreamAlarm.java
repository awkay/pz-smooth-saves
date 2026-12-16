package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.RoomDef;

/** Writes BuildingDef.alarmed directly (both doAlarm overloads match). */
@Patch(className = "zombie.AmbientStreamManager", methodName = "doAlarm")
public final class Patch_AmbientStreamAlarm {
    private Patch_AmbientStreamAlarm() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) RoomDef room) {
        Hooks.room(room, Hooks.ALARM);
    }
}

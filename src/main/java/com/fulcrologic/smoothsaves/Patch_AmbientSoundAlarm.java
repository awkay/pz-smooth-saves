package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.RoomDef;

/** Writes BuildingDef.alarmed directly (both doAlarm overloads match). */
@Patch(className = "zombie.AmbientSoundManager", methodName = "doAlarm")
public final class Patch_AmbientSoundAlarm {
    private Patch_AmbientSoundAlarm() {
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) RoomDef room) {
        Hooks.room(room, Hooks.ALARM);
    }
}

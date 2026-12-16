package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.RoomDef;

/** RoomDef.roofFixed setter. */
@Patch(className = "zombie.iso.RoomDef", methodName = "setRoofFixed")
public final class Patch_RoomSetRoofFixed {
    private Patch_RoomSetRoofFixed() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This RoomDef self, @Patch.Argument(0) boolean b) {
        Hooks.room(self, Hooks.ROOM_SET_ROOF_FIXED);
    }
}

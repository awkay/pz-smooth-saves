package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.RoomDef;

/** RoomDef.explored setter. */
@Patch(className = "zombie.iso.RoomDef", methodName = "setExplored")
public final class Patch_RoomSetExplored {
    private Patch_RoomSetExplored() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This RoomDef self, @Patch.Argument(0) boolean b) {
        Hooks.room(self, Hooks.ROOM_SET_EXPLORED);
    }
}

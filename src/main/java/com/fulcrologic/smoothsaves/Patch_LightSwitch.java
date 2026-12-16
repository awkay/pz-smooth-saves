package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.objects.IsoLightSwitch;

/** Writes RoomDef.lightsActive directly. */
@Patch(className = "zombie.iso.objects.IsoLightSwitch", methodName = "switchLight")
public final class Patch_LightSwitch {
    private Patch_LightSwitch() {
    }

    @Patch.OnExit
    public static void exit(@Patch.This IsoLightSwitch self, @Patch.Argument(0) boolean on) {
        Hooks.lightSwitch(self);
    }
}

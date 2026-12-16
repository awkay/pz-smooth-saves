package com.fulcrologic.smoothsaves;

import java.nio.ByteBuffer;
import me.zed_0xff.zombie_buddy.Patch;

/** Zones are being reloaded: forget the zone layout (and stop collecting marks for the old zones). */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "loadZone")
public final class Patch_LoadZone {
    private Patch_LoadZone() {
    }

    @Patch.OnEnter
    public static void enter(@Patch.Argument(0) ByteBuffer input) {
        Hooks.zonesLoading();
    }
}

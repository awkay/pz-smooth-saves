package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;

/** World unload: close mappings and forget the layout. */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "Dispose", strictMatch = true)
public final class Patch_MetaGridDispose {
    private Patch_MetaGridDispose() {
    }

    @Patch.OnEnter
    public static void enter() {
        Hooks.worldDisposed();
    }
}

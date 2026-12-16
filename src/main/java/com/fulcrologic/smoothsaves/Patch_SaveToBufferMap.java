package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.SaveBufferMap;

/** Times the metagrid part of each hot save and logs one line per save. */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "saveToBufferMap")
public final class Patch_SaveToBufferMap {
    private Patch_SaveToBufferMap() {
    }

    @Patch.OnEnter
    public static void enter(@Patch.Argument(0) SaveBufferMap map) {
        Hooks.saveToBufferMapEnter();
    }

    @Patch.OnExit
    public static void exit(@Patch.Argument(0) SaveBufferMap map) {
        Hooks.saveToBufferMapExit();
    }
}

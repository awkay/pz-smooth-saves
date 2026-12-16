package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.iso.IsoMetaGrid;

/** Hot save of map_meta.bin / map_zone.bin: returns true when Smooth Saves wrote the file, which skips the game's full serialization. */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "saveToSaveBufferMap")
public final class Patch_SaveToSaveBufferMap {
    private Patch_SaveToSaveBufferMap() {
    }

    @Patch.OnEnter(skipOn = true)
    public static boolean enter(@Patch.This IsoMetaGrid self, @Patch.Argument(1) String fileName) {
        return Hooks.saveToSaveBufferMap(self, fileName);
    }
}

package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;

/** IsoMetaGrid.save() (the game's full save, strictMatch: only the no-argument overload) truncates and rewrites both files: close our mappings first. */
@Patch(className = "zombie.iso.IsoMetaGrid", methodName = "save", strictMatch = true)
public final class Patch_FullSave {
    private Patch_FullSave() {
    }

    @Patch.OnEnter
    public static void enter() {
        Hooks.fullSaveEnter();
    }
}

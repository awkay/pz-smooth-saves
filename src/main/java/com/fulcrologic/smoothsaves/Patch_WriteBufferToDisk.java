package com.fulcrologic.smoothsaves;

import me.zed_0xff.zombie_buddy.Patch;
import zombie.util.ByteBufferPooledObject;

/** Bulk, atomic write of each hot-save buffer (World Streamer thread); true skips the byte-by-byte vanilla write. */
@Patch(className = "zombie.iso.ChunkSaveWorker", methodName = "writeBufferToDisk")
public final class Patch_WriteBufferToDisk {
    private Patch_WriteBufferToDisk() {
    }

    @Patch.OnEnter(skipOn = true)
    public static boolean enter(@Patch.Argument(0) String fileName, @Patch.Argument(1) ByteBufferPooledObject buffer) {
        return Hooks.writeBufferToDisk(fileName, buffer);
    }
}

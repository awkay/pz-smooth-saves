package com.fulcrologic.smoothsaves;

import com.fulcrologic.smoothsaves.core.Log;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import me.zed_0xff.zombie_buddy.Patch;

/**
 * Called by ZombieBuddy before it applies the {@code @Patch} classes of this package
 * ({@code Loader.ApplyPatchesFromPackage}: {@code Main.main}, then {@code PatchEngine.applyPatches}).
 * First loads every patch target class (see {@link #loadTargetClasses}), then loads the
 * configuration and reports, for each patch, whether its target method exists in this game build
 * (ZombieBuddy applies the patches either way; a missing target only means that hook never fires).
 */
public final class Main {
    private Main() {
    }

    /** Every patch class, in the order they are described in docs/specs/writers.md. */
    static final Class<?>[] PATCHES = {
            Patch_SaveToSaveBufferMap.class, Patch_SaveToBufferMap.class, Patch_WriteBufferToDisk.class,
            Patch_FullSave.class, Patch_MetaGridDispose.class, Patch_LoadZone.class, Patch_RemoveZone.class,
            Patch_ChunkMapUpdate.class,
            Patch_RoomSetExplored.class, Patch_RoomSetRoofFixed.class, Patch_BuildingSetAlarmed.class,
            Patch_BuildingSetHasBeenVisited.class, Patch_BuildingSetKeyId.class, Patch_BuildingSetAllExplored.class,
            Patch_AmbientStreamAlarm.class, Patch_AmbientSoundAlarm.class, Patch_AddZombiesToMap.class,
            Patch_AddIndoorZombies.class, Patch_AddIndoorZombiesToChunk.class, Patch_DoBuildingStash.class,
            Patch_RbChunkLoaded.class, Patch_RbBasicTableSpawn.class, Patch_RbBasicAddDeadSurvivor.class,
            Patch_RbBasicDoDeadSurvivor.class, Patch_LootRespawn.class, Patch_IsoBuildingSetAllExplored.class,
            Patch_LightSwitch.class, Patch_RegionRemoveFromMetaGrid.class,
            Patch_ZoneSetHourSeen.class, Patch_ZoneSetLastAction.class, Patch_ZoneSetHaveConstruction.class,
            Patch_ZoneSetName.class, Patch_ZoneSetOriginalName.class, Patch_ZoneSetType.class, Patch_ZoneSetX.class,
            Patch_ZoneSetY.class, Patch_ZoneSetW.class, Patch_ZoneSetH.class, Patch_ZoneDispose.class,
            Patch_AddSurvivorInHorde.class, Patch_CheckRanchStory.class, Patch_DoRandomRanch.class,
            Patch_DoRandomStory.class, Patch_UpdateVehicleStory.class,
    };

    public static void main(String[] args) {
        // First, and outside the try below, so a startup failure cannot skip it.
        List<String> notLoaded = loadTargetClasses(Main.class.getClassLoader());
        try {
            SmoothSaves s = SmoothSaves.get();
            s.startupLog();
            List<String> missing = new ArrayList<>();
            ClassLoader cl = Main.class.getClassLoader();
            for (Class<?> p : PATCHES) {
                Patch ann = p.getAnnotation(Patch.class);
                if (ann == null || !declares(cl, ann.className(), ann.methodName())) {
                    missing.add(ann == null ? p.getSimpleName() : ann.className() + "." + ann.methodName());
                }
            }
            if (missing.isEmpty()) {
                Log.info(PATCHES.length + " patch targets present in this game build");
            } else {
                Log.warn((PATCHES.length - missing.size()) + "/" + PATCHES.length + " patch targets present; missing: " + missing
                        + " (the game version may have changed; check=on in ~/Zomboid/smoothsaves.properties reports anything this misses)");
            }
        } catch (Throwable t) {
            Log.warn("startup failed; the mod stays inactive where it cannot run", t);
        }
        if (!notLoaded.isEmpty()) {
            Log.warn("could not load " + notLoaded.size() + " patch target class(es) before ZombieBuddy applies the patches: "
                    + notLoaded + " (their hooks may not be applied; check=on in ~/Zomboid/smoothsaves.properties reports anything this misses)");
        }
    }

    /** The classes named by the {@code @Patch} annotations of {@link #PATCHES}, each once, in order. */
    static Set<String> targetClasses() {
        Set<String> out = new LinkedHashSet<>();
        for (Class<?> p : PATCHES) {
            Patch ann = p.getAnnotation(Patch.class);
            if (ann != null) {
                out.add(ann.className());
            }
        }
        return out;
    }

    /**
     * Loads, without initializing, every patch target class, so that all of them are already loaded
     * when ZombieBuddy installs its ByteBuddy transformer right after this {@code main} returns.
     * ByteBuddy then retransforms each of them at install.
     *
     * <p>Why: if a target is still unloaded at install, it can be loaded <em>during</em> the
     * retransformation of another, already-loaded target (ByteBuddy reflects over that class's
     * fields and methods, which loads their types). ByteBuddy's circularity lock does not transform
     * classes loaded while a transformation is running, and the class was not loaded when the
     * retransformation set was taken, so it is never transformed and no error or "ignored" line is
     * logged. Seen with ZombieBuddy 2.3.4 when the targets were not loaded first: our
     * {@code Patch_Zone*} advice classes load {@code Zone}; retransforming {@code Zone} loaded
     * {@code RandomizedZoneStoryBase} (the type of a field), and {@code Patch_DoRandomStory} was
     * silently not applied. {@code PatchWiringTest} runs ZombieBuddy in a forked JVM to check that
     * every target is transformed.
     *
     * @return the targets that could not be loaded, with the reason (empty when all loaded)
     */
    static List<String> loadTargetClasses(ClassLoader cl) {
        List<String> failed = new ArrayList<>();
        for (String name : targetClasses()) {
            try {
                Class.forName(name, false, cl);
            } catch (Throwable t) {
                failed.add(name + " (" + t + ")");
            }
        }
        return failed;
    }

    /** Whether {@code className} declares a method {@code methodName} (without initializing the class). */
    static boolean declares(ClassLoader cl, String className, String methodName) {
        try {
            Class<?> c = Class.forName(className, false, cl);
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(methodName)) {
                    return true;
                }
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }
}

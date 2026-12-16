package com.fulcrologic.smoothsaves;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import me.zed_0xff.zombie_buddy.Patch;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Spec test 11: every {@code @Patch} names a class and method that exist in the installed game
 * jar, and the advice would bind to the intended overload(s) with compatible types.
 *
 * <p>Target classes are loaded from the installed jar in a separate class loader without
 * initialization. Which overloads an advice class binds to is computed with the same rules as
 * ZombieBuddy 2.3.4's {@code PatchEngine.applyPatches} (re-implemented here: it works on ByteBuddy
 * type descriptions at agent time), then each bound method is checked the way ByteBuddy's
 * {@code Advice} would: {@code @This} needs an instance method of a compatible type,
 * {@code @Argument(n)} needs a parameter n assignable to the advice parameter, skipOn advice
 * returns boolean.
 */
class PatchWiringTest {
    static URLClassLoader game;

    /** Patches that intentionally bind to more than one overload (the extra ones delegate or are harmless). */
    static final Map<String, Integer> EXPECTED_OVERLOADS = Map.of(
            "Patch_AmbientStreamAlarm", 2,     // doAlarm(RoomDef) calls doAlarm(RoomDef, boolean)
            "Patch_AmbientSoundAlarm", 2,
            "Patch_AddZombiesToMap", 2,         // (int, RoomDef) and (int, RoomDef, boolean)
            "Patch_AddIndoorZombiesToChunk", 2, // (IsoChunk, IsoRoom) and (IsoChunk, IsoRoom, int, ArrayList)
            "Patch_IsoBuildingSetAllExplored", 2 // (boolean) and (boolean, IsoRoom)
    );

    @BeforeAll
    static void loadGame() throws Exception {
        Path jar = Path.of(System.getProperty("smoothsaves.gameJar"));
        Path zb = Path.of(System.getProperty("smoothsaves.zbJar"));
        assumeTrue(Files.isRegularFile(jar), "game jar not installed at " + jar);
        game = new URLClassLoader(new URL[]{jar.toUri().toURL(), zb.toUri().toURL()}, ClassLoader.getPlatformClassLoader());
    }

    /** The same type, as the installed game jar defines it (by name; primitives map to themselves). */
    static Class<?> inGame(Class<?> c) throws ClassNotFoundException {
        if (c.isPrimitive()) {
            return c;
        }
        if (c.isArray()) {
            return inGame(c.getComponentType()).arrayType();
        }
        if (c.getName().startsWith("java.")) {
            return c;
        }
        return Class.forName(c.getName(), false, game);
    }

    static boolean isSpecial(Annotation a) {
        Class<? extends Annotation> t = a.annotationType();
        return t == Patch.This.class || t == Patch.Return.class || t == Patch.Thrown.class || t == Patch.Local.class
                || t == Patch.AllArguments.class;
    }

    static List<Method> adviceMethods(Class<?> patch) {
        List<Method> out = new ArrayList<>();
        for (Method m : patch.getDeclaredMethods()) {
            if (m.isAnnotationPresent(Patch.OnEnter.class) || m.isAnnotationPresent(Patch.OnExit.class)) {
                out.add(m);
            }
        }
        return out;
    }

    /** ZombieBuddy's overload selection for one advice class. */
    static List<Method> zbMatches(Class<?> patch, Class<?> target, String methodName) throws ClassNotFoundException {
        Patch ann = patch.getAnnotation(Patch.class);
        boolean strict = ann.strictMatch();
        boolean hasAllArguments = false;
        boolean hasNoParamMethod = false;
        Integer minParams = null;
        List<Map<Integer, Class<?>>> maps = new ArrayList<>();
        List<Boolean> exacts = new ArrayList<>();
        for (Method am : adviceMethods(patch)) {
            Annotation[][] pa = am.getParameterAnnotations();
            Class<?>[] pt = am.getParameterTypes();
            for (Annotation[] as : pa) {
                for (Annotation a : as) {
                    if (a instanceof Patch.AllArguments) {
                        hasAllArguments = true;
                    }
                }
            }
            if (am.getParameterCount() == 0 && !hasAllArguments) {
                hasNoParamMethod = true;
            }
            if (hasAllArguments) {
                continue;
            }
            Map<Integer, Class<?>> argMap = new HashMap<>();
            boolean any = false;
            boolean allSpecial = pt.length > 0;
            for (int i = 0; i < pa.length; i++) {
                boolean isArg = false;
                boolean skip = false;
                for (Annotation a : pa[i]) {
                    if (a instanceof Patch.Argument arg) {
                        isArg = true;
                        any = true;
                        allSpecial = false;
                        Class<?> t = pt[i].isArray() ? pt[i].getComponentType() : pt[i];
                        argMap.put(arg.value(), inGame(t));
                        break;
                    }
                    if (isSpecial(a)) {
                        skip = true;
                        break;
                    }
                }
                if (!skip && !isArg) {
                    allSpecial = false;
                    argMap.put(i, inGame(pt[i]));
                }
            }
            if (!argMap.isEmpty()) {
                maps.add(argMap);
                exacts.add(!any);
            }
            if (allSpecial && pt.length > 0) {
                hasNoParamMethod = true;
            }
            if (any && !argMap.isEmpty()) {
                int required = argMap.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1;
                if (minParams == null || required > minParams) {
                    minParams = required;
                }
            }
        }
        List<Method> out = new ArrayList<>();
        int min = minParams == null ? 0 : minParams;
        for (Method m : target.getDeclaredMethods()) {
            if (!m.getName().equals(methodName) || m.isSynthetic() || m.isBridge()) {
                continue;
            }
            if (hasAllArguments || (hasNoParamMethod && !strict && maps.isEmpty())) {
                out.add(m);
                continue;
            }
            int n = m.getParameterCount();
            boolean match = false;
            if (hasNoParamMethod && n == 0) {
                match = true;
            } else if (strict && hasNoParamMethod && maps.isEmpty() && n > 0) {
                match = false;
            } else {
                for (int i = 0; i < maps.size() && !match; i++) {
                    Map<Integer, Class<?>> map = maps.get(i);
                    boolean exact = exacts.get(i);
                    if ((!exact || n == map.size()) && (exact || n >= map.size()) && (exact || n >= min)) {
                        boolean all = true;
                        for (Map.Entry<Integer, Class<?>> e : map.entrySet()) {
                            if (e.getKey() >= n) {
                                all = false;
                                break;
                            }
                            Class<?> expected = e.getValue();
                            if (expected != Object.class && !assignable(m.getParameterTypes()[e.getKey()], expected)) {
                                all = false;
                                break;
                            }
                        }
                        match = all;
                    }
                }
                if (!match) {
                    match = hasNoParamMethod && !strict;
                }
            }
            if (match) {
                out.add(m);
            }
        }
        return out;
    }

    static boolean assignable(Class<?> from, Class<?> to) {
        return to.isAssignableFrom(from);
    }

    @Test
    void everyPatchTargetsARealMethodWithCompatibleAdvice() throws Exception {
        List<String> report = new ArrayList<>();
        for (Class<?> patch : Main.PATCHES) {
            Patch ann = patch.getAnnotation(Patch.class);
            String where = patch.getSimpleName() + " -> " + ann.className() + "." + ann.methodName();
            Class<?> target = Class.forName(ann.className(), false, game);
            List<Method> matches = zbMatches(patch, target, ann.methodName());
            int expected = EXPECTED_OVERLOADS.getOrDefault(patch.getSimpleName(), 1);
            assertEquals(expected, matches.size(), where + " binds to " + matches);
            for (Method m : matches) {
                assertEquals(target, m.getDeclaringClass(), where + ": declared in the named class");
                for (Method am : adviceMethods(patch)) {
                    assertTrue(Modifier.isStatic(am.getModifiers()) && Modifier.isPublic(am.getModifiers()), where + ": advice public static");
                    Patch.OnEnter enter = am.getAnnotation(Patch.OnEnter.class);
                    if (enter != null && enter.skipOn()) {
                        assertEquals(boolean.class, am.getReturnType(), where + ": skipOn advice returns boolean");
                    } else {
                        assertEquals(void.class, am.getReturnType(), where + ": advice returns void");
                    }
                    Annotation[][] pa = am.getParameterAnnotations();
                    Class<?>[] pt = am.getParameterTypes();
                    for (int i = 0; i < pa.length; i++) {
                        for (Annotation a : pa[i]) {
                            if (a instanceof Patch.This) {
                                assertFalse(Modifier.isStatic(m.getModifiers()), where + ": @This on a static method " + m);
                                assertTrue(inGame(pt[i]).isAssignableFrom(target), where + ": @This type " + pt[i].getName());
                            } else if (a instanceof Patch.Argument arg) {
                                assertTrue(arg.value() < m.getParameterCount(), where + ": @Argument(" + arg.value() + ") of " + m);
                                Class<?> actual = m.getParameterTypes()[arg.value()];
                                assertTrue(inGame(pt[i]).isAssignableFrom(actual),
                                        where + ": @Argument(" + arg.value() + ") " + pt[i].getName() + " vs " + actual.getName() + " in " + m);
                            }
                        }
                        assertTrue(pa[i].length > 0, where + ": unannotated advice parameter " + i);
                    }
                }
                report.add(where + " binds " + m.toGenericString().replace("zombie.", ""));
            }
        }
        report.forEach(l -> System.out.println("[wiring] " + l));
    }

    @Test
    void everyPatchClassIsListedAndLivesDirectlyInTheScannedPackage() throws Exception {
        Path dir = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .resolve("com/fulcrologic/smoothsaves");
        Set<String> annotated = new TreeSet<>();
        try (Stream<Path> files = Files.list(dir)) {
            for (Path f : files.toList()) {
                String n = f.getFileName().toString();
                if (n.endsWith(".class")) {
                    Class<?> c = Class.forName("com.fulcrologic.smoothsaves." + n.substring(0, n.length() - 6), false,
                            Main.class.getClassLoader());
                    if (c.isAnnotationPresent(Patch.class)) {
                        annotated.add(c.getName());
                    }
                }
            }
        }
        Set<String> listed = new TreeSet<>();
        for (Class<?> p : Main.PATCHES) {
            listed.add(p.getName());
            assertEquals("com.fulcrologic.smoothsaves", p.getPackageName(), "ZombieBuddy only applies patches in the exact javaPkgName");
        }
        assertEquals(annotated, listed);
        // No two patch classes for the same target method unless intended (both would apply, which is fine, but flag it).
        Set<String> targets = new HashSet<>();
        for (Class<?> p : Main.PATCHES) {
            Patch a = p.getAnnotation(Patch.class);
            assertTrue(targets.add(a.className() + "." + a.methodName()), "duplicate target " + a.className() + "." + a.methodName());
        }
    }

    // ------------------------------------------------------------------ ZombieBuddy itself, in a forked JVM

    /**
     * Runs ZombieBuddy's real patch engine on this package in a separate JVM (the game's JRE when
     * installed, with {@code -javaagent:ZombieBuddy.jar}, the game jar and our classes, and a
     * temporary {@code user.home}), in ZombieBuddy's own order: {@code Loader.ApplyPatchesFromPackage}
     * calls {@code Main.main}, then {@code PatchEngine.applyPatches}. Then checks that every target
     * class was transformed, that ZombieBuddy reported no error, that every target links (no verifier
     * error), that ByteBuddy inlines every advice into the named method, and that the hooks of three
     * target classes fire when their setters are called.
     */
    @Test
    void zombieBuddyTransformsEveryTargetClassAndTheHooksFire() throws Exception {
        Path gameJar = Path.of(System.getProperty("smoothsaves.gameJar"));
        Path zbJar = Path.of(System.getProperty("smoothsaves.zbJar"));
        assumeTrue(Files.isRegularFile(gameJar), "skipped: game jar not installed at " + gameJar);
        assumeTrue(Files.isRegularFile(zbJar), "skipped: ZombieBuddy jar not installed at " + zbJar);
        Path mainClasses = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path testClasses = Path.of(PatchWiringTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path home = Files.createTempDirectory("smoothsaves-zb-home");
        try {
            List<String> cmd = List.of(forkJava(gameJar).toString(), "-javaagent:" + zbJar, "-Duser.home=" + home,
                    "-Djava.awt.headless=true", "-Dsmoothsaves.modPath=" + mainClasses,
                    "-cp", String.join(java.io.File.pathSeparator, testClasses.toString(), mainClasses.toString(), gameJar.toString()),
                    ForkedPatchRun.class.getName());
            Process proc = new ProcessBuilder(cmd).redirectErrorStream(true).directory(home.toFile()).start();
            proc.getOutputStream().close();
            java.util.concurrent.CompletableFuture<String> out = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return new String(proc.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            if (!proc.waitFor(180, java.util.concurrent.TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                throw new AssertionError("forked JVM timed out; output:\n" + out.getNow(""));
            }
            String text = out.get(30, java.util.concurrent.TimeUnit.SECONDS);
            List<String> lines = text.lines().toList();
            lines.stream().filter(l -> l.startsWith("[ZB]") || l.startsWith("[Byte Buddy]") || l.startsWith("FORK")
                    || l.startsWith("[SmoothSaves]")).forEach(l -> System.out.println("[fork] " + l));
            String all = "\n--- forked JVM output ---\n" + text;
            assertEquals(0, proc.exitValue(), "forked JVM exit code" + all);
            assertTrue(lines.contains("FORK done"), "forked JVM finished" + all);

            // ZombieBuddy's own order: Main.main runs before the patches are collected and applied.
            int mainAt = indexOf(lines, "[ZB] class " + Main.class.getName() + ": method main() invoked successfully");
            if (mainAt < 0) {
                mainAt = indexOf(lines, "FORK fallback: Main.main returned");
            }
            int scanAt = indexOf(lines, "[ZB] Scanned ", " classes in package com.fulcrologic.smoothsaves");
            assertTrue(mainAt >= 0 && scanAt > mainAt, "Main.main ran, then ZombieBuddy scanned the package" + all);

            // (a) every target class was transformed, at install (already loaded) or when first loaded.
            // Only lines before the inlining check count: it retransforms every target once more.
            int checkAt = lines.indexOf("FORK inlining check");
            assertTrue(checkAt > scanAt, "the forked JVM reached the inlining check" + all);
            Set<String> transformed = new TreeSet<>();
            for (String l : lines.subList(scanAt, checkAt)) {
                if (l.startsWith("[ZB] Transformed: ")) {
                    transformed.add(l.substring("[ZB] Transformed: ".length()).replaceFirst(" \\(.*\\)$", ""));
                }
            }
            Set<String> missing = new TreeSet<>(Main.targetClasses());
            missing.removeAll(transformed);
            assertTrue(missing.isEmpty(), "target classes ZombieBuddy never transformed: " + missing + all);

            // (b) no error, ignored target or missing class reported while our package was applied
            List<String> problems = new ArrayList<>();
            for (String l : lines.subList(mainAt, lines.size())) {
                boolean fromZb = l.startsWith("[ZB]") || l.startsWith("[Byte Buddy]");
                if (fromZb && (l.contains("ERROR") || l.contains("IGNORED") || l.contains("not found"))) {
                    problems.add(l);
                }
            }
            assertTrue(problems.isEmpty(), "ZombieBuddy reported: " + problems + all);

            // (c) every target links after patching (initialization failures without natives are fine)
            List<String> bad = lines.stream().filter(l -> l.startsWith("FORK BAD")).toList();
            assertTrue(bad.isEmpty(), "patched classes that fail to link: " + bad + all);
            for (String t : Main.targetClasses()) {
                assertTrue(lines.stream().anyMatch(l -> l.startsWith("FORK linked ") && l.endsWith(" " + t)),
                        "Class.forName(" + t + ", true) was tried" + all);
            }

            // (d) ByteBuddy inlines each advice into the named method (real matching, not our
            // re-implementation above), and the hooks of three target classes fire
            for (Class<?> p : Main.PATCHES) {
                assertTrue(lines.contains("FORK inlined " + p.getSimpleName()), p.getSimpleName() + " inlined" + all);
            }
            for (String hook : ForkedPatchRun.HOOKS) {
                assertTrue(lines.stream().anyMatch(l -> l.startsWith("FORK hook " + hook + " fired")), "hook " + hook + " fired" + all);
            }
        } finally {
            try (Stream<Path> walk = Files.walk(home)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            }
        }
    }

    static int indexOf(List<String> lines, String prefix) {
        return indexOf(lines, prefix, "");
    }

    static int indexOf(List<String> lines, String prefix, String suffix) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).startsWith(prefix) && lines.get(i).endsWith(suffix)) {
                return i;
            }
        }
        return -1;
    }

    /** The game's own JRE (next to the game jar on macOS), else the JVM running the build. */
    static Path forkJava(Path gameJar) {
        String arch = System.getProperty("os.arch").contains("aarch64") ? "jre-aarch64" : "jre-x86_64";
        Path gameJava = gameJar.toAbsolutePath().getParent().resolveSibling("PlugIns").resolve(arch)
                .resolve("Contents/Home/bin/java");
        if (Files.isExecutable(gameJava)) {
            return gameJava;
        }
        return Path.of(ProcessHandle.current().info().command().orElseThrow());
    }

    /**
     * Main class of the forked JVM (ZombieBuddy is its agent). Prints {@code FORK ...} lines that the
     * test reads.
     */
    public static final class ForkedPatchRun {
        /**
         * Hooks fired by calling a hooked setter. {@code doRandomStory} (the patch that was once silently
         * not applied) cannot be called here: it reads {@code SandboxOptions}, whose initialization runs
         * Lua; its advice is checked in the bytecode instead, like every other patch.
         */
        static final List<String> HOOKS = List.of("room.setExplored", "building.setAlarmed", "zone.geometry");

        public static void main(String[] args) throws Throwable {
            String pkg = "com.fulcrologic.smoothsaves";
            ClassLoader cl = ForkedPatchRun.class.getClassLoader();
            applyLikeZombieBuddy(pkg);
            for (String t : Main.targetClasses()) {
                try {
                    Class.forName(t, true, cl);
                    System.out.println("FORK linked ok " + t);
                } catch (VerifyError | ClassFormatError | IncompatibleClassChangeError e) {
                    System.out.println("FORK BAD " + t + ": " + e);
                    System.out.println("FORK linked BAD " + t);
                } catch (Throwable e) {
                    System.out.println("FORK init failed (fine without the game running): " + t + ": " + e);
                    System.out.println("FORK linked init-failed " + t);
                }
            }
            fire("room.setExplored", () -> new zombie.iso.RoomDef(1, "probe").setExplored(true));
            fire("building.setAlarmed", () -> new zombie.iso.BuildingDef().setAlarmed(true));
            zombie.iso.zones.Zone zone = new zombie.iso.zones.Zone("probe", "ZoneStory", 10, 10, 0, 20, 20);
            fire("zone.geometry", () -> zone.setX(11));
            System.out.println("FORK inlining check");
            checkInlined(cl);
            System.out.println("FORK done");
            System.out.flush();
            System.exit(0);
        }

        /**
         * {@code Loader.ApplyPatchesFromPackage(pkg, null, MAIN)} as ZombieBuddy calls it for a mod jar
         * (our classes stand in for the jar in {@code g_known_jars}). If those internals are not
         * there, the same order through public calls: {@code Main.main}, then {@code applyPatches}.
         */
        static void applyLikeZombieBuddy(String pkg) throws Throwable {
            try {
                Class<?> loader = Class.forName("me.zed_0xff.zombie_buddy.Loader");
                java.lang.reflect.Field known = loader.getDeclaredField("g_known_jars");
                known.setAccessible(true);
                @SuppressWarnings("unchecked")
                Set<Path> jars = (Set<Path>) known.get(null);
                Class<?> phase = Class.forName("me.zed_0xff.zombie_buddy.Loader$Phase");
                Object main = null;
                for (Object c : phase.getEnumConstants()) {
                    if (c.toString().equals("MAIN")) {
                        main = c;
                    }
                }
                Method apply = loader.getDeclaredMethod("ApplyPatchesFromPackage", String.class, ClassLoader.class, phase);
                apply.setAccessible(true);
                jars.add(Path.of(System.getProperty("smoothsaves.modPath")));
                System.out.println("FORK order: Loader.ApplyPatchesFromPackage");
                apply.invoke(null, pkg, null, main);
            } catch (ReflectiveOperationException e) {
                if (e instanceof java.lang.reflect.InvocationTargetException ite) {
                    throw ite.getCause();
                }
                System.out.println("FORK order: Main.main then PatchEngine.applyPatches (ZombieBuddy internals changed: " + e + ")");
                Main.main(new String[0]);
                System.out.println("FORK fallback: Main.main returned");
                me.zed_0xff.zombie_buddy.PatchEngine.applyPatches(pkg, ForkedPatchRun.class.getClassLoader());
            }
        }

        /**
         * Retransforms every target once more with an observer transformer registered after
         * ZombieBuddy's, so it sees ByteBuddy's output, and reports for each patch whether its target
         * method calls {@code Hooks} (the inlined advice). This shows ByteBuddy's real method matching
         * and inlining per patch; it cannot show whether the class was transformed at install (this
         * retransformation runs ByteBuddy again), which the earlier "Transformed:" lines show.
         */
        static void checkInlined(ClassLoader cl) throws Throwable {
            java.lang.reflect.Field f = Class.forName("me.zed_0xff.zombie_buddy.Loader").getDeclaredField("g_instrumentation");
            f.setAccessible(true);
            java.lang.instrument.Instrumentation inst = (java.lang.instrument.Instrumentation) f.get(null);
            Set<String> targets = Main.targetClasses();
            Map<String, byte[]> bytes = new java.util.concurrent.ConcurrentHashMap<>();
            java.lang.instrument.ClassFileTransformer observer = new java.lang.instrument.ClassFileTransformer() {
                @Override
                public byte[] transform(ClassLoader loader, String name, Class<?> redefined,
                                        java.security.ProtectionDomain pd, byte[] classfile) {
                    if (name != null && targets.contains(name.replace('/', '.'))) {
                        bytes.put(name.replace('/', '.'), classfile.clone());
                    }
                    return null;
                }
            };
            inst.addTransformer(observer, true);
            try {
                for (String t : targets) {
                    inst.retransformClasses(Class.forName(t, false, cl));
                }
            } finally {
                inst.removeTransformer(observer);
            }
            for (Class<?> p : Main.PATCHES) {
                Patch ann = p.getAnnotation(Patch.class);
                byte[] b = bytes.get(ann.className());
                boolean inlined = b != null && callsHooks(b, ann.methodName());
                System.out.println("FORK " + (inlined ? "inlined " : "NOT inlined ") + p.getSimpleName());
            }
        }

        /** Whether a method named {@code methodName} in this class file calls a {@code Hooks} method. */
        static boolean callsHooks(byte[] classfile, String methodName) {
            String hooks = Hooks.class.getName().replace('.', '/');
            boolean[] found = {false};
            new net.bytebuddy.jar.asm.ClassReader(classfile).accept(new net.bytebuddy.jar.asm.ClassVisitor(net.bytebuddy.jar.asm.Opcodes.ASM9) {
                @Override
                public net.bytebuddy.jar.asm.MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                    if (!name.equals(methodName)) {
                        return null;
                    }
                    return new net.bytebuddy.jar.asm.MethodVisitor(net.bytebuddy.jar.asm.Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int op, String owner, String n, String d, boolean itf) {
                            if (owner.equals(hooks)) {
                                found[0] = true;
                            }
                        }
                    };
                }
            }, 0);
            return found[0];
        }

        interface Action {
            void run() throws Throwable;
        }

        static void fire(String hook, Action action) {
            long before = hookCount(hook);
            try {
                action.run();
            } catch (Throwable t) {
                System.out.println("FORK hook " + hook + " call threw " + t);
                t.printStackTrace(System.out);
            }
            long after = hookCount(hook);
            System.out.println("FORK hook " + hook + (after > before ? " fired" : " did NOT fire") + " (" + before + " -> " + after + ")");
        }

        /** The hook's count from {@code SmoothSaves.hookSummary()} ("name=count, ..."). */
        static long hookCount(String hook) {
            for (String part : SmoothSaves.get().hookSummary().split(", ")) {
                int eq = part.lastIndexOf('=');
                if (eq > 0 && part.substring(0, eq).equals(hook)) {
                    return Long.parseLong(part.substring(eq + 1));
                }
            }
            return 0;
        }
    }
}

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LineNumber;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Developer tool (not part of the mod): scans every class in the game jar for writes to the
 * fields that map_meta.bin and map_zone.bin persist, and for calls to the methods that write them.
 *
 * Run: java tools/WriterScan.java "<path to projectzomboid.jar>"
 *
 * Field owners are resolved through subclasses, because javac records the static receiver type
 * as the field owner (a write through a subclass-typed reference names the subclass).
 */
public class WriterScan {
    record Target(String owner, String name) {}

    static final Map<String, String> SUPER = new HashMap<>();

    public static void main(String[] args) throws Exception {
        String jarPath = args[0];
        Map<String, byte[]> classes = new HashMap<>();
        try (JarFile jar = new JarFile(jarPath)) {
            for (var it = jar.entries(); it.hasMoreElements(); ) {
                JarEntry e = it.nextElement();
                if (e.getName().endsWith(".class") && !e.getName().startsWith("META-INF")) {
                    classes.put(e.getName(), jar.getInputStream(e).readAllBytes());
                }
            }
        }
        List<ClassModel> models = new ArrayList<>();
        for (byte[] b : classes.values()) {
            ClassModel cm = ClassFile.of().parse(b);
            models.add(cm);
            cm.superclass().ifPresent(s -> SUPER.put(cm.thisClass().asInternalName(), s.asInternalName()));
        }

        if (args.length > 2 && args[1].equals("callers")) {
            callers(models, java.util.Arrays.asList(args).subList(2, args.length));
            return;
        }
        String room = "zombie/iso/RoomDef";
        String bld = "zombie/iso/BuildingDef";
        String zone = "zombie/iso/zones/Zone";
        String cell = "zombie/iso/IsoMetaCell";
        String grid = "zombie/iso/IsoMetaGrid";

        Set<Target> fieldWrites = new HashSet<>();
        for (String f : List.of("explored", "doneSpawn", "lightsActive", "roofFixed", "metaId", "userDefined")) {
            fieldWrites.add(new Target(room, f));
        }
        for (String f : List.of("alarmed", "seen", "hasBeenVisited", "lootRespawnHour", "alarmDecay", "keyId", "metaId", "userDefined")) {
            fieldWrites.add(new Target(bld, f));
        }
        for (String f : List.of("hourLastSeen", "haveConstruction", "lastActionTimestamp", "name", "type", "originalName",
                "x", "y", "z", "w", "h", "geometryType", "polylineWidth", "id")) {
            fieldWrites.add(new Target(zone, f));
        }

        Set<Target> calls = new HashSet<>();
        for (String m : List.of("setExplored", "setRoofFixed", "copyFrom")) calls.add(new Target(room, m));
        for (String m : List.of("setAlarmed", "setHasBeenVisited", "setKeyId", "setAllExplored", "setUserDefined")) calls.add(new Target(bld, m));
        for (String m : List.of("setHourSeenToCurrent", "setLastActionTimestamp", "setHaveConstruction", "setName",
                "setOriginalName", "setType", "setW", "setH", "setX", "setY", "Dispose", "checkStreamed", "unloading", "discard")) {
            calls.add(new Target(zone, m));
        }

        // Reads of list/collection fields whose mutation would change a record's structure.
        Set<Target> structureReads = new HashSet<>();
        structureReads.add(new Target(zone, "points"));
        structureReads.add(new Target(cell, "roomList"));
        structureReads.add(new Target(cell, "buildings"));
        structureReads.add(new Target(cell, "info"));
        structureReads.add(new Target(grid, "zones"));

        TreeSet<String> out = new TreeSet<>();
        for (ClassModel cm : models) {
            String cls = cm.thisClass().asInternalName();
            for (MethodModel mm : cm.methods()) {
                var code = mm.findAttribute(java.lang.classfile.Attributes.code());
                if (code.isEmpty()) continue;
                CodeAttribute ca = code.get();
                int line = -1;
                String where = cls.replace('/', '.') + "." + mm.methodName().stringValue() + mm.methodType().stringValue();
                for (var el : ca.elementList()) {
                    if (el instanceof LineNumber ln) {
                        line = ln.line();
                    } else if (el instanceof FieldInstruction fi) {
                        String owner = fi.owner().asInternalName();
                        String name = fi.name().stringValue();
                        if (fi.opcode() == Opcode.PUTFIELD || fi.opcode() == Opcode.PUTSTATIC) {
                            String base = baseOwner(owner, name, fieldWrites);
                            if (base != null) {
                                out.add("PUTFIELD  " + simple(base) + "." + name + (owner.equals(base) ? "" : " (via " + simple(owner) + ")")
                                        + "  <-  " + where + ":" + line);
                            }
                        } else {
                            String base = baseOwner(owner, name, structureReads);
                            if (base != null) {
                                out.add("READ      " + simple(base) + "." + name + (owner.equals(base) ? "" : " (via " + simple(owner) + ")")
                                        + "  <-  " + where + ":" + line);
                            }
                        }
                    } else if (el instanceof InvokeInstruction ii) {
                        String owner = ii.owner().asInternalName();
                        String name = ii.name().stringValue();
                        String base = baseOwner(owner, name, calls);
                        if (base != null) {
                            out.add("CALL      " + simple(base) + "." + name + (owner.equals(base) ? "" : " (via " + simple(owner) + ")")
                                    + "  <-  " + where + ":" + line);
                        }
                    }
                }
            }
        }
        // Declared methods of Zone subclasses that write the zone fields (overrides).
        for (ClassModel cm : models) {
            String cls = cm.thisClass().asInternalName();
            if (!cls.equals(zone) && isSubclass(cls, zone)) {
                out.add("SUBCLASS  " + simple(cls) + " extends " + simple(SUPER.get(cls)));
                for (MethodModel mm : cm.methods()) {
                    String n = mm.methodName().stringValue();
                    if (n.startsWith("save") || n.startsWith("load") || n.startsWith("set") || n.equals("Dispose")) {
                        out.add("OVERRIDE? " + simple(cls) + "." + n + mm.methodType().stringValue());
                    }
                }
            }
        }
        out.forEach(System.out::println);
    }

    /** Lists every call site of the given "pkg/Class.method" names (any descriptor, owner resolved through subclasses). */
    static void callers(List<ClassModel> models, List<String> names) {
        Set<Target> targets = new HashSet<>();
        for (String n : names) {
            int dot = n.lastIndexOf('.');
            targets.add(new Target(n.substring(0, dot), n.substring(dot + 1)));
        }
        TreeSet<String> out = new TreeSet<>();
        for (ClassModel cm : models) {
            String cls = cm.thisClass().asInternalName();
            for (MethodModel mm : cm.methods()) {
                var code = mm.findAttribute(java.lang.classfile.Attributes.code());
                if (code.isEmpty()) continue;
                int line = -1;
                for (var el : code.get().elementList()) {
                    if (el instanceof LineNumber ln) line = ln.line();
                    else if (el instanceof InvokeInstruction ii) {
                        String base = baseOwner(ii.owner().asInternalName(), ii.name().stringValue(), targets);
                        if (base != null) {
                            out.add(simple(base) + "." + ii.name().stringValue() + ii.typeSymbol().descriptorString()
                                    + "  <-  " + cls.replace('/', '.') + "." + mm.methodName().stringValue() + ":" + line);
                        }
                    }
                }
            }
        }
        out.forEach(System.out::println);
    }

    static boolean isSubclass(String cls, String base) {
        for (String c = cls; c != null; c = SUPER.get(c)) {
            if (c.equals(base)) return true;
        }
        return false;
    }

    static String baseOwner(String owner, String name, Set<Target> targets) {
        for (String c = owner; c != null; c = SUPER.get(c)) {
            if (targets.contains(new Target(c, name))) return c;
        }
        return null;
    }

    static String simple(String internal) {
        return internal.substring(internal.lastIndexOf('/') + 1);
    }
}

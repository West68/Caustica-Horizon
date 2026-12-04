package dev.comfyfluffy.caustica.rt.host;

import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Multi-frame generation (3x, 4x) on GPUs whose driver only offers 2x: loads the hash-pinned RTX40MFG files
 * through Caustica's bootstrap before NGX starts. The same files and checks as the Fabric version's
 * {@code ManagedMfg}; the hooks stay for the life of the process. Without the files, frame generation simply
 * stays at what the driver allows.
 */
public final class ExternalMfg {
    private static final Map<String, String> PINS = Map.of(
            "RTX40MFG.asi", "fb03c9e287c3adc052f4202ab3218eeda05b1e572cc4bdf1a4d3e0ed32b48b1c",
            "RTX40MFGCore.dll", "9ae8702ace7bedc13dc050b8fc6acbb09ee81fca8b04f35b1c68f6910c852808");
    private static String status = "not needed";
    private static volatile boolean loaded;

    private ExternalMfg() {
    }

    public static String status() {
        return status;
    }

    /** The RTX40MFG files are running: 3x and 4x work even where the driver reports only 2x. */
    public static boolean loaded() {
        return loaded;
    }

    /** Before NGX starts. Never throws unless a half-initialised native hook makes going on unsafe. */
    public static void load(Path gameDir, Consumer<String> log) {
        boolean nativeAttempted = false;
        try {
            Path root = gameDir.toAbsolutePath().normalize();
            Path target = root.resolve("native-experiments/managed-asi");
            if (!verified(target)) {
                Path source = null;
                for (Path candidate : List.of(root.resolve("native-experiments/asi"), target)) {
                    if (verified(candidate)) {
                        source = candidate;
                        break;
                    }
                }
                if (source == null) {
                    status = "RTX40MFG files not found in native-experiments/asi; frame generation stays at the driver's limit";
                    log.accept("[Caustica MFG] " + status);
                    return;
                }
                Files.createDirectories(target);
                for (String name : PINS.keySet()) {
                    byte[] bytes = Files.readAllBytes(source.resolve(name));
                    if (!matches(name, bytes)) {
                        throw new IllegalStateException("MFG source changed during import");
                    }
                    Files.write(target.resolve(name), bytes);
                }
            }
            Files.writeString(target.resolve("RTX40MFG-Universal.json"), "{\"followGame\":true,\"mode\":\"follow\",\"intervalLogging\":true}\n");
            byte[] loader;
            try (InputStream in = ExternalMfg.class.getResourceAsStream("/caustica/bootstrap/windows-x64/caustica_mfg_agent.dll")) {
                if (in == null) {
                    throw new IllegalStateException("the bundled bootstrap is missing from the jar");
                }
                loader = in.readAllBytes();
            }
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(loader));
            Path dll = root.resolve(".caustica-native/mfg-bootstrap/" + hash + "/caustica_mfg_agent.dll");
            Files.createDirectories(dll.getParent());
            if (!Files.isRegularFile(dll) || !Arrays.equals(loader, Files.readAllBytes(dll))) {
                Files.write(dll, loader);
            }
            SymbolLookup symbols = SymbolLookup.libraryLookup(dll, Arena.global());
            var bootstrap = Linker.nativeLinker().downcallHandle(symbols.find("CausticaMfgBootstrap").orElseThrow(),
                    FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS));
            byte[] dir = target.toRealPath().toString().getBytes(StandardCharsets.UTF_8);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment text = arena.allocate(dir.length + 1L);
                MemorySegment.copy(dir, 0, text, ValueLayout.JAVA_BYTE, 0L, dir.length);
                nativeAttempted = true;
                int result = (int) bootstrap.invokeExact(text);
                if (result != 0) {
                    throw new IllegalStateException("the MFG files refused to start: " + result
                            + " (another frame generation mod may have loaded its own copy)");
                }
            }
            loaded = true;
            status = "loaded; 3x and 4x are unlocked";
            log.accept("[Caustica MFG] " + status);
        } catch (Throwable t) {
            status = "not loaded: " + t;
            log.accept("[Caustica MFG] " + status);
            if (nativeAttempted) {
                // A failed start can leave hooks installed; NGX must not start on top of them.
                throw new IllegalStateException("[Caustica MFG] " + status + "; set frame-generation=2 and restart", t);
            }
        }
    }

    private static boolean verified(Path dir) throws Exception {
        for (Map.Entry<String, String> entry : PINS.entrySet()) {
            Path file = dir.resolve(entry.getKey());
            if (!Files.isRegularFile(file) || !matches(entry.getKey(), Files.readAllBytes(file))) {
                return false;
            }
        }
        return true;
    }

    private static boolean matches(String name, byte[] bytes) throws Exception {
        return PINS.get(name).equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
    }
}

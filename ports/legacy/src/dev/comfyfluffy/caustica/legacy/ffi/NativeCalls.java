package dev.comfyfluffy.caustica.legacy.ffi;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.APIUtil;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;
import org.lwjgl.system.libffi.LibFFI;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * The few parts of {@code java.lang.foreign} that the DLSS code uses, for Java 17 and 21, where that package is
 * missing or only a preview. Calls go through the libffi that is part of LWJGL. The port's build replaces the
 * imports, so the DLSS code itself stays the same in all versions.
 */
public final class NativeCalls {
    private NativeCalls() {
    }

    /** Value types; {@code size} is also the alignment. */
    public enum ValueLayout {
        JAVA_BYTE(1), JAVA_INT(4), JAVA_FLOAT(4), JAVA_LONG(8), ADDRESS(8);

        final int size;

        ValueLayout(int size) {
            this.size = size;
        }

        private FFIType type() {
            return switch (this) {
                case JAVA_INT -> LibFFI.ffi_type_sint32;
                case JAVA_FLOAT -> LibFFI.ffi_type_float;
                case JAVA_LONG -> LibFFI.ffi_type_sint64;
                case ADDRESS -> LibFFI.ffi_type_pointer;
                case JAVA_BYTE -> throw new IllegalArgumentException("bytes are not passed to functions");
            };
        }

        private void put(long address, Object value) {
            switch (this) {
                case JAVA_INT -> MemoryUtil.memPutInt(address, (Integer) value);
                case JAVA_FLOAT -> MemoryUtil.memPutFloat(address, (Float) value);
                case JAVA_LONG -> MemoryUtil.memPutLong(address, (Long) value);
                case ADDRESS -> MemoryUtil.memPutAddress(address, ((MemorySegment) value).address());
                case JAVA_BYTE -> throw new IllegalArgumentException("bytes are not passed to functions");
            }
        }
    }

    /** A block of native memory, or just an address when {@code size} is 0. Every access is bounds-checked. */
    public record MemorySegment(long address, long size) {
        public static final MemorySegment NULL = new MemorySegment(0L, 0L);

        private long at(long offset, long bytes) {
            if (address == 0L || offset < 0 || offset + bytes > size) {
                throw new IndexOutOfBoundsException("offset " + offset + " + " + bytes + " in " + size + " bytes");
            }
            return address + offset;
        }

        public void set(ValueLayout layout, long offset, byte value) {
            requireLayout(layout, ValueLayout.JAVA_BYTE);
            MemoryUtil.memPutByte(at(offset, 1), value);
        }

        public void setAtIndex(ValueLayout layout, long index, float value) {
            requireLayout(layout, ValueLayout.JAVA_FLOAT);
            MemoryUtil.memPutFloat(at(index * 4L, 4), value);
        }

        public int get(ValueLayout layout, long offset) {
            requireLayout(layout, ValueLayout.JAVA_INT);
            return MemoryUtil.memGetInt(at(offset, 4));
        }

        public static void copy(byte[] source, int from, MemorySegment target, ValueLayout layout, long offset, int count) {
            requireLayout(layout, ValueLayout.JAVA_BYTE);
            long address = target.at(offset, count);
            for (int i = 0; i < count; i++) {
                MemoryUtil.memPutByte(address + i, source[from + i]);
            }
        }

        private static void requireLayout(ValueLayout actual, ValueLayout expected) {
            if (actual != expected) {
                throw new IllegalArgumentException("expected " + expected + ", got " + actual);
            }
        }
    }

    /** Zero-initialised memory that is freed together; {@link #global()} memory is never freed. */
    public static final class Arena implements AutoCloseable {
        private static final Arena GLOBAL = new Arena(true);
        private final boolean global;
        private final List<Long> blocks = new ArrayList<>();

        private Arena(boolean global) {
            this.global = global;
        }

        public static Arena global() {
            return GLOBAL;
        }

        public static Arena ofConfined() {
            return new Arena(false);
        }

        public synchronized MemorySegment allocate(long bytes) {
            long address = MemoryUtil.nmemCallocChecked(1L, Math.max(1L, bytes)); // aligned for every layout
            blocks.add(address);
            return new MemorySegment(address, bytes);
        }

        public MemorySegment allocate(ValueLayout layout) {
            return allocate(layout.size);
        }

        public MemorySegment allocate(ValueLayout layout, long count) {
            return allocate(layout.size * count);
        }

        @Override
        public synchronized void close() {
            if (global) {
                throw new UnsupportedOperationException("the global arena cannot be closed");
            }
            blocks.forEach(MemoryUtil::nmemFree);
            blocks.clear();
        }
    }

    public record FunctionDescriptor(ValueLayout result, List<ValueLayout> arguments) {
        public static FunctionDescriptor of(ValueLayout result, ValueLayout... arguments) {
            return new FunctionDescriptor(result, List.of(arguments));
        }

        public static FunctionDescriptor ofVoid(ValueLayout... arguments) {
            return new FunctionDescriptor(null, List.of(arguments));
        }
    }

    /** Functions of a loaded library. The library stays loaded until the game exits. */
    public record SymbolLookup(SharedLibrary library) {
        public static SymbolLookup libraryLookup(java.nio.file.Path path, Arena arena) {
            return new SymbolLookup(APIUtil.apiCreateLibrary(path.toAbsolutePath().toString()));
        }

        public java.util.Optional<MemorySegment> find(String name) {
            long address = library.getFunctionAddress(name);
            return address == 0L ? java.util.Optional.empty() : java.util.Optional.of(new MemorySegment(address, 0L));
        }
    }

    public static final class Linker {
        private static final Linker INSTANCE = new Linker();

        private Linker() {
        }

        public static Linker nativeLinker() {
            return INSTANCE;
        }

        public MethodHandle downcallHandle(MemorySegment function, FunctionDescriptor descriptor) {
            return new MethodHandle(function.address(), descriptor);
        }
    }

    /**
     * A prepared native call. Named like its {@code java.lang.invoke} counterpart so that the calling code stays
     * the same. Wrong argument types throw before anything native runs.
     */
    public static final class MethodHandle {
        private final long function;
        private final FunctionDescriptor descriptor;
        private final FFICIF cif;
        private final int argumentBytes;

        MethodHandle(long function, FunctionDescriptor descriptor) {
            this.function = function;
            this.descriptor = descriptor;
            int count = descriptor.arguments().size();
            PointerBuffer types = MemoryUtil.memAllocPointer(Math.max(1, count)); // libffi keeps using both
            cif = FFICIF.calloc();
            for (int i = 0; i < count; i++) {
                types.put(i, descriptor.arguments().get(i).type());
            }
            types.limit(count);
            FFIType result = descriptor.result() == null ? LibFFI.ffi_type_void : descriptor.result().type();
            int status = LibFFI.ffi_prep_cif(cif, LibFFI.FFI_DEFAULT_ABI, result, types);
            if (status != LibFFI.FFI_OK) {
                throw new IllegalStateException("ffi_prep_cif failed: " + status);
            }
            argumentBytes = Math.max(8, count * 8);
        }

        public Object invokeExact(Object... arguments) {
            List<ValueLayout> layouts = descriptor.arguments();
            if (arguments.length != layouts.size()) {
                throw new IllegalArgumentException("expected " + layouts.size() + " arguments, got " + arguments.length);
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long values = stack.ncalloc(8, 1, argumentBytes);
                PointerBuffer pointers = stack.mallocPointer(Math.max(1, arguments.length));
                for (int i = 0; i < arguments.length; i++) {
                    layouts.get(i).put(values + i * 8L, arguments[i]);
                    pointers.put(i, values + i * 8L);
                }
                pointers.limit(arguments.length);
                ByteBuffer result = stack.calloc(8, 8); // libffi widens small results to 8 bytes
                LibFFI.ffi_call(cif, function, result, pointers);
                if (descriptor.result() == null) {
                    return null;
                }
                long address = MemoryUtil.memAddress(result);
                return switch (descriptor.result()) {
                    case JAVA_INT -> (Object) MemoryUtil.memGetInt(address);
                    case JAVA_FLOAT -> (Object) MemoryUtil.memGetFloat(address);
                    case JAVA_LONG -> (Object) MemoryUtil.memGetLong(address);
                    case ADDRESS -> new MemorySegment(MemoryUtil.memGetAddress(address), 0L);
                    case JAVA_BYTE -> throw new IllegalStateException("bytes are not returned");
                };
            }
        }
    }
}

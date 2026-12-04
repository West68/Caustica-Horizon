package dev.comfyfluffy.caustica.extvk;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/**
 * Hands the game window to Vulkan (settings: {@code present=vulkan}). The game's OpenGL context then lives in a
 * hidden window of its own, and the visible window has no OpenGL at all, so that a Vulkan swapchain can show
 * the picture. Everything is decided before the window exists; a failure up to the first frame gives the game
 * a normal OpenGL window instead. Called from the port's window mixins, on the render thread.
 */
public final class ExtVkWindow {
    private static Consumer<String> mirror = message -> { };
    private static long hidden;
    private static long main;
    private static boolean planned;
    private static boolean active;
    private static boolean vsync = true;

    private ExtVkWindow() {
    }

    /** Vulkan shows the game's picture. */
    public static boolean active() {
        return active;
    }

    /**
     * Right before the game creates its window; the OpenGL window hints are set. Starts the external device on a
     * hidden OpenGL window and, if it can present, asks GLFW for a window without OpenGL.
     */
    public static void beforeWindowCreated(Path gameDir, String description, Consumer<String> log) {
        mirror = log;
        if (ExtVk.PARKED) {
            return;
        }
        try {
            ExtVkSettings settings = ExtVkSettings.load(gameDir);
            if (!settings.enabled || settings.mode != ExtVkSettings.Mode.CAUSTICA || !settings.vulkanPresent) {
                return;
            }
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
                log.accept("[Caustica] present=vulkan only works on Windows; the game presents with OpenGL");
                return;
            }
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_FOCUS_ON_SHOW, GLFW.GLFW_FALSE);
            hidden = GLFW.glfwCreateWindow(64, 64, "Caustica OpenGL", 0L, 0L);
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_TRUE);
            GLFW.glfwWindowHint(GLFW.GLFW_FOCUS_ON_SHOW, GLFW.GLFW_TRUE);
            if (hidden == 0L) {
                log.accept("[Caustica] could not create the hidden OpenGL window; the game presents with OpenGL");
                return;
            }
            GLFW.glfwMakeContextCurrent(hidden);
            GL.createCapabilities();
            ExtVk.start(gameDir, true, description + ", Vulkan presenting requested", log);
            if (!ExtVk.canPresent()) {
                giveUp("the external Vulkan device did not start or cannot present (see caustica-extvk.log)");
                return;
            }
            GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_NO_API);
            planned = true;
        } catch (Throwable t) {
            giveUp("starting failed: " + t);
        }
    }

    /** Back to a normal start: nothing of ours stays, the game creates its OpenGL window as usual. */
    private static void giveUp(String why) {
        mirror.accept("[Caustica] Vulkan presenting is off for this launch: " + why);
        try {
            if (ExtVk.monitor() != null || ExtVk.core() != null) {
                ExtVk.stopForRestart(why);
            }
        } finally {
            if (hidden != 0L) {
                GLFW.glfwMakeContextCurrent(0L);
                GL.setCapabilities(null);
                GLFW.glfwDestroyWindow(hidden);
                hidden = 0L;
            }
        }
    }

    /**
     * Replaces {@code glfwMakeContextCurrent(window)} in the window's constructor. {@code replace} swaps the
     * game's window handle when the fallback has to create a new window.
     */
    public static void makeContextCurrent(long window, LongConsumer replace) {
        if (!planned) {
            GLFW.glfwMakeContextCurrent(window);
            return;
        }
        planned = false;
        GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_OPENGL_API);
        if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_CLIENT_API) != GLFW.GLFW_NO_API) {
            // Created before our hint (an early loading window): it already has OpenGL.
            giveUp("the window was created by the loader's early window (set earlyWindowControl=false in config/fml.toml)");
            GLFW.glfwMakeContextCurrent(window);
            return;
        }
        GLFW.glfwMakeContextCurrent(hidden);
        try {
            ExtVk.createPresenter(window).setVsync(vsync);
            main = window;
            active = true;
            mirror.accept("[Caustica] the picture is shown through Vulkan (frame generation and Reflex possible)");
        } catch (Throwable t) {
            if (ExtVk.monitor() != null) ExtVk.monitor().error(ExtVkMonitor.Module.PRESENT, "creating the Vulkan presenter failed; the game gets an OpenGL window", t);
            giveUp("creating the swapchain failed: " + t);
            replace.accept(openGlWindow(window));
        }
    }

    /** A normal OpenGL window in place of {@code old}, which has no OpenGL. */
    private static long openGlWindow(long old) {
        int width = 854;
        int height = 480;
        int x = Integer.MIN_VALUE;
        int y = 0;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer a = stack.mallocInt(1);
            IntBuffer b = stack.mallocInt(1);
            GLFW.glfwGetWindowSize(old, a, b);
            if (a.get(0) > 0 && b.get(0) > 0) {
                width = a.get(0);
                height = b.get(0);
            }
            GLFW.glfwGetWindowPos(old, a, b);
            x = a.get(0);
            y = b.get(0);
        }
        // The hints of the game's own window (Window's constructor): OpenGL 3.2 core, forward compatible.
        GLFW.glfwDefaultWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_CLIENT_API, GLFW.GLFW_OPENGL_API);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_CREATION_API, GLFW.GLFW_NATIVE_CONTEXT_API);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
        GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 2);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
        GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_FORWARD_COMPAT, GLFW.GLFW_TRUE);
        long window = GLFW.glfwCreateWindow(width, height, "Minecraft", 0L, 0L);
        if (window == 0L) {
            throw new IllegalStateException("could not create a replacement OpenGL window");
        }
        if (x != Integer.MIN_VALUE) {
            GLFW.glfwSetWindowPos(window, x, y);
        }
        GLFW.glfwDestroyWindow(old);
        GLFW.glfwMakeContextCurrent(window);
        return window;
    }

    /** Replaces {@code glfwSwapBuffers(window)}: the presenter shows the picture instead. */
    public static void swapBuffers(long window) {
        if (active && window == main) {
            return;
        }
        GLFW.glfwSwapBuffers(window);
    }

    public static void vsync(boolean on) {
        vsync = on;
        ExtVkPresenter presenter = ExtVk.presenter();
        if (presenter != null) {
            presenter.setVsync(on);
        }
    }

    /** Instead of the game's copy to the window. True if the frame was taken. */
    public static boolean present(int framebuffer, int width, int height) {
        ExtVkPresenter presenter = active ? ExtVk.presenter() : null;
        if (presenter == null) {
            return active; // after shutdown nothing may draw into the window either
        }
        presenter.present(framebuffer, width, height);
        return true;
    }

    /** The world and hand are drawn, the interface is not yet. */
    public static void beforeInterface(int framebuffer, int width, int height) {
        ExtVkPresenter presenter = active ? ExtVk.presenter() : null;
        if (presenter != null) {
            presenter.captureHudless(framebuffer, width, height);
        }
    }

    /** Start of the game loop (Reflex). */
    public static void loopStart() {
        ExtVkPresenter presenter = active ? ExtVk.presenter() : null;
        if (presenter != null) {
            presenter.frameStart();
        }
    }

    /** Game update done, drawing starts (Reflex). */
    public static void renderStart() {
        ExtVkPresenter presenter = active ? ExtVk.presenter() : null;
        if (presenter != null) {
            presenter.renderStart();
        }
    }
}

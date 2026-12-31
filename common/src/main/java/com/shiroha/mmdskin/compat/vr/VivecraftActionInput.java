package com.shiroha.mmdskin.compat.vr;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;

/** Read-only fallback for providers without MMD's dedicated OpenVR action sets. */
public final class VivecraftActionInput {
    static final String[] MENU_CAPTURE_ACTIONS = {
            "vivecraft.key.guiShift", "vivecraft.key.guiMiddleClick",
            "vivecraft.key.guiScrollAxis", "vivecraft.key.rotateAxis"
    };
    private static final String[] GAME_TRIGGERS = {"vivecraft.key.keyboardClick", "key.attack", "key.use"};
    private static final String[] GUI_TRIGGERS = {"vivecraft.key.keyboardClick", "vivecraft.key.guiLeftClick"};
    private static final String[] GAME_GRIPS = {"vivecraft.key.keyboardShift", "vivecraft.key.hotbarNext", "vivecraft.key.hotbarPrev"};
    private static final String[] GUI_GRIPS = {"vivecraft.key.keyboardShift", "vivecraft.key.guiShift", "vivecraft.key.guiMiddleClick"};
    private static final SteamVrUiInput.Button[] buttons = new SteamVrUiInput.Button[4];
    private static SteamVrMenuInput.Stick stick = SteamVrMenuInput.Stick.ZERO;
    private static Object currentProvider;
    private static RuntimeAccess runtime;
    private static Access access;
    private static long sampledAt;
    private static boolean logged;
    private static boolean sampledReverse;
    static { clear(); }
    private VivecraftActionInput() { }

    /** Called after the provider sampled actions, before Vivecraft forwards them to game bindings. */
    public static void poll(Object provider) {
        if (provider == null || usesDedicatedActions(provider.getClass())) { reset(); return; }
        try {
            if (currentProvider != provider) {
                reset(); currentProvider = provider;
                // A provider switch must not reuse up to 500 ms of old SteamVR samples.
                SteamVrUiInput.reset(); SteamVrMenuInput.reset();
                access = new Access(provider.getClass(),
                        Class.forName("org.vivecraft.client_vr.provider.openvr_lwjgl.VRInputAction"));
            }
            if (runtime == null) runtime = new RuntimeAccess();
            Object holder = runtime.holder.invoke(null), settings = runtime.settings.get(holder);
            if (!maySample(runtime.running.getBoolean(null), runtime.seated.getBoolean(settings),
                    runtime.viewOnly.getBoolean(holder), runtime.inputInitialized.getBoolean(provider))) { clear(); return; }
            boolean reverse = runtime.reverse.getBoolean(settings);
            boolean gui = Minecraft.getInstance().screen != null;
            long now = System.nanoTime();
            boolean physicalInput = OpenXrPhysicalInput.poll(provider, now);
            for (int physical = 0; physical < 2; physical++) {
                int logical = logicalHand(physical, reverse);
                // A successfully bound profile stays authoritative when inactive. Only a profile
                // that rejected/did not receive our bindings may use the old game-action adapter.
                boolean physicalHand = physicalInput && OpenXrPhysicalInput.hasHand(physical);
                buttons[physical] = physicalHand ? OpenXrPhysicalInput.trigger(physical)
                        : edge(buttons[physical], access.button(provider, logical, gui ? GUI_TRIGGERS : GAME_TRIGGERS), now);
                buttons[physical + 2] = physicalHand ? OpenXrPhysicalInput.grip(physical)
                        : edge(buttons[physical + 2], access.button(provider, logical, gui ? GUI_GRIPS : GAME_GRIPS), now);
            }
            stick = physicalInput && OpenXrPhysicalInput.hasHand(1) ? OpenXrPhysicalInput.rightStick() : access.stick(provider, logicalHand(1, reverse),
                    gui ? "vivecraft.key.guiScrollAxis" : "vivecraft.key.rotateAxis");
            sampledReverse = reverse;
            sampledAt = now;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            clear();
            if (!logged) {
                logged = true;
                LogManager.getLogger().warn("[VR input] Could not sample provider actions for MMD interaction", failure);
            }
        }
    }

    public static void reset() { currentProvider = null; access = null; clear(); }
    private static void clear() {
        Arrays.fill(buttons, SteamVrUiInput.Button.UP); stick = SteamVrMenuInput.Stick.ZERO; sampledAt = 0;
        OpenXrPhysicalInput.clearSamples();
    }
    public static boolean isFallbackActive() { return sampledAt != 0 && System.nanoTime() - sampledAt < 500_000_000L; }
    public static SteamVrUiInput.Button trigger(int physical) { return physical >= 0 && physical < 2 ? sample(physical) : SteamVrUiInput.Button.UP; }
    public static SteamVrUiInput.Button grip(int physical) { return physical >= 0 && physical < 2 ? sample(physical + 2) : SteamVrUiInput.Button.UP; }
    public static SteamVrMenuInput.Stick rightStick() { return isFallbackActive() ? stick : SteamVrMenuInput.Stick.ZERO; }
    public static boolean hasFrame(Object provider) { return provider == currentProvider && isFallbackActive(); }
    public static SteamVrUiInput.Button logicalTrigger(Object provider, int hand) {
        return hasFrame(provider) && hand >= 0 && hand < 2 ? trigger(logicalHand(hand, sampledReverse)) : SteamVrUiInput.Button.UP;
    }
    public static SteamVrUiInput.Button logicalGrip(Object provider, int hand) {
        return hasFrame(provider) && hand >= 0 && hand < 2 ? grip(logicalHand(hand, sampledReverse)) : SteamVrUiInput.Button.UP;
    }
    private static SteamVrUiInput.Button sample(int index) {
        return index >= 0 && index < 4 && isFallbackActive() ? buttons[index] : SteamVrUiInput.Button.UP;
    }

    static int logicalHand(int physical, boolean reverse) { return reverse ? physical : 1 - physical; }
    static boolean maySample(boolean running, boolean seated, boolean viewOnly, boolean inputInitialized) {
        return running && !seated && !viewOnly && inputInitialized;
    }
    static boolean isMenuAxis(String action) {
        return action.equals("vivecraft.key.guiScrollAxis") || action.equals("vivecraft.key.rotateAxis");
    }
    static boolean usesDedicatedActions(Class<?> type) {
        for (; type != null; type = type.getSuperclass()) {
            if (type.getName().equals("org.vivecraft.client_vr.provider.openvr_lwjgl.MCOpenVR")) return true;
        }
        return false;
    }
    static SteamVrUiInput.Button edge(SteamVrUiInput.Button previous, Button sample, long now) {
        if (!sample.active()) return SteamVrUiInput.Button.UP;
        long changed = previous.active() && previous.down() == sample.down() ? previous.changedAt() : now;
        return new SteamVrUiInput.Button(true, sample.down(), changed);
    }

    record Button(boolean active, boolean down) { static final Button UP = new Button(false, false); }

    static final class Access {
        private final Method inputAction;
        private final VivecraftRawActionReader raw;
        Access(Class<?> provider, Class<?> action) throws ReflectiveOperationException {
            inputAction = provider.getMethod("getInputAction", String.class);
            raw = new VivecraftRawActionReader(action);
        }
        Button button(Object provider, int logical, String... names) throws ReflectiveOperationException {
            boolean active = false, down = false;
            for (String name : names) {
                Object action = inputAction.invoke(provider, name);
                if (action == null) continue;
                boolean handed = raw.isHanded(action);
                var sample = raw.sample(action, handed ? logical : 0);
                if (!sample.active() || !handed && VivecraftInputOriginResolver.hand(provider, sample.origin()) != logical) continue;
                active = true; down |= sample.down();
            }
            return new Button(active, down);
        }
        SteamVrMenuInput.Stick stick(Object provider, int logical, String name) throws ReflectiveOperationException {
            Object action = inputAction.invoke(provider, name);
            if (action == null) return SteamVrMenuInput.Stick.ZERO;
            boolean handed = raw.isHanded(action);
            var axis = raw.axis(action, handed ? logical : 0);
            if (!axis.active() || !handed && VivecraftInputOriginResolver.hand(provider, axis.origin()) != logical) return SteamVrMenuInput.Stick.ZERO;
            return new SteamVrMenuInput.Stick(true, axis.x(), axis.y());
        }
    }

    private static final class RuntimeAccess {
        final Method holder;
        final Field settings, reverse, seated, running, viewOnly, inputInitialized;
        RuntimeAccess() throws ReflectiveOperationException {
            Class<?> dh = Class.forName("org.vivecraft.client_vr.ClientDataHolderVR");
            holder = dh.getMethod("getInstance"); settings = dh.getField("vrSettings");
            viewOnly = dh.getField("viewOnly");
            reverse = settings.getType().getField("reverseHands"); seated = settings.getType().getField("seated");
            running = Class.forName("org.vivecraft.client_vr.VRState").getField("VR_RUNNING");
            inputInitialized = Class.forName("org.vivecraft.client_vr.provider.MCVR").getDeclaredField("inputInitialized");
            inputInitialized.setAccessible(true);
        }
    }
}

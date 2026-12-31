package com.shiroha.mmdskin.compat.vr;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntSupplier;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryStack;

public final class OpenXrPhysicalInput {
    private static final String[] HANDS = {"/user/hand/left", "/user/hand/right"};
    private static final String[] PROFILES = {
            "/interaction_profiles/oculus/touch_controller",
            "/interaction_profiles/bytedance/pico4_controller",
            "/interaction_profiles/bytedance/pico_neo3_controller",
            "/interaction_profiles/htc/vive_controller",
            "/interaction_profiles/htc/vive_cosmos_controller"
    };
    private static Api api;
    private static Object provider;
    private static final Samples samples = new Samples();
    private static final boolean[] physicalHands = new boolean[2];
    private static boolean warned;
    private OpenXrPhysicalInput() {}

    /** Before session attachment, add actions to Vivecraft's already synchronized GLOBAL set. */
    public static void register(Object owner) {
        reset();
        try {
            Api created = new Api(owner);
            api = created;
            provider = owner;
            LogManager.getLogger().info("[VR input] Created independent OpenXR trigger, grip and stick actions");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) { failure(failure); }
    }

    /** Merge the original suggestion and retry it unchanged if a runtime rejects an added path. */
    public static int suggestBindings(Object owner, Object suggestion, IntSupplier originalCall) {
        if (owner != provider || api == null) return originalCall.getAsInt();
        Object original;
        try { original = api.suggestionBindings.invoke(suggestion); }
        catch (ReflectiveOperationException failure) { failure(failure); return originalCall.getAsInt(); }
        try {
            if (!api.appendBindings(owner, suggestion)) return originalCall.getAsInt();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            failure(failure);
            restoreSuggestion(suggestion, original);
            return originalCall.getAsInt();
        }
        int result;
        try { result = originalCall.getAsInt(); }
        finally { restoreSuggestion(suggestion, original); }
        try { api.acceptedProfiles.remove((long)api.suggestionProfile.invoke(suggestion)); }
        catch (ReflectiveOperationException failure) { failure(failure); }
        if (result >= 0) {
            try { api.acceptedProfiles.add((long)api.suggestionProfile.invoke(suggestion)); }
            catch (ReflectiveOperationException failure) { failure(failure); }
            return result;
        }
        failure(new IllegalStateException("OpenXR rejected augmented bindings (" + result + "); retrying Vivecraft bindings"));
        return originalCall.getAsInt();
    }

    private static void restoreSuggestion(Object suggestion, Object bindings) {
        try { api.suggestionSetBindings.invoke(suggestion, bindings); }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException("Could not restore original OpenXR bindings", failure); }
    }

    /** Runs after Vivecraft's sole xrSyncActions, with explicit physical subaction paths. */
    static boolean poll(Object owner, long now) {
        if (api == null || owner != provider) { clearSamples(); return false; }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int[] support = {api.support(owner, 0, stack), api.support(owner, 1, stack)};
            samples.poll((kind, hand) -> support[hand] == 1 ? api.read(owner, kind, hand, stack) : Sample.INACTIVE, now);
            for (int hand = 0; hand < 2; hand++) physicalHands[hand] = support[hand] != 0;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            clearSamples(); java.util.Arrays.fill(physicalHands, true); failure(failure); return true;
        }
    }

    static SteamVrUiInput.Button trigger(int physical) { return samples.button(0, physical); }
    static SteamVrUiInput.Button grip(int physical) { return samples.button(1, physical); }
    static SteamVrMenuInput.Stick rightStick() { return samples.stick(1); }
    static boolean hasHand(int physical) { return physical >= 0 && physical < 2 && physicalHands[physical]; }
    public static void clearSamples() { samples.clear(); java.util.Arrays.fill(physicalHands, false); }
    // Native actions belong to GLOBAL and are destroyed with its action set, not individually here.
    public static void reset() { api = null; provider = null; warned = false; clearSamples(); }

    private static void failure(Throwable failure) {
        if (!warned) {
            warned = true;
            LogManager.getLogger().warn("[VR input] Independent OpenXR controls are unavailable", failure);
        }
    }

    record Binding(int action, int physical, String path) {}
    /** Only an unaugmented profile can fall back. Losing focus or tracking releases the action. */
    static int support(int queryResult, long profile, java.util.Set<Long> accepted) {
        if (queryResult != 0 || profile == 0) return -1;
        return accepted.contains(profile) ? 1 : 0;
    }
    static List<Binding> bindings(String profile) {
        boolean touch = profile.equals(PROFILES[0]) || profile.equals(PROFILES[1]) || profile.equals(PROFILES[2]);
        boolean vive = profile.equals(PROFILES[3]), cosmos = profile.equals(PROFILES[4]);
        if (!touch && !vive && !cosmos) return List.of();
        List<Binding> result = new ArrayList<>();
        for (int hand = 0; hand < 2; hand++) {
            String prefix = HANDS[hand] + "/input/";
            result.add(new Binding(0, hand, prefix + (touch ? "trigger/value" : "trigger/click")));
            result.add(new Binding(1, hand, prefix + (touch ? "squeeze/value" : "squeeze/click")));
            result.add(new Binding(2, hand, prefix + (vive ? "trackpad" : "thumbstick")));
        }
        return List.copyOf(result);
    }

    record Sample(boolean active, boolean down, float x, float y) {
        static final Sample INACTIVE = new Sample(false, false, 0, 0);
    }
    @FunctionalInterface interface Reader { Sample read(int kind, int physical) throws ReflectiveOperationException; }
    static final class Samples {
        private final SteamVrUiInput.Button[][] buttons = new SteamVrUiInput.Button[2][2];
        private final SteamVrMenuInput.Stick[] sticks = new SteamVrMenuInput.Stick[2];
        Samples() { clear(); }
        void clear() {
            for (var row : buttons) java.util.Arrays.fill(row, SteamVrUiInput.Button.UP);
            java.util.Arrays.fill(sticks, SteamVrMenuInput.Stick.ZERO);
        }
        SteamVrUiInput.Button button(int kind, int physical) {
            return physical < 0 || physical > 1 ? SteamVrUiInput.Button.UP : buttons[kind][physical];
        }
        SteamVrMenuInput.Stick stick(int physical) {
            return physical < 0 || physical > 1 ? SteamVrMenuInput.Stick.ZERO : sticks[physical];
        }
        void poll(Reader reader, long now) throws ReflectiveOperationException {
            // Read the entire frame before publishing it; a failed query cannot leave one old hand held.
            Sample[][] next = new Sample[3][2];
            for (int kind = 0; kind < 3; kind++) for (int hand = 0; hand < 2; hand++) next[kind][hand] = reader.read(kind, hand);
            for (int hand = 0; hand < 2; hand++) {
                for (int kind = 0; kind < 2; kind++) {
                    Sample value = next[kind][hand];
                    buttons[kind][hand] = VivecraftActionInput.edge(buttons[kind][hand],
                            new VivecraftActionInput.Button(value.active(), value.active() && value.down()), now);
                }
                Sample axis = next[2][hand];
                sticks[hand] = axis.active() ? new SteamVrMenuInput.Stick(true, finite(axis.x()), finite(axis.y())) : SteamVrMenuInput.Stick.ZERO;
            }
        }
        private static float finite(float value) { return Float.isFinite(value) ? Math.clamp(value, -1f, 1f) : 0; }
    }

    private static final class Api {
        final Field session;
        final Object registeredSession;
        final Method getPath, infoCreate, infoType, infoAction, infoHand;
        final Method boolCreate, boolType, boolRead, boolActive, boolDown;
        final Method axisCreate, axisType, axisRead, axisActive, axisValue, axisX, axisY;
        final Method suggestionProfile, suggestionBindings, suggestionSetBindings;
        final Method profileCreate, profileType, profileRead, currentProfile;
        final Method bindingCreate, bindingGet, bindingCopy, bindingSet, bufferPosition, bufferRemaining;
        final Object[] actions = new Object[3];
        final long[] handPaths = new long[2];
        final int infoTag, boolTag, axisTag, profileTag;
        final java.util.Set<Long> acceptedProfiles = new java.util.HashSet<>();

        Api(Object owner) throws ReflectiveOperationException {
            Class<?> type = owner.getClass(), xr = Class.forName("org.lwjgl.openxr.XR10");
            Class<?> instanceClass = Class.forName("org.lwjgl.openxr.XrInstance"), sessionClass = Class.forName("org.lwjgl.openxr.XrSession");
            Class<?> setClass = Class.forName("org.lwjgl.openxr.XrActionSet"), actionClass = Class.forName("org.lwjgl.openxr.XrAction");
            Class<?> infoClass = Class.forName("org.lwjgl.openxr.XrActionStateGetInfo"), boolClass = Class.forName("org.lwjgl.openxr.XrActionStateBoolean");
            Class<?> axisClass = Class.forName("org.lwjgl.openxr.XrActionStateVector2f"), vectorClass = Class.forName("org.lwjgl.openxr.XrVector2f");
            Class<?> bindingClass = Class.forName("org.lwjgl.openxr.XrActionSuggestedBinding"), bufferClass = Class.forName("org.lwjgl.openxr.XrActionSuggestedBinding$Buffer");
            Class<?> suggestionClass = Class.forName("org.lwjgl.openxr.XrInteractionProfileSuggestedBinding");
            Class<?> profileClass = Class.forName("org.lwjgl.openxr.XrInteractionProfileState");
            getPath = type.getMethod("getPath", String.class);
            session = type.getField("session"); registeredSession = session.get(owner);
            Object instance = type.getField("instance").get(owner);
            Field handles = type.getDeclaredField("actionSetHandles"); handles.setAccessible(true);
            var sets = (java.util.Map<?, ?>) handles.get(owner);
            long handle = sets.entrySet().stream().filter(e -> e.getKey() instanceof Enum<?> key && key.name().equals("GLOBAL"))
                    .mapToLong(e -> ((Number)e.getValue()).longValue()).findFirst().orElse(0L);
            if (handle == 0 || registeredSession == null) throw new IllegalStateException("OpenXR GLOBAL set/session unavailable before attachment");
            Object global = setClass.getConstructor(long.class, instanceClass).newInstance(handle, instance);
            Constructor<?> action = actionClass.getConstructor(long.class, setClass);
            Method create = type.getDeclaredMethod("createAction", String.class, String.class, String.class, setClass, String[].class);
            create.setAccessible(true);
            String[] names = {"mmdskin_physical_trigger", "mmdskin_physical_grip", "mmdskin_physical_stick"};
            for (int i = 0; i < actions.length; i++) {
                long created = (long) create.invoke(owner, names[i], names[i], i == 2 ? "vector2" : "boolean", global, HANDS.clone());
                if (created == 0) throw new IllegalStateException("OpenXR could not create " + names[i]);
                actions[i] = action.newInstance(created, global);
            }
            for (int hand = 0; hand < 2; hand++) handPaths[hand] = (long)getPath.invoke(owner, HANDS[hand]);
            infoCreate = infoClass.getMethod("calloc", MemoryStack.class); infoType = infoClass.getMethod("type", int.class);
            infoAction = infoClass.getMethod("action", actionClass); infoHand = infoClass.getMethod("subactionPath", long.class);
            boolCreate = boolClass.getMethod("calloc", MemoryStack.class); boolType = boolClass.getMethod("type", int.class);
            boolRead = xr.getMethod("xrGetActionStateBoolean", sessionClass, infoClass, boolClass);
            boolActive = boolClass.getMethod("isActive"); boolDown = boolClass.getMethod("currentState");
            axisCreate = axisClass.getMethod("calloc", MemoryStack.class); axisType = axisClass.getMethod("type", int.class);
            axisRead = xr.getMethod("xrGetActionStateVector2f", sessionClass, infoClass, axisClass);
            axisActive = axisClass.getMethod("isActive"); axisValue = axisClass.getMethod("currentState");
            axisX = vectorClass.getMethod("x"); axisY = vectorClass.getMethod("y");
            infoTag = xr.getField("XR_TYPE_ACTION_STATE_GET_INFO").getInt(null);
            boolTag = xr.getField("XR_TYPE_ACTION_STATE_BOOLEAN").getInt(null); axisTag = xr.getField("XR_TYPE_ACTION_STATE_VECTOR2F").getInt(null);
            suggestionProfile = suggestionClass.getMethod("interactionProfile"); suggestionBindings = suggestionClass.getMethod("suggestedBindings");
            suggestionSetBindings = suggestionClass.getMethod("suggestedBindings", bufferClass);
            bindingCreate = bindingClass.getMethod("calloc", int.class, MemoryStack.class);
            bindingGet = bufferClass.getMethod("get", int.class); bindingCopy = bindingClass.getMethod("set", bindingClass);
            bindingSet = bindingClass.getMethod("set", actionClass, long.class);
            bufferPosition = bufferClass.getMethod("position"); bufferRemaining = bufferClass.getMethod("remaining");
            profileCreate = profileClass.getMethod("calloc", MemoryStack.class); profileType = profileClass.getMethod("type", int.class);
            profileRead = xr.getMethod("xrGetCurrentInteractionProfile", sessionClass, long.class, profileClass);
            currentProfile = profileClass.getMethod("interactionProfile");
            profileTag = xr.getField("XR_TYPE_INTERACTION_PROFILE_STATE").getInt(null);
        }

        boolean appendBindings(Object owner, Object suggestion) throws ReflectiveOperationException {
            long profile = (long)suggestionProfile.invoke(suggestion);
            List<Binding> added = List.of();
            for (String name : PROFILES) if ((long)getPath.invoke(owner, name) == profile) { added = bindings(name); break; }
            if (added.isEmpty()) return false;
            Object original = suggestionBindings.invoke(suggestion);
            int position = original == null ? 0 : (int)bufferPosition.invoke(original);
            int count = original == null ? 0 : (int)bufferRemaining.invoke(original);
            // Allocate on the caller's loadDefaultBindings stack: it survives through xrSuggest below this hook.
            Object merged = bindingCreate.invoke(null, count + added.size(), MemoryStack.stackGet());
            for (int i = 0; i < count; i++) bindingCopy.invoke(bindingGet.invoke(merged, i), bindingGet.invoke(original, position + i));
            for (int i = 0; i < added.size(); i++) {
                Binding binding = added.get(i);
                long path = (long)getPath.invoke(owner, binding.path());
                if (path == 0) throw new IllegalStateException("OpenXR rejected physical input path " + binding.path());
                bindingSet.invoke(bindingGet.invoke(merged, count + i), actions[binding.action()], path);
            }
            // Publish only after every appended binding is valid. Keep all original actions and profiles intact.
            suggestionSetBindings.invoke(suggestion, merged);
            return true;
        }

        Sample read(Object owner, int kind, int hand, MemoryStack stack) throws ReflectiveOperationException {
            Object activeSession = session.get(owner);
            if (activeSession != registeredSession || handPaths[hand] == 0) return Sample.INACTIVE;
            Object info = infoCreate.invoke(null, stack);
            infoType.invoke(info, infoTag); infoAction.invoke(info, actions[kind]); infoHand.invoke(info, handPaths[hand]);
            if (kind < 2) {
                Object state = boolCreate.invoke(null, stack); boolType.invoke(state, boolTag);
                int result = (int)boolRead.invoke(null, activeSession, info, state);
                if (!success(result, "xrGetActionStateBoolean")) return Sample.INACTIVE;
                return new Sample((boolean)boolActive.invoke(state), (boolean)boolDown.invoke(state), 0, 0);
            }
            Object state = axisCreate.invoke(null, stack); axisType.invoke(state, axisTag);
            int result = (int)axisRead.invoke(null, activeSession, info, state);
            if (!success(result, "xrGetActionStateVector2f")) return Sample.INACTIVE;
            Object axis = axisValue.invoke(state);
            return new Sample((boolean)axisActive.invoke(state), false, (float)axisX.invoke(axis), (float)axisY.invoke(axis));
        }

        int support(Object owner, int hand, MemoryStack stack) throws ReflectiveOperationException {
            Object activeSession = session.get(owner);
            if (activeSession != registeredSession || handPaths[hand] == 0) return -1;
            Object state = profileCreate.invoke(null, stack); profileType.invoke(state, profileTag);
            int result = (int)profileRead.invoke(null, activeSession, handPaths[hand], state);
            success(result, "xrGetCurrentInteractionProfile");
            return OpenXrPhysicalInput.support(result, (long)currentProfile.invoke(state), acceptedProfiles);
        }

        private boolean success(int result, String operation) {
            if (result < 0) failure(new IllegalStateException(operation + " failed: " + result));
            return result == 0;
        }
    }
}

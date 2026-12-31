package com.shiroha.mmdskin.compat.vr;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VivecraftActionInputTest {
    public enum Hand { LEFT, RIGHT } // Resolver must use names, not foreign enum ordinals.
    public static class Provider {
        public final Map<String, VivecraftRawActionReaderTest.Action> actions = new HashMap<>();
        public Object getInputAction(String name) { return actions.get(name); }
    }
    public static class OpenXr extends Provider {
        int originQueries;
        boolean reverse;
        public Hand resolveInputOriginControllerType(long path) {
            originQueries++;
            if (path != 100 && path != 200) return null;
            return (path == 100) != reverse ? Hand.RIGHT : Hand.LEFT;
        }
        private Hand getOriginControllerType(long origin) { throw new AssertionError("Prefer the public backend bridge"); }
    }
    public static class LegacyOpenVr extends Provider {
        protected Hand getOriginControllerType(long origin) { return origin == 100 ? Hand.RIGHT : origin == 200 ? Hand.LEFT : null; }
    }
    public static class DerivedLegacy extends LegacyOpenVr { }

    private VivecraftActionInput.Access access() throws Exception {
        return new VivecraftActionInput.Access(Provider.class, VivecraftRawActionReaderTest.Action.class);
    }
    private VivecraftRawActionReaderTest.Action button(long origin, boolean down) {
        var action = new VivecraftRawActionReaderTest.Action("boolean");
        action.digitalData[0].isActive = true;
        action.digitalData[0].state = down;
        action.digitalData[0].activeOrigin = origin;
        return action;
    }

    @Test void providerBridgeSupportsOpenXrAndLegacyPrivateHierarchy() throws Exception {
        var xr = new OpenXr();
        assertEquals(0, VivecraftInputOriginResolver.hand(xr, 100));
        assertEquals(1, VivecraftInputOriginResolver.hand(xr, 200));
        assertEquals(0, VivecraftInputOriginResolver.hand(new DerivedLegacy(), 100));
        assertEquals(1, VivecraftInputOriginResolver.hand(new DerivedLegacy(), 200));
        assertEquals(-1, VivecraftInputOriginResolver.hand(new Provider(), 100));
        int before = xr.originQueries;
        assertEquals(-1, VivecraftInputOriginResolver.hand(xr, 0));
        assertEquals(before, xr.originQueries, "Never query XR_NULL_PATH or OpenVR's invalid origin");
    }

    @Test void gameplayActionsKeepTheirRealHandAndRemainReadableWhenCaptured() throws Exception {
        var provider = new OpenXr();
        var attack = button(100, true); attack.enabled = false;
        var use = button(200, false);
        provider.actions.put("key.attack", attack); provider.actions.put("key.use", use);
        assertEquals(new VivecraftActionInput.Button(true, true), access().button(provider, 0, "key.attack", "key.use"));
        assertEquals(new VivecraftActionInput.Button(true, false), access().button(provider, 1, "key.attack", "key.use"));
        assertFalse(attack.enabled); assertTrue(attack.digitalData[0].state);
        provider.reverse = true;
        assertTrue(access().button(provider, 1, "key.attack", "key.use").down());
        assertFalse(access().button(provider, 0, "key.attack", "key.use").down());
        assertEquals(1, VivecraftActionInput.logicalHand(1, true));
        assertEquals(0, VivecraftActionInput.logicalHand(1, false));
    }

    @Test void noLeftGuiBindingDoesNotInventInputAndInactiveSetIsNotRelease() throws Exception {
        var provider = new OpenXr();
        var click = button(100, true);
        provider.actions.put("gui", click);
        assertEquals(VivecraftActionInput.Button.UP, access().button(provider, 1, "gui"));
        click.digitalData[0].isActive = false;
        assertEquals(VivecraftActionInput.Button.UP, access().button(provider, 0, "gui"));
        assertFalse(new VivecraftRawActionReader(VivecraftRawActionReaderTest.Action.class).released(click));
    }

    @Test void handedKeyboardDataDoesNotRequireAnOriginAndSupportsBothHands() throws Exception {
        var provider = new OpenXr();
        var click = button(0, true); click.handed = true;
        click.digitalData[1].isActive = true; click.digitalData[1].state = true;
        provider.actions.put("keyboard", click);
        assertTrue(access().button(provider, 0, "keyboard").down());
        assertTrue(access().button(provider, 1, "keyboard").down());
        assertEquals(0, provider.originQueries);
    }

    @Test void rightStickNeverConsumesSamplesOrBorrowsOtherHandAndClampsInvalidAxes() throws Exception {
        var provider = new OpenXr();
        var axis = new VivecraftRawActionReaderTest.Action("vector2");
        axis.analogData[0].isActive = true; axis.analogData[0].activeOrigin = 100;
        axis.analogData[0].x = .2f; axis.analogData[0].y = .9f;
        axis.enabled = false;
        provider.actions.put("stick", axis);
        assertEquals(new SteamVrMenuInput.Stick(true, .2f, .9f), access().stick(provider, 0, "stick"));
        assertEquals(SteamVrMenuInput.Stick.ZERO, access().stick(provider, 1, "stick"));
        assertEquals(.9f, axis.analogData[0].y); assertFalse(axis.enabled);
        axis.analogData[0].x = Float.NaN; axis.analogData[0].y = 2;
        assertEquals(new SteamVrMenuInput.Stick(true, 0, 1), access().stick(provider, 0, "stick"));
        axis.analogData[0].isActive = false;
        assertEquals(SteamVrMenuInput.Stick.ZERO, access().stick(provider, 0, "stick"));
    }

    @Test void buttonTimestampsChangeOnlyOnEdgesAndInactiveDataCannotStick() {
        var first = VivecraftActionInput.edge(SteamVrUiInput.Button.UP, new VivecraftActionInput.Button(true, false), 100);
        var pressed = VivecraftActionInput.edge(first, new VivecraftActionInput.Button(true, true), 200);
        var held = VivecraftActionInput.edge(pressed, new VivecraftActionInput.Button(true, true), 300);
        assertEquals(200, held.changedAt());
        var released = VivecraftActionInput.edge(held, new VivecraftActionInput.Button(true, false), 400);
        assertEquals(400, released.changedAt()); assertFalse(released.down());
        assertEquals(SteamVrUiInput.Button.UP, VivecraftActionInput.edge(held, VivecraftActionInput.Button.UP, 500));
    }

    @Test void lifecycleGuardRejectsViewOnlyUninitializedSeatedAndStoppedSessions() {
        assertTrue(VivecraftActionInput.maySample(true, false, false, true));
        assertFalse(VivecraftActionInput.maySample(true, false, true, true));
        assertFalse(VivecraftActionInput.maySample(true, false, false, false));
        assertFalse(VivecraftActionInput.maySample(true, true, false, true));
        assertFalse(VivecraftActionInput.maySample(false, false, false, true));
    }
}

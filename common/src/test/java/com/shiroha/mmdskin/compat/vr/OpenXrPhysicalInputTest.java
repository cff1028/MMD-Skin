package com.shiroha.mmdskin.compat.vr;

import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenXrPhysicalInputTest {
    @Test void touchBindingsProvideBothPhysicalHandsEvenWhenGuiHasNoLeftClickAction() {
        var bindings = OpenXrPhysicalInput.bindings("/interaction_profiles/oculus/touch_controller");
        assertEquals(6, bindings.size());
        for (int hand = 0; hand < 2; hand++) {
            String side = hand == 0 ? "left" : "right";
            assertTrue(bindings.contains(new OpenXrPhysicalInput.Binding(0, hand, "/user/hand/" + side + "/input/trigger/value")));
            assertTrue(bindings.contains(new OpenXrPhysicalInput.Binding(1, hand, "/user/hand/" + side + "/input/squeeze/value")));
            assertTrue(bindings.contains(new OpenXrPhysicalInput.Binding(2, hand, "/user/hand/" + side + "/input/thumbstick")));
        }
        assertTrue(OpenXrPhysicalInput.bindings("/interaction_profiles/unknown/controller").isEmpty());
        assertTrue(OpenXrPhysicalInput.bindings("/interaction_profiles/htc/vive_controller").stream()
                .filter(binding -> binding.action() == 2).allMatch(binding -> binding.path().endsWith("/trackpad")));
    }

    @Test void physicalSamplesDoNotNeedSourceMetadataOrBorrowAnotherHandsTrigger() throws Exception {
        var samples = new OpenXrPhysicalInput.Samples();
        samples.poll((kind, hand) -> new OpenXrPhysicalInput.Sample(true, kind == 0 && hand == 0, 0, 0), 100);
        assertTrue(samples.button(0, 0).down());
        assertFalse(samples.button(0, 1).down());
        assertTrue(samples.button(0, 1).active(), "An up right trigger must not inherit the held left trigger");
        assertFalse(samples.button(1, 0).down(), "Trigger and grip are independent physical actions");
        samples.poll((kind, hand) -> new OpenXrPhysicalInput.Sample(true, kind == 0 && hand == 0, 0, 0), 200);
        assertEquals(100, samples.button(0, 0).changedAt());
        samples.poll((kind, hand) -> hand == 0 ? OpenXrPhysicalInput.Sample.INACTIVE
                : new OpenXrPhysicalInput.Sample(true, kind == 0, 0, 0), 300);
        assertEquals(SteamVrUiInput.Button.UP, samples.button(0, 0));
        assertTrue(samples.button(0, 1).down());
        samples.clear();
        assertEquals(SteamVrUiInput.Button.UP, samples.button(0, 1));
    }

    @Test void rejectedProfilePreservesLegacyButLostFocusCannotResurrectGameActions() {
        Set<Long> accepted = Set.of(10L);
        assertEquals(1, OpenXrPhysicalInput.support(0, 10, accepted));
        assertEquals(0, OpenXrPhysicalInput.support(0, 20, accepted), "Rejected/unaugmented profile keeps the old input adapter");
        assertEquals(0, OpenXrPhysicalInput.support(0, 10, Set.of()), "All augmented suggestions rejected must not disable legacy input");
        assertEquals(-1, OpenXrPhysicalInput.support(8, 10, accepted), "Not focused clears input instead of borrowing stale game actions");
        assertEquals(-1, OpenXrPhysicalInput.support(-1, 10, accepted));
        assertEquals(-1, OpenXrPhysicalInput.support(0, 0, accepted), "No active controller profile is not a physical press");
    }

    @Test void independentStickSamplesKeepRightHandAxesAndClearInvalidOrInactiveData() throws Exception {
        var samples = new OpenXrPhysicalInput.Samples();
        samples.poll((kind, hand) -> kind != 2 ? OpenXrPhysicalInput.Sample.INACTIVE
                : new OpenXrPhysicalInput.Sample(true, false, hand == 0 ? -.8f : .25f, hand == 0 ? -.3f : .9f), 100);
        assertEquals(new SteamVrMenuInput.Stick(true, -.8f, -.3f), samples.stick(0));
        assertEquals(new SteamVrMenuInput.Stick(true, .25f, .9f), samples.stick(1));
        samples.poll((kind, hand) -> kind != 2 || hand == 0 ? OpenXrPhysicalInput.Sample.INACTIVE
                : new OpenXrPhysicalInput.Sample(true, false, Float.NaN, Float.POSITIVE_INFINITY), 200);
        assertEquals(SteamVrMenuInput.Stick.ZERO, samples.stick(0));
        assertEquals(new SteamVrMenuInput.Stick(true, 0, 0), samples.stick(1));
        samples.poll((kind, hand) -> OpenXrPhysicalInput.Sample.INACTIVE, 300);
        assertEquals(SteamVrMenuInput.Stick.ZERO, samples.stick(1));
    }

    @Test void logicalAndPhysicalMappingsAreInverseIncludingReverseHands() {
        for (boolean reverse : new boolean[]{false, true}) for (int physical = 0; physical < 2; physical++) {
            int logical = VivecraftActionInput.logicalHand(physical, reverse);
            assertEquals(physical, VivecraftActionInput.logicalHand(logical, reverse));
            assertEquals(physical, VivecraftUiInteraction.physicalHand(logical, reverse));
        }
    }
}

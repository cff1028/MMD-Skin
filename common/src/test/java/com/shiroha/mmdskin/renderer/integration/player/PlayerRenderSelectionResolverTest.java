package com.shiroha.mmdskin.renderer.integration.player;

import com.shiroha.mmdskin.renderer.integration.player.PlayerRenderSelectionResolver.View;
import org.junit.jupiter.api.Test;

import static com.shiroha.mmdskin.renderer.integration.player.PlayerMixinDelegate.RenderAction.*;
import static com.shiroha.mmdskin.renderer.integration.player.PlayerRenderSelectionResolver.View.*;
import static org.junit.jupiter.api.Assertions.*;

class PlayerRenderSelectionResolverTest {
    private static PlayerRenderSelectionResolver.PolicyInput state(View view, boolean body,
            boolean vr, boolean vanilla, boolean ysm) {
        return new PlayerRenderSelectionResolver.PolicyInput(view, true, true, body, vr, vanilla, ysm);
    }

    @Test void inventoryAllowsMmdWhenDesktopFirstPersonBodyIsDisabled() {
        assertNull(PlayerRenderSelectionResolver.resolvePolicy(state(INVENTORY, false, false, false, false)));
        assertEquals(SKIP_LOCAL_BODY, PlayerRenderSelectionResolver.resolvePolicy(state(WORLD, false, false, false, false)));
    }

    @Test void inventoryDoesNotCancelVanillaOrAnotherModsPreviewBecauseOfWorldBodyPolicy() {
        assertEquals(FALLTHROUGH, PlayerRenderSelectionResolver.resolvePolicy(state(INVENTORY, true, false, true, false)));
        assertEquals(FALLTHROUGH, PlayerRenderSelectionResolver.resolvePolicy(state(INVENTORY, true, false, false, true)));
        assertEquals(CANCEL, PlayerRenderSelectionResolver.resolvePolicy(state(WORLD, true, false, true, false)));
        assertEquals(CANCEL, PlayerRenderSelectionResolver.resolvePolicy(state(WORLD, true, false, false, true)));
    }

    @Test void vrWorldStillUsesMmdWhileInventoryIsIndependentlyEligible() {
        assertNull(PlayerRenderSelectionResolver.resolvePolicy(state(WORLD, false, true, false, false)));
        assertNull(PlayerRenderSelectionResolver.resolvePolicy(state(INVENTORY, false, true, false, false)));
    }

    @Test void shadowUsesSelectedAvatarWithEitherBodySettingAndRespectsOtherRenderers() {
        for (boolean showBody : new boolean[]{false, true}) {
            assertNull(PlayerRenderSelectionResolver.resolvePolicy(state(SHADOW, showBody, false, false, false)));
            assertNull(PlayerRenderSelectionResolver.resolvePolicy(state(SHADOW, showBody, true, false, false)));
            assertEquals(FALLTHROUGH, PlayerRenderSelectionResolver.resolvePolicy(state(SHADOW, showBody, false, true, false)));
            assertEquals(FALLTHROUGH, PlayerRenderSelectionResolver.resolvePolicy(state(SHADOW, showBody, false, false, true)));
            assertNull(PlayerRenderSelectionResolver.resolvePolicy(state(MIRROR, showBody, false, false, false)));
        }
    }

    @Test void remoteAndThirdPersonPlayersRetainTheirNormalWorldEligibility() {
        assertNull(PlayerRenderSelectionResolver.resolvePolicy(new PlayerRenderSelectionResolver.PolicyInput(
                WORLD, false, true, false, false, false, false)));
        assertNull(PlayerRenderSelectionResolver.resolvePolicy(new PlayerRenderSelectionResolver.PolicyInput(
                WORLD, true, false, false, false, false, false)));
    }
}

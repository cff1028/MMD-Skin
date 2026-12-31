package com.shiroha.mmdskin.player.animation;

import com.shiroha.mmdskin.ui.network.NetworkOpCode;
import com.shiroha.mmdskin.ui.network.PlayerModelSyncManager;
import com.shiroha.mmdskin.config.UIConstants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PendingAnimSignalCacheTest {
    private final UUID sender = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    @AfterEach
    void clear() {
        PendingAnimSignalCache.onDisconnect();
        PlayerModelSyncManager.onDisconnect();
    }

    @Test
    void preservesOrderedActionsStopsAndPartialMorphsUntilTheCorrectModelIsReady() {
        PendingAnimSignalCache.enqueue(sender, NetworkOpCode.CUSTOM_ANIM, "wave", 1);
        PendingAnimSignalCache.enqueue(sender, NetworkOpCode.MORPH_SYNC, "vpd:smile", 2);
        PendingAnimSignalCache.enqueue(other, NetworkOpCode.CUSTOM_ANIM, "bow", 3);
        PendingAnimSignalCache.enqueue(sender, NetworkOpCode.MORPH_SYNC, "vpd:wink", 4);
        PendingAnimSignalCache.enqueue(sender, NetworkOpCode.RESET_PHYSICS, "", 5);
        assertEquals(List.of("wave", "vpd:smile", "vpd:wink", ""),
                PendingAnimSignalCache.consume(sender, 6).stream().map(PendingAnimSignalCache.Signal::data).toList());
        assertTrue(PendingAnimSignalCache.consume(sender, 6).isEmpty());
        assertEquals("bow", PendingAnimSignalCache.consume(other, 6).getFirst().data());
    }

    @Test
    void expiresIndividualEventsEvenIfTheSenderSentMoreRecently() {
        long timeout = Duration.ofSeconds(30).toNanos();
        PendingAnimSignalCache.enqueue(sender, NetworkOpCode.CUSTOM_ANIM, "old", 0);
        PendingAnimSignalCache.enqueue(sender, NetworkOpCode.RESET_PHYSICS, "", timeout - 1);
        assertEquals(List.of(NetworkOpCode.RESET_PHYSICS),
                PendingAnimSignalCache.consume(sender, timeout).stream().map(PendingAnimSignalCache.Signal::opCode).toList());
    }

    @Test
    void forgetsSignalsOnRemovalAndDisconnect() {
        PendingAnimSignalCache.enqueue(sender, NetworkOpCode.MORPH_SYNC, "__reset__", 0);
        PendingAnimSignalCache.enqueue(other, NetworkOpCode.CUSTOM_ANIM, "bow", 0);
        PendingAnimSignalCache.remove(sender);
        assertTrue(PendingAnimSignalCache.consume(sender, 1).isEmpty());
        PendingAnimSignalCache.onDisconnect();
        assertTrue(PendingAnimSignalCache.consume(other, 1).isEmpty());
    }

    @Test
    void firstOrRepeatedModelSelectionPreservesEarlyPacketsButSwitchesRetireTheOldTargets() {
        PendingAnimSignalCache.enqueue(sender, NetworkOpCode.CUSTOM_ANIM, "wave", 0);
        PlayerModelSyncManager.onRemotePlayerModelReceived(sender, "Alice");
        PlayerModelSyncManager.onRemotePlayerModelReceived(sender, "Alice");
        assertEquals("wave", PendingAnimSignalCache.consume(sender, 1).getFirst().data());
        for (String model : List.of("Bob", UIConstants.DEFAULT_MODEL_NAME, "")) {
            PendingAnimSignalCache.enqueue(sender, NetworkOpCode.MORPH_SYNC, "preset:smile", 0);
            PlayerModelSyncManager.onRemotePlayerModelReceived(sender, model);
            assertTrue(PendingAnimSignalCache.consume(sender, 1).isEmpty());
        }
    }

    @Test
    void acceptsExistingSelectionTokensAndOnlyAssetNames() {
        assertTrue(PendingAnimSignalCache.isValid(NetworkOpCode.MORPH_SYNC, "__reset__"));
        assertTrue(PendingAnimSignalCache.isValid(NetworkOpCode.MORPH_SYNC, "preset:smile"));
        assertTrue(PendingAnimSignalCache.isValid(NetworkOpCode.MORPH_SYNC, "vpd:喜悦"));
        assertTrue(PendingAnimSignalCache.isValid(NetworkOpCode.MORPH_SYNC, "legacy"));
        assertFalse(PendingAnimSignalCache.isValid(NetworkOpCode.MORPH_SYNC, "vpd:"));
        assertFalse(PendingAnimSignalCache.isValid(NetworkOpCode.MORPH_SYNC, "vpd:../smile"));
        assertFalse(PendingAnimSignalCache.isValid(NetworkOpCode.CUSTOM_ANIM, "C:\\wave"));
        assertFalse(PendingAnimSignalCache.isValid(NetworkOpCode.CUSTOM_ANIM, "../wave"));
    }
}

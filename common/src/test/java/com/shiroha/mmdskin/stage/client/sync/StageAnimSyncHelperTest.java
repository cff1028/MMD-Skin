package com.shiroha.mmdskin.stage.client.sync;

import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class StageAnimSyncHelperTest {
    private final UUID sender = UUID.randomUUID();
    private final UUID session = UUID.randomUUID();
    private final StageDescriptor dance = new StageDescriptor("stage", List.of("dance.vmd"), null, null);

    @AfterEach
    void clear() {
        StageAnimSyncHelper.onDisconnect();
    }

    @Test
    void retriesWhenThePacketPrecedesTheEntityAndHonorsStopWhileWaiting() {
        List<UUID> lookups = new ArrayList<>();
        StageAnimSyncHelper.startStageAnim(sender, session, null, dance);
        for (int i = 0; i < 3; i++) {
            StageAnimSyncHelper.retryPending(session, id -> { lookups.add(id); return null; });
        }
        assertEquals(List.of(sender, sender, sender), lookups);
        StageAnimSyncHelper.endStageAnim(sender);
        StageAnimSyncHelper.retryPending(session, id -> fail("stop must cancel the pending start"));
    }

    @Test
    void dropsAnUnresolvedStartWhenLeavingTheSessionOrReachingTimeout() {
        StageAnimSyncHelper.startStageAnim(sender, session, null, dance);
        StageAnimSyncHelper.retryPending(UUID.randomUUID(), id -> fail("session has ended"));
        StageAnimSyncHelper.retryPending(session, id -> fail("stale start survived a session change"));
        StageAnimSyncHelper.startStageAnim(sender, session, null, dance);
        for (int i = 0; i < 100; i++) StageAnimSyncHelper.retryPending(session, id -> null);
        StageAnimSyncHelper.retryPending(session, id -> fail("start has timed out"));
    }
}

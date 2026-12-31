package com.shiroha.mmdskin.ui.spatial.backend;

import org.junit.jupiter.api.Test;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class PendingPreviewTest {
    @Test void rapidSelectionsSkipQueuedLoadsAndDisposeOnlyUnclaimedResults() {
        var work = new ArrayDeque<Runnable>();
        var released = new ArrayList<String>();
        var first = new PendingPreview<String>(work::add, cancelled -> fail("queued selection was cancelled"), released::add);
        first.cancel();
        var second = new PendingPreview<>(work::add, cancelled -> "second", released::add);
        assertNull(second.takeReady());
        while (!work.isEmpty()) work.remove().run();
        second.cancel();
        var last = new PendingPreview<>(work::add, cancelled -> "last", released::add);
        while (!work.isEmpty()) work.remove().run();
        assertEquals("last", last.takeReady());
        assertNull(last.takeReady());
        last.cancel();
        assertEquals(java.util.List.of("second"), released);
    }

    @Test void pollingAndClosingWhileNativeLoadIsBusyNeverWaitForIt() throws Exception {
        var worker = Executors.newSingleThreadExecutor();
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var reclaimed = new CompletableFuture<String>();
        try {
            var preview = new PendingPreview<>(worker, cancelled -> {
                started.countDown();
                try { if (!finish.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("blocked UI"); }
                catch (InterruptedException failure) { throw new AssertionError(failure); }
                assertTrue(cancelled.getAsBoolean());
                return "native handle";
            }, reclaimed::complete);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            assertNull(preview.takeReady());
            preview.cancel();
            finish.countDown();
            assertEquals("native handle", reclaimed.get(5, TimeUnit.SECONDS));
            assertNull(preview.takeReady());
        } finally { finish.countDown(); worker.shutdownNow(); }
    }
}

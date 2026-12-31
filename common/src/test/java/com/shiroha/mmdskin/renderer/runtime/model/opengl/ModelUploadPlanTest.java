package com.shiroha.mmdskin.renderer.runtime.model.opengl;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ModelUploadPlanTest {
    @Test void aLargeTransferAndItsFinalizerCannotRunInOneMenuFrame() {
        var plan = new ModelUploadPlan();
        int[] slices = {0};
        boolean[] finalized = {false};
        plan.add(limit -> {
            assertEquals(256 * 1024, limit);
            return ++slices[0] == 27;
        });
        plan.once(() -> finalized[0] = true);
        int frames = 0;
        do {
            int previous = slices[0];
            boolean done = plan.advanceFrame();
            assertTrue(slices[0] - previous <= 4);
            assertEquals(finalized[0], done);
            frames++;
        } while (!finalized[0]);
        assertTrue(frames >= 7);
        assertEquals(27, slices[0]);
    }
}

package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.junit.jupiter.api.Test;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class HeldItemFadeBufferTest {
    @Test void visibleAndHiddenItemsLeaveTheOriginalBufferUntouched() {
        MultiBufferSource source = type -> { throw new AssertionError("Not requested by this test"); };
        HeldItemFadeBuffer.render(source, 1, actual -> assertSame(source, actual));
        HeldItemFadeBuffer.render(source, Float.NaN, actual -> assertSame(source, actual));
        HeldItemFadeBuffer.render(source, 0, actual -> fail("Hidden item must not resolve or submit geometry"));
    }

    @Test void simultaneousFoilBaseAndSpecialConsumersStayAliveUntilTheirOrderedFlush() {
        RenderType base = type("base", DefaultVertexFormat.NEW_ENTITY);
        RenderType pattern = type("shield_pattern", DefaultVertexFormat.NEW_ENTITY);
        RenderType foil = RenderType.entityGlint();
        var order = new ArrayList<RenderType>();
        try (HeldItemFadeBuffer faded = new HeldItemFadeBuffer(.5f)) {
            // Vanilla obtains foil first, then a base consumer, and only THEN emits vertices.
            VertexConsumer glint = faded.getBuffer(foil);
            VertexConsumer item = faded.getBuffer(base);
            VertexConsumer special = faded.getBuffer(pattern);
            for (int i = 0; i < 4; i++) {
                glint.addVertex(i & 1, i >> 1, 0).setUv(.25f, .75f);
                vertex(item, i, 128);
                vertex(special, i, 255);
            }
            faded.finish((renderType, mesh) -> {
                order.add(renderType);
                assertEquals(4, mesh.drawState().vertexCount());
                assertSame(renderType.format(), mesh.drawState().format());
                if (renderType == foil) return;
                var bytes = mesh.vertexBuffer().order(ByteOrder.nativeOrder());
                int color = renderType.format().getOffset(VertexFormatElement.COLOR);
                assertEquals(200, Byte.toUnsignedInt(bytes.get(color)));
                assertEquals(80, Byte.toUnsignedInt(bytes.get(color + 1)));
                assertEquals(40, Byte.toUnsignedInt(bytes.get(color + 2)));
                assertEquals(renderType == base ? 128 : 255, Byte.toUnsignedInt(bytes.get(color + 3)),
                        "Material opacity must remain native until the completed image is faded");
                int uv = renderType.format().getOffset(VertexFormatElement.UV0);
                assertEquals(.25f, bytes.getFloat(uv));
                assertEquals(.75f, bytes.getFloat(uv + 4));
                int overlay = renderType.format().getOffset(VertexFormatElement.UV1);
                int light = renderType.format().getOffset(VertexFormatElement.UV2);
                assertEquals(3, bytes.getShort(overlay));
                assertEquals(7, bytes.getShort(overlay + 2));
                assertEquals(16, bytes.getShort(light));
                assertEquals(240, bytes.getShort(light + 2));
            }, null);
        }
        assertEquals(List.of(base, pattern, foil), order);
    }

    @Test void allVanillaFoilKindsKeepTheirPositionUvFormat() {
        for (RenderType foil : List.of(RenderType.glint(), RenderType.glintTranslucent(),
                RenderType.entityGlint(), RenderType.armorEntityGlint())) {
            assertTrue(HeldItemFadeBuffer.isGlint(foil));
            try (HeldItemFadeBuffer faded = new HeldItemFadeBuffer(.05f)) {
                var consumer = faded.getBuffer(foil);
                for (int i = 0; i < 4; i++) consumer.addVertex(i & 1, i >> 1, 0).setUv(.2f, .8f);
                faded.finish((type, mesh) -> {
                    assertSame(foil, type);
                    assertSame(foil.format(), mesh.drawState().format());
                    assertEquals(4, mesh.drawState().vertexCount());
                }, null);
            }
        }
    }

    @Test void bulkVerticesPreserveNativeTransparencyAndColorBeforeComposition() {
        RenderType base = type("native_color", DefaultVertexFormat.NEW_ENTITY);
        try (HeldItemFadeBuffer faded = new HeldItemFadeBuffer(.05f)) {
            var vertices = faded.getBuffer(base);
            for (int i = 0; i < 4; i++)
                vertices.addVertex(i & 1, i >> 1, 3, 0x40C85028, .25f, .75f, 0x00070003, 0x00F00010, 0, 1, 0);
            faded.finish((type, mesh) -> {
                int color = type.format().getOffset(VertexFormatElement.COLOR);
                var data = mesh.vertexBuffer();
                assertEquals(200, Byte.toUnsignedInt(data.get(color)));
                assertEquals(80, Byte.toUnsignedInt(data.get(color + 1)));
                assertEquals(40, Byte.toUnsignedInt(data.get(color + 2)));
                assertEquals(64, Byte.toUnsignedInt(data.get(color + 3)));
            }, null);
        }
    }

    @Test void failingDrawStillClosesTheOwnedBatchAndCannotPolluteTheCaller() {
        HeldItemFadeBuffer faded = new HeldItemFadeBuffer(.5f);
        var called = new AtomicBoolean();
        assertThrows(IllegalStateException.class, () -> {
            try (faded) {
                VertexConsumer item = faded.getBuffer(type("failure", DefaultVertexFormat.NEW_ENTITY));
                for (int i = 0; i < 4; i++) vertex(item, i, 255);
                faded.finish((type, mesh) -> { called.set(true); throw new IllegalStateException("draw failed"); }, null);
            }
        });
        assertTrue(called.get());
        assertThrows(IllegalStateException.class, () -> faded.getBuffer(RenderType.glint()));
        assertDoesNotThrow(faded::close);
    }

    @Test void worldFlushFollowsBackgroundBuffersAndDoesNotDrainForAnotherSourceOrReenter() {
        RenderType base = type("queued_item", DefaultVertexFormat.NEW_ENTITY);
        var events = new ArrayList<String>();
        try (ByteBufferBuilder worldMemory = new ByteBufferBuilder(256);
             ByteBufferBuilder privateMemory = new ByteBufferBuilder(256)) {
            var world = MultiBufferSource.immediate(worldMemory);
            var privateSource = MultiBufferSource.immediate(privateMemory);
            HeldItemFadeBuffer half = populated(base, .5f), faint = populated(base, .1f);
            HeldItemFadeBuffer.enqueueWorld(world, half);
            HeldItemFadeBuffer.enqueueWorld(world, faint);
            HeldItemFadeBuffer.flushWorld(privateSource, batch -> fail("A private UI/mirror flush must not drain world items"));
            events.add("background buffers finished");
            HeldItemFadeBuffer.flushWorld(world, batch -> {
                HeldItemFadeBuffer.flushWorld(world, duplicate -> fail("The queue must be detached before drawing"));
                batch.finish((type, mesh) -> {
                    int offset = type.format().getOffset(VertexFormatElement.COLOR) + 3;
                    events.add("item alpha " + Byte.toUnsignedInt(mesh.vertexBuffer().get(offset)));
                }, null);
            });
            HeldItemFadeBuffer.flushWorld(world, duplicate -> fail("A second endBatch cannot repeat the draw"));
            assertEquals(List.of("background buffers finished", "item alpha 255", "item alpha 255"), events);
            assertThrows(IllegalStateException.class, () -> half.getBuffer(base));
            assertThrows(IllegalStateException.class, () -> faint.getBuffer(base));
        } finally {
            HeldItemFadeBuffer.discardWorld();
        }
    }

    @Test void failedWorldDrawReleasesEveryBatchIncludingThoseNotYetDrawn() {
        RenderType base = type("queued_failure", DefaultVertexFormat.NEW_ENTITY);
        try (ByteBufferBuilder memory = new ByteBufferBuilder(256)) {
            var world = MultiBufferSource.immediate(memory);
            HeldItemFadeBuffer first = populated(base, .5f), second = populated(base, .25f);
            HeldItemFadeBuffer.enqueueWorld(world, first);
            HeldItemFadeBuffer.enqueueWorld(world, second);
            assertThrows(IllegalStateException.class, () -> HeldItemFadeBuffer.flushWorld(world,
                    batch -> batch.finish((type, mesh) -> { throw new IllegalStateException("GPU draw failed"); }, null)));
            assertThrows(IllegalStateException.class, () -> first.getBuffer(base));
            assertThrows(IllegalStateException.class, () -> second.getBuffer(base));
            HeldItemFadeBuffer.flushWorld(world, batch -> fail("Failed draws cannot leak to another eye"));
        } finally {
            HeldItemFadeBuffer.discardWorld();
        }
    }

    @Test void newFrameDiscardReleasesAbortedQueuesWithoutDrawing() {
        RenderType base = type("aborted_frame", DefaultVertexFormat.NEW_ENTITY);
        try (ByteBufferBuilder memory = new ByteBufferBuilder(256)) {
            var world = MultiBufferSource.immediate(memory);
            HeldItemFadeBuffer batch = populated(base, .5f);
            HeldItemFadeBuffer.enqueueWorld(world, batch);
            HeldItemFadeBuffer.discardWorld();
            assertThrows(IllegalStateException.class, () -> batch.getBuffer(base));
            HeldItemFadeBuffer.flushWorld(world, stale -> fail("Aborted geometry must not enter the next frame"));
            assertDoesNotThrow(HeldItemFadeBuffer::discardWorld);
        } finally {
            HeldItemFadeBuffer.discardWorld();
        }
    }

    @Test void worldPassFlushUsesCapturedSourcesEvenAfterTheActiveSourceChanges() {
        RenderType base = type("iris_override", DefaultVertexFormat.NEW_ENTITY);
        try (ByteBufferBuilder memoryA = new ByteBufferBuilder(256);
             ByteBufferBuilder memoryB = new ByteBufferBuilder(256)) {
            var sourceA = MultiBufferSource.immediate(memoryA);
            var sourceB = MultiBufferSource.immediate(memoryB);
            HeldItemFadeBuffer batch = populated(base, .5f);
            HeldItemFadeBuffer.enqueueWorld(sourceA, batch);
            HeldItemFadeBuffer.flushWorld(sourceB, wrong -> fail("Source B did not own the queued vertices"));
            var drawn = new ArrayList<HeldItemFadeBuffer>();
            HeldItemFadeBuffer.flushWorldPass(drawn::add);
            assertEquals(List.of(batch), drawn);
            HeldItemFadeBuffer.flushWorld(sourceA, duplicate -> fail("The base hook must not draw a second time"));
            HeldItemFadeBuffer.flushWorldPass(duplicate -> fail("The world-end fallback must be idempotent"));
            assertThrows(IllegalStateException.class, () -> batch.getBuffer(base));
        } finally {
            HeldItemFadeBuffer.discardWorld();
        }
    }

    @Test void worldPassFailureClosesPendingBatchesFromAllCapturedSources() {
        RenderType base = type("iris_pass_failure", DefaultVertexFormat.NEW_ENTITY);
        try (ByteBufferBuilder memoryA = new ByteBufferBuilder(256);
             ByteBufferBuilder memoryB = new ByteBufferBuilder(256)) {
            HeldItemFadeBuffer first = populated(base, .5f), second = populated(base, .5f);
            HeldItemFadeBuffer.enqueueWorld(MultiBufferSource.immediate(memoryA), first);
            HeldItemFadeBuffer.enqueueWorld(MultiBufferSource.immediate(memoryB), second);
            assertThrows(IllegalStateException.class, () -> HeldItemFadeBuffer.flushWorldPass(batch -> {
                throw new IllegalStateException("draw failed");
            }));
            assertThrows(IllegalStateException.class, () -> first.getBuffer(base));
            assertThrows(IllegalStateException.class, () -> second.getBuffer(base));
            HeldItemFadeBuffer.flushWorldPass(batch -> fail("Failed batches cannot enter the next eye"));
        } finally {
            HeldItemFadeBuffer.discardWorld();
        }
    }

    private static HeldItemFadeBuffer populated(RenderType type, float alpha) {
        HeldItemFadeBuffer batch = new HeldItemFadeBuffer(alpha);
        VertexConsumer consumer = batch.getBuffer(type);
        for (int i = 0; i < 4; i++) vertex(consumer, i, 255);
        return batch;
    }

    static RenderType type(String name, VertexFormat format) {
        return new RenderType(name, format, VertexFormat.Mode.QUADS, 256, false, false, () -> {}, () -> {}) {};
    }

    private static void vertex(VertexConsumer consumer, int i, int alpha) {
        consumer.addVertex(i & 1, i >> 1, 0).setColor(200, 80, 40, alpha)
                .setUv(.25f, .75f).setUv1(3, 7).setUv2(16, 240).setNormal(0, 1, 0);
    }

}

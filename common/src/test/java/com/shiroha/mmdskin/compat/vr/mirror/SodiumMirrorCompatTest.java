package com.shiroha.mmdskin.compat.vr.mirror;

import net.minecraft.world.phys.Vec3;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SodiumMirrorCompatTest {
    @Test void acceptingWholeRegionsPreservesEveryExpandedSectionTest() {
        Vec3 eye = new Vec3(64, 32, 0);
        var frustum = new Frustum(new Matrix4f(), new Matrix4f().perspective(1.5f, 1.7f, .05f, 1024));
        frustum.prepare(eye.x, eye.y, eye.z);
        int accepted = 0;
        for (int x = -384; x <= 384; x += 128) for (int z = -640; z <= 0; z += 128) {
            if (!SodiumMirrorCompat.regionInside(eye, frustum, 512, x, 0, z)) continue;
            accepted++;
            for (int px = x; px < x + 128; px += 16) for (int py = 0; py < 64; py += 16)
                for (int pz = z; pz < z + 128; pz += 16) {
                    assertTrue(SodiumMirrorCompat.withinDistance(eye, px, py, pz, 512));
                    assertTrue(frustum.isVisible(new AABB(px, py, pz, px + 16, py + 16, pz + 16).inflate(1.125)));
                }
        }
        assertTrue(accepted > 0);
        var custom = new Frustum(frustum) {};
        assertFalse(SodiumMirrorCompat.regionInside(eye, custom, 512, 0, 0, -256));
    }
    @Test void regionDistanceNeverRejectsASectionThatTheFlatCollectorWouldDraw() {
        for (var eye : new Vec3[]{new Vec3(-260, -48, 9), new Vec3(-64, 23, -84), new Vec3(1, -1, 128)}) {
            for (int rx = -2; rx <= 1; rx++) for (int ry = -1; ry <= 1; ry++) for (int rz = -1; rz <= 1; rz++) {
                int x = rx * 128, y = ry * 64, z = rz * 128;
                if (SodiumMirrorCompat.withinDistance(eye, x, y, z, 128, 64, 128, 96)) continue;
                for (int dx = 0; dx < 128; dx += 16) for (int dy = 0; dy < 64; dy += 16)
                    for (int dz = 0; dz < 128; dz += 16)
                        assertFalse(SodiumMirrorCompat.withinDistance(eye, x + dx, y + dy, z + dz, 96));
            }
        }
    }

    @Test void absentSodiumLeavesVanillaPathUsableWithoutCreatingAMinecraftClient() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer"));
        assertDoesNotThrow(() -> {
            try (var ignored = SodiumMirrorCompat.begin()) {
                assertFalse(SodiumMirrorCompat.prepare(null, null));
            }
            SodiumMirrorCompat.queueMissing(null);
            SodiumMirrorCompat.clearPending();
        });
    }

    @Test void reflectedSectionDistanceUsesItsBoundsInsteadOfOnlyTheSectionOrigin() {
        Vec3 eye = new Vec3(8, 8, 8);
        assertTrue(SodiumMirrorCompat.withinDistance(eye, 0, 0, 0, 16));
        assertTrue(SodiumMirrorCompat.withinDistance(eye, -16, 0, 0, 16));
        assertTrue(SodiumMirrorCompat.withinDistance(eye, 16, 0, 0, 16));
        assertFalse(SodiumMirrorCompat.withinDistance(eye, 32, 0, 0, 16));
        assertFalse(SodiumMirrorCompat.withinDistance(eye, 0, 32, 0, 16));
        assertFalse(SodiumMirrorCompat.withinDistance(eye, 0, 0, 32, 16));
    }
}

package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.ui.spatial.lumen.model.WorkbenchCamera;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.FloatBuffer;
import java.util.BitSet;

import static org.junit.jupiter.api.Assertions.*;

class AvatarPreviewBoundsTest {
    private final AvatarPreviewBounds model = new AvatarPreviewBounds(new Vector3f(3, 11, -1), new Vector3f(14, 9, 2));

    @Test void libraryOrbitFitsTheWholeModelWithoutZoomingAsItTurns() {
        float scale = model.orbit(0,248,360).getScale(new Vector3f()).x;
        for (int yaw = 0; yaw < 360; yaw += 15) {
            var view = model.orbit(yaw,248,360);
            assertEquals(scale,view.getScale(new Vector3f()).x,.0001f);
            for (int x : new int[]{-1,1}) for (int y : new int[]{-1,1}) for (int z : new int[]{-1,1}) {
                var corner = new Vector3f(model.halfSize()).mul(x,y,z).add(model.center());
                view.transformPosition(corner);
                assertTrue(corner.x>0 && corner.x<248 && corner.y>0 && corner.y<360);
            }
        }
    }

    @Test void measuresVisibleVerticesFromHeadToFeetIncludingWideAccessories() {
        var positions = FloatBuffer.wrap(new float[]{-11, 2, -3, 17, 20, 1, 1, 8, 0, 5000, 5000, 5000});
        var drawn = new BitSet();
        drawn.set(0, 3);
        var bounds = AvatarPreviewBounds.measure(positions, drawn);
        assertEquals(model, bounds);
    }

    @Test void defaultZoomFitsEveryCornerWhenTurnedOrTilted() {
        for (int yaw : new int[]{-28, 0, 90, 150}) for (int pitch : new int[]{-80, 0, 14, 80}) {
            var view = model.view(new WorkbenchCamera(yaw, pitch, 1, 0, 0));
            for (int x : new int[]{-1,1}) for (int y : new int[]{-1,1}) for (int z : new int[]{-1,1}) {
                Vector3f corner = new Vector3f(model.halfSize()).mul(x,y,z).add(model.center());
                view.transformPosition(corner);
                assertTrue(corner.x > 0 && corner.x < WorkbenchCamera.WIDTH);
                assertTrue(corner.y > 0 && corner.y < WorkbenchCamera.HEIGHT);
            }
        }
    }

    @Test void panFollowsThePointerInScreenPixelsEvenAfterZoomAndOrbit() {
        for (float zoom : new float[]{.4f, 1, 4, 8}) {
            Vector3f grip = new Vector3f(-4, 7, 1);
            Vector3f before = model.view(new WorkbenchCamera(63, 21, zoom, 0, 0)).transformPosition(new Vector3f(grip));
            Vector3f after = model.view(new WorkbenchCamera(63, 21, zoom, 32, 20)).transformPosition(new Vector3f(grip));
            assertEquals(32, after.x-before.x, .001);
            assertEquals(-20, after.y-before.y, .001);
        }
    }

    @Test void editingGripScaleOrOffsetDoesNotReframeTheAvatar() {
        var view = model.view(new WorkbenchCamera(0, 0, 1, 0, 0));
        Vector3f grip = view.transformPosition(1, 4, 0, new Vector3f());
        Vector3f tip = view.transformPosition(3, 4, 0, new Vector3f());
        Vector3f scaled = view.transformPosition(5, 4, 0, new Vector3f());
        assertEquals(2 * grip.distance(tip), grip.distance(scaled), .001);
        assertNotEquals(grip, view.transformPosition(1, 6, 0, new Vector3f()));
    }
}

package com.shiroha.mmdskin.ui.spatial.lumen.render;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TPoseArtTest {
    @Test void suppliedSvgKeepsBezierDetailsAndTransparentFaceCutout() throws Exception {
        try (var input = TPoseArt.class.getResourceAsStream("/assets/mmdskin/lumen/art/vr-tpose.svg")) {
            assertNotNull(input);
            var artwork = TPoseArt.parse(input);
            assertEquals(1563.78263f, artwork.width(), .001f);
            assertEquals(699.21533f, artwork.height(), .001f);
            assertEquals(4, artwork.contours().size());
            assertEquals(1, artwork.contours().stream().filter(TPoseArt.Contour::hole).count());
            assertTrue(artwork.contours().stream().mapToInt(c -> c.segments().size()).sum() > 200);
            float minX = Float.POSITIVE_INFINITY, maxX = Float.NEGATIVE_INFINITY;
            for (var contour : artwork.contours()) for (var segment : contour.segments()) {
                assertEquals(6, segment.points().length, "Preserve the original cubic curves");
                for (int i = 0; i < segment.points().length; i++) {
                    float value = segment.points()[i] + (i % 2 == 0 ? artwork.dx() : artwork.dy());
                    assertTrue(Float.isFinite(value));
                    if (i % 2 == 0) { minX = Math.min(minX, value); maxX = Math.max(maxX, value); }
                }
            }
            assertTrue(minX < 8 && maxX > artwork.width() - 8, "Both outstretched hands must survive conversion");
        }
    }
}

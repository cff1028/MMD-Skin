package com.shiroha.mmdskin.compat.vr;

/** Finds real connected water surfaces, including partial flowing-water cells. */
final class DesktopWaterSurface {
    @FunctionalInterface
    interface WaterCells {
        /** Fluid height within this block, or NaN for a dry/unavailable cell. */
        double height(int x, int y, int z);
    }

    private DesktopWaterSurface() {}

    static double sample(WaterCells cells, double x, double feetY, double z,
                         double width, double height, int minY, int maxY) {
        if (!Double.isFinite(x) || !Double.isFinite(feetY) || !Double.isFinite(z)
                || !Double.isFinite(width) || !Double.isFinite(height) || width <= 0 || height <= 0) {
            return Double.NaN;
        }
        double radius = width * .4;
        double[][] offsets = {{0, 0}, {-radius, 0}, {radius, 0}, {0, -radius}, {0, radius}};
        double surface = Double.NaN;
        for (double[] offset : offsets) {
            double candidate = column(cells, (int) Math.floor(x + offset[0]),
                    (int) Math.floor(z + offset[1]), feetY, height, minY, maxY);
            // At a flowing edge, use the lower contacted surface so an arm cannot
            // be placed above the lower part of the water it is supposed to touch.
            if (Double.isFinite(candidate) && (!Double.isFinite(surface) || candidate < surface)) {
                surface = candidate;
            }
        }
        return surface;
    }

    private static double column(WaterCells cells, int x, int z, double feetY,
                                 double bodyHeight, int minY, int maxY) {
        int bottom = Math.max(minY, (int) Math.floor(feetY - .05));
        int top = Math.min(maxY, (int) Math.floor(feetY + bodyHeight));
        for (int y = bottom; y <= top; y++) {
            double fluid = cells.height(x, y, z);
            if (!wet(fluid) || y + fluid <= feetY - .05 || y >= feetY + bodyHeight) continue;
            // Follow this water column rather than treating the top of the
            // player's current block as the surface when fully submerged.
            while (y < maxY) {
                double above = cells.height(x, y + 1, z);
                if (!wet(above)) break;
                y++;
                fluid = above;
            }
            return y + Math.min(1, fluid);
        }
        return Double.NaN;
    }

    private static boolean wet(double height) { return Double.isFinite(height) && height > 0; }
}

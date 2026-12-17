package com.aaris.quran;

/** North-up orthographic projection of the LRO albedo map. No Android or clock dependencies. */
final class MoonDisc {
    static final int SIZE = 192;
    private static final double RADIUS = (SIZE - 1) * .5;
    private final byte[] albedo = new byte[SIZE * SIZE];

    MoonDisc(int[] map, int width, int height) {
        for (int row = 0; row < SIZE; row++) {
            double y = (row - RADIUS) / RADIUS;
            double halfWidth = Math.sqrt(1 - y * y);
            int v = (int) Math.round((.5 + Math.asin(y) / Math.PI) * (height - 1));
            for (int col = 0; col < SIZE; col++) {
                double x = (col - RADIUS) / RADIUS;
                if (Math.abs(x) > halfWidth) continue;
                int u = (int) Math.round((.5 + Math.asin(x / halfWidth) / (2 * Math.PI)) * (width - 1));
                albedo[row * SIZE + col] = (byte) map[v * width + u];
            }
        }
    }

    int[] light(double phase) {
        int[] pixels = new int[SIZE * SIZE];
        double sx = Math.sin(phase), sz = -Math.cos(phase);
        for (int row = 0; row < SIZE; row++) {
            double y = (row - RADIUS) / RADIUS;
            for (int col = 0; col < SIZE; col++) {
                double x = (col - RADIUS) / RADIUS;
                double zz = 1 - x * x - y * y;
                if (zz <= 0) continue;
                double z = Math.sqrt(zz);
                // Dot product with the Sun direction gives the curved terminator.
                // Soft earthshine keeps some terrain visible on the dark limb.
                double incident = Math.max(0, x * sx + z * sz);
                // A lunar surface scatters light back toward the viewer. Preserve
                // the crescent along the limb instead of blackening it like a matte sphere.
                double light = Math.sqrt(incident * (.42 + 1.16 / (z + incident)));
                int index = row * SIZE + col;
                double reflectance = Math.max(30, (albedo[index] & 255) * 1.33 - 48);
                int tone = (int) (reflectance * (.16 + .16 * z + .79 * light));
                int alpha = (int) (255 * Math.min(1, zz * RADIUS * .5));
                pixels[index] = (alpha << 24) | (Math.min(255, tone + 3) << 16)
                        | (Math.min(255, tone + 9) << 8) | Math.min(255, tone + 19);
            }
        }
        return pixels;
    }
}

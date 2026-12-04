package io.github.atlas.engine.render.pipeline;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BackdropBlurRendererTest {
    @Test
    void finiteKernelIsSymmetricAndNormalized() {
        var kernel = BackdropBlurRenderer.Gaussian.create(2d, 100);
        assertEquals(6, kernel.radius());
        assertEquals(0f, kernel.tail());
        double sum = 1d;
        for (int i = 1; i <= 6; i++) sum += 2d * Math.exp(-i * i / 8d);
        assertEquals(1d, sum * kernel.normalization(), 1e-7d);
        assertEquals(Math.expm1(-1d / 8d), kernel.ratioDelta(), 1e-8d);
        assertEquals(Math.expm1(-1d / 4d), kernel.stepDelta(), 1e-8d);
    }

    @Test
    void largeKernelCombinesClampedTailsWithoutLosingTheirWeight() {
        double sigma = 300d;
        var kernel = BackdropBlurRenderer.Gaussian.create(sigma, 64);
        assertEquals(64, kernel.radius());
        double total = 1d;
        double retained = 0d;
        for (int i = 1; i <= 900; i++) {
            double weight = Math.exp(-i * i / (2d * sigma * sigma));
            total += 2d * weight;
            if (i <= 64) retained += weight;
        }
        assertEquals(1d / total, kernel.normalization(), 1e-9d);
        assertEquals(((total - 1d) * 0.5d - retained) / total, kernel.tail(), 3e-8d);
        assertEquals(1d, (1d + 2d * retained) * kernel.normalization() + 2d * kernel.tail(), 1e-7d);
    }

    @Test
    void enormousRadiusStillHasBoundedWorkAndNormalizedClampedEdges() {
        var kernel = BackdropBlurRenderer.Gaussian.create(1e40d, 64);
        assertEquals(64, kernel.radius());
        assertTrue(Float.isFinite(kernel.normalization()));
        assertEquals(0.5f, kernel.tail());
        assertEquals(1d, 129d * kernel.normalization() + 2d * kernel.tail(), 1e-7d);
    }

    @Test
    void rotatedBoundsIncludeFullPixelSupportAndUseNativeFramebufferY() {
        Matrix4f pose = new Matrix4f().translation(80f, 20f, 0f)
                .m00(0f).m01(1f).m10(-1f).m11(0f);
        var bounds = BackdropBlurRenderer.bounds(200, 100, 100f, 50f, pose,
                0f, 0f, 10f, 20f, 4f);
        assertNotNull(bounds);
        assertEquals(107, bounds.x());
        assertEquals(27, bounds.y());
        assertEquals(66, bounds.width());
        assertEquals(46, bounds.height());
        assertEquals(4d, bounds.sigmaX());
        assertEquals(4d, bounds.sigmaY());
    }

    @Test
    void screenEdgesClampPaddingAndPoseDoesNotScaleScreenSpaceSigma() {
        var bounds = BackdropBlurRenderer.bounds(200, 100, 100f, 50f,
                new Matrix4f().scaling(2f), 0f, 0f, 10f, 10f, 4f);
        assertNotNull(bounds);
        assertEquals(0, bounds.x());
        assertEquals(47, bounds.y());
        assertEquals(53, bounds.width());
        assertEquals(53, bounds.height());
        assertEquals(4d, bounds.sigmaX());
        assertEquals(4d, bounds.sigmaY());
    }

    @Test
    void invisibleOrDisabledBlurDoesNotProduceAnActiveCrop() {
        Matrix4f pose = new Matrix4f();
        assertNull(BackdropBlurRenderer.bounds(200, 100, 100f, 50f, pose,
                110f, 0f, 120f, 10f, 100f));
        assertNull(BackdropBlurRenderer.bounds(200, 100, 100f, 50f, pose,
                0f, 0f, 0f, 10f, 4f));
        assertNull(BackdropBlurRenderer.bounds(200, 100, 100f, 50f, pose,
                0f, 0f, 10f, 10f, 0f));
    }
}

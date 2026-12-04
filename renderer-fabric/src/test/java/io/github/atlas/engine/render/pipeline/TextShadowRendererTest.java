package io.github.atlas.engine.render.pipeline;

import io.github.atlas.engine.render.api.ShadowSpec;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TextShadowRendererTest {
    private static final ShadowSpec SHADOW = ShadowSpec.dropShadow(1f, 2f, 4f, 0x80000000);

    @Test
    void downscaleAndTranslationReuseNativeDensityAndLocalBlurKey() {
        var nativeSize = prepare(new Matrix4f(), 2f, 2f, 4096);
        for (float scale : new float[]{0.5f, 0.625f, 0.8f, 1f}) {
            var animated = prepare(new Matrix4f().translation(230f, 70f, 0f)
                    .scale(scale, scale, 1f), 2f, 2f, 4096);
            assertEquals(nativeSize, animated);
        }
        assertEquals(2f, nativeSize.scaleX());
        assertEquals(2f, nativeSize.scaleY());
        assertEquals(4f, nativeSize.sigmaX());
        assertEquals(4f, nativeSize.sigmaY());
    }

    @Test
    void nativeFloorIsConservativeAcrossUnequalFramebufferAxesAndRotation() {
        var nativeSize = prepare(new Matrix4f(), 2f, 3f, 4096);
        var rotated = prepare(new Matrix4f().rotateZ(0.7f).scale(0.5f, 0.5f, 1f), 2f, 3f, 4096);
        assertEquals(nativeSize, rotated);
        assertEquals(3f, rotated.scaleX());
        assertEquals(3f, rotated.scaleY());
    }

    @Test
    void upscaleRetainsRasterQualityAndDeviceLimitsStillBoundAttachments() {
        var enlarged = prepare(new Matrix4f().scaling(2f, 2f, 1f), 2f, 3f, 4096);
        assertEquals(4f, enlarged.scaleX());
        assertEquals(6f, enlarged.scaleY());
        assertEquals(8f, enlarged.sigmaX());
        assertEquals(12f, enlarged.sigmaY());
        var limited = prepare(new Matrix4f().scaling(100f), 2f, 3f, 64);
        assertTrue(limited.width() <= 64);
        assertTrue(limited.height() <= 64);
        assertTrue(limited.width() > 0);
        assertTrue(limited.height() > 0);
    }

    @Test
    void coverageKeysIgnoreFaceStyleButRejectChangedGlyphGeometry() {
        var prepared = prepare(new Matrix4f(), 2f, 2f, 4096);
        var original = source(0xFFFFFFFF);
        Object atlas = new Object();
        var key = new TextShadowRenderer.CoverageKey(atlas, 1L, prepared, List.of(original), 20);
        var recolored = source(0x00123456);
        assertTrue(key.matches(List.of(recolored)));
        recolored.cpuVertices.putFloat(12, 0.75f);
        assertFalse(key.matches(List.of(recolored)));
        var moved = source(0xFFFFFFFF);
        moved.cpuVertices.putFloat(0, 1f);
        assertFalse(key.matches(List.of(moved)));
    }

    private static TextShadowRenderer.Prepared prepare(Matrix4f pose, float x, float y, int maxSize) {
        return TextShadowRenderer.prepare(10f, 20f, 110f, 36f, pose, SHADOW, x, y, maxSize);
    }

    private static BatchManager.TextSource source(int color) {
        var source = new BatchManager.TextSource(null, 0);
        source.byteLength = 4 * 24;
        source.quadCount = 1;
        source.cpuVertices = ByteBuffer.allocate(source.byteLength);
        for (int i = 0; i < 4; i++) {
            source.cpuVertices.putFloat(i % 2 * 10f).putFloat(i / 2 * 10f).putFloat(0f);
            source.cpuVertices.putFloat(i % 2).putFloat(i / 2).putInt(color);
        }
        source.cpuVertices.flip();
        return source;
    }
}

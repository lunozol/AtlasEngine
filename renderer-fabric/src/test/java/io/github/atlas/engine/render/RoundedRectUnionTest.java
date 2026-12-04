package io.github.atlas.engine.render;

import io.github.atlas.engine.render.api.RoundedRectUnion;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class RoundedRectUnionTest {
    @Test
    void settledEndpointRetainsExactStaticGeometryAndFastPath() throws Exception {
        float[] widths = {80f, 60f, 59f};
        try (var original = RoundedRectUnion.rightAlignedRows(100f, 10f, 20f, 6f, widths);
             var animated = RoundedRectUnion.animatedRightAlignedRows(100f, 10f, 20f, 6f,
                     widths, new float[]{1f, 1f, 1f}, new float[]{1f, 1f, 1f}, new float[]{20f, 40f, 60f})) {
            assertNotNull(animated);
            assertFalse(animated.hasOpacity());
            assertEquals(bytes(original, "data"), bytes(animated, "data"));
            assertEquals(original.left(), animated.left());
            assertEquals(original.top(), animated.top());
            assertEquals(original.right(), animated.right());
            assertEquals(original.bottom(), animated.bottom());
        }
    }

    @Test
    void concavePatchScalesAndFadesWithItsLowerRow() throws Exception {
        try (var shape = rows(new float[]{1f, 0.5f}, new float[]{0.8f, 0.25f})) {
            assertTrue(shape.hasOpacity());
            var geometry = bytes(shape, "data").asFloatBuffer();
            float[] actual = new float[geometry.remaining()];
            geometry.get(actual);
            assertArrayEquals(new float[]{
                    60f, 20f, 40f, 10f, 6f, 0f, 6f, 6f,
                    68.5f, 36.5f, 1.5f, 1.5f, 0f, 0f, -3f, 0f,
                    85f, 40f, 15f, 5f, 0f, 3f, 0f, 3f
            }, actual);
            var opacity = bytes(shape, "opacityData").asFloatBuffer();
            assertEquals(0.8f, opacity.get());
            assertEquals(1f, opacity.get());
            assertEquals(0.25f, opacity.get());
            assertEquals(0.5f, opacity.get());
            assertEquals(0.25f, opacity.get());
            assertEquals(0.5f, opacity.get());
            assertFalse(opacity.hasRemaining());
        }
    }

    @Test
    void invisibleLowerRowCannotLeaveAnOccludingConcavePatch() throws Exception {
        try (var shape = rows(new float[]{1f, 0f}, new float[]{1f, 0f})) {
            assertEquals(8 * Float.BYTES, bytes(shape, "data").remaining());
            assertEquals(20f, shape.left());
            assertEquals(30f, shape.bottom());
        }
        assertNull(rows(new float[]{1f, 0.5f}, new float[]{0f, 0f}));
        assertNull(rows(new float[]{0f, 0f}, new float[]{1f, 1f}));
        assertNull(RoundedRectUnion.animatedRightAlignedRows(0f, 0f, 20f, 6f,
                new float[0], new float[0], new float[0], new float[0]));
    }

    @Test
    void visibleLowerRowRetainsItsPatchEvenWhenUpperRowIsInvisible() throws Exception {
        try (var shape = rows(new float[]{1f, 0.5f}, new float[]{0f, Float.MIN_VALUE})) {
            assertEquals(16 * Float.BYTES, bytes(shape, "data").remaining());
            assertEquals(67f, shape.left());
            assertEquals(35f, shape.top());
            var opacity = bytes(shape, "opacityData").asFloatBuffer();
            assertEquals(Float.MIN_VALUE, opacity.get());
            assertEquals(0.5f, opacity.get());
            assertEquals(Float.MIN_VALUE, opacity.get());
            assertEquals(0.5f, opacity.get());
        }
    }

    @Test
    void originalWidthOrderIsPreservedEvenWhenScaledWidthsCross() throws Exception {
        float[] widths = {80f, 60f};
        float[] scales = {0.5f, 1f};
        float[] opacities = {1f, 1f};
        try (var shape = RoundedRectUnion.animatedRightAlignedRows(100f, 10f, 20f, 6f,
                widths, scales, opacities, new float[]{20f, 40f})) {
            widths[0] = 1f;
            scales[1] = 0.1f;
            opacities[1] = 0f;
            var geometry = bytes(shape, "data").asFloatBuffer();
            assertEquals(20f, geometry.get(2));
            assertEquals(30f, geometry.get(18));
            assertEquals(100f, shape.right());
            assertEquals(1f, bytes(shape, "opacityData").asFloatBuffer().get(4));
        }
    }

    @Test
    void compressedCentersCloseGapsAndMoveLowerRowFilletsTogether() throws Exception {
        try (var shape = RoundedRectUnion.animatedRightAlignedRows(100f, 10f, 20f, 6f,
                new float[]{80f, 60f, 40f}, new float[]{1f, 0.75f, 1f},
                new float[]{1f, 0.5f, 1f}, new float[]{20f, 35f, 50f})) {
            var geometry = bytes(shape, "data").asFloatBuffer();
            assertEquals(20f, geometry.get(1));
            assertEquals(35f, geometry.get(17));
            assertEquals(50f, geometry.get(33));
            assertEquals(43f, geometry.get(25)); // The final fillet follows its lower row.
            assertTrue(geometry.get(17) + geometry.get(19) >= geometry.get(33) - geometry.get(35));
            assertEquals(60f, shape.bottom());
        }
    }

    @Test
    void zeroHeightMiddleRowDoesNotLeaveAPlaceInTheUnion() throws Exception {
        try (var shape = RoundedRectUnion.animatedRightAlignedRows(100f, 10f, 20f, 6f,
                new float[]{80f, 60f, 40f}, new float[]{1f, 0f, 1f},
                new float[]{1f, 1f, 1f}, new float[]{20f, 30f, 40f})) {
            var geometry = bytes(shape, "data").asFloatBuffer();
            assertEquals(40f, geometry.get(17));
            assertEquals(30f, geometry.get(17) - geometry.get(19));
            assertEquals(50f, shape.bottom());
        }
    }

    @Test
    void rejectsInvalidAlphaAndScaleEvenOnInvisibleRows() {
        for (float alpha : new float[]{-0.01f, 1.01f, Float.NaN, Float.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,
                    () -> rows(new float[]{1f, 0.5f}, new float[]{0f, alpha}));
        }
        for (float scale : new float[]{-1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class,
                    () -> rows(new float[]{1f, scale}, new float[]{0f, 0f}));
        }
    }

    private static RoundedRectUnion rows(float[] scales, float[] opacities) {
        return RoundedRectUnion.animatedRightAlignedRows(100f, 10f, 20f, 6f,
                new float[]{80f, 60f}, scales, opacities, new float[]{20f, 40f});
    }

    // Inspect the actual packed primitives without requiring a native graphics device.
    private static ByteBuffer bytes(RoundedRectUnion shape, String name) throws Exception {
        var field = RoundedRectUnion.class.getDeclaredField(name);
        field.setAccessible(true);
        return ((ByteBuffer) field.get(shape)).asReadOnlyBuffer().order(ByteOrder.nativeOrder());
    }
}

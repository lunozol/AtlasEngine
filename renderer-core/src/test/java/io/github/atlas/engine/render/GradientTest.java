package io.github.atlas.engine.render;

import io.github.atlas.engine.render.api.Gradient;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.*;

class GradientTest {
    private static final float EPSILON = 0.00001f;

    @Test
    void cardinalDirectionsUseLocalGuiCoordinates() {
        ByteBuffer right = bytes(Gradient.linear(0, -1, -1).paint(10, 20, 80, 40));
        assertEquals(0, parameter(right, 10, 30), EPSILON);
        assertEquals(1, parameter(right, 90, 30), EPSILON);
        ByteBuffer down = bytes(Gradient.linear(90, -1, -1).paint(10, 20, 80, 40));
        assertEquals(0, parameter(down, 40, 20), EPSILON);
        assertEquals(1, parameter(down, 40, 60), EPSILON);
        ByteBuffer left = bytes(Gradient.linear(180, -1, -1).paint(10, 20, 80, 40));
        assertEquals(1, parameter(left, 10, 30), EPSILON);
        assertEquals(0, parameter(left, 90, 30), EPSILON);
        ByteBuffer up = bytes(Gradient.linear(-90, -1, -1).paint(10, 20, 80, 40));
        assertEquals(1, parameter(up, 40, 20), EPSILON);
        assertEquals(0, parameter(up, 40, 60), EPSILON);
    }

    @Test
    void arbitraryAngleFitsProjectedCornersAndIsContinuousAcrossTheBox() {
        ByteBuffer paint = bytes(Gradient.linear(30, -1, -1).paint(-8, 12, 120, 24));
        assertEquals(0, parameter(paint, -8, 12), EPSILON);
        assertEquals(1, parameter(paint, 112, 36), EPSILON);
        assertEquals(0.5f, parameter(paint, 52, 24), EPSILON);
        assertEquals((float) Math.tan(Math.toRadians(30)), paint.getFloat(36) / paint.getFloat(32), EPSILON);
        assertEquals(parameter(paint, 40, 20), parameter(paint, 41, 20)
                - paint.getFloat(32), EPSILON);
    }

    @Test
    void transparentEndpointCannotIntroduceAColourFringe() {
        ByteBuffer paint = bytes(Gradient.linear(0, 0x00FF0000, 0x800000FF).paint(0, 0, 10, 10));
        for (int offset = 0; offset < 16; offset += 4) assertEquals(0f, paint.getFloat(offset));
        float midpointAlpha = paint.getFloat(28) * 0.5f;
        float midpointBlue = paint.getFloat(24) * 0.5f;
        assertEquals(64f / 255f, midpointAlpha, EPSILON);
        assertEquals(1f, midpointBlue / midpointAlpha, EPSILON);
        assertEquals(0f, paint.getFloat(16));
        ByteBuffer encoded = bytes(Gradient.linear(0, 0x80804020, -1).paint(0, 0, 1, 1));
        assertEquals((128f / 255f) * (128f / 255f), encoded.getFloat(0), EPSILON);
    }

    @Test
    void degenerateProjectedBoundsUseTheStartColour() {
        ByteBuffer line = bytes(Gradient.linear(0, -1, -1).paint(20, 30, 0, 10));
        assertEquals(0f, parameter(line, 20, 35));
        ByteBuffer point = bytes(Gradient.linear(37, -1, -1).paint(20, 30, 0, 0));
        assertEquals(0, parameter(point, 20, 30));
    }

    @Test
    void equivalentTurnsSharePaintButDifferentBoundsDoNot() {
        Gradient gradient = Gradient.linear(-330, -1, 0);
        assertEquals(gradient, Gradient.linear(30, -1, 0));
        assertEquals(gradient.paint(1, 2, 3, 4), Gradient.linear(390, -1, 0).paint(1, 2, 3, 4));
        assertNotEquals(gradient.paint(1, 2, 3, 4), gradient.paint(2, 2, 3, 4));
        assertFalse(Gradient.linear(0, 0x00FF0000, 0x000000FF).isVisible());
        assertThrows(IllegalArgumentException.class, () -> Gradient.linear(Float.NaN, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> gradient.paint(0, 0, -1, 1));
    }

    private static ByteBuffer bytes(Gradient.Paint paint) {
        ByteBuffer buffer = ByteBuffer.allocate(48).order(ByteOrder.nativeOrder());
        paint.write(buffer);
        return buffer;
    }

    private static float parameter(ByteBuffer paint, float x, float y) {
        return x * paint.getFloat(32) + y * paint.getFloat(36) + paint.getFloat(40);
    }
}

package io.github.atlas.engine.render.pipeline;

import io.github.atlas.engine.render.api.CanvasLayer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;


import static org.junit.jupiter.api.Assertions.*;

class BatchManagerStateTest {
    @Test
    void nestedScopesRestorePoseAbsoluteAlphaAndLayer() {
        var state = new BatchManager.State();
        Matrix4f initial = new Matrix4f().translation(8f, 12f, 0f);
        state.begin(initial);
        state.globalAlpha(0.6f);
        state.layer = CanvasLayer.BACKGROUND;
        state.push();
        state.pose.scale(0.5f, 0.75f, 1f);
        Matrix4f nested = new Matrix4f(state.pose);
        state.globalAlpha(0.3f);
        state.layer = CanvasLayer.FOREGROUND;
        state.push();
        state.pose.translate(20f, 30f, 0f);
        state.globalAlpha(0.8f);
        state.pop();
        assertEquals(nested, state.pose);
        assertEquals(0.3f, state.alpha);
        assertEquals(CanvasLayer.FOREGROUND, state.layer);
        state.pop();
        assertEquals(initial, state.pose);
        assertEquals(0.6f, state.alpha);
        assertEquals(CanvasLayer.BACKGROUND, state.layer);
        assertThrows(IllegalStateException.class, state::pop);
    }

    @Test
    void rotationUsesRadiansAndRestoresWithScope() {
        var state = new BatchManager.State();
        state.begin(null);
        state.push();
        state.rotate((float) (Math.PI / 2));

        Vector3f rotated = state.pose.transformPosition(1f, 0f, 0f, new Vector3f());
        assertEquals(0f, rotated.x, 1e-6f);
        assertEquals(1f, rotated.y, 1e-6f);

        state.pop();
        assertEquals(new Matrix4f(), state.pose);
    }

    @Test
    void beginDiscardsUnbalancedScopesAndSnapshotsTheInitialPose() {
        var state = new BatchManager.State();
        state.push();
        state.pushScissor(1f, 2f, 3f, 4f);
        state.globalAlpha(0f);
        state.layer = CanvasLayer.FOREGROUND;
        state.pose.translate(4f, 5f, 0f);
        state.begin(null);
        assertEquals(new Matrix4f(), state.pose);
        assertEquals(1f, state.alpha);
        assertEquals(CanvasLayer.SCREEN, state.layer);
        assertThrows(IllegalStateException.class, state::pop);
        assertNull(state.scissor);
        assertThrows(IllegalStateException.class, state::popScissor);
        Matrix4f initial = new Matrix4f().translation(2f, 3f, 0f);
        state.begin(initial);
        initial.identity();
        assertEquals(2f, state.pose.m30());
        assertEquals(3f, state.pose.m31());
    }

    @Test
    void alphaClampsAndRejectsNonfiniteValuesWithoutChangingState() {
        var state = new BatchManager.State();
        state.globalAlpha(-2f);
        assertEquals(0f, state.alpha);
        state.globalAlpha(2f);
        assertEquals(1f, state.alpha);
        state.globalAlpha(0.4f);
        for (float invalid : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> state.globalAlpha(invalid));
            assertEquals(0.4f, state.alpha);
        }
    }

    @Test
    void scissorsIntersectAndRestoreWithoutFollowingLaterPoseChanges() {
        var state = new BatchManager.State();
        state.begin(new Matrix4f().translation(10f, 20f, 0f).scale(2f, 3f, 1f));
        state.pushScissor(0f, 0f, 50f, 30f);
        assertScissor(state, 10, 20, 110, 110);
        state.pose.identity();
        assertScissor(state, 10, 20, 110, 110);

        state.push();
        state.pushScissor(30f, 40f, 100f, 80f);
        state.pose.translate(100f, 100f, 0f);
        state.pop();
        assertScissor(state, 30, 40, 110, 110);
        state.pushScissor(200f, 200f, 10f, 10f);
        assertTrue(state.scissor.empty());
        state.popScissor();
        assertScissor(state, 30, 40, 110, 110);
        state.popScissor();
        assertScissor(state, 10, 20, 110, 110);
        state.popScissor();
        assertNull(state.scissor);
        assertThrows(IllegalStateException.class, state::popScissor);
    }
    @Test
    void roundedScissorRadiusScalesWithPoseAndRejectsInvalidValues() {
        var state = new BatchManager.State();
        state.begin(new Matrix4f().translation(10f, 20f, 0f).scale(2f, 3f, 1f));
        state.pushScissor(0f, 0f, 20f, 10f, 4f);
        assertEquals(12f, state.scissor.radius, 0.00001f);

        assertThrows(IllegalArgumentException.class, () -> state.pushScissor(0f, 0f, 10f, 10f, -1f));
        assertEquals(12f, state.scissor.radius, 0.00001f);
        state.popScissor();
        assertNull(state.scissor);
    }


    @Test
    void scissorsBoundAllFourCornersUnderRotationAndReflection() {
        var state = new BatchManager.State();
        state.begin(new Matrix4f().translation(40f, 20f, 0f)
                .rotateZ((float) (Math.PI / 2)).scale(-2f, 3f, 1f));
        state.pushScissor(1f, 2f, 4f, 6f);
        assertScissor(state, 16, 10, 34, 18);
    }

    @Test
    void emptyScissorsAndInvalidBoundsDoNotLoseTheirParent() {
        var state = new BatchManager.State();
        state.pushScissor(1f, 2f, 30f, 40f);
        for (float[] size : new float[][]{{0f, 10f}, {10f, 0f}, {-5f, 10f}, {10f, -5f}}) {
            state.pushScissor(2f, 3f, size[0], size[1]);
            assertTrue(state.scissor.empty());
            state.popScissor();
            assertScissor(state, 1, 2, 31, 42);
        }
        for (float invalid : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            for (int component = 0; component < 4; component++) {
                float x = component == 0 ? invalid : 2f;
                float y = component == 1 ? invalid : 3f;
                float width = component == 2 ? invalid : 4f;
                float height = component == 3 ? invalid : 5f;
                assertThrows(IllegalArgumentException.class, () -> state.pushScissor(x, y, width, height));
                assertScissor(state, 1, 2, 31, 42);
            }
        }
        state.pose.m00(Float.NaN);
        assertThrows(IllegalArgumentException.class, () -> state.pushScissor(2f, 3f, 4f, 5f));
        assertScissor(state, 1, 2, 31, 42);
        state.popScissor();
        assertNull(state.scissor);
    }

    @Test
    void projectiveScissorsDivideByWAndKeepParentAcrossAHorizon() {
        var state = new BatchManager.State();
        state.begin(new Matrix4f().m03(0.1f));
        state.pushScissor(0f, 0f, 10f, 20f);
        assertScissor(state, 0, 0, 5, 20);
        state.begin(null);
        state.pushScissor(10f, 20f, 30f, 40f);
        state.pose.m03(1f).m33(0f);
        state.pushScissor(-1f, -1f, 2f, 2f);
        assertScissor(state, 10, 20, 40, 60);
    }

    private static void assertScissor(BatchManager.State state, double left, double top,
                                      double right, double bottom) {
        assertNotNull(state.scissor);
        assertEquals(left, state.scissor.left, 0.00001);
        assertEquals(top, state.scissor.top, 0.00001);
        assertEquals(right, state.scissor.right, 0.00001);
        assertEquals(bottom, state.scissor.bottom, 0.00001);
    }

}

package io.github.atlas.engine.render;

import io.github.atlas.engine.render.api.CornerRadii;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class Canvas2DTest {

    @Test
    void shrinkingCornersClampsAtZeroWithoutReorderingCorners() {
        CornerRadii custom = CornerRadii.of(12f, 4f, 16f, 0f);

        CornerRadii shrunk = custom.shrink(2f);
        assertEquals(10f, shrunk.topLeft());
        assertEquals(2f, shrunk.topRight());
        assertEquals(14f, shrunk.bottomRight());
        assertEquals(0f, shrunk.bottomLeft());
    }

}

package io.github.atlas.engine.render;

import io.github.atlas.engine.render.api.TextAlign;
import io.github.atlas.engine.render.font.MsdfAtlasData;
import io.github.atlas.engine.render.font.MsdfFont;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class TextAlignTest {

    @Test
    void testTextAlignMasks() {
        // NanoVG bitmask values
        assertEquals(1 << 0, TextAlign.LEFT.getMask());
        assertEquals(1 << 1, TextAlign.CENTER.getMask());
        assertEquals(1 << 2, TextAlign.RIGHT.getMask());

        assertEquals(1 << 3, TextAlign.TOP.getMask());
        assertEquals(1 << 4, TextAlign.MIDDLE.getMask());
        assertEquals(1 << 5, TextAlign.BOTTOM.getMask());
        assertEquals(1 << 6, TextAlign.BASELINE.getMask());

    }

    @Test
    void testTextAlignToMask() {
        int mask1 = TextAlign.toMask(TextAlign.CENTER, TextAlign.MIDDLE);
        assertTrue(TextAlign.isCenter(mask1));
        assertTrue(TextAlign.isMiddle(mask1));
        assertFalse(TextAlign.isLeft(mask1));
        assertFalse(TextAlign.isTop(mask1));

        int mask2 = TextAlign.toMask(TextAlign.RIGHT, TextAlign.BOTTOM);
        assertTrue(TextAlign.isRight(mask2));
        assertTrue(TextAlign.isBottom(mask2));

        // When only horizontal is specified, vertical defaults to TOP
        int mask3 = TextAlign.toMask(TextAlign.CENTER);
        assertTrue(TextAlign.isCenter(mask3));
        assertTrue(TextAlign.isTop(mask3));

        // When only vertical is specified, horizontal defaults to LEFT
        int mask4 = TextAlign.toMask(TextAlign.MIDDLE);
        assertTrue(TextAlign.isLeft(mask4));
        assertTrue(TextAlign.isMiddle(mask4));
    }

    @Test
    void fontMetricsScaleFromTypographicUnits() {
        MsdfAtlasData data = new MsdfAtlasData();
        data.metrics.ascender = 0.75f;
        data.metrics.descender = -0.25f;
        data.metrics.capHeight = 0.7083333f;
        data.metrics.lineHeight = 1.25f;

        MsdfFont font = new MsdfFont("TestFont", null, null, null, data);

        float size = 16.0f;
        assertEquals(12.0f, font.getAscender(size), 0.001f);
        assertEquals(-4.0f, font.getDescender(size), 0.001f);
        assertEquals(16.0f, font.getHeight(size), 0.001f);
        assertEquals(20.0f, font.getLineHeight(size), 0.001f);

    }
}

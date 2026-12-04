package io.github.atlas.engine.render;

import io.github.atlas.engine.render.api.Canvas2D;
import io.github.atlas.engine.render.api.Gradient;
import io.github.atlas.engine.render.api.ShadowSpec;
import io.github.atlas.engine.render.api.TextAlign;
import io.github.atlas.engine.render.font.MsdfAtlasData;
import io.github.atlas.engine.render.font.MsdfFont;
import io.github.atlas.engine.render.font.TextMesh;
import io.github.atlas.engine.render.pipeline.BatchManager;
import io.github.atlas.engine.render.api.CanvasLayer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TextLayoutCacheTest {
    private static final CaptureBatch BATCH = new CaptureBatch();
    private static final float EPSILON = 0.0001f;

    @BeforeEach
    void clearCapture() {
        BATCH.begin(null);
        Canvas2D.installBackend(BATCH);
        BATCH.glyphs.clear();
        BATCH.mesh = null;
        BATCH.paint = null;
        BATCH.paints.clear();
    }

    @Test
    void leftAlignedTextSkipsMeasurementButKeepsKerning() {
        try (CountingFont font = font()) {
            font.draw(BATCH, "AV", 10.25f, 20.25f, 16, 0xFFFFFFFF,
                    ShadowSpec.NONE, CanvasLayer.SCREEN, TextAlign.TOP_LEFT);
            assertEquals(0, font.widthScans);
            assertGlyph(0, 10, 20.8f, 0xFFFFFFFF);
            assertGlyph(1, 18, 20.8f, 0xFFFFFFFF);
        }
    }

    @Test
    void cachedCenteringKeepsFractionalOriginAndDoesNotRemeasure() {
        try (CountingFont font = font()) {
            cached(font, "AV", 10.25f, 20.25f, 0xFFFFFFFF, TextAlign.TOP_CENTER);
            assertGlyph(0, 1, 20.8f, 0xFFFFFFFF);
            assertGlyph(1, 9, 20.8f, 0xFFFFFFFF);
            BATCH.glyphs.clear();
            cached(font, "AV", 10.25f, 20.25f, 0xFFFFFFFF, TextAlign.TOP_CENTER);
            assertEquals(1, font.widthScans);
            assertGlyph(0, 1, 20.8f, 0xFFFFFFFF);
            assertGlyph(1, 9, 20.8f, 0xFFFFFFFF);
        }
    }

    @Test
    void rightAlignmentAndVertexColorRemainPartOfTheLayout() {
        try (CountingFont font = font()) {
            cached(font, "AV", 10.25f, 20.25f, 0x80AABBCC, TextAlign.TOP_RIGHT);
            assertGlyph(0, -8, 20.8f, 0x80AABBCC);
            assertGlyph(1, 0, 20.8f, 0x80AABBCC);
            BATCH.glyphs.clear();
            cached(font, "AV", 11.25f, 20.25f, 0xFF123456, TextAlign.TOP_RIGHT);
            assertGlyph(0, -7, 20.8f, 0xFF123456);
        }
    }

    @Test
    void multilineCenteringRoundsEachLineIndependently() {
        try (CountingFont font = font()) {
            cached(font, "A\nV", 10.65f, 20.65f, 0xFFFFFFFF, TextAlign.TOP_CENTER);
            assertGlyph(0, 6, 21.8f, 0xFFFFFFFF);
            assertGlyph(1, 5, 41.8f, 0xFFFFFFFF);
        }
    }

    @Test
    void missingGlyphFallbackPreservesExistingMeasurementSemantics() {
        try (CountingFont font = font()) {
            cached(font, "AZV", 10.25f, 20.25f, 0xFFFFFFFF, TextAlign.TOP_CENTER);
            assertEquals(3, BATCH.glyphs.size());
            assertGlyph(0, 1, 20.8f, 0xFFFFFFFF);
            assertGlyph(1, 10.6f, 20.8f, 0xFFFFFFFF);
            assertGlyph(2, 17, 20.8f, 0xFFFFFFFF);
        }
    }

    @Test
    void fontInvalidationRefreshesCachedAdvancesAndBaselines() {
        try (CountingFont font = font()) {
            cached(font, "AV", 10.25f, 20.25f, 0xFFFFFFFF, TextAlign.TOP_LEFT);
            long version = font.getLayoutVersion();
            font.getData().glyphs.getFirst().advance = 0.8f;
            font.getData().metrics.ascender = 0.875f;
            font.invalidateLayout();
            BATCH.glyphs.clear();
            cached(font, "AV", 10.25f, 20.25f, 0xFFFFFFFF, TextAlign.TOP_LEFT);
            assertTrue(font.getLayoutVersion() > version);
            assertGlyph(0, 10, 22.8f, 0xFFFFFFFF);
            assertGlyph(1, 21.2f, 22.8f, 0xFFFFFFFF);
        }
    }

    @Test
    void pendingMeshReferenceSurvivesCacheInvalidation() {
        try (CountingFont font = font()) {
            cached(font, "AV", 10.25f, 20.25f, 0xFFFFFFFF, TextAlign.TOP_LEFT);
            TextMesh pending = BATCH.mesh;
            pending.retain();
            font.invalidateLayout();
            assertEquals(2, pending.quadCount());
            assertEquals(10, pending.vertexData().getFloat(0), EPSILON);
            pending.release();
            assertThrows(IllegalStateException.class, pending::retain);
        }
    }

    @Test
    void cachedGradientAnimationRetainsNeutralGeometryAndLogicalBounds() {
        try (CountingFont font = font()) {
            Gradient first = Gradient.linear(0, 0xFFFF0000, 0x000000FF);
            font.drawCached(BATCH, "AV", 10.25f, 20.25f, 16, 0, ShadowSpec.NONE,
                    CanvasLayer.SCREEN, TextAlign.TOP_CENTER, first);
            TextMesh mesh = BATCH.mesh;
            assertGlyph(0, 1, 20.8f, 0xFFFFFFFF);
            assertPaintBounds(BATCH.paint, 1, 20, 18.4f, 16);
            BATCH.glyphs.clear();
            Gradient animated = Gradient.linear(127, 0x8000FF00, 0xFFFF00FF);
            font.drawCached(BATCH, "AV", 10.25f, 20.25f, 16, 0xFF123456, ShadowSpec.NONE,
                    CanvasLayer.SCREEN, TextAlign.TOP_CENTER, animated);
            assertSame(mesh, BATCH.mesh);
            assertEquals(1, font.widthScans);
            assertEquals(animated, BATCH.paint.gradient());
            assertGlyph(0, 1, 20.8f, 0xFFFFFFFF);
        }
    }

    @Test
    void poseOpacityAndShadowAnimationDoNotInvalidateRetainedGlyphGeometry() {
        try (CountingFont font = font()) {
            cached(font, "AV", 10.25f, 20.25f, 0x80123456, TextAlign.TOP_CENTER);
            TextMesh mesh = BATCH.mesh;
            ByteBuffer original = mesh.vertexData();
            BATCH.glyphs.clear();
            BATCH.push();
            try {
                BATCH.translate(100f, 20f);
                BATCH.scale(0.5f, 0.5f);
                BATCH.globalAlpha(0.25f);
                font.drawCached(BATCH, "AV", 10.25f, 20.25f, 16, 0x80123456,
                        ShadowSpec.dropShadow(1f, 2f, 4f, 0x80000000),
                        CanvasLayer.SCREEN, TextAlign.TOP_CENTER);
            } finally {
                BATCH.pop();
            }
            assertSame(mesh, BATCH.mesh);
            assertEquals(original, mesh.vertexData());
            assertEquals(1, font.widthScans);
            assertGlyph(0, 1, 20.8f, 0x80123456);
        }
    }

    @Test
    void zeroGlobalAlphaSkipsTextMeasurementAndRetainedLayoutCreation() {
        try (CountingFont font = font()) {
            Canvas2D.begin();
            try {
                Canvas2D.globalAlpha(0f);
                Canvas2D.text("AV").font(font).position(10f, 20f).center().cached().draw();
                Canvas2D.text("AV").font(font).position(10f, 20f).center().draw();
                assertEquals(0, font.widthScans);
            } finally {
                Canvas2D.begin();
            }
        }
    }

    @Test
    void gradientBoundsIncludeSpacesButExcludeGlyphOverhangAndAtlasPadding() {
        try (CountingFont font = font()) {
            MsdfAtlasData.GlyphInfo space = new MsdfAtlasData.GlyphInfo();
            space.unicode = ' ';
            space.advance = 0.5f;
            font.getData().glyphs.add(space);
            font.getData().glyphs.getFirst().planeBounds = new MsdfAtlasData.Bounds(-0.2f, 1.1f, 0.9f, -0.2f);
            font.invalidateLayout();
            font.draw(BATCH, " A ", 10.25f, 20.25f, 16, 0, ShadowSpec.NONE,
                    CanvasLayer.SCREEN, TextAlign.TOP_LEFT, Gradient.linear(0, -1, -1));
            assertEquals(1, BATCH.glyphs.size());
            assertGlyph(0, 14.8f, 14.4f, 0xFFFFFFFF);
            assertPaintBounds(BATCH.paint, 10, 20, 25.6f, 16);
        }
    }

    @Test
    void multilineGradientSpansOneTypographicBlockIncludingEmptyRows() {
        try (CountingFont font = font()) {
            Gradient gradient = Gradient.linear(90, -1, 0xFF000000);
            font.draw(BATCH, "AV\n\nA\n", 10.65f, 20.65f, 16, -1, ShadowSpec.NONE,
                    CanvasLayer.SCREEN, TextAlign.TOP_CENTER, gradient);
            assertEquals(3, BATCH.glyphs.size());
            assertPaintBounds(BATCH.paint, 1, 21, 18.4f, 76);
            for (Gradient.Paint paint : BATCH.paints) assertSame(BATCH.paint, paint);
            Gradient.Paint streamed = BATCH.paint;
            font.drawCached(BATCH, "AV\n\nA\n", 10.65f, 20.65f, 16, -1, ShadowSpec.NONE,
                    CanvasLayer.SCREEN, TextAlign.TOP_CENTER, gradient);
            assertEquals(streamed, BATCH.paint);
        }
    }

    @Test
    void gradientFallbackKeepsLegacyAdvanceMeasurementAndGlyphlessCacheDoesNotDraw() {
        try (CountingFont font = font()) {
            Gradient gradient = Gradient.linear(37, -1, 0);
            font.drawCached(BATCH, "AZV", 10.25f, 20.25f, 16, -1, ShadowSpec.NONE,
                    CanvasLayer.SCREEN, TextAlign.TOP_CENTER, gradient);
            assertGlyph(2, 17, 20.8f, 0xFFFFFFFF);
            assertPaintBounds(BATCH.paint, 1, 20, 18.4f, 16);
            font.getData().glyphs.clear();
            font.invalidateLayout();
            BATCH.glyphs.clear();
            BATCH.mesh = null;
            font.drawCached(BATCH, "missing\n", 0, 0, 16, -1, ShadowSpec.NONE,
                    CanvasLayer.SCREEN, TextAlign.TOP_CENTER, gradient);
            int scans = font.widthScans;
            font.drawCached(BATCH, "missing\n", 0, 0, 16, -1, ShadowSpec.NONE,
                    CanvasLayer.SCREEN, TextAlign.TOP_CENTER, Gradient.linear(90, -1, -1));
            assertEquals(scans, font.widthScans);
            assertTrue(BATCH.glyphs.isEmpty());
            assertNull(BATCH.mesh);
        }
    }

    private static void assertPaintBounds(Gradient.Paint paint, float left, float top, float width, float height) {
        assertNotNull(paint);
        assertEquals(left, paint.left(), EPSILON);
        assertEquals(top, paint.top(), EPSILON);
        assertEquals(width, paint.width(), EPSILON);
        assertEquals(height, paint.height(), EPSILON);
    }

    private static void cached(CountingFont font, String text, float x, float y, int color, int align) {
        font.drawCached(BATCH, text, x, y, 16, color, ShadowSpec.NONE, CanvasLayer.SCREEN, align);
    }

    private static void assertGlyph(int index, float left, float top, int color) {
        Glyph glyph = BATCH.glyphs.get(index);
        assertEquals(left, glyph.left, EPSILON);
        assertEquals(top, glyph.top, EPSILON);
        assertEquals(color, glyph.color);
    }

    private static CountingFont font() {
        MsdfAtlasData data = new MsdfAtlasData();
        data.metrics.ascender = 0.75f;
        data.metrics.descender = -0.25f;
        data.metrics.lineHeight = 1.25f;
        data.glyphs.add(glyph('A', 0.6f));
        data.glyphs.add(glyph('V', 0.65f));
        data.glyphs.add(glyph('?', 0.4f));
        data.kerning.add(new MsdfAtlasData.KerningInfo('A', 'V', -0.1f));
        return new CountingFont(data);
    }

    private static MsdfAtlasData.GlyphInfo glyph(char character, float advance) {
        MsdfAtlasData.GlyphInfo glyph = new MsdfAtlasData.GlyphInfo();
        glyph.unicode = character;
        glyph.advance = advance;
        glyph.planeBounds = new MsdfAtlasData.Bounds(0, 0.7f, advance, 0);
        glyph.atlasBounds = new MsdfAtlasData.Bounds(0, 0, 24, 32);
        return glyph;
    }

    private static final class CountingFont extends MsdfFont {
        private int widthScans;

        private CountingFont(MsdfAtlasData data) {
            super("layout-test", null, null, null, data);
        }

        @Override
        public float getLineWidth(String text, float size) {
            widthScans++;
            return super.getLineWidth(text, size);
        }
    }

    private record Glyph(float left, float top, int color) {}

    private static final class CaptureBatch extends BatchManager {
        private final List<Glyph> glyphs = new ArrayList<>();
        private TextMesh mesh;
        private Gradient.Paint paint;
        private final List<Gradient.Paint> paints = new ArrayList<>();

        @Override
        public void drawTextQuad(MsdfFont font, float left, float top, float right, float bottom,
                                 float u0, float v0, float u1, float v1, int color,
                                 ShadowSpec shadow, CanvasLayer layer, Gradient.Paint paint) {
            this.paint = paint;
            paints.add(paint);
            drawTextQuad(font, left, top, right, bottom, u0, v0, u1, v1, color, shadow, layer);
        }

        @Override
        public void drawTextMesh(MsdfFont font, TextMesh mesh, ShadowSpec shadow, CanvasLayer layer, Gradient.Paint paint) {
            this.paint = paint;
            drawTextMesh(font, mesh, shadow, layer);
        }

        @Override
        public void drawTextQuad(MsdfFont font, float left, float top, float right, float bottom,
                                 float u0, float v0, float u1, float v1, int color,
                                 ShadowSpec shadow, CanvasLayer layer) {
            glyphs.add(new Glyph(left, top, color));
        }

        @Override
        public void drawTextMesh(MsdfFont font, TextMesh mesh, ShadowSpec shadow, CanvasLayer layer) {
            this.mesh = mesh;
            ByteBuffer data = mesh.vertexData();
            for (int offset = 0; offset < data.remaining(); offset += 4 * 24) {
                int color = (data.get(offset + 23) & 255) << 24
                        | (data.get(offset + 20) & 255) << 16
                        | (data.get(offset + 21) & 255) << 8
                        | data.get(offset + 22) & 255;
                glyphs.add(new Glyph(data.getFloat(offset), data.getFloat(offset + 4), color));
            }
        }
    }
}

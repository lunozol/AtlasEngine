package io.github.atlas.engine.render.font;

import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.atlas.engine.render.api.CanvasFont;
import io.github.atlas.engine.render.api.CanvasLayer;
import io.github.atlas.engine.render.api.Gradient;
import io.github.atlas.engine.render.api.ShadowSpec;
import io.github.atlas.engine.render.api.TextAlign;
import io.github.atlas.engine.render.pipeline.BatchManager;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2FloatOpenHashMap;

import java.util.LinkedHashMap;
import java.util.Map;

public class MsdfFont implements AutoCloseable, CanvasFont {

    private final String name;
    private final GpuTexture texture;
    private final GpuTextureView textureView;
    private final GpuSampler sampler;
    private final MsdfAtlasData data;
    private final Int2ObjectOpenHashMap<MsdfAtlasData.GlyphInfo> glyphMap = new Int2ObjectOpenHashMap<>();
    private final Long2FloatOpenHashMap kerningMap = new Long2FloatOpenHashMap();

    private static final int MAX_CACHED_LAYOUTS = 128;
    private static final int MAX_CACHED_LAYOUT_BYTES = 4 * 1024 * 1024;
    private final LinkedHashMap<LayoutKey, TextMesh> layoutCache = new LinkedHashMap<>(16, 0.75f, true);
    private int cachedLayoutBytes;
    private long layoutVersion;
    private boolean closed;

    private record LayoutKey(String text, float x, float y, float size, int color, int align, boolean gradient) {
        int storageBytes(TextMesh mesh) { return mesh.storageBytes() + text.length() * Character.BYTES; }
    }

    public MsdfFont(
            String name,
            GpuTexture texture,
            GpuTextureView textureView,
            GpuSampler sampler,
            MsdfAtlasData data
    ) {
        this.name = name;
        this.texture = texture;
        this.textureView = textureView;
        this.sampler = sampler;
        this.data = data;

        rebuildLookupTables();
    }

    private void rebuildLookupTables() {
        glyphMap.clear();
        kerningMap.clear();
        if (data.glyphs != null) {
            for (MsdfAtlasData.GlyphInfo g : data.glyphs) {
                glyphMap.put(g.unicode, g);
            }
        }
        if (data.kerning != null) {
            for (MsdfAtlasData.KerningInfo k : data.kerning) {
                long key = (((long) k.unicode1) << 32) | (k.unicode2 & 0xFFFFFFFFL);
                kerningMap.put(key, k.advance);
            }
        }
    }

    public String getName() {
        return name;
    }

    public GpuTexture getTexture() {
        return texture;
    }

    public GpuTextureView getTextureView() {
        return textureView;
    }

    public GpuSampler getSampler() {
        return sampler;
    }

    /**
     * Mutable atlas metadata. After changing metrics, glyphs, kerning or atlas dimensions,
     * call {@link #invalidateLayout()} before measuring or drawing again.
     */
    public MsdfAtlasData getData() {
        return data;
    }

    public long getLayoutVersion() {
        return layoutVersion;
    }

    /** Rebuilds glyph/kerning lookups, releases cached meshes and invalidates dependent HUD layouts. */
    public void invalidateLayout() {
        clearLayoutCache();
        rebuildLookupTables();
        layoutVersion++;
    }

    private void clearLayoutCache() {
        for (TextMesh mesh : layoutCache.values()) mesh.close();
        layoutCache.clear();
        cachedLayoutBytes = 0;
    }

    public float getWidth(String text, float size) {
        if (text == null || text.isEmpty()) return 0f;
        if (text.indexOf('\n') == -1) {
            return getLineWidth(text, size);
        }
        float maxWidth = 0f;
        int len = text.length();
        int start = 0;
        for (int i = 0; i <= len; i++) {
            if (i == len || text.charAt(i) == '\n') {
                float w = getLineWidth(text.substring(start, i), size);
                if (w > maxWidth) maxWidth = w;
                start = i + 1;
            }
        }
        return maxWidth;
    }

    public float getLineWidth(String line, float size) {
        if (line == null || line.isEmpty()) return 0f;
        float width = 0f;
        int prevChar = -1;
        int len = line.length();

        for (int i = 0; i < len; i++) {
            int c = line.charAt(i);
            MsdfAtlasData.GlyphInfo glyph = glyphMap.get(c);
            if (glyph != null) {
                if (prevChar != -1) {
                    long key = (((long) prevChar) << 32) | (c & 0xFFFFFFFFL);
                    float kern = kerningMap.get(key);
                    if (kern != 0f) {
                        width += kern * size;
                    }
                }
                width += glyph.advance * size;
                prevChar = c;
            }
        }

        return width;
    }

    public float getLineHeight(float size) {
        return data.metrics != null ? data.metrics.lineHeight * size : size * 1.25f;
    }

    public float getAscender(float size) {
        return data.metrics != null ? data.metrics.ascender * size : size * 0.75f;
    }

    public float getDescender(float size) {
        return data.metrics != null ? data.metrics.descender * size : -size * 0.25f;
    }

    public float getCapHeight(float size) {
        if (data.metrics != null && data.metrics.capHeight > 0f) {
            return data.metrics.capHeight * size;
        }
        return getAscender(size) * 0.944f;
    }

    public float getHeight(float size) {
        return getAscender(size) - getDescender(size);
    }

    /**
     * Draws text with optional coverage-blurred shadows rendered by the batch renderer.
     * Shadow offsets and blur radius are in GUI-scaled units, independent of font size;
     * the blur sigma is half the radius. Text does not use shadow spread.
     */
    public void draw(
            BatchManager batchManager,
            String text,
            float x,
            float y,
            float size,
            int colorArgb,
            ShadowSpec shadow,
            CanvasLayer layer
    ) {
        draw(batchManager, text, x, y, size, colorArgb, shadow, layer, TextAlign.DEFAULT_MASK);
    }

    public void draw(
            BatchManager batchManager,
            String text,
            float x,
            float y,
            float size,
            int colorArgb,
            ShadowSpec shadow,
            CanvasLayer layer,
            TextAlign... aligns
    ) {
        draw(batchManager, text, x, y, size, colorArgb, shadow, layer, TextAlign.toMask(aligns));
    }

    public void draw(
            BatchManager batchManager,
            String text,
            float x,
            float y,
            float size,
            int colorArgb,
            ShadowSpec shadow,
            CanvasLayer layer,
            int alignMask
    ) {
        draw(batchManager, text, x, y, size, colorArgb, shadow, layer, alignMask, null);
    }

    /**
     * Draws a whole-block gradient, ignoring {@code colorArgb} when the gradient is non-null.
     * Logical advances (including spaces) and typographic ascender/descender bounds define
     * the paint, not individual glyph quads. For animation, prefer {@link #drawCached}.
     */
    public void draw(
            BatchManager batchManager, String text, float x, float y, float size,
            int colorArgb, ShadowSpec shadow, CanvasLayer layer, int alignMask, Gradient gradient
    ) {
        if (closed) throw new IllegalStateException("This font has been closed");
        if (text == null || text.isEmpty() || invisible(colorArgb, shadow, gradient)) return;
        layout(batchManager, null, text, x, y, size, gradient == null ? colorArgb : 0xFFFFFFFF,
                shadow, layer, alignMask, gradient);
    }

    /**
     * Opt-in retained geometry. The per-font LRU holds at most 128 layouts and 4 MiB of
     * vertex storage plus text-key characters. Oversized layouts use ordinary streaming.
     * Shadow style is deliberately not part of the geometry key. Gradient layouts
     * retain neutral-white vertices and logical paint bounds; changing endpoints or
     * angle does not remeasure, rebuild, or upload glyph geometry.
     */
    public void drawCached(
            BatchManager batchManager, String text, float x, float y, float size,
            int colorArgb, ShadowSpec shadow, CanvasLayer layer, int alignMask
    ) {
        drawCached(batchManager, text, x, y, size, colorArgb, shadow, layer, alignMask, null);
    }

    /** Retains geometry independently of gradient style; e.g. pass {@code Gradient.linear(angle, a, b)} each frame. */
    public void drawCached(
            BatchManager batchManager, String text, float x, float y, float size,
            int colorArgb, ShadowSpec shadow, CanvasLayer layer, int alignMask, Gradient gradient
    ) {
        if (closed) throw new IllegalStateException("This font has been closed");
        if (text == null || text.isEmpty() || invisible(colorArgb, shadow, gradient)) return;
        int vertexColor = gradient == null ? colorArgb : 0xFFFFFFFF;
        long maximumBytes = (long) text.length() * (4 * 24 + Character.BYTES);
        if (maximumBytes > MAX_CACHED_LAYOUT_BYTES) {
            layout(batchManager, null, text, x, y, size, vertexColor, shadow, layer, alignMask, gradient);
            return;
        }
        LayoutKey key = new LayoutKey(text, x, y, size, vertexColor, alignMask, gradient != null);
        TextMesh mesh = layoutCache.get(key);
        if (mesh == null) {
            TextMesh.Builder builder = new TextMesh.Builder(text.length());
            layout(null, builder, text, x, y, size, vertexColor, shadow, layer, alignMask, gradient);
            mesh = builder.build();
            int bytes = key.storageBytes(mesh);
            while (!layoutCache.isEmpty() && (layoutCache.size() >= MAX_CACHED_LAYOUTS
                    || cachedLayoutBytes + bytes > MAX_CACHED_LAYOUT_BYTES)) {
                Map.Entry<LayoutKey, TextMesh> oldest = layoutCache.firstEntry();
                layoutCache.pollFirstEntry();
                cachedLayoutBytes -= oldest.getKey().storageBytes(oldest.getValue());
                oldest.getValue().close();
            }
            layoutCache.put(key, mesh);
            cachedLayoutBytes += bytes;
        }
        if (mesh.quadCount() != 0) {
            if (gradient == null) batchManager.drawTextMesh(this, mesh, shadow, layer);
            else batchManager.drawTextMesh(this, mesh, shadow, layer, mesh.paint(gradient));
        }
    }

    private static boolean invisible(int color, ShadowSpec shadow, Gradient gradient) {
        return (gradient == null ? (color >>> 24) == 0 : !gradient.isVisible())
                && (shadow == null || (shadow.argbColor() >>> 24) == 0);
    }

    private void layout(
            BatchManager batchManager, TextMesh.Builder mesh, String text,
            float x, float y, float size, int colorArgb, ShadowSpec shadow,
            CanvasLayer layer, int alignMask, Gradient gradient
    ) {
        if (gradient != null) {
            layoutGradient(batchManager, mesh, text, x, y, size, shadow, layer, alignMask, gradient);
            return;
        }
        if (text.indexOf('\n') == -1) {
            drawLine(batchManager, mesh, text, x, y, size, colorArgb, shadow, layer, alignMask, 0, 1, Float.NaN, null);
            return;
        }
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (!lines[i].isEmpty()) {
                drawLine(batchManager, mesh, lines[i], x, y, size, colorArgb, shadow, layer, alignMask,
                        i, lines.length, Float.NaN, null);
            }
        }
    }

    private void layoutGradient(
            BatchManager batchManager, TextMesh.Builder mesh, String text, float x, float y, float size,
            ShadowSpec shadow, CanvasLayer layer, int alignMask, Gradient gradient
    ) {
        String[] lines = text.split("\n", -1);
        float[] widths = new float[lines.length];
        float left = Float.POSITIVE_INFINITY, top = Float.POSITIVE_INFINITY;
        float right = Float.NEGATIVE_INFINITY, bottom = Float.NEGATIVE_INFINITY;
        float ascender = getAscender(size);
        float descender = getDescender(size);
        for (int i = 0; i < lines.length; i++) {
            float width = widths[i] = getLineWidth(lines[i], size);
            float lineLeft = Math.round(alignedLeft(x, width, alignMask));
            float baseline = Math.round(baseline(y, size, alignMask, i, lines.length));
            left = Math.min(left, lineLeft);
            right = Math.max(right, lineLeft + width);
            top = Math.min(top, baseline - ascender);
            bottom = Math.max(bottom, baseline - descender);
        }
        float width = Math.max(0f, right - left);
        float height = Math.max(0f, bottom - top);
        if (mesh != null) mesh.paintBounds(left, top, width, height);
        Gradient.Paint paint = mesh == null ? gradient.paint(left, top, width, height) : null;
        for (int i = 0; i < lines.length; i++) {
            drawLine(batchManager, mesh, lines[i], x, y, size, 0xFFFFFFFF, shadow, layer, alignMask,
                    i, lines.length, widths[i], paint);
        }
    }

    private static float alignedLeft(float x, float width, int alignMask) {
        if (TextAlign.isCenter(alignMask)) return x - width * 0.5f;
        if (TextAlign.isRight(alignMask)) return x - width;
        return x;
    }

    private float baseline(float y, float size, int alignMask, int lineIndex, int totalLines) {
        float ascender = getAscender(size);
        float descender = getDescender(size);
        float lineHeight = getLineHeight(size);
        if (TextAlign.isMiddle(alignMask)) {
            return y + (ascender + descender - (totalLines - 1) * lineHeight) * 0.5f + lineIndex * lineHeight;
        } else if (TextAlign.isBottom(alignMask)) {
            return y + descender - (totalLines - 1) * lineHeight + lineIndex * lineHeight;
        } else if (TextAlign.isBaseline(alignMask)) {
            return y + lineIndex * lineHeight;
        }
        return y + ascender + lineIndex * lineHeight;
    }

    private void drawLine(
            BatchManager batchManager,
            TextMesh.Builder mesh,
            String text,
            float x,
            float y,
            float size,
            int colorArgb,
            ShadowSpec shadow,
            CanvasLayer layer,
            int alignMask,
            int lineIndex,
            int totalLines,
            float measuredWidth,
            Gradient.Paint paint
    ) {
        if (text == null || text.isEmpty()) return;

        float startX = x;
        if (TextAlign.isCenter(alignMask) || TextAlign.isRight(alignMask)) {
            float width = Float.isNaN(measuredWidth) ? getLineWidth(text, size) : measuredWidth;
            startX = alignedLeft(x, width, alignMask);
        }
        float baselineY = baseline(y, size, alignMask, lineIndex, totalLines);

        float cursorX = Math.round(startX);
        baselineY = Math.round(baselineY);
        int prevChar = -1;

        float atlasW = (float) data.atlas.width;
        float atlasH = (float) data.atlas.height;
        float invAtlasW = 1.0f / atlasW;
        float invAtlasH = 1.0f / atlasH;

        int len = text.length();
        for (int i = 0; i < len; i++) {
            int c = text.charAt(i);
            MsdfAtlasData.GlyphInfo glyph = glyphMap.get(c);
            if (glyph == null) {
                glyph = glyphMap.get((int) '?');
            }

            if (glyph != null) {
                if (prevChar != -1) {
                    long key = (((long) prevChar) << 32) | (c & 0xFFFFFFFFL);
                    float kern = kerningMap.get(key);
                    if (kern != 0f) {
                        cursorX += kern * size;
                    }
                }

                if (glyph.planeBounds != null && glyph.atlasBounds != null) {
                    float qLeft = cursorX + glyph.planeBounds.left * size;
                    float qRight = cursorX + glyph.planeBounds.right * size;
                    float qTop = baselineY - glyph.planeBounds.top * size;
                    float qBottom = baselineY - glyph.planeBounds.bottom * size;

                    float u0 = glyph.atlasBounds.left * invAtlasW;
                    float v0 = glyph.atlasBounds.top * invAtlasH;
                    float u1 = glyph.atlasBounds.right * invAtlasW;
                    float v1 = glyph.atlasBounds.bottom * invAtlasH;

                    if (mesh != null) {
                        mesh.quad(qLeft, qTop, qRight, qBottom, u0, v0, u1, v1, colorArgb);
                    } else if (paint == null) {
                        batchManager.drawTextQuad(
                                this,
                                qLeft, qTop, qRight, qBottom,
                                u0, v0, u1, v1,
                                colorArgb,
                                shadow,
                                layer
                        );
                    } else {
                        batchManager.drawTextQuad(this, qLeft, qTop, qRight, qBottom,
                                u0, v0, u1, v1, colorArgb, shadow, layer, paint);
                    }
                }

                cursorX += glyph.advance * size;
                prevChar = c;
            }
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        clearLayoutCache();
        if (textureView != null) textureView.close();
        if (texture != null) texture.close();
        if (sampler != null) sampler.close();
    }
}

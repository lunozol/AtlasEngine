package io.github.atlas.engine.render.font;

import java.util.ArrayList;
import java.util.List;

public class MsdfAtlasData {
    public AtlasInfo atlas = new AtlasInfo();
    public MetricsInfo metrics = new MetricsInfo();
    public List<GlyphInfo> glyphs = new ArrayList<>();
    public List<KerningInfo> kerning = new ArrayList<>();

    public static class AtlasInfo {
        public String type = "mtsdf";
        public float distanceRange = 6.0f;
        public float size = 48.0f;
        public int width = 1024;
        public int height = 1024;
        public String yOrigin = "top";
    }

    public static class MetricsInfo {
        public float lineHeight = 1.25f;
        public float ascender = 0.75f;
        public float descender = -0.25f;
        public float capHeight = 0.7083333f;
        public float underlineY = -0.1f;
        public float underlineThickness = 0.05f;
    }

    public static class GlyphInfo {
        public int unicode;
        public float advance;
        public Bounds planeBounds;
        public Bounds atlasBounds;
    }

    public static class Bounds {
        public float left;
        public float top;
        public float right;
        public float bottom;

        public Bounds() {}

        public Bounds(float left, float top, float right, float bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }

    public static class KerningInfo {
        public int unicode1;
        public int unicode2;
        public float advance;

        public KerningInfo() {}

        public KerningInfo(int unicode1, int unicode2, float advance) {
            this.unicode1 = unicode1;
            this.unicode2 = unicode2;
            this.advance = advance;
        }
    }
}

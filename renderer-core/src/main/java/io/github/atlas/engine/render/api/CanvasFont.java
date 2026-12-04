package io.github.atlas.engine.render.api;

/** Font metrics and identity required by the backend-neutral Canvas2D API. */
public interface CanvasFont {
    String getName();
    float getWidth(String text, float size);
    float getHeight(float size);
    float getLineHeight(float size);
}

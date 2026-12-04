package io.github.atlas.engine.render.api;

import org.joml.Matrix4f;

/**
 * Rendering SPI installed by a platform adapter. Implementations own GPU state, resources,
 * lifecycle, and composition while the Canvas2D API remains independent of Minecraft classes.
 */
public interface CanvasBackend {
    void begin(Matrix4f pose);
    void push();
    void pop();
    void pushScissor(float x, float y, float width, float height, float radius);
    void popScissor();
    boolean isScissorEmpty();
    void translate(float x, float y);
    void scale(float x, float y);
    void rotate(float radians);
    void globalAlpha(float alpha);
    float getGlobalAlpha();
    void flushAll();

    CanvasFont getDefaultFont();
    CanvasFont getFont(String name);

    void drawRoundedRect(float x, float y, float width, float height, CornerRadii radii,
                         int colorArgb, ShadowSpec shadow, CanvasLayer layer, Gradient gradient,
                         float blurRadius, float strokeWidth, int strokeColor,
                         float fillFraction, int fillColor);
    void drawRoundedRectUnion(CanvasShape shape, int colorArgb, ShadowSpec shadow,
                              CanvasLayer layer, Gradient gradient, float blurRadius);
    void drawText(CanvasFont font, String text, float x, float y, float size, int colorArgb,
                  ShadowSpec shadow, CanvasLayer layer, int alignMask, Gradient gradient, boolean cached);
}

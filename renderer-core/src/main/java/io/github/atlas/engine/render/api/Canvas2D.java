package io.github.atlas.engine.render.api;

import org.joml.Matrix4f;

/**
 * Ordered, backend-neutral 2D drawing API.
 *
 * <p>Install a platform backend before drawing. The adapter owns resource loading,
 * GPU submission, lifecycle, and platform-specific coordinate conversion.
 */
public final class Canvas2D {

    private static volatile CanvasBackend backend;

    private Canvas2D() {}

    /** Installs the platform implementation used by subsequent Canvas2D calls. */
    public static void installBackend(CanvasBackend rendererBackend) {
        backend = java.util.Objects.requireNonNull(rendererBackend, "rendererBackend");
    }

    private static CanvasBackend backend() {
        CanvasBackend current = backend;
        if (current == null) {
            throw new IllegalStateException("No Canvas2D backend has been installed");
        }
        return current;
    }

    /** Resets pose, global alpha (one), layer (screen), saved states and scissors. */
    public static void begin() {
        backend().begin(null);
    }

    /**
     * Begins drawing with a copied local pose and resets opacity, layer, saved scopes and scissors.
     * Gradients follow that pose, including text rotation.
     * For example:
     * <pre>{@code
     * Canvas2D.begin(new Matrix4f().translation(80, 40, 0).rotateZ((float) Math.toRadians(20)));
     * Canvas2D.text("Atlas").position(0, 0)
     *         .gradient(Gradient.linear(0, 0xFFFF8800, 0xFF8844FF)).draw();
     * Canvas2D.end();
     * }</pre>
     */
    public static void begin(Matrix4f pose) {
        backend().begin(pose);
    }



    /**
     * Saves pose, absolute global alpha and current layer. Always pair with {@link #pop()}:
     * <pre>{@code
     * Canvas2D.push();
     * try {
     *     Canvas2D.translate(right, centerY);
     *     Canvas2D.scale(0.75f, 0.75f);
     *     Canvas2D.translate(-right, -centerY);
     *     Canvas2D.globalAlpha(0.5f);
     *     Canvas2D.text("Atlas").position(right, centerY).right().middle().cached().draw();
     * } finally {
     *     Canvas2D.pop();
     * }
     * }</pre>
     * Stack storage is reused once its maximum nesting depth has been reached.
     */
    public static void push() {
        backend().push();
    }

    /** Restores the last saved state; throws if no matching {@link #push()} exists. */
    public static void pop() {
        backend().pop();
    }

    /**
     * Pushes an intersecting rounded clip in local GUI units, using the pose at this call.
     * Later pose changes do not move it. Rotated rectangles use their screen-aligned
     * bounding box; radius is scaled by the pose and clamped to half the smaller clip dimension.
     * Framebuffer edges round outwards and clamp to the viewport. Nonpositive dimensions clip
     * everything; bounds and radius must be finite, and radius must be nonnegative.
     * Pair with {@link #popScissor()} independently of {@link #push()} / {@link #pop()}.
     * Stack storage is reused; {@code begin(...)} clears all scissors.
     */
    public static void pushScissor(float x, float y, float width, float height, float radius) {
        backend().pushScissor(x, y, width, height, radius);
    }

    /** Pushes a square-cornered clip. */
    public static void pushScissor(float x, float y, float width, float height) {
        pushScissor(x, y, width, height, 0f);
    }

    /** Restores the parent clip, or disables clipping; throws if no matching push exists. */
    public static void popScissor() {
        backend().popScissor();
    }

    /** Translates subsequent draws in the current local coordinate system. */
    public static void translate(float x, float y) {
        backend().translate(x, y);
    }

    /** Scales subsequent draws about the local origin; translate to a pivot first if needed. */
    public static void scale(float x, float y) {
        backend().scale(x, y);
    }

    /** Rotates subsequent draws counterclockwise about the local origin; angle is in radians. */
    public static void rotate(float radians) {
        backend().rotate(radians);
    }

    /**
     * Sets absolute per-draw opacity, clamped to [0, 1]; rejects NaN and infinity.
     * Applied once after fill, backdrop and stroke composition, including shadows.
     * Zero skips submissions; {@link #pop()} restores the previous value.
     */
    public static void globalAlpha(float alpha) {
        backend().globalAlpha(alpha);
    }

    public static void end() {
        // Marks recording finished; queued batches will be flushed during GuiRenderer.render()
    }

    public static void flush() {
        backend().flushAll();
    }

    /** Reuses cached geometry; fill and shadow are composited once, without internal seams. */
    public static RoundedRectUnionBuilder roundedRectUnion(CanvasShape shape) {
        return new RoundedRectUnionBuilder(shape);
    }

    public static RoundedRectBuilder roundedRect() {
        return new RoundedRectBuilder();
    }

    public static TextBuilder text(String content) {
        return new TextBuilder(content);
    }

    public static final class RoundedRectUnionBuilder {
        private final CanvasShape shape;
        private int color = 0xFFFFFFFF;
        private Gradient gradient;
        private float blurRadius;
        private ShadowSpec shadow = ShadowSpec.NONE;
        private CanvasLayer layer = CanvasLayer.SCREEN;

        private RoundedRectUnionBuilder(CanvasShape shape) {
            this.shape = shape;
        }

        public RoundedRectUnionBuilder color(int argb) {
            this.color = argb;
            this.gradient = null;
            return this;
        }

        /** Overrides solid colour, without tinting. The gradient spans the whole union. */
        public RoundedRectUnionBuilder gradient(Gradient gradient) {
            this.gradient = java.util.Objects.requireNonNull(gradient, "gradient");
            return this;
        }

        /**
         * Blurs the current backdrop beneath the union. The screen-space Gaussian uses
         * GUI-unit radius and sigma = radius / 2, independent of pose scale/rotation;
         * the pose transforms the clip. Zero disables blur.
         */
        public RoundedRectUnionBuilder blur(float radius) {
            this.blurRadius = checkedBlur(radius);
            return this;
        }

        public RoundedRectUnionBuilder shadow(ShadowSpec shadow) {
            this.shadow = shadow;
            return this;
        }

        public RoundedRectUnionBuilder layer(CanvasLayer layer) {
            this.layer = layer;
            return this;
        }

        public RoundedRectUnionBuilder background() {
            return layer(CanvasLayer.BACKGROUND);
        }

        public RoundedRectUnionBuilder screen() {
            return layer(CanvasLayer.SCREEN);
        }

        public RoundedRectUnionBuilder foreground() {
            return layer(CanvasLayer.FOREGROUND);
        }

        public void draw() {
            backend().drawRoundedRectUnion(shape, color, shadow, layer, gradient, blurRadius);
        }
    }

    public static class RoundedRectBuilder {
        private float x, y, width, height;
        private CornerRadii radius = CornerRadii.ZERO;
        private int color = 0xFFFFFFFF;
        private Gradient gradient;
        private float blurRadius;
        private ShadowSpec shadow = ShadowSpec.NONE;
        private float strokeWidth = 0f;
        private int strokeColor = 0;
        private float fillFraction;
        private int fillColor;
        private CanvasLayer layer = CanvasLayer.SCREEN;

        public RoundedRectBuilder bounds(float x, float y, float width, float height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            return this;
        }

        public RoundedRectBuilder position(float x, float y) {
            this.x = x;
            this.y = y;
            return this;
        }

        public RoundedRectBuilder size(float width, float height) {
            this.width = width;
            this.height = height;
            return this;
        }

        public RoundedRectBuilder radius(CornerRadii radius) {
            this.radius = radius;
            return this;
        }

        public RoundedRectBuilder radius(float radius) {
            this.radius = CornerRadii.all(radius);
            return this;
        }

        public RoundedRectBuilder color(int argb) {
            this.color = argb;
            this.gradient = null;
            return this;
        }

        /**
         * Overrides solid colour, without tinting. For example,
         * {@code roundedRect().bounds(8, 8, 120, 24).gradient(Gradient.linear(45, 0xFFFF8800, 0xFF8844FF)).draw()}.
         */
        public RoundedRectBuilder gradient(Gradient gradient) {
            this.gradient = java.util.Objects.requireNonNull(gradient, "gradient");
            return this;
        }

        /**
         * Blurs beneath the entire outer shape, including strokes, with no second blur
         * for the inner fill. Radius is in screen-aligned GUI units (sigma = radius / 2),
         * independent of pose scale/rotation; the pose transforms the clip. Zero disables.
         */
        public RoundedRectBuilder blur(float radius) {
            this.blurRadius = checkedBlur(radius);
            return this;
        }

        public RoundedRectBuilder shadow(ShadowSpec shadow) {
            this.shadow = shadow;
            return this;
        }

        /** Draws an inward ring; translucent fills do not reveal a solid stroke-coloured underlay. */
        public RoundedRectBuilder stroke(float strokeWidth, int strokeColor) {
            this.strokeWidth = strokeWidth;
            this.strokeColor = strokeColor;
            return this;
        }

        /**
         * Composites a rounded left-to-right fill over this rectangle before edge coverage.
         * Unlike two overlapping draws, shared antialiased edges do not reveal a dark track.
         * The fraction clamps to [0, 1]; the fill uses this rectangle's corner radii.
         */
        public RoundedRectBuilder horizontalFill(float fraction, int argb) {
            if (!Float.isFinite(fraction)) throw new IllegalArgumentException("Fill fraction must be finite");
            this.fillFraction = Math.clamp(fraction, 0f, 1f);
            this.fillColor = argb;
            return this;
        }

        public RoundedRectBuilder layer(CanvasLayer layer) {
            this.layer = layer;
            return this;
        }

        public RoundedRectBuilder background() {
            this.layer = CanvasLayer.BACKGROUND;
            return this;
        }

        public RoundedRectBuilder screen() {
            this.layer = CanvasLayer.SCREEN;
            return this;
        }

        public RoundedRectBuilder foreground() {
            this.layer = CanvasLayer.FOREGROUND;
            return this;
        }

        public void draw() {
            backend().drawRoundedRect(x, y, width, height, radius, color, shadow, layer,
                    gradient, blurRadius, strokeWidth, strokeColor, fillFraction, fillColor);
        }
    }

    public static class TextBuilder {
        private String content;
        private CanvasFont font;
        private float x, y;
        private float size = 16.0f;
        private int color = 0xFFFFFFFF;
        private Gradient gradient;
        private ShadowSpec shadow = ShadowSpec.NONE;
        private CanvasLayer layer = CanvasLayer.SCREEN;
        private int align = TextAlign.DEFAULT_MASK;
        private boolean cached;

        public TextBuilder(String content) {
            this.content = content;
        }

        /** Opts stable text into the font's bounded retained-geometry cache; dynamic text streams by default. */
        public TextBuilder cached() {
            this.cached = true;
            return this;
        }

        public TextBuilder font(CanvasFont font) {
            this.font = font;
            return this;
        }

        public TextBuilder font(String fontName) {
            this.font = backend().getFont(fontName);
            return this;
        }

        public TextBuilder position(float x, float y) {
            this.x = x;
            this.y = y;
            return this;
        }

        public TextBuilder align(TextAlign... aligns) {
            this.align = TextAlign.toMask(aligns);
            return this;
        }

        public TextBuilder align(int alignMask) {
            this.align = alignMask;
            return this;
        }

        public TextBuilder left() {
            this.align = (this.align & ~TextAlign.HORIZONTAL_MASK) | TextAlign.LEFT.getMask();
            return this;
        }

        public TextBuilder center() {
            this.align = (this.align & ~TextAlign.HORIZONTAL_MASK) | TextAlign.CENTER.getMask();
            return this;
        }

        public TextBuilder right() {
            this.align = (this.align & ~TextAlign.HORIZONTAL_MASK) | TextAlign.RIGHT.getMask();
            return this;
        }

        public TextBuilder top() {
            this.align = (this.align & ~TextAlign.VERTICAL_MASK) | TextAlign.TOP.getMask();
            return this;
        }

        public TextBuilder middle() {
            this.align = (this.align & ~TextAlign.VERTICAL_MASK) | TextAlign.MIDDLE.getMask();
            return this;
        }

        public TextBuilder bottom() {
            this.align = (this.align & ~TextAlign.VERTICAL_MASK) | TextAlign.BOTTOM.getMask();
            return this;
        }

        public TextBuilder baseline() {
            this.align = (this.align & ~TextAlign.VERTICAL_MASK) | TextAlign.BASELINE.getMask();
            return this;
        }

        public TextBuilder centered() {
            return align(TextAlign.CENTER, TextAlign.MIDDLE);
        }

        public TextBuilder centerIn(float rx, float ry, float rw, float rh) {
            this.x = rx + rw * 0.5f;
            this.y = ry + rh * 0.5f;
            return align(TextAlign.CENTER, TextAlign.MIDDLE);
        }

        public TextBuilder centerHorizontally(float rx, float rw) {
            this.x = rx + rw * 0.5f;
            return center();
        }

        public TextBuilder centerVertically(float ry, float rh) {
            this.y = ry + rh * 0.5f;
            return middle();
        }

        public float measureWidth() {
            CanvasFont targetFont = (this.font != null) ? this.font : backend().getDefaultFont();
            return (targetFont != null && content != null) ? targetFont.getWidth(content, size) : 0f;
        }

        public float measureHeight() {
            CanvasFont targetFont = (this.font != null) ? this.font : backend().getDefaultFont();
            return (targetFont != null) ? targetFont.getHeight(size) : size;
        }

        public float measureLineHeight() {
            CanvasFont targetFont = (this.font != null) ? this.font : backend().getDefaultFont();
            return (targetFont != null) ? targetFont.getLineHeight(size) : size * 1.25f;
        }

        public TextBuilder size(float size) {
            this.size = size;
            return this;
        }

        public TextBuilder color(int argb) {
            this.color = argb;
            this.gradient = null;
            return this;
        }

        /**
         * Paints the logical whole text block, independent of glyph atlas padding.
         * {@code text("Atlas").cached().gradient(Gradient.linear(90, 0xFFFFFFFF, 0xFF8844FF)).draw()}
         * retains neutral geometry when the gradient is animated.
         */
        public TextBuilder gradient(Gradient gradient) {
            this.gradient = java.util.Objects.requireNonNull(gradient, "gradient");
            return this;
        }

        public TextBuilder shadow(ShadowSpec shadow) {
            this.shadow = shadow;
            return this;
        }

        public TextBuilder layer(CanvasLayer layer) {
            this.layer = layer;
            return this;
        }

        public TextBuilder background() {
            this.layer = CanvasLayer.BACKGROUND;
            return this;
        }

        public TextBuilder screen() {
            this.layer = CanvasLayer.SCREEN;
            return this;
        }

        public TextBuilder foreground() {
            this.layer = CanvasLayer.FOREGROUND;
            return this;
        }

        public void draw() {
            CanvasBackend current = backend();
            if (current.getGlobalAlpha() == 0f || current.isScissorEmpty()) return;
            CanvasFont targetFont = (this.font != null) ? this.font : current.getDefaultFont();
            if (targetFont != null) {
                current.drawText(targetFont, content, x, y, size, color, shadow, layer, align, gradient, cached);
            }
        }
    }

    private static float checkedBlur(float radius) {
        if (!Float.isFinite(radius) || radius < 0f) {
            throw new IllegalArgumentException("Backdrop blur radius must be finite and nonnegative");
        }
        return radius;
    }
}

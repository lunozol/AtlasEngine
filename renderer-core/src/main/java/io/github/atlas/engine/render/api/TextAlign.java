package io.github.atlas.engine.render.api;

/**
 * Text alignment flags modeled after NanoVG (NVGalign).
 * Supports horizontal (LEFT, CENTER, RIGHT) and vertical (TOP, MIDDLE, BOTTOM, BASELINE) alignment.
 * <p>
 * By default in Atlas Engine, text aligns from the TOP and LEFT (matching standard GUI coordinates).
 */
public enum TextAlign {
    // Horizontal alignment flags (NanoVG NVG_ALIGN_LEFT, NVG_ALIGN_CENTER, NVG_ALIGN_RIGHT)
    LEFT(1 << 0, Kind.HORIZONTAL),
    CENTER(1 << 1, Kind.HORIZONTAL),
    RIGHT(1 << 2, Kind.HORIZONTAL),

    // Vertical alignment flags (NanoVG NVG_ALIGN_TOP, NVG_ALIGN_MIDDLE, NVG_ALIGN_BOTTOM, NVG_ALIGN_BASELINE)
    TOP(1 << 3, Kind.VERTICAL),
    MIDDLE(1 << 4, Kind.VERTICAL),
    BOTTOM(1 << 5, Kind.VERTICAL),
    BASELINE(1 << 6, Kind.VERTICAL);

    public enum Kind {
        HORIZONTAL,
        VERTICAL
    }

    private final int mask;
    private final Kind kind;

    TextAlign(int mask, Kind kind) {
        this.mask = mask;
        this.kind = kind;
    }

    public int getMask() {
        return mask;
    }

    public Kind getKind() {
        return kind;
    }

    public boolean isHorizontal() {
        return kind == Kind.HORIZONTAL;
    }

    public boolean isVertical() {
        return kind == Kind.VERTICAL;
    }

    // Mask groups
    public static final int HORIZONTAL_MASK = LEFT.mask | CENTER.mask | RIGHT.mask;
    public static final int VERTICAL_MASK = TOP.mask | MIDDLE.mask | BOTTOM.mask | BASELINE.mask;

    // Default alignment: TOP-LEFT
    public static final int DEFAULT_MASK = LEFT.mask | TOP.mask;

    // Convenience compound masks
    public static final int TOP_LEFT = LEFT.mask | TOP.mask;
    public static final int TOP_CENTER = CENTER.mask | TOP.mask;
    public static final int TOP_RIGHT = RIGHT.mask | TOP.mask;
    public static final int MIDDLE_LEFT = LEFT.mask | MIDDLE.mask;
    public static final int MIDDLE_CENTER = CENTER.mask | MIDDLE.mask;
    public static final int MIDDLE_RIGHT = RIGHT.mask | MIDDLE.mask;
    public static final int BOTTOM_LEFT = LEFT.mask | BOTTOM.mask;
    public static final int BOTTOM_CENTER = CENTER.mask | BOTTOM.mask;
    public static final int BOTTOM_RIGHT = RIGHT.mask | BOTTOM.mask;

    /**
     * Converts a vararg array of TextAlign into a combined bitmask.
     * If no horizontal align is specified, defaults to LEFT.
     * If no vertical align is specified, defaults to TOP.
     */
    public static int toMask(TextAlign... aligns) {
        if (aligns == null || aligns.length == 0) {
            return DEFAULT_MASK;
        }
        int h = 0;
        int v = 0;
        for (TextAlign a : aligns) {
            if (a == null) continue;
            if (a.isHorizontal()) {
                h = a.mask;
            } else if (a.isVertical()) {
                v = a.mask;
            }
        }
        if (h == 0) h = LEFT.mask;
        if (v == 0) v = TOP.mask;
        return h | v;
    }

    public static boolean isLeft(int mask) {
        return (mask & LEFT.mask) != 0 || (mask & HORIZONTAL_MASK) == 0;
    }

    public static boolean isCenter(int mask) {
        return (mask & CENTER.mask) != 0;
    }

    public static boolean isRight(int mask) {
        return (mask & RIGHT.mask) != 0;
    }

    public static boolean isTop(int mask) {
        return (mask & TOP.mask) != 0 || (mask & VERTICAL_MASK) == 0;
    }

    public static boolean isMiddle(int mask) {
        return (mask & MIDDLE.mask) != 0;
    }

    public static boolean isBottom(int mask) {
        return (mask & BOTTOM.mask) != 0;
    }

    public static boolean isBaseline(int mask) {
        return (mask & BASELINE.mask) != 0;
    }
}

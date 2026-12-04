package io.github.atlas.engine.render.api;

public record CornerRadii(float topLeft, float topRight, float bottomRight, float bottomLeft) {
    public static final CornerRadii ZERO = new CornerRadii(0f, 0f, 0f, 0f);

    public static CornerRadii all(float radius) {
        return new CornerRadii(radius, radius, radius, radius);
    }

    public static CornerRadii top(float radius) {
        return new CornerRadii(radius, radius, 0f, 0f);
    }

    public static CornerRadii bottom(float radius) {
        return new CornerRadii(0f, 0f, radius, radius);
    }

    public static CornerRadii of(float topLeft, float topRight, float bottomRight, float bottomLeft) {
        return new CornerRadii(topLeft, topRight, bottomRight, bottomLeft);
    }

    public CornerRadii shrink(float amount) {
        return new CornerRadii(
                Math.max(0f, topLeft - amount),
                Math.max(0f, topRight - amount),
                Math.max(0f, bottomRight - amount),
                Math.max(0f, bottomLeft - amount)
        );
    }
}

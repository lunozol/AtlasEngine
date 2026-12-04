package io.github.atlas.engine.render.api;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * A two-colour linear gradient in local GUI coordinates: 0 degrees points right,
 * 90 degrees points down, and positive angles rotate clockwise. Endpoint ARGB
 * channels use the same encoded UI colour space as solid fills (no linear-light
 * conversion); interpolation is premultiplied so transparent endpoints cannot tint.
 * For example, {@code Canvas2D.roundedRect().bounds(8, 8, 120, 24)
 * .gradient(Gradient.linear(30, 0x70FF8800, 0x708844FF)).blur(8).draw();}
 * A fully opaque fill hides the backdrop, so its blur work is skipped automatically.
 */
public final class Gradient {
    private final float angleDegrees;
    private final float directionX;
    private final float directionY;
    private final int startArgb;
    private final int endArgb;

    private Gradient(float angleDegrees, int startArgb, int endArgb) {
        if (!Float.isFinite(angleDegrees)) throw new IllegalArgumentException("Gradient angle must be finite");
        float angle = angleDegrees % 360f;
        if (angle < 0f) angle += 360f;
        this.angleDegrees = angle == 0f ? 0f : angle;
        double radians = Math.toRadians(angle);
        this.directionX = angle == 90f || angle == 270f ? 0f : (float) Math.cos(radians);
        this.directionY = angle == 0f || angle == 180f ? 0f : (float) Math.sin(radians);
        this.startArgb = startArgb;
        this.endArgb = endArgb;
    }

    public static Gradient linear(float angleDegrees, int startArgb, int endArgb) {
        return new Gradient(angleDegrees, startArgb, endArgb);
    }

    public float angleDegrees() { return angleDegrees; }
    public int startArgb() { return startArgb; }
    public int endArgb() { return endArgb; }
    public boolean isVisible() { return (startArgb >>> 24) != 0 || (endArgb >>> 24) != 0; }
    public boolean isOpaque() { return (startArgb >>> 24) == 255 && (endArgb >>> 24) == 255; }

    /** Fits the projection to the entire local bounding box, not individual glyphs or primitives. */
    public Paint paint(float left, float top, float width, float height) {
        return new Paint(this, left, top, width, height);
    }

    @Override
    public boolean equals(Object object) {
        return object instanceof Gradient other && angleDegrees == other.angleDegrees
                && startArgb == other.startArgb && endArgb == other.endArgb;
    }

    @Override
    public int hashCode() {
        int hash = Float.hashCode(angleDegrees);
        hash = 31 * hash + startArgb;
        return 31 * hash + endArgb;
    }

    /**
     * Gradient plus logical local bounds; the last two components are width/height,
     * not right/bottom. Equality defines compatible batch paint. Degenerate projections
     * use the start colour. {@link #write(ByteBuffer)} appends exactly 48 native-order
     * std140 bytes: premultiplied RGBA endpoints, then (projection X, Y, bias, 0).
     * The caller supplies a buffer with the renderer's byte order.
     */
    public record Paint(Gradient gradient, float left, float top, float width, float height) {
        public static final int BYTES = 48;

        public Paint {
            Objects.requireNonNull(gradient, "gradient");
            if (!Float.isFinite(left) || !Float.isFinite(top) || !Float.isFinite(width)
                    || !Float.isFinite(height) || width < 0f || height < 0f) {
                throw new IllegalArgumentException("Gradient bounds must be finite with nonnegative dimensions");
            }
        }

        public void write(ByteBuffer buffer) {
            writeColor(buffer, gradient.startArgb);
            writeColor(buffer, gradient.endArgb);
            double dx = gradient.directionX;
            double dy = gradient.directionY;
            double span = Math.abs(dx) * width + Math.abs(dy) * height;
            float px = span > 0 ? (float) (dx / span) : 0f;
            float py = span > 0 ? (float) (dy / span) : 0f;
            float bias = span > 0 ? (float) (0.5 - ((double) left + width * 0.5) * px
                    - ((double) top + height * 0.5) * py) : 0f;
            buffer.putFloat(px).putFloat(py).putFloat(bias).putFloat(0f);
        }

        private static void writeColor(ByteBuffer buffer, int argb) {
            float alpha = (argb >>> 24) / 255f;
            buffer.putFloat(((argb >>> 16) & 255) / 255f * alpha)
                    .putFloat(((argb >>> 8) & 255) / 255f * alpha)
                    .putFloat((argb & 255) / 255f * alpha).putFloat(alpha);
        }
    }
}

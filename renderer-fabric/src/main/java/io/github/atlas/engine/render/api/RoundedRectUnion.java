package io.github.atlas.engine.render.api;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;

import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * Reusable geometry for one seamless fill and its exterior shadow.
 * Rebuild static shapes only when layout changes, animated shapes when row scale/opacity changes.
 * Draw with {@link Canvas2D#roundedRectUnion(CanvasShape)}.
 * Upload and close on the render thread, after all queued draws using this shape have flushed.
 *
 * <pre>{@code
 * RoundedRectUnion shape = RoundedRectUnion.builder()
 *         .rect(10, 10, 120, 24, 6)
 *         .rect(30, 34, 100, 24, CornerRadii.bottom(6))
 *         .build();
 * }</pre>
 */
public final class RoundedRectUnion implements AutoCloseable, CanvasShape {
    private record Rect(float x, float y, float width, float height, CornerRadii radii) {}

    private final ByteBuffer data;
    private final ByteBuffer opacityData;
    private final float left, top, right, bottom;
    private GpuBuffer buffer;
    private boolean closed;

    private RoundedRectUnion(List<Rect> rectangles) {
        this(rectangles, null);
    }

    private RoundedRectUnion(List<Rect> rectangles, float[] opacities) {
        if (rectangles.isEmpty()) throw new IllegalArgumentException("A rectangle union cannot be empty");
        this.data = ByteBuffer.allocateDirect(rectangles.size() * 8 * Float.BYTES).order(ByteOrder.nativeOrder());
        float left = Float.POSITIVE_INFINITY;
        this.opacityData = opacities == null ? null
                : ByteBuffer.allocateDirect(rectangles.size() * 2 * Float.BYTES).order(ByteOrder.nativeOrder());
        float top = Float.POSITIVE_INFINITY;
        float right = Float.NEGATIVE_INFINITY;
        float bottom = Float.NEGATIVE_INFINITY;
        for (Rect rect : rectangles) {
            left = Math.min(left, rect.x());
            top = Math.min(top, rect.y());
            right = Math.max(right, rect.x() + rect.width());
            bottom = Math.max(bottom, rect.y() + rect.height());
            // Two RGBA32F texels: center/half-size, then radii in TR/BR/TL/BL order.
            data.putFloat(rect.x() + rect.width() * 0.5f).putFloat(rect.y() + rect.height() * 0.5f);
            data.putFloat(rect.width() * 0.5f).putFloat(rect.height() * 0.5f);
            CornerRadii radii = rect.radii();
            data.putFloat(radii.topRight()).putFloat(radii.bottomRight());
            data.putFloat(radii.topLeft()).putFloat(radii.bottomLeft());
        }
        if (opacityData != null) {
            for (int i = 0; i < rectangles.size() * 2; i++) opacityData.putFloat(opacities[i]);
            opacityData.flip();
        }
        data.flip();
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builds touching, right-aligned rows with rounded outer corners and concave step joins.
     * Widths must be positive and ordered widest first. The array is consumed immediately, not retained.
     */
    public static RoundedRectUnion rightAlignedRows(
            float right, float top, float rowHeight, float radius, float... widths) {
        if (!(rowHeight > 0f) || !Float.isFinite(rowHeight)) {
            throw new IllegalArgumentException("Row height must be positive and finite");
        }
        if (!(radius >= 0f) || !Float.isFinite(radius)) {
            throw new IllegalArgumentException("Corner radius must be non-negative and finite");
        }
        Builder builder = builder();
        for (int i = 0; i < widths.length; i++) {
            if (!(widths[i] > 0f) || !Float.isFinite(widths[i])
                    || (i > 0 && widths[i] > widths[i - 1])) {
                throw new IllegalArgumentException("Row widths must be positive, finite, and ordered widest first");
            }
            boolean first = i == 0;
            boolean last = i == widths.length - 1;
            float left = right - widths[i];
            float nextLeft = last ? right : right - widths[i + 1];
            float y = top + i * rowHeight;
            float outerRadius = last ? radius : Math.min(radius, nextLeft - left);
            builder.rect(left, y, widths[i], rowHeight,
                    new CornerRadii(first ? radius : 0f, first ? radius : 0f,
                            last ? radius : 0f, outerRadius));
            // Keep sub-two-pixel steps sharp rather than adding microscopic fillet patches.
            if (!last && radius > 0f && nextLeft - left >= 2f) {
                float innerRadius = Math.min(radius, nextLeft - left);
                builder.concaveTopLeft(nextLeft - innerRadius, y + rowHeight, innerRadius);
            }
        }
        return builder.build();
    }

    /**
     * Builds widest-first rows at the supplied vertical centers, scaling each row about its
     * right edge and center. Concave patches move, scale and fade with their lower row.
     * Zero-scale or zero-opacity rows and their patches are omitted. Returns {@code null} if none are visible.
     *
     * <p>All four arrays must have equal lengths and are consumed immediately. Widths must be
     * positive, finite and widest-first; scales must be non-negative and finite; opacities must be
     * finite values in [0, 1]; row centers must be finite. The zero-scale endpoint is fully collapsed.
     * Changing unions stream uploads; the all-one, uniformly spaced endpoint uses the static path.
     */
    public static RoundedRectUnion animatedRightAlignedRows(
            float right, float top, float rowHeight, float radius,
            float[] widths, float[] scales, float[] opacities, float[] rowCenters) {
        if (!Float.isFinite(right) || !Float.isFinite(top)) {
            throw new IllegalArgumentException("Row origin must be finite");
        }
        if (!(rowHeight > 0f) || !Float.isFinite(rowHeight)) {
            throw new IllegalArgumentException("Row height must be positive and finite");
        }
        if (!(radius >= 0f) || !Float.isFinite(radius)) {
            throw new IllegalArgumentException("Corner radius must be non-negative and finite");
        }
        if (widths.length != scales.length || widths.length != opacities.length || widths.length != rowCenters.length) {
            throw new IllegalArgumentException("Row widths, scales, opacities and centers must have equal lengths");
        }
        boolean visible = false;
        boolean settled = true;
        for (int i = 0; i < widths.length; i++) {
            if (!(widths[i] > 0f) || !Float.isFinite(widths[i])
                    || (i > 0 && widths[i] > widths[i - 1])) {
                throw new IllegalArgumentException("Row widths must be positive, finite, and ordered widest first");
            }
            if (!(scales[i] >= 0f) || !Float.isFinite(scales[i])) {
                throw new IllegalArgumentException("Row scales must be non-negative and finite");
            }
            if (!(opacities[i] >= 0f && opacities[i] <= 1f)) {
                throw new IllegalArgumentException("Row opacities must be finite values in [0, 1]");
            }
            if (!Float.isFinite(rowCenters[i])) {
                throw new IllegalArgumentException("Row centers must be finite");
            }
            visible |= scales[i] > 0f && opacities[i] > 0f;
            settled &= scales[i] == 1f && opacities[i] == 1f
                    && rowCenters[i] == top + (i + 0.5f) * rowHeight;
        }
        if (!visible) return null;
        if (settled) return rightAlignedRows(right, top, rowHeight, radius, widths);

        List<Rect> rectangles = new ArrayList<>();
        float[] primitiveOpacities = new float[(widths.length * 2 - 1) * 2];
        for (int i = 0; i < widths.length; i++) {
            boolean first = i == 0;
            boolean last = i == widths.length - 1;
            float left = right - widths[i];
            float nextLeft = last ? right : right - widths[i + 1];
            float y = rowCenters[i] - rowHeight * 0.5f;
            float outerRadius = last ? radius : Math.min(radius, nextLeft - left);
            if (scales[i] > 0f && opacities[i] > 0f) {
                primitiveOpacities[rectangles.size() * 2] = opacities[i];
                primitiveOpacities[rectangles.size() * 2 + 1] = scales[i];
                rectangles.add(scaled(new Rect(left, y, widths[i], rowHeight,
                        new CornerRadii(first ? radius : 0f, first ? radius : 0f,
                                last ? radius : 0f, outerRadius)),
                        right, rowCenters[i], scales[i]));
            }
            // Preserve the static primitive order, but the patch belongs to the LOWER row.
            if (!last && radius > 0f && nextLeft - left >= 2f
                    && scales[i + 1] > 0f && opacities[i + 1] > 0f) {
                float innerRadius = Math.min(radius, nextLeft - left);
                primitiveOpacities[rectangles.size() * 2] = opacities[i + 1];
                primitiveOpacities[rectangles.size() * 2 + 1] = scales[i + 1];
                rectangles.add(scaled(new Rect(nextLeft - innerRadius, rowCenters[i + 1] - rowHeight * 0.5f,
                        innerRadius, innerRadius, new CornerRadii(-innerRadius, 0f, 0f, 0f)),
                        right, rowCenters[i + 1], scales[i + 1]));
            }
        }
        return new RoundedRectUnion(rectangles, primitiveOpacities);
    }

    private static Rect scaled(Rect rect, float pivotX, float pivotY, float scale) {
        // Retain bit-identical static geometry at the settled endpoint.
        if (scale == 1f) return rect;
        CornerRadii radii = rect.radii();
        return new Rect(pivotX + (rect.x() - pivotX) * scale,
                pivotY + (rect.y() - pivotY) * scale,
                rect.width() * scale, rect.height() * scale,
                new CornerRadii(radii.topLeft() * scale, radii.topRight() * scale,
                        radii.bottomRight() * scale, radii.bottomLeft() * scale));
    }

    /** Builds independent shapes; later changes to the builder do not affect earlier builds. */
    public static final class Builder {
        private final List<Rect> rectangles = new ArrayList<>();

        private Builder() {}

        public Builder rect(float x, float y, float width, float height, float radius) {
            return rect(x, y, width, height, CornerRadii.all(radius));
        }

        public Builder rect(float x, float y, float width, float height, CornerRadii radii) {
            if (radii.topLeft() < 0f || radii.topRight() < 0f
                    || radii.bottomRight() < 0f || radii.bottomLeft() < 0f) {
                throw new IllegalArgumentException("Use concaveTopLeft() instead of negative corner radii");
            }
            rectangles.add(new Rect(x, y, width, height, radii));
            return this;
        }

        /**
         * Adds a radius-sized square filled outside a circle centered at its bottom-left corner.
         * Beyond either tangent, the union shader measures distance to the arc's endpoints.
         */
        public Builder concaveTopLeft(float x, float y, float radius) {
            if (!(radius > 0f) || !Float.isFinite(radius)) {
                throw new IllegalArgumentException("Fillet radius must be positive and finite");
            }
            rectangles.add(new Rect(x, y, radius, radius, new CornerRadii(-radius, 0f, 0f, 0f)));
            return this;
        }

        public RoundedRectUnion build() {
            return new RoundedRectUnion(rectangles);
        }
    }

    /** Whether the weighted shader and its per-primitive opacity/row-scale stream are required. */
    public boolean hasOpacity() {
        return opacityData != null;
    }

    /**
     * Returns two RGBA32F texels per primitive. Static shapes upload once and own their buffer;
     * changing shapes upload into the encoder's transient storage on each call.
     *
     * <p>Bind an explicit full backing view,
     * {@code new GpuBufferSlice(slice.buffer(), 0L, slice.buffer().size())}, as {@code ShapeRects}.
     * The buffer overload cannot slice transient buffers, and OpenGL ignores texel-buffer ranges.
     * Weighted draws use {@link #ranges} to delimit the actual primitive data.
     * Keep this shape alive until queued draws have been encoded; transient slices then remain
     * valid until encoder completion without retaining this shape's CPU storage.
     */
    public GpuBufferSlice geometry(CommandEncoder encoder) {
        if (closed) throw new IllegalStateException("This rectangle union has been closed");
        if (hasOpacity()) return upload(encoder, data, 4 * Float.BYTES);
        if (buffer == null) {
            buffer = RenderSystem.getDevice().createBuffer(
                    () -> "atlas rounded rectangle union", GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, data);
            Reference.reachabilityFence(data);
        }
        return buffer.slice();
    }

    /**
     * Returns one RG32F texel (opacity, original row scale) per primitive, or {@code null} for
     * static geometry. Bind an explicit full backing slice as {@code ShapeOpacity}, as in {@link #geometry}.
     */
    public GpuBufferSlice opacity(CommandEncoder encoder) {
        if (closed) throw new IllegalStateException("This rectangle union has been closed");
        return opacityData == null ? null : upload(encoder, opacityData, 2 * Float.BYTES);
    }

    /**
     * Uploads the weighted shader's 16-byte std140 {@code ShapeRanges} block: geometry start in
     * RGBA32F texels, opacity start in RG32F texels, primitive count, unused. Pass the slices
     * returned by this draw's {@link #geometry} and {@link #opacity} calls; bind both texel streams
     * as explicit full backing slices on every backend. Static draws do not require this block.
     */
    public GpuBufferSlice ranges(CommandEncoder encoder, GpuBufferSlice geometry, GpuBufferSlice opacity) {
        if (closed) throw new IllegalStateException("This rectangle union has been closed");
        if (!hasOpacity()) throw new IllegalStateException("Static unions do not have weighted ranges");
        ByteBuffer ranges = encoder.transientMemory().allocateCpu(16L, Integer.BYTES).order(ByteOrder.nativeOrder());
        ranges.putInt(Math.toIntExact(geometry.offset() / (4 * Float.BYTES)));
        ranges.putInt(Math.toIntExact(opacity.offset() / (2 * Float.BYTES)));
        ranges.putInt(data.remaining() / (8 * Float.BYTES)).putInt(0).flip();
        return encoder.transientMemory().uploadGpu(ranges,
                RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(),
                GpuBuffer.USAGE_UNIFORM).slice(0L, 16L);
    }

    private static GpuBufferSlice upload(CommandEncoder encoder, ByteBuffer source, int texelBytes) {
        // Both backends copy the native bytes synchronously into encoder-owned memory.
        // The view is bound at offset zero, so only the indexed texel needs element alignment;
        // device minTexelBufferOffsetAlignment never applies to these suballocations.
        GpuBufferSlice result = encoder.transientMemory()
                .uploadGpu(source, texelBytes, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER);
        Reference.reachabilityFence(source);
        // Uploads may round allocation lengths up: padding must never become a primitive.
        return result.slice(0L, source.remaining());
    }
    public float left() { return left; }
    public float top() { return top; }
    public float right() { return right; }
    public float bottom() { return bottom; }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (buffer != null) {
            buffer.close();
            buffer = null;
        }
    }
}

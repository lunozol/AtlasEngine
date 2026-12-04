package io.github.atlas.engine.render.font;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.atlas.engine.render.api.Gradient;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Immutable, absolute local glyph quads in the renderer's 24-byte vertex format.
 * The creator owns one reference; queued draws must retain/release their own references.
 * Closing releases only the creator's reference, and final GPU disposal is fenced.
 * CPU-only construction and disposal never initialize the render system. Upload on the render thread.
 */
public final class TextMesh implements AutoCloseable {
    private static final int BYTES_PER_QUAD = 4 * 24;

    private final ByteBuffer data;
    private final int storageBytes;
    private final float left, top, right, bottom;
    private final float paintLeft, paintTop, paintWidth, paintHeight;
    private GpuBuffer buffer;
    private int references = 1;
    private boolean ownerClosed;

    private TextMesh(Builder builder) {
        builder.data.flip();
        this.data = builder.data.slice().asReadOnlyBuffer().order(ByteOrder.nativeOrder());
        this.storageBytes = builder.data.capacity();
        this.left = builder.quads == 0 ? 0f : builder.left;
        this.top = builder.quads == 0 ? 0f : builder.top;
        this.right = builder.quads == 0 ? 0f : builder.right;
        this.bottom = builder.quads == 0 ? 0f : builder.bottom;
        this.paintLeft = builder.paintLeft;
        this.paintTop = builder.paintTop;
        this.paintWidth = builder.paintWidth;
        this.paintHeight = builder.paintHeight;
    }

    public int quadCount() { return data.limit() / BYTES_PER_QUAD; }
    public int byteSize() { return data.limit(); }
    public float left() { return left; }
    public float top() { return top; }
    public float right() { return right; }
    public float bottom() { return bottom; }

    /** Reuses retained logical/typographic bounds, without reading glyph vertices or measuring text. */
    public Gradient.Paint paint(Gradient gradient) {
        return gradient.paint(paintLeft, paintTop, paintWidth, paintHeight);
    }

    /** Read-only native-order view, positioned at zero, limited to the actual vertices. */
    public ByteBuffer vertexData() {
        return data.asReadOnlyBuffer().order(ByteOrder.nativeOrder());
    }

    /** Lazily creates one immutable GPU buffer, reused until the last reference is released. */
    public synchronized GpuBuffer vertexBuffer() {
        if (references == 0) throw new IllegalStateException("This text mesh has been released");
        if (byteSize() == 0) throw new IllegalStateException("An empty text mesh has no vertex buffer");
        if (buffer == null) {
            buffer = RenderSystem.getDevice().createBuffer(
                    () -> "atlas retained text mesh", GpuBuffer.USAGE_VERTEX, vertexData());
        }
        return buffer;
    }

    public synchronized void retain() {
        if (references == 0) throw new IllegalStateException("This text mesh has been released");
        references++;
    }

    public synchronized void release() {
        if (references == 0) throw new IllegalStateException("This text mesh has already been released");
        if (--references == 0 && buffer != null) {
            GpuBuffer retired = buffer;
            buffer = null;
            RenderSystem.queueFencedTask(retired::close);
        }
    }

    @Override
    public synchronized void close() {
        if (ownerClosed) return;
        ownerClosed = true;
        release();
    }

    int storageBytes() { return storageBytes; }

    /** Font traversal supplies already aligned and rounded absolute local glyph coordinates. */
    static final class Builder {
        private final ByteBuffer data;
        private int quads;
        private float left = Float.POSITIVE_INFINITY, top = Float.POSITIVE_INFINITY;
        private float right = Float.NEGATIVE_INFINITY, bottom = Float.NEGATIVE_INFINITY;
        private float paintLeft, paintTop, paintWidth, paintHeight;

        Builder(int maximumQuads) {
            data = ByteBuffer.allocateDirect(Math.multiplyExact(maximumQuads, BYTES_PER_QUAD))
                    .order(ByteOrder.nativeOrder());
        }

        void paintBounds(float left, float top, float width, float height) {
            this.paintLeft = left;
            this.paintTop = top;
            this.paintWidth = width;
            this.paintHeight = height;
        }

        void quad(float left, float top, float right, float bottom,
                  float u0, float v0, float u1, float v1, int color) {
            vertex(left, top, u0, v0, color);
            vertex(left, bottom, u0, v1, color);
            vertex(right, bottom, u1, v1, color);
            vertex(right, top, u1, v0, color);
            this.left = Math.min(this.left, left);
            this.top = Math.min(this.top, top);
            this.right = Math.max(this.right, right);
            this.bottom = Math.max(this.bottom, bottom);
            quads++;
        }

        private void vertex(float x, float y, float u, float v, int argb) {
            data.putFloat(x).putFloat(y).putFloat(0f).putFloat(u).putFloat(v);
            data.put((byte) (argb >>> 16)).put((byte) (argb >>> 8))
                    .put((byte) argb).put((byte) (argb >>> 24));
        }

        TextMesh build() { return new TextMesh(this); }
    }
}

package io.github.atlas.engine.render.pipeline;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import io.github.atlas.engine.render.api.CanvasBackend;
import io.github.atlas.engine.render.api.CanvasFont;
import io.github.atlas.engine.render.api.CanvasLayer;
import io.github.atlas.engine.render.api.CanvasShape;
import io.github.atlas.engine.render.api.CornerRadii;
import io.github.atlas.engine.render.api.Gradient;
import io.github.atlas.engine.render.api.RoundedRectUnion;
import io.github.atlas.engine.render.api.ShadowSpec;
import io.github.atlas.engine.render.font.MsdfFont;
import io.github.atlas.engine.render.font.MsdfFontManager;
import io.github.atlas.engine.render.font.TextMesh;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.Projection;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;

public class BatchManager implements AutoCloseable, CanvasBackend {

    private static final int INITIAL_CAPACITY = 1024 * 1024; // 1 MB
    private static final Vector4f WHITE = new Vector4f(1f, 1f, 1f, 1f);
    private ByteBuffer bgBuffer;
    private ByteBuffer screenBuffer;
    private ByteBuffer fgBuffer;


    public enum PipelineType {
        SDF_RECT,
        MSDF_TEXT,
        SDF_UNION
    }

    /** Ordered draw sources; adjacent streamed glyphs share a range, never cross a retained mesh. */
    static final class TextSource {
        final TextMesh mesh;
        final int byteOffset;
        int byteLength;
        int quadCount;
        ByteBuffer cpuVertices;
        GpuBufferSlice vertices;

        TextSource(TextMesh mesh, int byteOffset) {
            this.mesh = mesh;
            this.byteOffset = byteOffset;
        }
    }

    private static class Section {
        PipelineType type;
        MsdfFont font;
        final Matrix4f pose;
        final float globalAlpha;
        final Vector4f colorModulator;
        final boolean scissored;
        final double scissorLeft, scissorTop, scissorRight, scissorBottom;
        final float scissorRadius;
        int scissorX, scissorY, scissorWidth, scissorHeight;
        GpuBufferSlice roundedScissor;
        int quadCount;
        int byteOffset;
        int byteLength;
        RoundedRectUnion unionShape;
        GpuBufferSlice unionGeometry;
        GpuBufferSlice unionOpacity;
        GpuBufferSlice unionRanges;
        ShadowSpec shadow = ShadowSpec.NONE;
        Gradient.Paint paint;
        float blurRadius;
        float strokeWidth;
        int strokeColor;
        float fillFraction;
        int fillColor;
        float left = Float.POSITIVE_INFINITY;
        float top = Float.POSITIVE_INFINITY;
        float right = Float.NEGATIVE_INFINITY;
        float bottom = Float.NEGATIVE_INFINITY;
        TextShadowRenderer.Prepared preparedShadow;
        final List<TextSource> textSources;
        // A changing streamed label must not allocate new cached textures every frame.
        boolean retainedText = true;
        GpuBufferSlice mergedVertices;

        Section(PipelineType type, MsdfFont font, State state, int byteOffset) {
            this.type = type;
            this.font = font;
            this.pose = new Matrix4f(state.pose);
            this.globalAlpha = state.alpha;
            this.colorModulator = globalAlpha == 1f ? WHITE : new Vector4f(1f, 1f, 1f, globalAlpha);
            State.Scissor scissor = state.scissor;
            scissored = scissor != null;
            scissorLeft = scissored ? scissor.left : 0d;
            scissorTop = scissored ? scissor.top : 0d;
            scissorRight = scissored ? scissor.right : 0d;
            scissorBottom = scissored ? scissor.bottom : 0d;
            scissorRadius = scissored ? (float) scissor.radius : 0f;
            this.byteOffset = byteOffset;
            this.textSources = type == PipelineType.MSDF_TEXT ? new ArrayList<>() : List.of();
        }

        boolean matchesScissor(State.Scissor scissor) {
            return scissor == null ? !scissored : scissored
                    && scissorLeft == scissor.left && scissorTop == scissor.top
                    && scissorRight == scissor.right && scissorBottom == scissor.bottom
                    && scissorRadius == scissor.radius;
        }

        void prepareScissor(int guiScale, int width, int height) {
            if (!scissored) return;
            scissorX = (int) Math.clamp(Math.floor(scissorLeft * guiScale), 0d, width);
            int top = (int) Math.clamp(Math.floor(scissorTop * guiScale), 0d, height);
            int right = (int) Math.clamp(Math.ceil(scissorRight * guiScale), 0d, width);
            int bottom = (int) Math.clamp(Math.ceil(scissorBottom * guiScale), 0d, height);
            scissorY = height - bottom;
            scissorWidth = right - scissorX;
            scissorHeight = bottom - top;
        }

        boolean visible() {
            return quadCount > 0 && (!scissored || scissorWidth > 0 && scissorHeight > 0);
        }
    }

    private final List<Section> bgSections = new ArrayList<>();
    private final List<Section> screenSections = new ArrayList<>();
    private final List<Section> fgSections = new ArrayList<>();

    private final State state = new State();

    /** Mutable recording state only; submitted sections always own separate immutable snapshots. */
    static final class State {
        final Matrix4f pose = new Matrix4f();
        float alpha = 1f;
        CanvasLayer layer = CanvasLayer.SCREEN;
        private final List<SavedState> stack = new ArrayList<>();
        private int depth;
        private final List<Scissor> scissors = new ArrayList<>();
        private int scissorDepth;
        Scissor scissor;

        static final class Scissor {
            double left, top, right, bottom;
            double radius;

            boolean empty() {
                return !(right > left && bottom > top);
            }

            void set(Matrix4f pose, float x, float y, float width, float height, float radius, Scissor parent) {
                if (!Float.isFinite(radius) || radius < 0f) {
                    throw new IllegalArgumentException("Scissor radius must be finite and nonnegative");
                }
                if (width <= 0f || height <= 0f || parent != null && parent.empty()) {
                    left = top = right = bottom = this.radius = 0d;
                    return;
                }
                double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
                double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
                double minW = Double.POSITIVE_INFINITY, maxW = Double.NEGATIVE_INFINITY;
                for (int corner = 0; corner < 4; corner++) {
                    double cx = (corner & 1) == 0 ? x : (double) x + width;
                    double cy = (corner & 2) == 0 ? y : (double) y + height;
                    double w = pose.m03() * cx + pose.m13() * cy + pose.m33();
                    double px = pose.m00() * cx + pose.m10() * cy + pose.m30();
                    double py = pose.m01() * cx + pose.m11() * cy + pose.m31();
                    if (!Double.isFinite(w) || !Double.isFinite(px) || !Double.isFinite(py)) {
                        throw new IllegalArgumentException("Scissor transform must be finite");
                    }
                    minW = Math.min(minW, w);
                    maxW = Math.max(maxW, w);
                    if (w != 0d) {
                        px /= w;
                        py /= w;
                        minX = Math.min(minX, px);
                        minY = Math.min(minY, py);
                        maxX = Math.max(maxX, px);
                        maxY = Math.max(maxY, py);
                    }
                }
                // A projective horizon has no finite corner-bounded image.
                if (minW <= 0d && maxW >= 0d) {
                    minX = minY = Double.NEGATIVE_INFINITY;
                    maxX = maxY = Double.POSITIVE_INFINITY;
                }
                left = parent == null ? minX : Math.max(minX, parent.left);
                top = parent == null ? minY : Math.max(minY, parent.top);
                right = parent == null ? maxX : Math.min(maxX, parent.right);
                bottom = parent == null ? maxY : Math.min(maxY, parent.bottom);
                double scaleX = Math.hypot(pose.m00(), pose.m01());
                double scaleY = Math.hypot(pose.m10(), pose.m11());
                double transformedRadius = radius * Math.max(scaleX, scaleY);
                if (!Double.isFinite(transformedRadius)) {
                    throw new IllegalArgumentException("Scissor radius transform must be finite");
                }
                if (parent == null || left == minX && top == minY && right == maxX && bottom == maxY) {
                    this.radius = transformedRadius;
                } else if (left == parent.left && top == parent.top
                        && right == parent.right && bottom == parent.bottom) {
                    this.radius = parent.radius;
                } else {
                    this.radius = parent.radius == 0d ? transformedRadius
                            : transformedRadius == 0d ? parent.radius : Math.min(parent.radius, transformedRadius);
                }
            }
        }

        private static final class SavedState {
            final Matrix4f pose = new Matrix4f();
            float alpha;
            CanvasLayer layer;
        }

        void begin(Matrix4f initialPose) {
            if (initialPose == null) pose.identity();
            else pose.set(initialPose);
            alpha = 1f;
            layer = CanvasLayer.SCREEN;
            depth = 0;
            scissorDepth = 0;
            scissor = null;
        }

        void push() {
            if (depth == stack.size()) stack.add(new SavedState());
            SavedState saved = stack.get(depth++);
            saved.pose.set(pose);
            saved.alpha = alpha;
            saved.layer = layer;
        }

        void pop() {
            if (depth == 0) throw new IllegalStateException("Canvas2D.pop() without a matching push()");
            SavedState saved = stack.get(--depth);
            pose.set(saved.pose);
            alpha = saved.alpha;
            layer = saved.layer;
        }
        void rotate(float radians) {
            pose.rotateZ(radians);
        }

        void globalAlpha(float value) {
            if (!Float.isFinite(value)) throw new IllegalArgumentException("Global alpha must be finite");
            alpha = Math.clamp(value, 0f, 1f);
        }

        void pushScissor(float x, float y, float width, float height, float radius) {
            if (!Float.isFinite(x) || !Float.isFinite(y)
                    || !Float.isFinite(width) || !Float.isFinite(height)) {
                throw new IllegalArgumentException("Scissor bounds must be finite");
            }
            if (scissorDepth == scissors.size()) scissors.add(new Scissor());
            Scissor next = scissors.get(scissorDepth);
            next.set(pose, x, y, width, height, radius, scissor);
            scissor = next;
            scissorDepth++;
        }

        void pushScissor(float x, float y, float width, float height) {
            pushScissor(x, y, width, height, 0f);
        }

        void popScissor() {
            if (scissorDepth == 0) {
                throw new IllegalStateException("Canvas2D.popScissor() without a matching pushScissor()");
            }
            scissorDepth--;
            scissor = scissorDepth == 0 ? null : scissors.get(scissorDepth - 1);
        }
    }

    private Projection guiProjection;
    private ProjectionMatrixBuffer projectionBuffer;
    private final TextShadowRenderer textShadows = new TextShadowRenderer();
    private final BackdropBlurRenderer backdrops = new BackdropBlurRenderer();
    private boolean closed;

    // Compatible all-retained sections keep their original single draw. The ordered mesh
    // identity key is exact (meshes are immutable); the cache owns its copied GPU geometry,
    // not mesh ownership. Both count and bytes are bounded; eviction is fenced after submit.
    private static final int MAX_MESH_RUNS = 64;
    private static final long MAX_MESH_RUN_BYTES = 4L * 1024 * 1024;
    private final LinkedHashMap<MeshRun, GpuBuffer> meshRuns = new LinkedHashMap<>(16, 0.75f, true);
    private final List<GpuBuffer> retiredMeshRuns = new ArrayList<>();
    private long meshRunBytes;

    private static final class MeshRun {
        final WeakReference<?>[] meshes;
        final int bytes;

        MeshRun(List<TextSource> sources, int bytes) {
            meshes = new WeakReference<?>[sources.size()];
            for (int i = 0; i < meshes.length; i++) meshes[i] = new WeakReference<>(sources.get(i).mesh);
            this.bytes = bytes;
        }

        boolean matches(List<TextSource> sources) {
            if (meshes.length != sources.size()) return false;
            for (int i = 0; i < meshes.length; i++) {
                if (meshes[i].get() != sources.get(i).mesh) return false;
            }
            return true;
        }
    }

    private GpuBufferSlice mergedRun(CommandEncoder encoder, List<TextSource> sources) {
        if (sources.size() < 2) return null;
        int bytes = 0;
        for (TextSource source : sources) {
            if (source.mesh == null) return null;
            bytes = Math.addExact(bytes, source.byteLength);
        }
        MeshRun found = null;
        for (MeshRun key : meshRuns.keySet()) {
            if (key.matches(sources)) {
                found = key;
                break;
            }
        }
        if (found != null) return meshRuns.get(found).slice();
        if (bytes > MAX_MESH_RUN_BYTES) return null;
        ByteBuffer vertices = encoder.transientMemory().allocateCpu(bytes, 4L).order(ByteOrder.nativeOrder());
        for (TextSource source : sources) vertices.put(source.cpuVertices.duplicate());
        vertices.flip();
        GpuBuffer buffer = RenderSystem.getDevice().createBuffer(
                () -> "atlas retained text section", GpuBuffer.USAGE_VERTEX, vertices);
        try {
            MeshRun key = new MeshRun(sources, bytes);
            while (meshRuns.size() >= MAX_MESH_RUNS || meshRunBytes + bytes > MAX_MESH_RUN_BYTES) {
                var oldest = meshRuns.entrySet().iterator();
                var entry = oldest.next();
                oldest.remove();
                meshRunBytes -= entry.getKey().bytes;
                retiredMeshRuns.add(entry.getValue());
            }
            meshRuns.put(key, buffer);
            meshRunBytes += bytes;
            return buffer.slice();
        } catch (RuntimeException | Error failure) {
            retiredMeshRuns.add(buffer);
            throw failure;
        }
    }

    private void fenceMeshRuns() {
        if (retiredMeshRuns.isEmpty()) return;
        List<GpuBuffer> buffers = List.copyOf(retiredMeshRuns);
        retiredMeshRuns.clear();
        RenderSystem.queueFencedTask(() -> buffers.forEach(GpuBuffer::close));
    }

    public BatchManager() {
        this.bgBuffer = ByteBuffer.allocateDirect(INITIAL_CAPACITY).order(ByteOrder.nativeOrder());
        this.screenBuffer = ByteBuffer.allocateDirect(INITIAL_CAPACITY).order(ByteOrder.nativeOrder());
        this.fgBuffer = ByteBuffer.allocateDirect(INITIAL_CAPACITY).order(ByteOrder.nativeOrder());
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> close());
    }

    /** Rendering hooks stop recording once client shutdown has disposed GPU resources. */
    public boolean isClosed() {
        return closed;
    }

    public void begin(Matrix4f pose) {
        state.begin(pose);
    }

    public void push() {
        state.push();
    }

    public void pop() {
        state.pop();
    }

    public void pushScissor(float x, float y, float width, float height, float radius) {
        state.pushScissor(x, y, width, height, radius);
    }

    public void pushScissor(float x, float y, float width, float height) {
        pushScissor(x, y, width, height, 0f);
    }

    public void popScissor() {
        state.popScissor();
    }

    public boolean isScissorEmpty() {
        return state.scissor != null && state.scissor.empty();
    }

    public void translate(float x, float y) {
        state.pose.translate(x, y, 0f);
    }

    public void scale(float x, float y) {
        state.pose.scale(x, y, 1f);
    }

    public void rotate(float radians) {
        state.rotate(radians);
    }

    public void globalAlpha(float alpha) {
        state.globalAlpha(alpha);
    }

    public float getGlobalAlpha() {
        return state.alpha;
    }

    public void setPose(Matrix4f pose) {
        if (pose != null) {
            state.pose.set(pose);
        } else {
            state.pose.identity();
        }
    }

    public void setLayer(CanvasLayer layer) {
        state.layer = (layer != null) ? layer : CanvasLayer.SCREEN;
    }

    private ByteBuffer getActiveBuffer() {
        return switch (state.layer) {
            case BACKGROUND -> bgBuffer;
            case SCREEN -> screenBuffer;
            case FOREGROUND -> fgBuffer;
        };
    }

    private void setActiveBuffer(ByteBuffer newBuf) {
        switch (state.layer) {
            case BACKGROUND -> bgBuffer = newBuf;
            case SCREEN -> screenBuffer = newBuf;
            case FOREGROUND -> fgBuffer = newBuf;
        }
    }

    private List<Section> getActiveSections() {
        return switch (state.layer) {
            case BACKGROUND -> bgSections;
            case SCREEN -> screenSections;
            case FOREGROUND -> fgSections;
        };
    }

    private void ensureCapacity(int bytesNeeded) {
        ByteBuffer buf = getActiveBuffer();
        if (buf.remaining() < bytesNeeded) {
            int newCap = Math.max(buf.capacity() * 2, buf.position() + bytesNeeded);
            ByteBuffer newBuf = ByteBuffer.allocateDirect(newCap).order(ByteOrder.nativeOrder());
            buf.flip();
            newBuf.put(buf);
            setActiveBuffer(newBuf);
        }
    }

    private Section getOrCreateSection(PipelineType type, MsdfFont font, ShadowSpec shadow, Gradient.Paint paint) {
        List<Section> sections = getActiveSections();
        ByteBuffer buf = getActiveBuffer();

        if (!sections.isEmpty()) {
            Section last = sections.get(sections.size() - 1);
            if (last.type == type && last.font == font && last.pose.equals(state.pose)
                    && last.globalAlpha == state.alpha
                    && last.matchesScissor(state.scissor)
                    && last.shadow.equals(shadow) && java.util.Objects.equals(last.paint, paint)
                    && last.blurRadius == 0f && last.strokeWidth == 0f && last.fillFraction == 0f) {
                return last;
            }
        }

        Section section = new Section(type, font, state, buf.position());
        section.shadow = shadow;
        section.paint = paint;
        sections.add(section);
        return section;
    }

    public void drawRoundedRect(
            float x, float y, float width, float height,
            CornerRadii radii,
            int colorArgb,
            ShadowSpec shadow,
            CanvasLayer layer
    ) {
        drawRoundedRect(x, y, width, height, radii, colorArgb, shadow, layer, null, 0f, 0f, 0, 0f, 0);
    }

    public void drawRoundedRect(
            float x, float y, float width, float height, CornerRadii radii,
            int colorArgb, ShadowSpec shadow, CanvasLayer layer, Gradient gradient, float blurRadius,
            float strokeWidth, int strokeColor, float fillFraction, int fillColor
    ) {
        if (state.alpha == 0f || isScissorEmpty()) return;
        if (shadow == null) shadow = ShadowSpec.NONE;
        if (width <= 0f || height <= 0f) return;
        strokeWidth = strokeWidth > 0f && (strokeColor >>> 24) != 0
                ? Math.min(strokeWidth, Math.max(width, height)) : 0f;
        if ((fillColor >>> 24) == 0) fillFraction = 0f;
        boolean opaqueFill = gradient == null ? (colorArgb >>> 24) == 255 : gradient.isOpaque();
        if (opaqueFill && (strokeWidth == 0f || (strokeColor >>> 24) == 255)) blurRadius = 0f;
        if ((gradient == null ? (colorArgb >>> 24) == 0 : !gradient.isVisible())
                && (shadow.argbColor() >>> 24) == 0 && blurRadius <= 0f && strokeWidth == 0f && fillFraction <= 0f) return;
        if (layer != null) state.layer = layer;
        Gradient.Paint paint = gradient == null ? null : gradient.paint(x + strokeWidth, y + strokeWidth,
                Math.max(0f, width - 2f * strokeWidth), Math.max(0f, height - 2f * strokeWidth));
        Section section;
        if (blurRadius > 0f || strokeWidth > 0f || fillFraction > 0f) {
            section = new Section(PipelineType.SDF_RECT, null, state, getActiveBuffer().position());
            section.paint = paint;
            section.blurRadius = blurRadius;
            section.strokeWidth = strokeWidth;
            section.strokeColor = strokeColor;
            section.fillFraction = fillFraction;
            section.fillColor = fillColor;
            section.left = x;
            section.top = y;
            section.right = x + width;
            section.bottom = y + height;
            getActiveSections().add(section);
        } else {
            section = getOrCreateSection(PipelineType.SDF_RECT, null, ShadowSpec.NONE, paint);
        }

        if (radii == null) radii = CornerRadii.ZERO;

        float offX = shadow.offsetX();
        float offY = shadow.offsetY();
        float blurSigma = 0.5f * shadow.blurRadius();
        float spread = shadow.spread();
        int shadowColor = shadow.argbColor();

        float margin = ((shadowColor >>> 24) > 0 && shadow.blurRadius() > 0f)
                ? (3.0f * blurSigma + Math.max(spread, 0.0f) + 2.0f)
                : 0f;

        float minX = x - (Math.max(0f, -offX) + margin);
        float minY = y - (Math.max(0f, -offY) + margin);
        float maxX = x + width + (Math.max(0f,  offX) + margin);
        float maxY = y + height + (Math.max(0f,  offY) + margin);

        float cx = x + width * 0.5f;
        float cy = y + height * 0.5f;
        float hw = width * 0.5f;
        float hh = height * 0.5f;

        ensureCapacity(4 * 68);
        ByteBuffer buf = getActiveBuffer();

        putRectVertex(buf, minX, minY, colorArgb, cx, cy, hw, hh, radii, offX, offY, blurSigma, spread, shadowColor);
        putRectVertex(buf, minX, maxY, colorArgb, cx, cy, hw, hh, radii, offX, offY, blurSigma, spread, shadowColor);
        putRectVertex(buf, maxX, maxY, colorArgb, cx, cy, hw, hh, radii, offX, offY, blurSigma, spread, shadowColor);
        putRectVertex(buf, maxX, minY, colorArgb, cx, cy, hw, hh, radii, offX, offY, blurSigma, spread, shadowColor);

        section.quadCount++;
        section.byteLength += 4 * 68;
    }

    public void drawRoundedRectUnion(CanvasShape shape, int colorArgb, ShadowSpec shadow, CanvasLayer layer) {
        drawRoundedRectUnion(shape, colorArgb, shadow, layer, null, 0f);
    }

    public void drawRoundedRectUnion(CanvasShape shape, int colorArgb, ShadowSpec shadow,
                                     CanvasLayer layer, Gradient gradient, float blurRadius) {
        if (state.alpha == 0f || isScissorEmpty()) return;
        if (!(shape instanceof RoundedRectUnion union)) {
            throw new IllegalArgumentException("The Minecraft backend requires a RoundedRectUnion shape");
        }
        if (shadow == null) shadow = ShadowSpec.NONE;
        if (gradient == null ? (colorArgb >>> 24) == 255 : gradient.isOpaque()) blurRadius = 0f;
        if ((shadow.argbColor() >>> 24) == 0
                && (gradient == null ? (colorArgb >>> 24) == 0 : !gradient.isVisible())
                && blurRadius <= 0f) return;
        setLayer(layer);
        ensureCapacity(4 * 68);
        ByteBuffer buf = getActiveBuffer();
        Section section = new Section(PipelineType.SDF_UNION, null, state, buf.position());
        section.unionShape = union;
        section.paint = gradient == null ? null : gradient.paint(
                shape.left(), shape.top(), shape.right() - shape.left(), shape.bottom() - shape.top());
        section.blurRadius = blurRadius;
        section.left = shape.left();
        section.top = shape.top();
        section.right = shape.right();
        section.bottom = shape.bottom();
        section.quadCount = 1;
        section.byteLength = 4 * 68;
        getActiveSections().add(section);

        float sigma = 0.5f * shadow.blurRadius();
        float margin = 3f * sigma + Math.max(0f, shadow.spread()) + 2f;
        float minX = shape.left() + Math.min(0f, shadow.offsetX()) - margin;
        float minY = shape.top() + Math.min(0f, shadow.offsetY()) - margin;
        float maxX = shape.right() + Math.max(0f, shadow.offsetX()) + margin;
        float maxY = shape.bottom() + Math.max(0f, shadow.offsetY()) + margin;
        putRectVertex(buf, minX, minY, colorArgb, 0, 0, 0, 0, CornerRadii.ZERO,
                shadow.offsetX(), shadow.offsetY(), sigma, shadow.spread(), shadow.argbColor());
        putRectVertex(buf, minX, maxY, colorArgb, 0, 0, 0, 0, CornerRadii.ZERO,
                shadow.offsetX(), shadow.offsetY(), sigma, shadow.spread(), shadow.argbColor());
        putRectVertex(buf, maxX, maxY, colorArgb, 0, 0, 0, 0, CornerRadii.ZERO,
                shadow.offsetX(), shadow.offsetY(), sigma, shadow.spread(), shadow.argbColor());
        putRectVertex(buf, maxX, minY, colorArgb, 0, 0, 0, 0, CornerRadii.ZERO,
                shadow.offsetX(), shadow.offsetY(), sigma, shadow.spread(), shadow.argbColor());
    }

    private void putRectVertex(
            ByteBuffer buf,
            float px, float py,
            int color,
            float cx, float cy, float hw, float hh,
            CornerRadii r,
            float offX, float offY, float blurSigma, float spread,
            int shadowColor
    ) {
        buf.putFloat(px).putFloat(py).putFloat(0.0f);
        putColor(buf, color);
        buf.putFloat(cx).putFloat(cy).putFloat(hw).putFloat(hh);
        buf.putFloat(r.topRight()).putFloat(r.bottomRight()).putFloat(r.topLeft()).putFloat(r.bottomLeft());
        buf.putFloat(offX).putFloat(offY).putFloat(blurSigma).putFloat(spread);
        putColor(buf, shadowColor);
    }

    /**
     * Appends an unexpanded face quad. Shadows are section-level coverage masks in local GUI units;
     * font, pose, layer and shadow style delimit sections, while face colors may vary per glyph.
     */
    public void drawTextQuad(
            MsdfFont font,
            float left, float top, float right, float bottom,
            float u0, float v0, float u1, float v1,
            int colorArgb,
            ShadowSpec shadow,
            CanvasLayer layer
    ) {
        drawTextQuad(font, left, top, right, bottom, u0, v0, u1, v1, colorArgb, shadow, layer, null);
    }

    public void drawTextQuad(
            MsdfFont font, float left, float top, float right, float bottom,
            float u0, float v0, float u1, float v1, int colorArgb,
            ShadowSpec shadow, CanvasLayer layer, Gradient.Paint paint
    ) {
        if (state.alpha == 0f || isScissorEmpty()) return;
        if (layer != null) state.layer = layer;
        if (shadow == null) shadow = ShadowSpec.NONE;
        if ((paint == null ? (colorArgb >>> 24) == 0 : !paint.gradient().isVisible())
                && (shadow.argbColor() >>> 24) == 0) return;
        Section section = getOrCreateSection(PipelineType.MSDF_TEXT, font, shadow, paint);
        section.retainedText = false;

        ensureCapacity(4 * 24);
        ByteBuffer buf = getActiveBuffer();
        TextSource source = section.textSources.isEmpty() ? null
                : section.textSources.get(section.textSources.size() - 1);
        if (source == null || source.mesh != null) {
            source = new TextSource(null, buf.position());
            section.textSources.add(source);
        }
        source.quadCount++;
        source.byteLength += 4 * 24;
        putTextVertex(buf, left, top, u0, v0, colorArgb);
        putTextVertex(buf, left, bottom, u0, v1, colorArgb);
        putTextVertex(buf, right, bottom, u1, v1, colorArgb);
        putTextVertex(buf, right, top, u1, v0, colorArgb);
        section.left = Math.min(section.left, left);
        section.top = Math.min(section.top, top);
        section.right = Math.max(section.right, right);
        section.bottom = Math.max(section.bottom, bottom);
        section.quadCount++;
        section.byteLength += 4 * 24;
    }

    /**
     * Records immutable absolute-local glyph geometry without copying or uploading its vertices.
     * Queue ownership is released after submission (or discard), independently of cache ownership.
     * Retained and streamed sources remain in face order and share one section coverage union.
     */
    public void drawTextMesh(MsdfFont font, TextMesh mesh, ShadowSpec shadow, CanvasLayer layer) {
        drawTextMesh(font, mesh, shadow, layer, null);
    }

    public void drawTextMesh(MsdfFont font, TextMesh mesh, ShadowSpec shadow, CanvasLayer layer, Gradient.Paint paint) {
        if (state.alpha == 0f || isScissorEmpty() || mesh.quadCount() == 0) return;
        if (shadow == null) shadow = ShadowSpec.NONE;
        ByteBuffer vertices = mesh.vertexData();
        if ((shadow.argbColor() >>> 24) == 0 && paint == null) {
            boolean visible = false;
            for (int offset = 23; offset < vertices.limit(); offset += 24) {
                if (vertices.get(offset) != 0) {
                    visible = true;
                    break;
                }
            }
            if (!visible) return;
        }
        if (layer != null) state.layer = layer;
        if (paint != null && !paint.gradient().isVisible() && (shadow.argbColor() >>> 24) == 0) return;
        Section section = getOrCreateSection(PipelineType.MSDF_TEXT, font, shadow, paint);
        TextSource source = new TextSource(mesh, 0);
        source.byteLength = mesh.byteSize();
        source.quadCount = mesh.quadCount();
        source.cpuVertices = vertices;
        mesh.retain();
        try {
            section.textSources.add(source);
        } catch (RuntimeException | Error failure) {
            mesh.release();
            throw failure;
        }
        section.left = Math.min(section.left, mesh.left());
        section.top = Math.min(section.top, mesh.top());
        section.right = Math.max(section.right, mesh.right());
        section.bottom = Math.max(section.bottom, mesh.bottom());
        section.quadCount += mesh.quadCount();
    }

    private void putTextVertex(ByteBuffer buf, float px, float py, float u, float v, int color) {
        buf.putFloat(px).putFloat(py).putFloat(0.0f);
        buf.putFloat(u).putFloat(v);
        putColor(buf, color);
    }

    private void putColor(ByteBuffer buf, int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        buf.put((byte) r).put((byte) g).put((byte) b).put((byte) a);
    }

    public void flushBackground() {
        flushSections(bgSections, bgBuffer, () -> "atlas background 2d pass");
    }

    public void flushScreen() {
        flushSections(screenSections, screenBuffer, () -> "atlas screen 2d pass");
    }

    public void flushForeground() {
        flushSections(fgSections, fgBuffer, () -> "atlas foreground 2d pass");
    }

    public void flushAll() {
        flushBackground();
        flushScreen();
        flushForeground();
    }
    @Override
    public CanvasFont getDefaultFont() {
        return MsdfFontManager.getDefaultFont();
    }

    @Override
    public CanvasFont getFont(String name) {
        return MsdfFontManager.getFont(name);
    }

    @Override
    public void drawText(CanvasFont font, String text, float x, float y, float size, int colorArgb,
                         ShadowSpec shadow, CanvasLayer layer, int alignMask, Gradient gradient, boolean cached) {
        if (!(font instanceof MsdfFont msdfFont)) {
            throw new IllegalArgumentException("The Minecraft backend requires an MsdfFont");
        }
        if (cached) {
            msdfFont.drawCached(this, text, x, y, size, colorArgb, shadow, layer, alignMask, gradient);
        } else {
            msdfFont.draw(this, text, x, y, size, colorArgb, shadow, layer, alignMask, gradient);
        }
    }

    private void flushSections(
            List<Section> sections,
            ByteBuffer dataBuffer,
            Supplier<String> passLabel
    ) {
        try {
            flushQueued(sections, dataBuffer, passLabel);
        } finally {
            discard(sections, dataBuffer);
        }
    }

    private static void discard(List<Section> sections, ByteBuffer dataBuffer) {
        try {
            for (Section section : sections) {
                for (TextSource source : section.textSources) {
                    if (source.mesh != null) source.mesh.release();
                }
            }
        } finally {
            sections.clear();
            dataBuffer.clear();
        }
    }

    private void flushQueued(List<Section> sections, ByteBuffer dataBuffer, Supplier<String> passLabel) {
        if (sections.isEmpty()) return;
        Minecraft minecraft = Minecraft.getInstance();
        Object shaderGeneration = io.github.atlas.engine.mixin.RenderSystemAccessor.atlas$getCurrentPipelineCache();
        if (shaderGeneration == null || minecraft.gui == null || minecraft.gui.overlay() != null) return;
        Window window = minecraft.getWindow();
        if (window == null) return;
        RenderTarget target = minecraft.gameRenderer.mainRenderTarget();
        if (target == null || target.getColorTextureView() == null) return;

        int maxIndexCount = 0;
        for (Section sec : sections) {
            sec.prepareScissor(window.getGuiScale(), target.width, target.height);
            if (sec.visible()) maxIndexCount = Math.max(maxIndexCount, sec.quadCount * 6);
        }
        if (maxIndexCount == 0) return;

        dataBuffer.flip();

        // Match vanilla's fractional GUI extent; rounded layout dimensions must not stretch pixels.
        float canvasW = target.width / (float) window.getGuiScale();
        float canvasH = target.height / (float) window.getGuiScale();
        if (guiProjection == null) {
            guiProjection = new Projection();
        }
        guiProjection.setupOrtho(1000.0F, 11000.0F, canvasW, canvasH, true);
        if (projectionBuffer == null) {
            projectionBuffer = new ProjectionMatrixBuffer("atlas_engine_canvas2d");
        }
        GpuBufferSlice projSlice = projectionBuffer.getBuffer(guiProjection);

        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        boolean submitted = false;
        RenderPass renderPass = null;
        try {
            textShadows.beginFlush(shaderGeneration);
            GpuBufferSlice totalVertexSlice = dataBuffer.hasRemaining()
                    ? encoder.transientMemory().uploadGpu(dataBuffer, 4L, GpuBuffer.USAGE_VERTEX) : null;
            for (Section sec : sections) {
                if (!sec.visible()) continue;
                ByteBuffer scissor = encoder.transientMemory().allocateCpu(32, 4L).order(ByteOrder.nativeOrder());
                if (sec.scissored && sec.scissorRadius > 0f
                        && Double.isFinite(sec.scissorLeft) && Double.isFinite(sec.scissorTop)
                        && Double.isFinite(sec.scissorRight) && Double.isFinite(sec.scissorBottom)) {
                    float scale = window.getGuiScale();
                    float left = (float) (sec.scissorLeft * scale);
                    float top = (float) (sec.scissorTop * scale);
                    float right = (float) (sec.scissorRight * scale);
                    float bottom = (float) (sec.scissorBottom * scale);
                    float radius = Math.min(sec.scissorRadius * scale,
                            Math.max(0f, Math.min(right - left, bottom - top) * 0.5f));
                    scissor.putFloat((left + right) * 0.5f)
                            .putFloat(target.height - (top + bottom) * 0.5f)
                            .putFloat((right - left) * 0.5f).putFloat((bottom - top) * 0.5f)
                            .putFloat(radius).putFloat(0f).putFloat(0f).putFloat(0f);
                } else {
                    scissor.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f)
                            .putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f);
                }
                scissor.flip();
                sec.roundedScissor = encoder.transientMemory().uploadGpu(scissor,
                        RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(),
                        GpuBuffer.USAGE_UNIFORM);
                if (sec.unionShape != null) {
                    sec.unionGeometry = sec.unionShape.geometry(encoder);
                    if (sec.unionShape.hasOpacity()) {
                        sec.unionOpacity = sec.unionShape.opacity(encoder);
                        sec.unionRanges = sec.unionShape.ranges(encoder, sec.unionGeometry, sec.unionOpacity);
                    }
                }
                sec.mergedVertices = mergedRun(encoder, sec.textSources);
                for (TextSource source : sec.textSources) {
                    if (source.mesh != null) {
                        if (sec.mergedVertices == null) source.vertices = source.mesh.vertexBuffer().slice();
                    } else {
                        source.vertices = totalVertexSlice.slice(source.byteOffset, source.byteLength);
                        source.cpuVertices = dataBuffer.slice(source.byteOffset, source.byteLength).order(ByteOrder.nativeOrder());
                    }
                }
                if (sec.type == PipelineType.MSDF_TEXT && (sec.shadow.argbColor() >>> 24) != 0) {
                    sec.preparedShadow = textShadows.prepare(sec.left, sec.top, sec.right, sec.bottom,
                            sec.pose, sec.shadow, target.width / canvasW, target.height / canvasH);
                }
            }
            // Do not replace shared indices after any section has recorded draws.
            RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS).getBuffer(maxIndexCount);
            for (Section sec : sections) {
                if (!sec.visible()) continue;
                TextShadowRenderer.Result shadowResult = null;
                if (sec.preparedShadow != null) {
                    shadowResult = textShadows.find(sec.preparedShadow, sec.font, sec.textSources);
                    if (shadowResult == null) {
                        if (renderPass != null) {
                            renderPass.close();
                            renderPass = null;
                        }
                        shadowResult = textShadows.renderMaskAndBlur(encoder, sec.preparedShadow,
                                sec.font, sec.textSources, sec.mergedVertices, sec.retainedText);
                    }
                }
                BackdropBlurRenderer.Result backdrop = null;
                if (sec.blurRadius > 0f) {
                    if (renderPass != null) {
                        renderPass.close();
                        renderPass = null;
                    }
                    backdrop = backdrops.render(encoder, target.getColorTextureView(), target.width, target.height,
                            canvasW, canvasH, sec.pose, sec.left, sec.top, sec.right, sec.bottom, sec.blurRadius);
                }
                if (renderPass == null) {
                    renderPass = encoder.createRenderPass(passLabel, target.getColorTextureView(),
                            Optional.empty(), target.hasDepth() ? target.getDepthTextureView() : null,
                            OptionalDouble.empty());
                    RenderSystem.bindDefaultUniforms(renderPass);
                    // Keep the Atlas Engine projection local; never overwrite vanilla rendering state.
                    renderPass.setUniform("Projection", projSlice);
                }
                if (sec.scissored) {
                    renderPass.enableScissor(sec.scissorX, sec.scissorY, sec.scissorWidth, sec.scissorHeight);
                } else {
                    renderPass.disableScissor();
                }

                // The engine retains the matrix in its last-transform equality cache.
                // Finish this section's snapshot once; never mutate it after upload.
                sec.pose.translateLocal(0.0F, 0.0F, -11000.0F);
                GpuBufferSlice dynamicTransforms = RenderSystem.getDynamicUniforms().writeTransform(
                        sec.pose, sec.colorModulator);
                if (sec.preparedShadow != null) {
                    textShadows.composite(encoder, renderPass, sec.preparedShadow, shadowResult,
                            sec.shadow, projSlice, dynamicTransforms, sec.roundedScissor);
                }

                RenderPipeline pipeline = switch (sec.type) {
                    case SDF_RECT -> sec.fillFraction > 0f
                            ? ModRenderPipelines.horizontalFill(sec.paint != null, backdrop != null, sec.strokeWidth > 0f)
                            : sec.strokeWidth > 0f
                                    ? ModRenderPipelines.stroke(sec.paint != null, backdrop != null)
                                    : ModRenderPipelines.shape(false, sec.paint != null, backdrop != null);
                    case MSDF_TEXT -> sec.paint == null ? ModRenderPipelines.MSDF_TEXT_PIPELINE
                            : ModRenderPipelines.MSDF_TEXT_GRADIENT_PIPELINE;
                    case SDF_UNION -> sec.unionOpacity != null
                            ? ModRenderPipelines.weightedUnion(sec.paint != null, backdrop != null)
                            : ModRenderPipelines.shape(true, sec.paint != null, backdrop != null);
                };
                if (pipeline == null) continue;
                CompiledRenderPipeline compiled = RenderSystem.getCompiledPipelineNullable(pipeline);
                if (compiled == null) continue;
                renderPass.setPipeline(compiled);
                renderPass.setUniform("Projection", projSlice);
                renderPass.setUniform("DynamicTransforms", dynamicTransforms);
                renderPass.setUniform("RoundedScissor", sec.roundedScissor);
                if (sec.type == PipelineType.MSDF_TEXT && sec.font != null) {
                    renderPass.setUniform("Sampler0", sec.font.getTextureView(), sec.font.getSampler());
                }
                if (sec.unionGeometry != null) {
                    // Both backends bind whole texel buffers. Animated unions carry explicit
                    // offsets/counts, since OpenGL glTexBuffer ignores a slice's range.
                    renderPass.setUniform("ShapeRects", sec.unionOpacity == null ? sec.unionGeometry
                            : new GpuBufferSlice(sec.unionGeometry.buffer(), 0L, sec.unionGeometry.buffer().size()));
                }
                if (sec.unionOpacity != null) {
                    renderPass.setUniform("ShapeOpacity", new GpuBufferSlice(
                            sec.unionOpacity.buffer(), 0L, sec.unionOpacity.buffer().size()));
                    renderPass.setUniform("ShapeRanges", sec.unionRanges);
                }
                if (sec.paint != null) {
                    ByteBuffer paint = encoder.transientMemory().allocateCpu(48, 4L).order(ByteOrder.nativeOrder());
                    sec.paint.write(paint);
                    paint.flip();
                    renderPass.setUniform("GradientPaint", encoder.transientMemory().uploadGpu(paint,
                            RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(),
                            GpuBuffer.USAGE_UNIFORM));
                }
                if (backdrop != null) {
                    renderPass.setUniform("BackdropSampler", backdrop.texture(), backdrop.sampler());
                    renderPass.setUniform("BackdropParams", backdrop.params());
                }
                if (sec.strokeWidth > 0f) {
                    ByteBuffer stroke = encoder.transientMemory().allocateCpu(32, 4L).order(ByteOrder.nativeOrder());
                    float alpha = (sec.strokeColor >>> 24) / 255f;
                    stroke.putFloat(((sec.strokeColor >>> 16) & 255) / 255f * alpha)
                            .putFloat(((sec.strokeColor >>> 8) & 255) / 255f * alpha)
                            .putFloat((sec.strokeColor & 255) / 255f * alpha).putFloat(alpha);
                    stroke.putFloat(sec.strokeWidth).putFloat(0f).putFloat(0f).putFloat(0f).flip();
                    renderPass.setUniform("StrokePaint", encoder.transientMemory().uploadGpu(stroke,
                            RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(),
                            GpuBuffer.USAGE_UNIFORM));
                }
                if (sec.fillFraction > 0f) {
                    ByteBuffer fill = encoder.transientMemory().allocateCpu(32, 4L).order(ByteOrder.nativeOrder());
                    float alpha = (sec.fillColor >>> 24) / 255f;
                    fill.putFloat(((sec.fillColor >>> 16) & 255) / 255f * alpha)
                            .putFloat(((sec.fillColor >>> 8) & 255) / 255f * alpha)
                            .putFloat((sec.fillColor & 255) / 255f * alpha).putFloat(alpha);
                    fill.putFloat(sec.fillFraction).putFloat(0f).putFloat(0f).putFloat(0f).flip();
                    renderPass.setUniform("HorizontalFillPaint", encoder.transientMemory().uploadGpu(fill,
                            RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(),
                            GpuBuffer.USAGE_UNIFORM));
                }
                if (sec.mergedVertices != null) {
                    drawSource(renderPass, sec.mergedVertices, sec.quadCount * 6);
                } else if (sec.type == PipelineType.MSDF_TEXT) {
                    for (TextSource source : sec.textSources) {
                        drawSource(renderPass, source.vertices, source.quadCount * 6);
                    }
                } else {
                    drawSource(renderPass, totalVertexSlice.slice(sec.byteOffset, sec.byteLength), sec.quadCount * 6);
                }
            }
            if (renderPass != null) {
                renderPass.close();
                renderPass = null;
            }
            encoder.submit();
            submitted = true;
        } finally {
            try {
                if (renderPass != null) renderPass.close();
            } finally {
                try {
                    textShadows.endFlush(submitted);
                } finally {
                    fenceMeshRuns();
                    backdrops.endFlush();
                }
            }
        }
    }

    private static void drawSource(RenderPass pass, GpuBufferSlice vertices, int indexCount) {
        RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        pass.setVertexBuffer(0, vertices);
        pass.setIndexBuffer(indices.getBuffer(indexCount), indices.type());
        pass.drawIndexed(indexCount, 1, 0, 0, 0);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        discard(bgSections, bgBuffer);
        discard(screenSections, screenBuffer);
        discard(fgSections, fgBuffer);
        retiredMeshRuns.addAll(meshRuns.values());
        meshRuns.clear();
        meshRunBytes = 0;
        fenceMeshRuns();
        textShadows.close();
        backdrops.close();
        if (projectionBuffer != null) {
            ProjectionMatrixBuffer retiredProjection = projectionBuffer;
            RenderSystem.queueFencedTask(retiredProjection::close);
            projectionBuffer = null;
        }
    }
}

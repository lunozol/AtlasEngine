package io.github.atlas.engine.render.pipeline;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.atlas.engine.render.api.ShadowSpec;
import io.github.atlas.engine.render.font.MsdfFont;
import net.minecraft.client.renderer.Projection;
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

/** Local-space glyph coverage union, separable Gaussian blur, and posed shadow composition. */
final class TextShadowRenderer implements AutoCloseable {
    private static final GpuFormat MASK_FORMAT = GpuFormat.R16_FLOAT;
    private static final Vector4f CLEAR = new Vector4f();
    // LRU budgets include BOTH R16F images and the exact CPU geometry key. Dynamic-only
    // sections stream through reusable attachments, avoiding allocation/eviction every frame.
    private static final int MAX_CACHE_ENTRIES = 64;
    private static final long MAX_CACHE_BYTES = 16L * 1024 * 1024;
    private static final int MAX_GAUSSIANS = 32;
    private final LinkedHashMap<CoverageKey, Result> cache = new LinkedHashMap<>(16, 0.75f, true);
    private final LinkedHashMap<Integer, Gaussian> gaussians = new LinkedHashMap<>(16, 0.75f, true);
    private long cacheBytes;
    private Object shaderGeneration;
    private final Projection maskProjection = new Projection();
    private final Matrix4f projectionMatrix = new Matrix4f();
    // Retirement is scheduled only AFTER the encoder submits: an entry evicted during a
    // flush may already be referenced by that same encoder, not merely a previous frame.
    private final List<Runnable> retired = new ArrayList<>();
    private Result streaming;
    private Texture horizontal;
    private GpuSampler sampler;

    record Prepared(float left, float top, float scaleX, float scaleY, int width, int height,
                    float sigmaX, float sigmaY) {}

    /** Padding includes full finite Gaussian support, offset, and a transparent texel border. */
    Prepared prepare(float left, float top, float right, float bottom, Matrix4f pose,
                     ShadowSpec shadow, float targetScaleX, float targetScaleY) {
        int maxSize = RenderSystem.getDevice().getDeviceInfo().limits().maxTextureSizeForFormat(MASK_FORMAT);
        return prepare(left, top, right, bottom, pose, shadow, targetScaleX, targetScaleY, maxSize);
    }

    static Prepared prepare(float left, float top, float right, float bottom, Matrix4f pose,
                            ShadowSpec shadow, float targetScaleX, float targetScaleY, int maxSize) {
        // Keep downscaled retained labels at native GUI density. Pose and opacity are
        // composition state, so an animation below 1x can reuse its exact coverage key.
        // The larger native axis remains conservative under rotation/non-square pixels.
        float nativeScale = Math.max(0.001f, Math.max(targetScaleX, targetScaleY));
        float scaleX = Math.max(nativeScale, (float) Math.hypot(pose.m00() * targetScaleX, pose.m01() * targetScaleY));
        float scaleY = Math.max(nativeScale, (float) Math.hypot(pose.m10() * targetScaleX, pose.m11() * targetScaleY));
        float sigma = Math.max(0f, shadow.blurRadius() * 0.5f);
        float extentX = right - left + 6f * sigma + Math.abs(shadow.offsetX());
        float extentY = bottom - top + 6f * sigma + Math.abs(shadow.offsetY());
        scaleX = Math.min(scaleX, (maxSize - 4f) / Math.max(extentX, 0.001f));
        scaleY = Math.min(scaleY, (maxSize - 4f) / Math.max(extentY, 0.001f));
        int supportX = (int) Math.ceil(3f * sigma * scaleX);
        int supportY = (int) Math.ceil(3f * sigma * scaleY);
        float paddedLeft = left + Math.min(0f, shadow.offsetX()) - (supportX + 1f) / scaleX;
        float paddedTop = top + Math.min(0f, shadow.offsetY()) - (supportY + 1f) / scaleY;
        int width = Math.max(1, (int) Math.ceil((right - left + Math.abs(shadow.offsetX())) * scaleX) + 2 * supportX + 2);
        int height = Math.max(1, (int) Math.ceil((bottom - top + Math.abs(shadow.offsetY())) * scaleY) + 2 * supportY + 2);
        return new Prepared(paddedLeft, paddedTop, scaleX, scaleY, width, height, sigma * scaleX, sigma * scaleY);
    }

    void beginFlush(Object generation) {
        if (shaderGeneration != generation) {
            invalidate();
            shaderGeneration = generation;
        }
    }

    private void invalidate() {
        for (Result result : cache.values()) retired.add(result::close);
        cache.clear();
        cacheBytes = 0;
    }

    /** Exact geometry comparison; immutable retained sources short-circuit by identity. */
    Result find(Prepared prepared, MsdfFont font, List<BatchManager.TextSource> sources) {
        if (cache.isEmpty()) return null;
        Object atlas = font.getTextureView();
        long version = font.getLayoutVersion();
        CoverageKey found = null;
        for (CoverageKey key : cache.keySet()) {
            if (key.atlas == atlas && key.version == version
                    && key.prepared.equals(prepared) && key.matches(sources)) {
                found = key;
                break;
            }
        }
        return found == null ? null : cache.get(found);
    }

    Result renderMaskAndBlur(CommandEncoder encoder, Prepared prepared, MsdfFont font,
                             List<BatchManager.TextSource> sources, GpuBufferSlice mergedVertices, boolean retain) {
        ensureSampler();
        int words = geometryWords(sources);
        long bytes = coverageBytes(prepared, words, sources.size());
        boolean cacheable = retain && bytes <= MAX_CACHE_BYTES;
        Result result;
        if (cacheable) {
            result = new Result(prepared.width, prepared.height);
        } else {
            if (streaming == null || streaming.width < prepared.width || streaming.height < prepared.height) {
                int width = prepared.width;
                int height = prepared.height;
                if (streaming != null) {
                    width = Math.max(width, streaming.width);
                    height = Math.max(height, streaming.height);
                    retired.add(streaming::close);
                }
                streaming = new Result(width, height);
            }
            result = streaming;
        }
        try {
            maskProjection.setupOrtho(1000f, 11000f, result.width / prepared.scaleX,
                    result.height / prepared.scaleY, false);
            ByteBuffer projection = cpu(encoder, 64);
            maskProjection.getMatrix(projectionMatrix).get(projection);
            projection.position(64).flip();
            GpuBufferSlice projectionSlice = uniform(encoder, projection);
            // DynamicGpuData retains its matrix argument; a mutable scratch matrix
            // would make the next distinct mask compare equal to the previous one.
            GpuBufferSlice transform = RenderSystem.getDynamicUniforms().writeTransform(
                    new Matrix4f().translation(-prepared.left, -prepared.top, -11000f));
            try (RenderPass pass = encoder.createRenderPass(() -> "atlas text coverage mask", result.mask.view,
                    Optional.of(CLEAR))) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(ModRenderPipelines.MSDF_TEXT_MASK_PIPELINE));
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("Projection", projectionSlice);
                pass.setUniform("DynamicTransforms", transform);
                pass.setUniform("Sampler0", font.getTextureView(), font.getSampler());
                pass.enableScissor(0, 0, prepared.width, prepared.height);
                if (mergedVertices != null) {
                    pass.setVertexBuffer(0, mergedVertices);
                    int quads = 0;
                    for (BatchManager.TextSource source : sources) quads += source.quadCount;
                    drawQuads(pass, quads * 6);
                } else {
                    for (BatchManager.TextSource source : sources) {
                        pass.setVertexBuffer(0, source.vertices);
                        drawQuads(pass, source.quadCount * 6);
                    }
                }
            }
            if (prepared.sigmaX > 0f || prepared.sigmaY > 0f) {
                ensureHorizontal(prepared.width, prepared.height);
                blur(encoder, result.mask, horizontal, prepared, prepared.sigmaX, true);
                blur(encoder, horizontal, result.blurred, prepared, prepared.sigmaY, false);
            }
            if (cacheable) {
                CoverageKey key = new CoverageKey(font.getTextureView(), font.getLayoutVersion(), prepared, sources, words);
                while (cache.size() >= MAX_CACHE_ENTRIES || cacheBytes + bytes > MAX_CACHE_BYTES) {
                    var eldest = cache.entrySet().iterator();
                    var entry = eldest.next();
                    eldest.remove();
                    cacheBytes -= entry.getKey().bytes();
                    retired.add(entry.getValue()::close);
                }
                cache.put(key, result);
                cacheBytes += bytes;
            }
            return result;
        } catch (RuntimeException | Error failure) {
            if (cacheable) retired.add(result::close);
            throw failure;
        }
    }

    private void ensureSampler() {
        if (sampler == null) {
            sampler = RenderSystem.getDevice().createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                    FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
        }
    }

    private void ensureHorizontal(int width, int height) {
        if (horizontal != null && horizontal.width >= width && horizontal.height >= height) return;
        if (horizontal != null) {
            width = Math.max(width, horizontal.width);
            height = Math.max(height, horizontal.height);
            retired.add(horizontal::close);
        }
        horizontal = new Texture("atlas text horizontal blur", width, height);
    }

    private Gaussian gaussian(float sigma) {
        int key = Float.floatToIntBits(sigma);
        Gaussian existing = gaussians.get(key);
        if (existing != null) return existing;
        int radius = (int) Math.ceil(3f * sigma);
        double exponent = sigma > 0f ? -0.5 / ((double) sigma * sigma) : Double.NEGATIVE_INFINITY;
        double ratio = Math.exp(exponent);
        double ratioStep = ratio * ratio;
        double weight = 1d;
        double nextRatio = ratio;
        double sum = 1d;
        for (int i = 1; i <= radius; i++) {
            weight *= nextRatio;
            nextRatio *= ratioStep;
            sum += 2d * weight;
        }
        Gaussian computed = new Gaussian(radius, (float) (1d / sum),
                (float) Math.expm1(exponent), (float) Math.expm1(2d * exponent));
        if (gaussians.size() == MAX_GAUSSIANS) {
            var oldest = gaussians.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
        gaussians.put(key, computed);
        return computed;
    }

    private record Gaussian(int radius, float normalization, float ratioDelta, float stepDelta) {}

    private void blur(CommandEncoder encoder, Texture source, Texture destination, Prepared prepared,
                      float sigma, boolean horizontalPass) {
        Gaussian coefficients = gaussian(sigma);
        ByteBuffer params = cpu(encoder, 64);
        params.putFloat(horizontalPass ? 1f / source.width : 0f)
                .putFloat(horizontalPass ? 0f : 1f / source.height)
                .putFloat(coefficients.radius).putFloat(coefficients.normalization);
        params.putFloat(coefficients.ratioDelta).putFloat(coefficients.stepDelta).putFloat(0f).putFloat(0f);
        // Fullscreen UVs refer to the destination attachment, not the active rectangle.
        params.putFloat((float) destination.width / source.width)
                .putFloat((float) destination.height / source.height).putFloat(0f).putFloat(0f);
        activeBounds(params, prepared, source.width, source.height);
        params.flip();
        GpuBufferSlice uniform = uniform(encoder, params);
        try (RenderPass pass = encoder.createRenderPass(() -> "atlas text Gaussian blur", destination.view, Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(ModRenderPipelines.TEXT_SHADOW_BLUR_PIPELINE));
            pass.setUniform("Sampler0", source.view, sampler);
            pass.setUniform("BlurParams", uniform);
            pass.enableScissor(0, 0, prepared.width, prepared.height);
            pass.draw(3, 1, 0, 0);
        }
    }

    /** Original coverage is excluded independently of face alpha, so translucent interiors stay clean. */
    void composite(CommandEncoder encoder, RenderPass pass, Prepared prepared, Result result, ShadowSpec shadow,
                   GpuBufferSlice projection, GpuBufferSlice transform, GpuBufferSlice roundedScissor) {
        float u1 = (float) prepared.width / result.width;
        float v1 = (float) prepared.height / result.height;
        float right = prepared.left + prepared.width / prepared.scaleX;
        float bottom = prepared.top + prepared.height / prepared.scaleY;
        ByteBuffer vertices = cpu(encoder, 4 * 24);
        vertex(vertices, prepared.left, prepared.top, 0f, 0f, shadow.argbColor());
        vertex(vertices, prepared.left, bottom, 0f, v1, shadow.argbColor());
        vertex(vertices, right, bottom, u1, v1, shadow.argbColor());
        vertex(vertices, right, prepared.top, u1, 0f, shadow.argbColor());
        vertices.flip();
        GpuBufferSlice quad = encoder.transientMemory().uploadGpu(vertices, 4L, GpuBuffer.USAGE_VERTEX);
        ByteBuffer params = cpu(encoder, 32);
        params.putFloat(shadow.offsetX() * prepared.scaleX / result.width)
                .putFloat(shadow.offsetY() * prepared.scaleY / result.height).putFloat(0f).putFloat(0f);
        activeBounds(params, prepared, result.width, result.height);
        params.flip();
        pass.setPipeline(RenderSystem.getCompiledPipeline(ModRenderPipelines.TEXT_SHADOW_COMPOSITE_PIPELINE));
        pass.setUniform("Projection", projection);
        pass.setUniform("RoundedScissor", roundedScissor);
        pass.setUniform("DynamicTransforms", transform);
        pass.setUniform("Sampler0", prepared.sigmaX > 0f || prepared.sigmaY > 0f ? result.blurred.view : result.mask.view, sampler);
        pass.setUniform("GlyphMask", result.mask.view, sampler);
        pass.setUniform("ShadowComposite", uniform(encoder, params));
        pass.setVertexBuffer(0, quad);
        drawQuads(pass, 6);
    }

    private static void activeBounds(ByteBuffer params, Prepared prepared, int width, int height) {
        // Clamp to texel CENTERS, not edges: bilinear filtering must never blend stale
        // pooled texels just beyond the active rectangle. The outer texels are transparent.
        params.putFloat(0.5f / width).putFloat(0.5f / height)
                .putFloat((prepared.width - 0.5f) / width).putFloat((prepared.height - 0.5f) / height);
    }

    void endFlush(boolean submitted) {
        if (!submitted) invalidate();
        fenceRetired();
    }

    private void fenceRetired() {
        if (retired.isEmpty()) return;
        List<Runnable> resources = List.copyOf(retired);
        retired.clear();
        RenderSystem.queueFencedTask(() -> resources.forEach(Runnable::run));
    }

    private static long coverageBytes(Prepared prepared, int words, int sources) {
        // Budget image bytes and all key-array payloads, plus fixed key/array overhead.
        return 4L * prepared.width * prepared.height + 4L * words + 40L * sources + 128L;
    }

    private static int geometryWords(List<BatchManager.TextSource> sources) {
        int words = 0;
        for (BatchManager.TextSource source : sources) words += source.byteLength / 24 * 5;
        return words;
    }

    static final class CoverageKey {
        final Object atlas;
        final long version;
        final Prepared prepared;
        final int[] geometry;
        final WeakReference<?>[] sourceMeshes;
        final int[] sourceStarts;

        CoverageKey(Object atlas, long version, Prepared prepared, List<BatchManager.TextSource> sources, int words) {
            this.atlas = atlas;
            this.version = version;
            this.prepared = prepared;
            geometry = new int[words];
            sourceMeshes = new WeakReference<?>[sources.size()];
            sourceStarts = new int[sources.size() + 1];
            int index = 0;
            int sourceIndex = 0;
            for (BatchManager.TextSource source : sources) {
                sourceMeshes[sourceIndex] = source.mesh == null ? null : new WeakReference<>(source.mesh);
                sourceStarts[sourceIndex++] = index;
                for (int vertex = 0; vertex < source.byteLength; vertex += 24) {
                    for (int field = 0; field < 20; field += 4) {
                        int value = source.cpuVertices.getInt(vertex + field);
                        geometry[index++] = value;
                    }
                }
            }
            sourceStarts[sourceIndex] = index;
        }

        boolean matches(List<BatchManager.TextSource> sources) {
            if (geometry.length != geometryWords(sources)) return false;
            int index = 0;
            int sourceIndex = 0;
            for (BatchManager.TextSource source : sources) {
                int words = source.byteLength / 24 * 5;
                if (sourceIndex < sourceMeshes.length && source.mesh != null
                        && sourceMeshes[sourceIndex] != null && source.mesh == sourceMeshes[sourceIndex].get()
                        && index == sourceStarts[sourceIndex]
                        && index + words == sourceStarts[sourceIndex + 1]) {
                    index += words;
                    sourceIndex++;
                    continue;
                }
                sourceIndex++;
                for (int vertex = 0; vertex < source.byteLength; vertex += 24) {
                    for (int field = 0; field < 20; field += 4) {
                        if (geometry[index++] != source.cpuVertices.getInt(vertex + field)) return false;
                    }
                }
            }
            return true;
        }

        long bytes() {
            return coverageBytes(prepared, geometry.length, sourceMeshes.length);
        }
    }

    private static void drawQuads(RenderPass pass, int indexCount) {
        RenderSystem.AutoStorageIndexBuffer indices = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
        GpuBuffer buffer = indices.getBuffer(indexCount);
        pass.setIndexBuffer(buffer, indices.type());
        pass.drawIndexed(indexCount, 1, 0, 0, 0);
    }

    private static ByteBuffer cpu(CommandEncoder encoder, int bytes) {
        return encoder.transientMemory().allocateCpu(bytes, 4L).order(ByteOrder.nativeOrder());
    }

    private static GpuBufferSlice uniform(CommandEncoder encoder, ByteBuffer data) {
        return encoder.transientMemory().uploadGpu(data,
                RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM);
    }

    private static void vertex(ByteBuffer data, float x, float y, float u, float v, int argb) {
        data.putFloat(x).putFloat(y).putFloat(0f).putFloat(u).putFloat(v);
        data.put((byte) (argb >>> 16)).put((byte) (argb >>> 8)).put((byte) argb).put((byte) (argb >>> 24));
    }

    @Override
    public void close() {
        invalidate();
        if (streaming != null) {
            retired.add(streaming::close);
            streaming = null;
        }
        if (horizontal != null) {
            retired.add(horizontal::close);
            horizontal = null;
        }
        if (sampler != null) {
            retired.add(sampler::close);
            sampler = null;
        }
        gaussians.clear();
        shaderGeneration = null;
        fenceRetired();
    }

    static final class Result implements AutoCloseable {
        final int width;
        final int height;
        final Texture mask;
        final Texture blurred;

        Result(int width, int height) {
            this.width = width;
            this.height = height;
            mask = new Texture("atlas text mask", width, height);
            try {
                blurred = new Texture("atlas text blurred mask", width, height);
            } catch (RuntimeException | Error failure) {
                mask.close();
                throw failure;
            }
        }

        @Override
        public void close() {
            mask.close();
            blurred.close();
        }
    }

    private static final class Texture implements AutoCloseable {
        final int width;
        final int height;
        final GpuTexture texture;
        final GpuTextureView view;
        private boolean closed;

        Texture(String label, int width, int height) {
            this.width = width;
            this.height = height;
            texture = RenderSystem.getDevice().createTexture(label,
                    GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING,
                    MASK_FORMAT, width, height, 1, 1);
            try {
                view = RenderSystem.getDevice().createTextureView(texture);
            } catch (RuntimeException | Error failure) {
                texture.close();
                throw failure;
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            view.close();
            texture.close();
        }
    }
}

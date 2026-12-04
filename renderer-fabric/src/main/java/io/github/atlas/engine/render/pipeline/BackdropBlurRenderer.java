package io.github.atlas.engine.render.pipeline;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;

/**
 * Fresh, separable Gaussian filtering of the already-composited main target's display RGB.
 * The backdrop is opaque: Minecraft can clear the world target to visible fog RGB with zero
 * alpha, so target alpha is not coverage and must not affect blur brightness or opacity.
 * Previously composited translucent UI remains in the captured RGB without being blended again.
 * The caller must close its source render pass before calling {@link #render}; the source
 * is never a destination attachment here. Radius is in screen-aligned GUI units and sigma
 * is radius / 2: pose scales/rotates the clipping shape, not the Gaussian. Filtering uses
 * the existing framebuffer/UI colour space, not a separate linear-light conversion.
 *
 * <p>The normalized symmetric kernel has finite support ceil(3 sigma) on each pixel axis.
 * Outside the framebuffer it extends the nearest edge pixel. Crops include the entire
 * support plus an antialiasing border. Adjacent taps use linear-filtered pairs; taps farther
 * than the whole source extent are combined into their identical clamped edge samples,
 * retaining their weight even for enormous radii. No downsampling or radius truncation is
 * performed. The coefficient cache is bounded; framebuffer contents are never cached.
 *
 * <p>Results are consumed before the next invocation on the same ordered encoder. Pooled
 * textures can be larger than their active crop, so all sampling clamps to active texel
 * centres. Call {@link #endFlush()} after submitting (also in the caller's finally path)
 * to fence replaced/closed attachments only after their last encoded use.
 */
final class BackdropBlurRenderer implements AutoCloseable {
    private static final GpuFormat FORMAT = GpuFormat.RGBA16_FLOAT;
    private static final int MAX_GAUSSIANS = 32;
    private final LinkedHashMap<KernelKey, Gaussian> gaussians = new LinkedHashMap<>(16, 0.75f, true);
    private final List<Runnable> retired = new ArrayList<>();
    private Texture horizontal;
    private Texture blurred;
    private GpuSampler sampler;
    private boolean pendingSubmission;

    record Result(GpuTextureView texture, GpuSampler sampler, GpuBufferSlice params) {}

    record Bounds(int x, int y, int width, int height, double sigmaX, double sigmaY) {}

    Result render(CommandEncoder encoder, GpuTextureView source, int targetWidth, int targetHeight,
                  float guiWidth, float guiHeight, Matrix4f pose,
                  float left, float top, float right, float bottom, float blurRadius) {
        Bounds bounds = bounds(targetWidth, targetHeight, guiWidth, guiHeight, pose,
                left, top, right, bottom, blurRadius);
        if (bounds == null) return null;
        pendingSubmission = true;
        ensureResources(bounds.width, bounds.height);
        blur(encoder, source, horizontal, bounds.width, bounds.height,
                bounds.x, bounds.y, bounds.sigmaX, true,
                targetWidth, targetHeight);
        blur(encoder, horizontal.view, blurred, bounds.width, bounds.height,
                0, 0, bounds.sigmaY, false, bounds.width, bounds.height);

        ByteBuffer params = cpu(encoder, 32);
        // Both render backends map NDC [-1,+1] to native framebuffer [0,size].
        // Sampling and gl_FragCoord use those same native coordinates: no API-specific flip.
        params.putFloat(1f / blurred.width).putFloat(1f / blurred.height)
                .putFloat(-(float) bounds.x / blurred.width).putFloat(-(float) bounds.y / blurred.height);
        activeBounds(params, bounds.width, bounds.height, blurred.width, blurred.height);
        params.flip();
        return new Result(blurred.view, sampler, uniform(encoder, params));
    }

    /** Conservative four-corner bounds in native framebuffer coordinates, including rotation. */
    static Bounds bounds(int targetWidth, int targetHeight, float guiWidth, float guiHeight,
                         Matrix4f pose, float left, float top, float right, float bottom, float radius) {
        if (!Float.isFinite(radius) || radius < 0f) throw new IllegalArgumentException("Invalid blur radius");
        if (radius == 0f || targetWidth <= 0 || targetHeight <= 0 || !(guiWidth > 0f) || !(guiHeight > 0f)
                || !Float.isFinite(guiWidth) || !Float.isFinite(guiHeight)
                || !(right > left) || !(bottom > top)
                || !Float.isFinite(left) || !Float.isFinite(top)
                || !Float.isFinite(right) || !Float.isFinite(bottom)) return null;
        double scaleX = targetWidth / (double) guiWidth;
        double scaleY = targetHeight / (double) guiHeight;
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double minW = Double.POSITIVE_INFINITY;
        double maxW = Double.NEGATIVE_INFINITY;
        for (int corner = 0; corner < 4; corner++) {
            double x = (corner & 1) == 0 ? left : right;
            double y = (corner & 2) == 0 ? top : bottom;
            double w = pose.m03() * x + pose.m13() * y + pose.m33();
            double px = pose.m00() * x + pose.m10() * y + pose.m30();
            double py = pose.m01() * x + pose.m11() * y + pose.m31();
            if (!Double.isFinite(w) || !Double.isFinite(px) || !Double.isFinite(py)) return null;
            minW = Math.min(minW, w);
            maxW = Math.max(maxW, w);
            if (w != 0d) {
                px = px / w * scaleX;
                // BatchManager's invertY=true orthographic projection puts GUI y=0 at NDC +1.
                py = targetHeight - py / w * scaleY;
                minX = Math.min(minX, px);
                maxX = Math.max(maxX, px);
                minY = Math.min(minY, py);
                maxY = Math.max(maxY, py);
            }
        }
        if (minW <= 0d && maxW >= 0d) {
            // A projective horizon intersects the shape: its finite image is not corner-bounded.
            minX = minY = 0d;
            maxX = targetWidth;
            maxY = targetHeight;
        }
        if (!(maxX > minX) || !(maxY > minY) || maxX <= 0d || maxY <= 0d
                || minX >= targetWidth || minY >= targetHeight) return null;
        double sigmaX = radius * 0.5d * scaleX;
        double sigmaY = radius * 0.5d * scaleY;
        double padX = Math.ceil(3d * sigmaX) + 1d;
        double padY = Math.ceil(3d * sigmaY) + 1d;
        int x = (int) Math.max(0d, Math.floor(minX) - padX);
        int y = (int) Math.max(0d, Math.floor(minY) - padY);
        int endX = (int) Math.min(targetWidth, Math.ceil(maxX) + padX);
        int endY = (int) Math.min(targetHeight, Math.ceil(maxY) + padY);
        return new Bounds(x, y, endX - x, endY - y, sigmaX, sigmaY);
    }

    private void ensureResources(int width, int height) {
        if (sampler == null) {
            sampler = RenderSystem.getDevice().createSampler(AddressMode.CLAMP_TO_EDGE, AddressMode.CLAMP_TO_EDGE,
                    FilterMode.LINEAR, FilterMode.LINEAR, 1, OptionalDouble.empty());
        }
        if (horizontal != null && horizontal.width >= width && horizontal.height >= height) return;
        if (horizontal != null) {
            width = Math.max(width, horizontal.width);
            height = Math.max(height, horizontal.height);
        }
        Texture nextHorizontal = new Texture("atlas backdrop horizontal", width, height);
        Texture nextBlurred;
        try {
            nextBlurred = new Texture("atlas backdrop blurred", width, height);
        } catch (RuntimeException | Error failure) {
            nextHorizontal.close();
            throw failure;
        }
        if (horizontal != null) retired.add(horizontal::close);
        if (blurred != null) retired.add(blurred::close);
        horizontal = nextHorizontal;
        blurred = nextBlurred;
    }

    private Gaussian gaussian(double sigma, int limit) {
        // All extents beyond finite support produce the same kernel; do not churn the
        // bounded cache when differently sized widgets use the same blur radius.
        limit = (int) Math.min(Math.ceil(3d * sigma), limit);
        KernelKey key = new KernelKey(Double.doubleToLongBits(sigma), limit);
        Gaussian existing = gaussians.get(key);
        if (existing != null) return existing;
        Gaussian computed = Gaussian.create(sigma, limit);
        if (gaussians.size() == MAX_GAUSSIANS) {
            var oldest = gaussians.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
        gaussians.put(key, computed);
        return computed;
    }

    private record KernelKey(long sigmaBits, int limit) {}

    record Gaussian(int radius, float normalization, float ratioDelta, float stepDelta, float tail) {
        static Gaussian create(double sigma, int limit) {
            double support = Math.ceil(3d * sigma);
            int radius = (int) Math.min(support, limit);
            double exponent = sigma > 0d ? -0.5d / (sigma * sigma) : Double.NEGATIVE_INFINITY;
            double retained = 0d;
            for (int i = 1; i <= radius; i++) retained += Math.exp(exponent * i * i);
            double total;
            if (support <= limit) {
                total = 1d + 2d * retained;
            } else if (sigma <= 128d) {
                double sum = retained;
                for (int i = radius + 1; i <= (int) support; i++) sum += Math.exp(exponent * i * i);
                total = 1d + 2d * sum;
            } else {
                // Midpoint Euler-Maclaurin summation. At sigma>128 the omitted correction
                // is below float precision; the erf series is positive and converges quickly.
                double boundary = support + 0.5d;
                double x = boundary / (Math.sqrt(2d) * sigma);
                double term = 1d;
                double series = 1d;
                for (int n = 1; n < 64; n++) {
                    term *= 2d * x * x / (2d * n + 1d);
                    series += term;
                    if (term < series * 1e-16d) break;
                }
                double erf = 2d / Math.sqrt(Math.PI) * x * Math.exp(-x * x) * series;
                total = sigma * Math.sqrt(2d * Math.PI) * erf
                        + boundary / (12d * sigma * sigma) * Math.exp(-x * x);
            }
            float tail = (float) Math.max(0d, ((total - 1d) * 0.5d - retained) / total);
            return new Gaussian(radius, (float) (1d / total), (float) Math.expm1(exponent),
                    (float) Math.expm1(2d * exponent), tail);
        }
    }

    private void blur(CommandEncoder encoder, GpuTextureView source, Texture destination,
                      int width, int height, int sourceX, int sourceY, double sigma,
                      boolean horizontalPass, int activeWidth, int activeHeight) {
        Gaussian kernel = gaussian(sigma, horizontalPass ? activeWidth : activeHeight);
        int sourceWidth = source.getWidth(0);
        int sourceHeight = source.getHeight(0);
        ByteBuffer params = cpu(encoder, 80);
        params.putFloat(horizontalPass ? 1f / sourceWidth : 0f)
                .putFloat(horizontalPass ? 0f : 1f / sourceHeight)
                .putFloat(kernel.radius).putFloat(kernel.normalization);
        params.putFloat(kernel.ratioDelta).putFloat(kernel.stepDelta).putFloat(0f).putFloat(0f);
        params.putFloat((float) destination.width / sourceWidth)
                .putFloat((float) destination.height / sourceHeight)
                .putFloat((float) sourceX / sourceWidth).putFloat((float) sourceY / sourceHeight);
        activeBounds(params, activeWidth, activeHeight, sourceWidth, sourceHeight);
        params.putFloat(kernel.tail).putFloat(0f).putFloat(0f).putFloat(0f);
        params.flip();
        GpuBufferSlice uniform = uniform(encoder, params);
        try (RenderPass pass = encoder.createRenderPass(() -> "atlas backdrop Gaussian blur", destination.view, Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(ModRenderPipelines.BACKDROP_BLUR_PIPELINE));
            pass.setUniform("Sampler0", source, sampler);
            pass.setUniform("BackdropBlurParams", uniform);
            pass.enableScissor(0, 0, width, height);
            pass.draw(3, 1, 0, 0);
        }
    }

    private static void activeBounds(ByteBuffer params, int width, int height, int textureWidth, int textureHeight) {
        params.putFloat(0.5f / textureWidth).putFloat(0.5f / textureHeight)
                .putFloat((width - 0.5f) / textureWidth).putFloat((height - 0.5f) / textureHeight);
    }

    private static ByteBuffer cpu(CommandEncoder encoder, int bytes) {
        return encoder.transientMemory().allocateCpu(bytes, 4L).order(ByteOrder.nativeOrder());
    }

    private static GpuBufferSlice uniform(CommandEncoder encoder, ByteBuffer params) {
        return encoder.transientMemory().uploadGpu(params,
                RenderSystem.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(), GpuBuffer.USAGE_UNIFORM);
    }

    void endFlush() {
        pendingSubmission = false;
        fenceRetired();
    }

    private void fenceRetired() {
        if (retired.isEmpty()) return;
        List<Runnable> resources = List.copyOf(retired);
        retired.clear();
        RenderSystem.queueFencedTask(() -> resources.forEach(Runnable::run));
    }

    @Override
    public void close() {
        if (horizontal != null) {
            retired.add(horizontal::close);
            horizontal = null;
        }
        if (blurred != null) {
            retired.add(blurred::close);
            blurred = null;
        }
        if (sampler != null) {
            retired.add(sampler::close);
            sampler = null;
        }
        gaussians.clear();
        if (!pendingSubmission) fenceRetired();
    }

    private static final class Texture implements AutoCloseable {
        final int width;
        final int height;
        final GpuTexture texture;
        final GpuTextureView view;

        Texture(String label, int width, int height) {
            this.width = width;
            this.height = height;
            texture = RenderSystem.getDevice().createTexture(label,
                    GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING,
                    FORMAT, width, height, 1, 1);
            try {
                view = RenderSystem.getDevice().createTextureView(texture);
            } catch (RuntimeException | Error failure) {
                texture.close();
                throw failure;
            }
        }

        @Override
        public void close() {
            view.close();
            texture.close();
        }
    }
}

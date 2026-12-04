package io.github.atlas.engine.render.pipeline;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;

import java.util.Optional;

public final class ModRenderPipelines {

    private ModRenderPipelines() {}

    public static final Identifier SDF_RECT_SHADER = Identifier.fromNamespaceAndPath("atlas", "core/sdf_rect");

    public static final Identifier MSDF_TEXT_SHADER = Identifier.fromNamespaceAndPath("atlas", "core/msdf_text");

    private static final RenderPipeline[][][] SHAPE_PIPELINES = new RenderPipeline[2][2][2];
    private static final RenderPipeline[][] STROKE_PIPELINES = new RenderPipeline[2][2];
    private static final RenderPipeline[][][] FILL_PIPELINES = new RenderPipeline[2][2][2];
    private static final RenderPipeline[][] WEIGHTED_UNION_PIPELINES = new RenderPipeline[2][2];
    public static RenderPipeline MSDF_TEXT_PIPELINE;
    public static RenderPipeline MSDF_TEXT_GRADIENT_PIPELINE;
    public static RenderPipeline MSDF_TEXT_MASK_PIPELINE;
    public static RenderPipeline TEXT_SHADOW_BLUR_PIPELINE;
    public static RenderPipeline TEXT_SHADOW_COMPOSITE_PIPELINE;
    public static RenderPipeline BACKDROP_BLUR_PIPELINE;

    public static void init() {
        if (MSDF_TEXT_PIPELINE != null) return;
        for (int union = 0; union < 2; union++) {
            for (int gradient = 0; gradient < 2; gradient++) {
                for (int backdrop = 0; backdrop < 2; backdrop++) {
                    SHAPE_PIPELINES[union][gradient][backdrop] = shapePipeline(
                            union != 0, gradient != 0, backdrop != 0, false, false, false);
                }
            }
        }
        for (int gradient = 0; gradient < 2; gradient++) {
            for (int backdrop = 0; backdrop < 2; backdrop++) {
                STROKE_PIPELINES[gradient][backdrop] = shapePipeline(false, gradient != 0, backdrop != 0, true, false, false);
                WEIGHTED_UNION_PIPELINES[gradient][backdrop] = shapePipeline(
                        true, gradient != 0, backdrop != 0, false, true, false);
                for (int stroke = 0; stroke < 2; stroke++) {
                    FILL_PIPELINES[gradient][backdrop][stroke] = shapePipeline(
                            false, gradient != 0, backdrop != 0, stroke != 0, false, true);
                }
            }
        }
        MSDF_TEXT_PIPELINE = textPipeline(false);
        MSDF_TEXT_GRADIENT_PIPELINE = textPipeline(true);

        MSDF_TEXT_MASK_PIPELINE = RenderPipelines.register(
                RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                        .withLocation(Identifier.fromNamespaceAndPath("atlas", "pipeline/msdf_text_mask"))
                        .withVertexShader(MSDF_TEXT_SHADER)
                        .withFragmentShader(Identifier.fromNamespaceAndPath("atlas", "core/msdf_text_mask"))
                        .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                        .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                        .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                        .withVertexBinding(0, ModVertexFormats.MSDF_TEXT_FORMAT)
                        .withColorTargetState(new ColorTargetState(Optional.of(BlendFunction.MAX),
                                GpuFormat.R16_FLOAT, ColorTargetState.WRITE_RED))
                        .withDepthStencilState(Optional.empty())
                        .withPrimitiveTopology(PrimitiveTopology.QUADS)
                        .withCull(false)
                        .build()
        );

        Identifier blurShader = Identifier.fromNamespaceAndPath("atlas", "core/text_shadow_blur");
        TEXT_SHADOW_BLUR_PIPELINE = RenderPipelines.register(
                RenderPipeline.builder()
                        .withLocation(Identifier.fromNamespaceAndPath("atlas", "pipeline/text_shadow_blur"))
                        .withVertexShader(blurShader)
                        .withFragmentShader(blurShader)
                        .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                        .withBindGroupLayout(BindGroupLayout.builder()
                                .withUniform("BlurParams", UniformType.UNIFORM_BUFFER).build())
                        .withColorTargetState(new ColorTargetState(Optional.empty(),
                                GpuFormat.R16_FLOAT, ColorTargetState.WRITE_RED))
                        .withDepthStencilState(Optional.empty())
                        .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                        .withCull(false)
                        .build()
        );

        Identifier backdropShader = Identifier.fromNamespaceAndPath("atlas", "core/backdrop_blur");
        BACKDROP_BLUR_PIPELINE = RenderPipelines.register(RenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("atlas", "pipeline/backdrop_blur"))
                .withVertexShader(backdropShader).withFragmentShader(backdropShader)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                .withBindGroupLayout(BindGroupLayout.builder()
                        .withUniform("BackdropBlurParams", UniformType.UNIFORM_BUFFER).build())
                .withColorTargetState(new ColorTargetState(Optional.empty(), GpuFormat.RGBA16_FLOAT,
                        ColorTargetState.WRITE_ALL))
                .withDepthStencilState(Optional.empty())
                .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withCull(false).build());

        TEXT_SHADOW_COMPOSITE_PIPELINE = RenderPipelines.register(
                RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                        .withLocation(Identifier.fromNamespaceAndPath("atlas", "pipeline/text_shadow_composite"))
                        .withVertexShader(MSDF_TEXT_SHADER)
                        .withFragmentShader(Identifier.fromNamespaceAndPath("atlas", "core/text_shadow_composite"))
                        .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                        .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                        .withBindGroupLayout(BindGroupLayouts.SAMPLER0)
                        .withBindGroupLayout(BindGroupLayout.builder()
                                .withUniform("GlyphMask", UniformType.COMBINED_IMAGE_SAMPLER)
                                .withUniform("ShadowComposite", UniformType.UNIFORM_BUFFER).build())
                        .withBindGroupLayout(roundedScissorLayout())
                        .withVertexBinding(0, ModVertexFormats.MSDF_TEXT_FORMAT)
                        .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA))
                        .withDepthStencilState(Optional.empty())
                        .withPrimitiveTopology(PrimitiveTopology.QUADS)
                        .withCull(false)
                        .build()
        );

    }

    /** Only paint changes split batches; solid draws keep their original shader fast path. */
    public static RenderPipeline shape(boolean union, boolean gradient, boolean backdrop) {
        return SHAPE_PIPELINES[union ? 1 : 0][gradient ? 1 : 0][backdrop ? 1 : 0];
    }

    public static RenderPipeline stroke(boolean gradient, boolean backdrop) {
        return STROKE_PIPELINES[gradient ? 1 : 0][backdrop ? 1 : 0];
    }

    public static RenderPipeline horizontalFill(boolean gradient, boolean backdrop, boolean stroke) {
        return FILL_PIPELINES[gradient ? 1 : 0][backdrop ? 1 : 0][stroke ? 1 : 0];
    }

    public static RenderPipeline weightedUnion(boolean gradient, boolean backdrop) {
        return WEIGHTED_UNION_PIPELINES[gradient ? 1 : 0][backdrop ? 1 : 0];
    }

    private static RenderPipeline shapePipeline(
            boolean union, boolean gradient, boolean backdrop, boolean stroke, boolean weighted, boolean fill) {
        String name = union ? "sdf_union" : "sdf_rect";
        String suffix = (gradient ? "_gradient" : "") + (backdrop ? "_backdrop" : "")
                + (stroke ? "_stroke" : "") + (weighted ? "_weighted" : "") + (fill ? "_fill" : "");
        var builder = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("atlas", "pipeline/" + name + suffix))
                .withVertexShader(SDF_RECT_SHADER)
                .withFragmentShader(Identifier.fromNamespaceAndPath("atlas", "core/" + name))
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                .withBindGroupLayout(roundedScissorLayout());
        if (union) {
            builder.withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("ShapeRects", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT).build());
        }
        if (weighted) {
            builder.withShaderDefine("ATLAS_UNION_OPACITY").withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("ShapeOpacity", UniformType.TEXEL_BUFFER, GpuFormat.RG32_FLOAT)
                    .withUniform("ShapeRanges", UniformType.UNIFORM_BUFFER).build());
        }
        if (gradient) {
            builder.withShaderDefine("ATLAS_GRADIENT").withBindGroupLayout(gradientLayout());
        }
        if (backdrop) {
            builder.withShaderDefine("ATLAS_BACKDROP").withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("BackdropSampler", UniformType.COMBINED_IMAGE_SAMPLER)
                    .withUniform("BackdropParams", UniformType.UNIFORM_BUFFER).build());
        }
        if (stroke) {
            builder.withShaderDefine("ATLAS_STROKE").withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("StrokePaint", UniformType.UNIFORM_BUFFER).build());
        }
        if (fill) {
            builder.withShaderDefine("ATLAS_HORIZONTAL_FILL").withBindGroupLayout(BindGroupLayout.builder()
                    .withUniform("HorizontalFillPaint", UniformType.UNIFORM_BUFFER).build());
        }
        return RenderPipelines.register(builder.withVertexBinding(0, ModVertexFormats.SDF_RECT_FORMAT)
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withDepthStencilState(Optional.empty())
                .withPrimitiveTopology(PrimitiveTopology.QUADS).withCull(false).build());
    }

    private static BindGroupLayout roundedScissorLayout() {
        return BindGroupLayout.builder().withUniform("RoundedScissor", UniformType.UNIFORM_BUFFER).build();
    }

    private static BindGroupLayout gradientLayout() {
        return BindGroupLayout.builder().withUniform("GradientPaint", UniformType.UNIFORM_BUFFER).build();
    }

    private static RenderPipeline textPipeline(boolean gradient) {
        var builder = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                .withLocation(Identifier.fromNamespaceAndPath("atlas",
                        gradient ? "pipeline/msdf_text_gradient" : "pipeline/msdf_text"))
                .withVertexShader(MSDF_TEXT_SHADER).withFragmentShader(MSDF_TEXT_SHADER)
                .withBindGroupLayout(BindGroupLayouts.PROJECTION)
                .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS)
                .withBindGroupLayout(BindGroupLayouts.SAMPLER0);
        builder.withBindGroupLayout(roundedScissorLayout());
        if (gradient) builder.withShaderDefine("ATLAS_GRADIENT").withBindGroupLayout(gradientLayout());
        return RenderPipelines.register(builder.withVertexBinding(0, ModVertexFormats.MSDF_TEXT_FORMAT)
                .withColorTargetState(new ColorTargetState(BlendFunction.TRANSLUCENT))
                .withDepthStencilState(Optional.empty())
                .withPrimitiveTopology(PrimitiveTopology.QUADS).withCull(false).build());
    }
}

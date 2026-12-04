package io.github.atlas.engine.render.pipeline;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;

public final class ModVertexFormats {

    private ModVertexFormats() {}

    public static final VertexFormat SDF_RECT_FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .addAttribute("RectBounds", GpuFormat.RGBA32_FLOAT)
            .addAttribute("Radii", GpuFormat.RGBA32_FLOAT)
            .addAttribute("ShadowParams", GpuFormat.RGBA32_FLOAT)
            .addAttribute("ShadowColor", GpuFormat.RGBA8_UNORM)
            .build();

    // 24-byte face/mask vertex; shadow styling belongs to the batch section.
    public static final VertexFormat MSDF_TEXT_FORMAT = VertexFormat.builder(0)
            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
            .addAttribute("UV0", GpuFormat.RG32_FLOAT)
            .addAttribute("Color", GpuFormat.RGBA8_UNORM)
            .build();
}

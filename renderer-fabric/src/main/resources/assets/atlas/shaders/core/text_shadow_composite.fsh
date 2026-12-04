#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;
uniform sampler2D GlyphMask;
layout(std140) uniform ShadowComposite {
    vec4 OffsetUV;
    vec4 ActiveBounds;
};
layout(location = 0) in vec2 v_TexCoord;
layout(location = 1) in vec4 v_Color;
layout(location = 3) in float v_GlobalAlpha;
layout(location = 0) out vec4 fragColor;
#include <atlas:rounded_scissor.glsl>

float coverage(sampler2D source, vec2 uv) {
    if (any(lessThan(uv, ActiveBounds.xy)) || any(greaterThan(uv, ActiveBounds.zw))) return 0.0;
    return texture(source, clamp(uv, ActiveBounds.xy, ActiveBounds.zw)).r;
}

void main() {
    vec2 shadowUV = v_TexCoord - OffsetUV.xy;
    float blurred = coverage(Sampler0, shadowUV);
    float faceCoverage = coverage(GlyphMask, v_TexCoord);
    float alpha = clamp(blurred * (1.0 - faceCoverage), 0.0, 1.0) * v_Color.a * v_GlobalAlpha;
    fragColor = vec4(v_Color.rgb * alpha, alpha) * roundedScissorCoverage();
}

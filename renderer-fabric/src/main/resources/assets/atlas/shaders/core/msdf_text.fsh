#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;

layout(location = 0) in vec2 v_TexCoord;
layout(location = 1) in vec4 v_Color;
#ifdef ATLAS_GRADIENT
layout(location = 2) in vec2 v_LocalPosition;
#endif
layout(location = 3) in float v_GlobalAlpha;

layout(location = 0) out vec4 fragColor;

#include <atlas:msdf_coverage.glsl>
#include <atlas:surface_paint.glsl>
#include <atlas:rounded_scissor.glsl>

void main() {
    float faceAlpha = msdfCoverage(Sampler0, v_TexCoord);
    if (faceAlpha <= 0.001) discard;
    float clipCoverage = roundedScissorCoverage();
    if (clipCoverage <= 0.0) discard;
#ifdef ATLAS_GRADIENT
    vec4 paint = atlasPaint(v_LocalPosition, v_Color);
#else
    vec4 paint = atlasPaint(vec2(0.0), v_Color);
#endif
    fragColor = vec4(paint.rgb, paint.a * faceAlpha * v_GlobalAlpha * clipCoverage);
}

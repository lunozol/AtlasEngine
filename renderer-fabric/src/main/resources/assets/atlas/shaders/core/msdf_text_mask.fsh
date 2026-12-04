#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;

layout(location = 0) in vec2 v_TexCoord;

layout(location = 0) out vec4 fragColor;

#include <atlas:msdf_coverage.glsl>

void main() {
    float coverage = msdfCoverage(Sampler0, v_TexCoord);
    if (coverage <= 0.001) discard;
    // MAX blending unions glyph coverage independently of face color and opacity.
    fragColor = vec4(coverage);
}

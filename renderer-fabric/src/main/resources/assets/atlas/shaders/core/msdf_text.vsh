#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};
layout(std140) uniform Projection {
    mat4 ProjMat;
};

layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
layout(location = 2) in vec4 Color;

layout(location = 0) out vec2 v_TexCoord;
layout(location = 1) out vec4 v_Color;
#ifdef ATLAS_GRADIENT
layout(location = 2) out vec2 v_LocalPosition;
#endif
layout(location = 3) out float v_GlobalAlpha;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    v_TexCoord = UV0;
    v_Color = vec4(Color.rgb * ColorModulator.rgb, Color.a);
    v_GlobalAlpha = ColorModulator.a;
#ifdef ATLAS_GRADIENT
    v_LocalPosition = Position.xy;
#endif
}

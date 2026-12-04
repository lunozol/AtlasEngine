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
layout(location = 1) in vec4 Color;
layout(location = 2) in vec4 RectBounds;
layout(location = 3) in vec4 Radii;
layout(location = 4) in vec4 ShadowParams;
layout(location = 5) in vec4 ShadowColor;

layout(location = 0) out vec2 v_FragPos;
layout(location = 1) out vec4 v_Color;
layout(location = 2) out vec4 v_RectBounds;
layout(location = 3) out vec4 v_Radii;
layout(location = 4) out vec4 v_ShadowParams;
layout(location = 5) out vec4 v_ShadowColor;
layout(location = 6) out float v_GlobalAlpha;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    v_FragPos = Position.xy;
    v_Color = vec4(Color.rgb * ColorModulator.rgb, Color.a);
    v_GlobalAlpha = ColorModulator.a;
    v_RectBounds = RectBounds;
    v_Radii = Radii;
    v_ShadowParams = ShadowParams;
    v_ShadowColor = ShadowColor;
}

#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;
layout(std140) uniform BackdropBlurParams {
    vec4 StepRadiusNormalization;
    vec4 Recurrence;
    vec4 SourceUVTransform;
    vec4 ActiveBounds;
    vec4 SourceMode;
};
layout(location = 0) in vec2 v_TexCoord;
layout(location = 0) out vec4 fragColor;

vec3 sampleBackdrop(vec2 uv) {
    return texture(Sampler0, clamp(uv, ActiveBounds.xy, ActiveBounds.zw)).rgb;
}

void main() {
    vec2 uv = v_TexCoord * SourceUVTransform.xy + SourceUVTransform.zw;
    vec2 stepUV = StepRadiusNormalization.xy;
    int radius = int(StepRadiusNormalization.z);
    vec3 sum = sampleBackdrop(uv);
    float weight = 1.0;
    float ratioDelta = Recurrence.x;
    // Main-target RGB is already composited; its alpha is not display coverage.
    // Pair adjacent weights; CPU normalization avoids fragment exponentials and division.
    for (int i = 1; i <= radius; i += 2) {
        weight += weight * ratioDelta;
        ratioDelta += (1.0 + ratioDelta) * Recurrence.y;
        float firstWeight = weight;
        float secondWeight = 0.0;
        if (i + 1 <= radius) {
            weight += weight * ratioDelta;
            ratioDelta += (1.0 + ratioDelta) * Recurrence.y;
            secondWeight = weight;
        }
        float pairWeight = firstWeight + secondWeight;
        if (pairWeight > 0.0) {
            vec2 delta = stepUV * (float(i) + secondWeight / pairWeight);
            sum += pairWeight * (sampleBackdrop(uv + delta) + sampleBackdrop(uv - delta));
        }
    }
    vec3 result = sum * StepRadiusNormalization.w;
    if (SourceMode.x > 0.0) {
        // All remaining taps lie beyond the source extent and clamp to its two edges.
        vec2 edgeDelta = stepUV * float(radius + 1);
        result += SourceMode.x * (sampleBackdrop(uv + edgeDelta) + sampleBackdrop(uv - edgeDelta));
    }
    fragColor = vec4(result, 1.0);
}

#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D Sampler0;
layout(std140) uniform BlurParams {
    vec4 StepRadiusNormalization;
    vec4 Recurrence;
    vec4 SourceUVScale;
    vec4 ActiveBounds;
};
layout(location = 0) in vec2 v_TexCoord;
layout(location = 0) out vec4 fragColor;

float coverage(vec2 uv) {
    if (any(lessThan(uv, ActiveBounds.xy)) || any(greaterThan(uv, ActiveBounds.zw))) return 0.0;
    return texture(Sampler0, clamp(uv, ActiveBounds.xy, ActiveBounds.zw)).r;
}

void main() {
    vec2 stepUV = StepRadiusNormalization.xy;
    vec2 sourceUV = v_TexCoord * SourceUVScale.xy;
    int radius = int(StepRadiusNormalization.z);
    float sum = coverage(sourceUV);
    float weight = 1.0;
    float ratioDelta = Recurrence.x;
    // Pair adjacent Gaussian taps into one linear-filtered sample on each side.
    // Recurrence and normalization are prepared on the CPU; no fragment exponentials.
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
            float offset = float(i) + secondWeight / pairWeight;
            vec2 delta = stepUV * offset;
            sum += pairWeight * (coverage(sourceUV + delta) + coverage(sourceUV - delta));
        }
    }
    fragColor = vec4(sum * StepRadiusNormalization.w);
}

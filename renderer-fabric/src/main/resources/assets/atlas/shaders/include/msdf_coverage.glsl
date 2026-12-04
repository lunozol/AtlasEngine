// Default atlas: 6.0 px distance range / 1024 atlas dimension.
// Keep the face and shadow mask on the same RGB-median coverage calculation.
const float UNIT_RANGE = 0.005859375;

float median(float r, float g, float b) {
    return max(min(r, g), min(max(r, g), b));
}

float msdfCoverage(sampler2D atlas, vec2 texCoord) {
    vec2 screenTexSize = vec2(1.0) / max(fwidth(texCoord), vec2(0.000001));
    float screenPxRange = max(0.5 * (UNIT_RANGE * screenTexSize.x + UNIT_RANGE * screenTexSize.y), 1.0);
    vec3 texSample = texture(atlas, texCoord).rgb;
    float sd = median(texSample.r, texSample.g, texSample.b) - 0.5;
    float screenPxDist = screenPxRange * sd;
    return clamp(screenPxDist + 0.5, 0.0, 1.0);
}

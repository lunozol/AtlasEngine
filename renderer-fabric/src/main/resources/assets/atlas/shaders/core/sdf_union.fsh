#version 330
#extension GL_ARB_separate_shader_objects : require

#include <atlas:rounded_box.glsl>
#include <atlas:surface_paint.glsl>
#include <atlas:rounded_scissor.glsl>

uniform samplerBuffer ShapeRects;
#ifdef ATLAS_UNION_OPACITY
uniform samplerBuffer ShapeOpacity;
layout(std140) uniform ShapeRanges {
    ivec4 UnionRanges;
};
#endif

layout(location = 0) in vec2 v_FragPos;
layout(location = 1) in vec4 v_Color;
layout(location = 4) in vec4 v_ShadowParams;
layout(location = 5) in vec4 v_ShadowColor;
layout(location = 6) in float v_GlobalAlpha;
layout(location = 0) out vec4 fragColor;

float primitiveDistance(vec2 point, vec4 bounds, vec4 radii) {
    vec2 p = point - bounds.xy;
    if (radii.z < 0.0) {
        float radius = -radii.z;
        // Circle-relative coordinates, with both axes pointing into the patch.
        vec2 q = vec2(p.x + bounds.z, bounds.w - p.y);
        // Beyond either tangent, the closest boundary is an arc endpoint.
        // Clipping the circle SDF to a box underestimates this distance and
        // leaves a square footprint in the exterior shadow.
        if (min(q.x, q.y) < 0.0) {
            return min(length(q - vec2(radius, 0.0)), length(q - vec2(0.0, radius)));
        }
        vec2 edge = q - vec2(radius);
        float box = min(max(edge.x, edge.y), 0.0) + length(max(edge, 0.0));
        return max(radius - length(q), box);
    }
    return sdRoundedBox(p, bounds.zw, radii);
}

float unionDistance(vec2 point) {
    float distance = 1e20;
    int count = textureSize(ShapeRects) / 2;
    for (int i = 0; i < count; i++) {
        vec4 bounds = texelFetch(ShapeRects, i * 2);
        vec4 radii = texelFetch(ShapeRects, i * 2 + 1);
        distance = min(distance, primitiveDistance(point, bounds, radii));
    }
    return distance;
}

// Displaced shadows need both distances, but only one fetch of each primitive's data.
vec2 unionDistances(vec2 point, vec2 shiftedPoint) {
    vec2 distances = vec2(1e20);
    int count = textureSize(ShapeRects) / 2;
    for (int i = 0; i < count; i++) {
        vec4 bounds = texelFetch(ShapeRects, i * 2);
        vec4 radii = texelFetch(ShapeRects, i * 2 + 1);
        distances = min(distances, vec2(primitiveDistance(point, bounds, radii),
                primitiveDistance(shiftedPoint, bounds, radii)));
    }
    return distances;
}

float shadowAlpha(float distance, float sigma) {
    if (sigma <= 0.5) return clamp(0.5 - distance / max(fwidth(distance), 1e-4), 0.0, 1.0);
    float x = distance / (sigma * 1.41421356);
    float t = 1.0 / (1.0 + 0.3275911 * abs(x));
    float poly = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))));
    return clamp(0.5 - 0.5 * sign(x) * (1.0 - poly * exp(-x * x)), 0.0, 1.0);
}

#ifdef ATLAS_UNION_OPACITY
// Every derivative is evaluated in this uniform-count loop, never under a
// fragment-dependent coverage branch. Fetch each primitive only once.
vec2 weightedUnion(vec2 point) {
    float distance = 1e20;
    float coverage = 0.0;
    float shadow = 0.0;
    for (int i = 0; i < UnionRanges.z; i++) {
        vec4 bounds = texelFetch(ShapeRects, UnionRanges.x + i * 2);
        vec4 radii = texelFetch(ShapeRects, UnionRanges.x + i * 2 + 1);
        vec2 properties = texelFetch(ShapeOpacity, UnionRanges.y + i).rg;
        float opacity = properties.x;
        float rowScale = properties.y;
        float d = primitiveDistance(point, bounds, radii);
        float shifted = primitiveDistance(point - v_ShadowParams.xy * rowScale, bounds, radii)
                - v_ShadowParams.w * rowScale;
        float aa = max(fwidth(d), 1e-4);
        distance = min(distance, d);
        coverage = max(coverage, opacity * (1.0 - smoothstep(0.0, aa, d)));
        shadow = max(shadow, opacity * shadowAlpha(shifted, v_ShadowParams.z * rowScale));
    }
    float outside = smoothstep(0.0, max(fwidth(distance), 1e-4), distance);
    return vec2(coverage, shadow * outside);
}
#endif

void main() {
    float clipCoverage = roundedScissorCoverage();
    if (clipCoverage <= 0.0) discard;
    vec4 paint = atlasPaint(v_FragPos, v_Color);
#ifdef ATLAS_UNION_OPACITY
    vec2 weighted = weightedUnion(v_FragPos);
    float fillAlpha = paint.a * weighted.x;
    float shadow = weighted.y * v_ShadowColor.a;
#else
    bool displacedShadow = v_ShadowColor.a > 0.001 && any(notEqual(v_ShadowParams.xy, vec2(0.0)));
    vec2 distances = displacedShadow
            ? unionDistances(v_FragPos, v_FragPos - v_ShadowParams.xy)
            : vec2(unionDistance(v_FragPos));
    float aa = max(fwidth(distances.x), 1e-4);
    // Interior coverage is always one, including shared edges where min(SDF) is zero.
    // Feather only the exterior, so adjacent translucent rows cannot leave a seam.
    float outside = smoothstep(0.0, aa, distances.x);
    float fillAlpha = paint.a * (1.0 - outside);
    float shadow = 0.0;
    if (v_ShadowColor.a > 0.001) {
        float shiftedDistance = distances.y - v_ShadowParams.w;
        shadow = shadowAlpha(shiftedDistance, v_ShadowParams.z) * v_ShadowColor.a * outside;
    }
#endif
    float alpha = fillAlpha + shadow;
    if (alpha * v_GlobalAlpha <= 0.001) discard;
    fragColor = vec4((paint.rgb * fillAlpha + v_ShadowColor.rgb * shadow) / alpha,
            alpha * v_GlobalAlpha * clipCoverage);
}

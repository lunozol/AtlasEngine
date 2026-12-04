#version 330
#extension GL_ARB_separate_shader_objects : require

layout(location = 0) in vec2 v_FragPos;       // Logical pixel coordinate of current fragment
layout(location = 1) in vec4 v_Color;         // Rectangle fill color
layout(location = 2) in vec4 v_RectBounds;    // xy: center, zw: halfSize (width/2, height/2)
layout(location = 3) in vec4 v_Radii;         // x: top-right, y: bottom-right, z: top-left, w: bottom-left
layout(location = 4) in vec4 v_ShadowParams;  // xy: offset, z: blurSigma (blurRadius * 0.5), w: spread
layout(location = 5) in vec4 v_ShadowColor;   // Shadow RGBA
layout(location = 6) in float v_GlobalAlpha;

layout(location = 0) out vec4 fragColor;

#include <atlas:rounded_box.glsl>
#include <atlas:surface_paint.glsl>
#include <atlas:rounded_scissor.glsl>

#ifdef ATLAS_STROKE
layout(std140) uniform StrokePaint {
    vec4 StrokeColor; // Premultiplied RGBA
    vec4 StrokeMetrics; // x: inward width in local GUI units
};
#endif

#ifdef ATLAS_HORIZONTAL_FILL
layout(std140) uniform HorizontalFillPaint {
    vec4 FillColor; // Premultiplied RGBA
    vec4 FillMetrics; // x: left-to-right fraction
};
#endif

vec4 rectanglePaint(vec2 localPos, vec2 halfSize, vec4 radii, float coverage) {
    vec4 paint = atlasPaintPremultiplied(v_FragPos, v_Color);
#ifdef ATLAS_HORIZONTAL_FILL
    float fillCoverage = coverage;
    if (FillMetrics.x < 1.0) {
        float halfWidth = halfSize.x * FillMetrics.x;
        float distance = sdRoundedBox(localPos + vec2(halfSize.x - halfWidth, 0.0),
                vec2(halfWidth, halfSize.y), radii);
        float aa = max(fwidth(distance), 1e-4);
        fillCoverage = smoothstep(0.0, 1.0, clamp(0.5 - distance / aa, 0.0, 1.0));
    }
    // The fill is contained by the face; resolve shared coverage before framebuffer blending.
    float share = coverage > 0.0 ? clamp(fillCoverage / coverage, 0.0, 1.0) : 0.0;
    vec4 fill = FillColor * share;
    paint = fill + paint * (1.0 - fill.a);
#endif
    return paint;
}

// Analytical Gaussian CDF drop-shadow evaluation over exact rounded box SDF
float roundedBoxShadow(vec2 p, vec2 b, vec4 r, float sigma) {
    float d = sdRoundedBox(p, b, r);
    if (sigma <= 0.5) {
        float aa = max(fwidth(d), 1e-4);
        return clamp(0.5 - d / aa, 0.0, 1.0);
    }
    float x = d / (sigma * 1.41421356);
    // Stable Abramowitz & Stegun Gaussian error function approximation (formula 7.1.26)
    float t = 1.0 / (1.0 + 0.3275911 * abs(x));
    float poly = t * (0.254829592 + t * (-0.284496736 + t * (1.421413741 + t * (-1.453152027 + t * 1.061405429))));
    float erfVal = sign(x) * (1.0 - poly * exp(-x * x));
    return clamp(0.5 - 0.5 * erfVal, 0.0, 1.0);
}

void main() {
    float clipCoverage = roundedScissorCoverage();
    if (clipCoverage <= 0.0) discard;
    vec2 localPos = v_FragPos - v_RectBounds.xy;

    // 1. Evaluate Exact Signed Distance
    float dist = sdRoundedBox(localPos, v_RectBounds.zw, v_Radii);

    // fwidth converts local SDF distance to the current screen-pixel footprint.
    float aa = max(fwidth(dist), 1e-4);
    float rectAlpha = clamp(0.5 - dist / aa, 0.0, 1.0);
    rectAlpha = smoothstep(0.0, 1.0, rectAlpha);

#ifdef ATLAS_STROKE
    float innerCoverage = 0.0;
    vec2 innerSize = v_RectBounds.zw - vec2(StrokeMetrics.x);
    vec4 innerRadii = max(v_Radii - vec4(StrokeMetrics.x), vec4(0.0));
    vec4 facePaint = vec4(0.0);
    if (all(greaterThan(innerSize, vec2(0.0)))) {
        float innerDistance = sdRoundedBox(localPos, innerSize, innerRadii);
        float innerAA = max(fwidth(innerDistance), 1e-4);
        innerCoverage = smoothstep(0.0, 1.0, clamp(0.5 - innerDistance / innerAA, 0.0, 1.0));
        facePaint = rectanglePaint(localPos, innerSize, innerRadii, innerCoverage);
    }
    float fillShare = rectAlpha > 0.0 ? clamp(innerCoverage / rectAlpha, 0.0, 1.0) : 0.0;
    vec4 paint = atlasFinishPaint(mix(StrokeColor, facePaint, fillShare));
#else
#ifdef ATLAS_HORIZONTAL_FILL
    vec4 paint = atlasFinishPaint(rectanglePaint(localPos, v_RectBounds.zw, v_Radii, rectAlpha));
#else
    vec4 paint = atlasPaint(v_FragPos, v_Color);
#endif
#endif

    // 2. Evaluate Analytical Gaussian Drop Shadow
    vec4 shadowResult = vec4(0.0);
    if (v_ShadowColor.a > 0.001) {
        vec2 shadowPos = localPos - v_ShadowParams.xy;
        vec2 shadowHalfSize = v_RectBounds.zw + vec2(v_ShadowParams.w);
        vec4 shadowRadii = max(v_Radii + sign(v_Radii) * v_ShadowParams.w, vec4(0.0));
        float sAlpha = roundedBoxShadow(shadowPos, shadowHalfSize, shadowRadii, v_ShadowParams.z);
        shadowResult = vec4(v_ShadowColor.rgb, v_ShadowColor.a * sAlpha);
    } else {
        // Fast path: if no shadow requested, early discard if fully outside the rectangle
        if (rectAlpha <= 0.001) discard;
        fragColor = vec4(paint.rgb, paint.a * rectAlpha * v_GlobalAlpha * clipCoverage);
        return;
    }

    // 3. Composite Rectangle Fill and Drop Shadow
    // The shadow renders outside the shape and does not bleed into or alter the rectangle's fill alpha
    float fillEffAlpha = paint.a * rectAlpha;
    float shadowEffAlpha = shadowResult.a * (1.0 - rectAlpha);

    float outAlpha = fillEffAlpha + shadowEffAlpha;
    if (outAlpha <= 0.001) discard;

    vec3 premulColor = paint.rgb * fillEffAlpha + shadowResult.rgb * shadowEffAlpha;
    fragColor = vec4(premulColor / outAlpha, outAlpha * v_GlobalAlpha * clipCoverage);
}

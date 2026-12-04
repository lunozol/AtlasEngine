#ifdef ATLAS_GRADIENT
layout(std140) uniform GradientPaint {
    vec4 GradientStart;
    vec4 GradientEnd;
    vec4 GradientProjection;
};
#endif

#ifdef ATLAS_BACKDROP
uniform sampler2D BackdropSampler;
layout(std140) uniform BackdropParams {
    vec4 ScreenToBlur;
    vec4 BackdropBounds;
};
#endif

// Paint endpoints are premultiplied in the existing UI colour space.
vec4 atlasPaintPremultiplied(vec2 localPosition, vec4 solidColour) {
#ifdef ATLAS_GRADIENT
    float t = clamp(dot(localPosition, GradientProjection.xy) + GradientProjection.z, 0.0, 1.0);
    return mix(GradientStart, GradientEnd, t);
#else
    return vec4(solidColour.rgb * solidColour.a, solidColour.a);
#endif
}

// Coverage is applied after compositing, so antialiased edges sample the backdrop only once.
vec4 atlasFinishPaint(vec4 paint) {
#ifdef ATLAS_BACKDROP
    // Blur captures display RGB as opaque, independently of Minecraft's target alpha.
    vec2 uv = clamp(gl_FragCoord.xy * ScreenToBlur.xy + ScreenToBlur.zw,
            BackdropBounds.xy, BackdropBounds.zw);
    paint += texture(BackdropSampler, uv) * (1.0 - paint.a);
#endif
    return paint.a > 0.0 ? vec4(paint.rgb / paint.a, paint.a) : vec4(0.0);
}

vec4 atlasPaint(vec2 localPosition, vec4 solidColour) {
#if defined(ATLAS_GRADIENT) || defined(ATLAS_BACKDROP)
    return atlasFinishPaint(atlasPaintPremultiplied(localPosition, solidColour));
#else
    return solidColour;
#endif
}

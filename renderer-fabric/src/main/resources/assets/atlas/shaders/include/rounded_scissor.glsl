layout(std140) uniform RoundedScissor {
    vec4 ScissorBounds;  // center and half-size in framebuffer pixels
    vec4 ScissorMetrics; // x: radius in framebuffer pixels
};

float roundedScissorCoverage() {
    float radius = ScissorMetrics.x;
    if (radius <= 0.0) return 1.0;
    vec2 p = abs(gl_FragCoord.xy - ScissorBounds.xy) - max(ScissorBounds.zw - vec2(radius), vec2(0.0));
    float distance = length(max(p, vec2(0.0))) + min(max(p.x, p.y), 0.0) - radius;
    return clamp(0.5 - distance / max(fwidth(distance), 1e-4), 0.0, 1.0);
}

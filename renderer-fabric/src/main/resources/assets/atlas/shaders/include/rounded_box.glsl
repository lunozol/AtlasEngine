// Radii: top-right, bottom-right, top-left, bottom-left; GUI +Y points down.
float sdRoundedBox(vec2 p, vec2 b, vec4 r) {
    if (r.z < -0.001) {
        return -r.z - length(p - vec2(-b.x, b.y));
    }
    vec2 radX = (p.x > 0.0) ? vec2(r.x, r.y) : vec2(r.z, r.w);
    float radius = clamp((p.y < 0.0) ? radX.x : radX.y, 0.0, min(b.x, b.y));
    vec2 q = abs(p) - b + vec2(radius);
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - radius;
}

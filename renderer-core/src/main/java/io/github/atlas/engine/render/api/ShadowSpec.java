package io.github.atlas.engine.render.api;

public record ShadowSpec(float offsetX, float offsetY, float blurRadius, float spread, int argbColor) {
    public static final ShadowSpec NONE = new ShadowSpec(0f, 0f, 0f, 0f, 0x00000000);

    // Mirrors CSS filter: drop-shadow(offsetX offsetY blurRadius color)
    public static ShadowSpec dropShadow(float offsetX, float offsetY, float blurRadius, int argbColor) {
        return new ShadowSpec(offsetX, offsetY, blurRadius, 0f, argbColor);
    }

    // Mirrors CSS box-shadow: offsetX offsetY blurRadius spread color
    public static ShadowSpec boxShadow(float offsetX, float offsetY, float blurRadius, float spread, int argbColor) {
        return new ShadowSpec(offsetX, offsetY, blurRadius, spread, argbColor);
    }
}

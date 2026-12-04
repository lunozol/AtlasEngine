package io.github.atlas.engine.render.api;

/** Backend-neutral bounds contract for reusable compound shapes. */
public interface CanvasShape {
    float left();
    float top();
    float right();
    float bottom();
}

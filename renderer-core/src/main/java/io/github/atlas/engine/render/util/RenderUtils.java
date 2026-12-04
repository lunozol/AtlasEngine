package io.github.atlas.engine.render.util;

public class RenderUtils {
    public static boolean hovered(float x, float y, float width, float height, float mouseX, float mouseY) {
       return mouseX >= x && mouseX <= x + width && mouseY >= y && mouseY <= y + height;
    }
}

package io.github.atlas.engine.render;

import io.github.atlas.engine.render.api.Canvas2D;
import io.github.atlas.engine.render.pipeline.BatchManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import io.github.atlas.engine.mixin.RenderSystemAccessor;
import org.joml.Matrix4f;

/** Minecraft-specific entry points kept out of the portable renderer API. */
public final class MinecraftCanvas2D {
    private MinecraftCanvas2D() {}

    public static void begin(GuiGraphicsExtractor extractor) {
        if (extractor == null) {
            Canvas2D.begin();
            return;
        }
        var pose = extractor.pose();
        Matrix4f matrix = new Matrix4f()
                .m00(pose.m00()).m01(pose.m01())
                .m10(pose.m10()).m11(pose.m11())
                .m30(pose.m20()).m31(pose.m21());
        Canvas2D.begin(matrix);
    }

    public static float scaledX(double windowX) {
        var window = Minecraft.getInstance().getWindow();
        return (float) (windowX * window.getGuiScaledWidth() / window.getScreenWidth());
    }

    public static float scaledY(double windowY) {
        var window = Minecraft.getInstance().getWindow();
        return (float) (windowY * window.getGuiScaledHeight() / window.getScreenHeight());
    }

    public static boolean isActive() {
        return !getBatchManager().isClosed()
                && RenderSystemAccessor.atlas$getCurrentPipelineCache() != null;
    }

    public static BatchManager getBatchManager() {
        return AtlasEngineClient.getBatchManager();
    }
}

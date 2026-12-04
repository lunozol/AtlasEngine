package io.github.atlas.engine.render;

import io.github.atlas.engine.render.api.Canvas2D;
import io.github.atlas.engine.render.font.MsdfFontManager;
import io.github.atlas.engine.render.pipeline.BatchManager;
import io.github.atlas.engine.render.pipeline.ModRenderPipelines;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;

/** Initializes the Minecraft/Fabric backend for the portable renderer API. */
public final class AtlasEngineClient implements ClientModInitializer {
    private static BatchManager batchManager;

    @Override
    public void onInitializeClient() {
        batchManager = new BatchManager();
        Canvas2D.installBackend(batchManager);
        ModRenderPipelines.init();
        ClientLifecycleEvents.CLIENT_STARTED.register(client -> MsdfFontManager.init());
    }

    static BatchManager getBatchManager() {
        if (batchManager == null) {
            throw new IllegalStateException("The Atlas Engine Minecraft renderer is not initialized");
        }
        return batchManager;
    }
}

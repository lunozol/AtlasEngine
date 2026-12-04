package io.github.atlas.engine.render.font;

import com.google.gson.Gson;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.*;
import io.github.atlas.engine.render.font.converter.MsdfAtlasGenerator;
import net.fabricmc.loader.api.FabricLoader;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;
import java.util.OptionalDouble;

public class MsdfFontManager {

    private static final Gson GSON = new Gson();
    public static final String GOOGLE_SANS = "googlesans";
    public static final String ATLAS_SERIF = "atlas-serif";
    private static final Map<String, MsdfFont> FONTS = new HashMap<>();
    private static MsdfFont defaultFont;

    public static synchronized void init() {
        if (defaultFont != null && FONTS.containsKey(ATLAS_SERIF)) return;

        try {
            GpuDevice device;
            try {
                device = RenderSystem.getDevice();
            } catch (Throwable t) {
                // Render device not initialized yet, will be lazily loaded when first frame renders
                return;
            }
            if (device == null) return;

            if (defaultFont == null) {
                try (InputStream pngStream = MsdfFontManager.class.getResourceAsStream("/assets/atlas/fonts/default_font.png");
                     InputStream jsonStream = MsdfFontManager.class.getResourceAsStream("/assets/atlas/fonts/default_font.json")) {
                    if (pngStream != null && jsonStream != null) {
                        byte[] pngData = pngStream.readAllBytes();
                        String jsonString = new String(jsonStream.readAllBytes(), StandardCharsets.UTF_8);
                        defaultFont = createFontFromData("default", pngData, jsonString);
                    }
                }

                if (defaultFont == null) {
                    try (InputStream stream = MsdfFontManager.class.getResourceAsStream("/assets/atlas/fonts/default_font.ttf")) {
                        if (stream != null) {
                            byte[] fontBytes = stream.readAllBytes();
                            defaultFont = loadOrGenerateFont("default", fontBytes,
                                    MsdfAtlasGenerator.GeneratorConfig.defaultConfig());
                        }
                    }
                }

                if (defaultFont != null) {
                    FONTS.put("default", defaultFont);
                    FONTS.put(GOOGLE_SANS, defaultFont);
                    FONTS.put("googlesans-regular", defaultFont);
                    FONTS.put("google-sans", defaultFont);
                    FONTS.put("google sans", defaultFont);
                    System.out.println("[Atlas Engine] Loaded Google Sans MSDF font successfully.");
                }
            }

            if (!FONTS.containsKey(ATLAS_SERIF)) {
                try (InputStream pngStream = MsdfFontManager.class.getResourceAsStream("/assets/atlas/fonts/atlas-serif.png");
                     InputStream jsonStream = MsdfFontManager.class.getResourceAsStream("/assets/atlas/fonts/atlas-serif.json")) {
                    if (pngStream != null && jsonStream != null) {
                        MsdfFont atlasSerif = createFontFromData(ATLAS_SERIF, pngStream.readAllBytes(),
                                new String(jsonStream.readAllBytes(), StandardCharsets.UTF_8));
                        FONTS.put(ATLAS_SERIF, atlasSerif);
                        FONTS.put("atlas serif", atlasSerif);
                        System.out.println("[Atlas Engine] Loaded Atlas Serif MSDF font successfully (derived from PT Serif).");
                    }
                }
            }
        } catch (Throwable t) {
            System.err.println("[Atlas Engine] Failed to initialize MSDF fonts: " + t.getMessage());
            t.printStackTrace();
        }
    }

    public static MsdfFont getDefaultFont() {
        if (defaultFont == null) {
            init();
        }
        return defaultFont;
    }

    public static MsdfFont getFont(String name) {
        if (defaultFont == null || name != null && !FONTS.containsKey(name.toLowerCase())) {
            init();
        }
        if (name == null) return defaultFont;
        MsdfFont font = FONTS.get(name.toLowerCase());
        if (font != null) return font;
        font = FONTS.get(name);
        return font != null ? font : defaultFont;
    }

    public static MsdfFont loadFont(Path ttfOrOtfPath) throws Exception {
        byte[] fontBytes = Files.readAllBytes(ttfOrOtfPath);
        String name = ttfOrOtfPath.getFileName().toString().replaceAll("\\.[^.]+$", "");
        MsdfFont font = loadOrGenerateFont(name, fontBytes, MsdfAtlasGenerator.GeneratorConfig.defaultConfig());
        FONTS.put(name, font);
        return font;
    }

    private static MsdfFont loadOrGenerateFont(
            String name,
            byte[] fontBytes,
            MsdfAtlasGenerator.GeneratorConfig config
    ) throws Exception {
        Path cacheDir = FabricLoader.getInstance().getGameDir().resolve(".minecraft/cache/atlas-engine/fonts");
        Files.createDirectories(cacheDir);

        String hash = computeHash(fontBytes, config);
        Path pngCache = cacheDir.resolve(hash + ".png");
        Path jsonCache = cacheDir.resolve(hash + ".json");

        byte[] pngData;
        String jsonString;

        if (Files.exists(pngCache) && Files.exists(jsonCache)) {
            pngData = Files.readAllBytes(pngCache);
            jsonString = Files.readString(jsonCache, StandardCharsets.UTF_8);
        } else {
            try (ByteArrayInputStream bais = new ByteArrayInputStream(fontBytes)) {
                MsdfAtlasGenerator.MsdfAtlasResult result = MsdfAtlasGenerator.generate(bais, config);
                pngData = result.pngBytes();
                jsonString = result.jsonString();
                Files.write(pngCache, pngData);
                Files.writeString(jsonCache, jsonString, StandardCharsets.UTF_8);
            }
        }

        return createFontFromData(name, pngData, jsonString);
    }

    private static MsdfFont createFontFromData(String name, byte[] pngData, String jsonString) throws Exception {
        MsdfAtlasData atlasData = GSON.fromJson(jsonString, MsdfAtlasData.class);

        GpuDevice device = RenderSystem.getDevice();
        NativeImage nativeImage = NativeImage.read(new ByteArrayInputStream(pngData));

        GpuTexture texture = device.createTexture(
                () -> "Atlas Engine Font Texture: " + name,
                GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_COPY_DST,
                GpuFormat.RGBA8_UNORM,
                nativeImage.getWidth(),
                nativeImage.getHeight(),
                1,
                1
        );

        CommandEncoder encoder = device.createCommandEncoder();
        encoder.writeToTexture(texture, nativeImage);
        encoder.submit();
        nativeImage.close();

        GpuTextureView textureView = device.createTextureView(texture);
        GpuSampler sampler = device.createSampler(
                AddressMode.CLAMP_TO_EDGE,
                AddressMode.CLAMP_TO_EDGE,
                FilterMode.LINEAR,
                FilterMode.LINEAR,
                1,
                OptionalDouble.empty()
        );

        return new MsdfFont(name, texture, textureView, sampler, atlasData);
    }

    private static String computeHash(byte[] bytes, MsdfAtlasGenerator.GeneratorConfig config) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(bytes);
        digest.update(String.valueOf(config.fontSize()).getBytes(StandardCharsets.UTF_8));
        digest.update(String.valueOf(config.pxRange()).getBytes(StandardCharsets.UTF_8));
        byte[] hash = digest.digest();
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) {
            hex.append(String.format("%02x", b));
        }
        return hex.toString();
    }
}

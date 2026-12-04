package io.github.atlas.engine.render.font.converter;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.github.atlas.engine.render.font.MsdfAtlasData;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphMetrics;
import java.awt.font.GlyphVector;
import java.awt.font.LineMetrics;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.PathIterator;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

public class MsdfAtlasGenerator {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public record GeneratorConfig(
            float fontSize,
            float pxRange,
            int atlasWidth,
            int atlasHeight,
            int padding,
            String charset
    ) {
        public static final String DEFAULT_CHARSET;
        static {
            StringBuilder sb = new StringBuilder();
            for (char c = 32; c <= 126; c++) {
                sb.append(c);
            }
            sb.append("•°±²³µ¶·¹º»¼½¾¿×÷€£¥©®™—–‘’“”«»…✓✗★☆♠♣♥♦→←↑↓");
            DEFAULT_CHARSET = sb.toString();
        }

        public static GeneratorConfig defaultConfig() {
            return new GeneratorConfig(48.0f, 6.0f, 1024, 1024, 4, DEFAULT_CHARSET);
        }
    }

    public record MsdfAtlasResult(
            BufferedImage image,
            MsdfAtlasData data,
            byte[] pngBytes,
            String jsonString
    ) {
        public void save(File pngFile, File jsonFile) throws IOException {
            if (pngFile.getParentFile() != null) pngFile.getParentFile().mkdirs();
            if (jsonFile.getParentFile() != null) jsonFile.getParentFile().mkdirs();
            Files.write(pngFile.toPath(), pngBytes);
            Files.writeString(jsonFile.toPath(), jsonString);
        }
    }

    public static void main(String[] args) {
        String inputPath = null;
        String outputDir = "./out";
        float size = 48.0f;
        float pxRange = 6.0f;

        for (int i = 0; i < args.length; i++) {
            if ("--input".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                inputPath = args[++i];
            } else if ("--output".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                outputDir = args[++i];
            } else if ("--size".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                size = Float.parseFloat(args[++i]);
            } else if ("--pxrange".equalsIgnoreCase(args[i]) && i + 1 < args.length) {
                pxRange = Float.parseFloat(args[++i]);
            }
        }

        if (inputPath == null) {
            System.err.println("Usage: java MsdfAtlasGenerator --input <font.ttf/otf> [--output <dir>] [--size <48>] [--pxrange <6>]");
            System.exit(1);
        }

        try (FileInputStream fis = new FileInputStream(inputPath)) {
            GeneratorConfig config = new GeneratorConfig(size, pxRange, 1024, 1024, 4, GeneratorConfig.DEFAULT_CHARSET);
            MsdfAtlasResult result = generate(fis, config);
            File outDir = new File(outputDir);
            outDir.mkdirs();
            String baseName = new File(inputPath).getName().replaceAll("\\.[^.]+$", "");
            result.save(new File(outDir, baseName + ".png"), new File(outDir, baseName + ".json"));
            System.out.println("Generated MSDF atlas for " + baseName + " in " + outputDir);
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    public static MsdfAtlasResult generate(InputStream fontStream, GeneratorConfig config) throws Exception {
        Font rawFont = Font.createFont(Font.TRUETYPE_FONT, fontStream);
        Font font = rawFont.deriveFont(config.fontSize);
        FontRenderContext frc = new FontRenderContext(new AffineTransform(), true, true);

        LineMetrics lm = font.getLineMetrics("Mg", frc);
        float ascent = lm.getAscent();
        float descent = lm.getDescent();
        float lineHeight = lm.getHeight();
        GlyphVector gvH = font.createGlyphVector(frc, "H");
        Rectangle boundsH = gvH.getGlyphOutline(0).getBounds();
        float capHeight = boundsH.isEmpty() ? ascent * 0.7f : -boundsH.y;

        float maxAscent = capHeight;
        for (String sample : new String[]{"d", "l", "h", "k", "b", "t", "f", "O"}) {
            GlyphVector gv = font.createGlyphVector(frc, sample);
            Rectangle b = gv.getGlyphOutline(0).getBounds();
            if (!b.isEmpty() && -b.y > maxAscent) {
                maxAscent = -b.y;
            }
        }
        float ascender = maxAscent;

        float minDescent = 0f;
        for (String sample : new String[]{"p", "y", "g", "j", "q"}) {
            GlyphVector gv = font.createGlyphVector(frc, sample);
            Rectangle b = gv.getGlyphOutline(0).getBounds();
            if (!b.isEmpty()) {
                float d = -(b.y + b.height);
                if (d < minDescent) {
                    minDescent = d;
                }
            }
        }
        float descender = minDescent == 0f ? -descent : minDescent;

        MsdfAtlasData data = new MsdfAtlasData();
        data.atlas.type = "mtsdf";
        data.atlas.distanceRange = config.pxRange;
        data.atlas.size = config.fontSize;
        data.atlas.width = config.atlasWidth;
        data.atlas.height = config.atlasHeight;
        data.atlas.yOrigin = "top";

        data.metrics.lineHeight = Math.max(1.2f, (ascender - descender) / config.fontSize * 1.25f);
        data.metrics.ascender = ascender / config.fontSize;
        data.metrics.descender = descender / config.fontSize;
        data.metrics.capHeight = capHeight / config.fontSize;
        data.metrics.underlineY = lm.getUnderlineOffset() / config.fontSize;
        data.metrics.underlineThickness = lm.getUnderlineThickness() / config.fontSize;

        BufferedImage atlasImage = new BufferedImage(config.atlasWidth, config.atlasHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = atlasImage.createGraphics();
        g2.setColor(new Color(0, 0, 0, 0));
        g2.fillRect(0, 0, config.atlasWidth, config.atlasHeight);
        g2.dispose();

        int pad = config.padding + (int) Math.ceil(config.pxRange);
        int cursorX = config.padding;
        int cursorY = config.padding;
        int rowHeight = 0;

        for (int i = 0; i < config.charset.length(); i++) {
            char c = config.charset.charAt(i);
            String str = String.valueOf(c);
            GlyphVector gv = font.createGlyphVector(frc, str);
            GlyphMetrics gm = gv.getGlyphMetrics(0);
            Shape rawOutline = gv.getGlyphOutline(0);
            Rectangle rawBounds = rawOutline.getBounds();

            Shape outline;
            Rectangle bounds;
            if (!rawBounds.isEmpty()) {
                Area area = new Area(rawOutline);
                outline = area.isEmpty() ? rawOutline : area;
                bounds = outline.getBounds();
            } else {
                outline = rawOutline;
                bounds = rawBounds;
            }

            int glyphW = bounds.isEmpty() ? (int) Math.ceil(gm.getAdvanceX()) : bounds.width;
            int glyphH = bounds.isEmpty() ? (int) Math.ceil(lineHeight) : bounds.height;
            int boxW = glyphW + pad * 2;
            int boxH = glyphH + pad * 2;

            if (cursorX + boxW > config.atlasWidth - config.padding) {
                cursorX = config.padding;
                cursorY += rowHeight + config.padding;
                rowHeight = 0;
            }

            if (cursorY + boxH > config.atlasHeight - config.padding) {
                break; // Atlas full
            }

            if (boxH > rowHeight) {
                rowHeight = boxH;
            }

            int packX = cursorX;
            int packY = cursorY;

            MsdfAtlasData.GlyphInfo glyphInfo = new MsdfAtlasData.GlyphInfo();
            glyphInfo.unicode = c;
            glyphInfo.advance = gm.getAdvanceX() / config.fontSize;

            if (!bounds.isEmpty()) {
                float planeLeft = (bounds.x - pad) / config.fontSize;
                float planeRight = (bounds.x + bounds.width + pad) / config.fontSize;
                float planeTop = (-bounds.y + pad) / config.fontSize;
                float planeBottom = (-(bounds.y + bounds.height) - pad) / config.fontSize;

                glyphInfo.planeBounds = new MsdfAtlasData.Bounds(planeLeft, planeTop, planeRight, planeBottom);
                glyphInfo.atlasBounds = new MsdfAtlasData.Bounds(packX, packY, packX + boxW, packY + boxH);

                renderGlyphMtsdf(outline, bounds, packX, packY, boxW, boxH, pad, config.pxRange, atlasImage);
            }

            data.glyphs.add(glyphInfo);
            cursorX += boxW + config.padding;
        }

        // Kerning pairs calculation
        for (int i = 0; i < config.charset.length(); i++) {
            char c1 = config.charset.charAt(i);
            for (int j = 0; j < config.charset.length(); j++) {
                char c2 = config.charset.charAt(j);
                GlyphVector pairGv = font.createGlyphVector(frc, new String(new char[]{c1, c2}));
                float defaultAdv = font.createGlyphVector(frc, String.valueOf(c1)).getGlyphMetrics(0).getAdvanceX();
                float actualSecondX = (float) pairGv.getGlyphPosition(1).getX();
                float kernDelta = actualSecondX - defaultAdv;
                if (Math.abs(kernDelta) > 0.001f) {
                    data.kerning.add(new MsdfAtlasData.KerningInfo(c1, c2, kernDelta / config.fontSize));
                }
            }
        }

        ByteArrayOutputStream pngOut = new ByteArrayOutputStream();
        ImageIO.write(atlasImage, "png", pngOut);
        byte[] pngBytes = pngOut.toByteArray();
        String jsonString = GSON.toJson(data);

        return new MsdfAtlasResult(atlasImage, data, pngBytes, jsonString);
    }

    private static void renderGlyphMtsdf(
            Shape outline,
            Rectangle bounds,
            int packX,
            int packY,
            int boxW,
            int boxH,
            int pad,
            float pxRange,
            BufferedImage atlasImage
    ) {
        List<Contour> contours = extractContours(outline);
        colorEdges(contours);

        IntStream.range(0, boxH).parallel().forEach(py -> {
            for (int px = 0; px < boxW; px++) {
                float glyphX = (bounds.x - pad) + px + 0.5f;
                float glyphY = (bounds.y - pad) + py + 0.5f;

                boolean inside = outline.contains(glyphX, glyphY);

                float minSdR = Float.MAX_VALUE;
                float minSdG = Float.MAX_VALUE;
                float minSdB = Float.MAX_VALUE;
                float minSdA = Float.MAX_VALUE;

                for (Contour contour : contours) {
                    for (Edge edge : contour.edges) {
                        float dist = edge.distanceTo(glyphX, glyphY);
                        float sd = inside ? dist : -dist;

                        if ((edge.color & 1) != 0) minSdR = minAbs(minSdR, sd);
                        if ((edge.color & 2) != 0) minSdG = minAbs(minSdG, sd);
                        if ((edge.color & 4) != 0) minSdB = minAbs(minSdB, sd);
                        minSdA = minAbs(minSdA, sd);
                    }
                }

                if (minSdR == Float.MAX_VALUE) minSdR = inside ? pxRange : -pxRange;
                if (minSdG == Float.MAX_VALUE) minSdG = inside ? pxRange : -pxRange;
                if (minSdB == Float.MAX_VALUE) minSdB = inside ? pxRange : -pxRange;
                if (minSdA == Float.MAX_VALUE) minSdA = inside ? pxRange : -pxRange;

                // Error correction pass: resolve any channel clashes against the true distance field (A)
                float med = Math.max(Math.min(minSdR, minSdG), Math.min(Math.max(minSdR, minSdG), minSdB));
                if (med * minSdA < 0f && Math.abs(med) > 0.05f) {
                    minSdR = minSdA;
                    minSdG = minSdA;
                    minSdB = minSdA;
                }

                int r = clampColor(minSdR, pxRange);
                int g = clampColor(minSdG, pxRange);
                int b = clampColor(minSdB, pxRange);
                int a = clampColor(minSdA, pxRange);

                int argb = (a << 24) | (r << 16) | (g << 8) | b;
                atlasImage.setRGB(packX + px, packY + py, argb);
            }
        });
    }

    private static float minAbs(float current, float candidate) {
        return Math.abs(candidate) < Math.abs(current) ? candidate : current;
    }

    private static int clampColor(float sd, float pxRange) {
        float norm = sd / pxRange + 0.5f;
        if (norm <= 0.0f) return 0;
        if (norm >= 1.0f) return 255;
        return (int) (norm * 255.0f);
    }

    private static List<Contour> extractContours(Shape shape) {
        List<Contour> contours = new ArrayList<>();
        // High-precision curve subdivision (0.1px flatness)
        PathIterator pi = shape.getPathIterator(null, 0.1);
        double[] coords = new double[6];
        Contour current = null;
        double startX = 0, startY = 0;
        double lastX = 0, lastY = 0;

        while (!pi.isDone()) {
            int type = pi.currentSegment(coords);
            switch (type) {
                case PathIterator.SEG_MOVETO -> {
                    current = new Contour();
                    contours.add(current);
                    startX = coords[0];
                    startY = coords[1];
                    lastX = startX;
                    lastY = startY;
                }
                case PathIterator.SEG_LINETO -> {
                    if (current != null) {
                        current.edges.add(new Edge((float) lastX, (float) lastY, (float) coords[0], (float) coords[1]));
                    }
                    lastX = coords[0];
                    lastY = coords[1];
                }
                case PathIterator.SEG_CLOSE -> {
                    if (current != null && (lastX != startX || lastY != startY)) {
                        current.edges.add(new Edge((float) lastX, (float) lastY, (float) startX, (float) startY));
                    }
                    lastX = startX;
                    lastY = startY;
                }
            }
            pi.next();
        }

        return contours;
    }

    private static void colorEdges(List<Contour> contours) {
        int[] colorCycle = new int[]{3, 5, 6}; // Yellow (1+2), Magenta (1+4), Cyan (2+4)

        for (Contour contour : contours) {
            List<Edge> edges = contour.edges;
            if (edges.isEmpty()) continue;
            if (edges.size() <= 2) {
                for (Edge edge : edges) {
                    edge.color = 7; // All channels for degenerate or microscopic contours
                }
                continue;
            }

            // 1. Detect sharp corners using adjacent edge tangent angle
            List<Integer> cornerIndices = new ArrayList<>();
            int n = edges.size();
            for (int i = 0; i < n; i++) {
                Edge e0 = edges.get(i);
                Edge e1 = edges.get((i + 1) % n);

                float dx0 = e0.x1 - e0.x0;
                float dy0 = e0.y1 - e0.y0;
                float len0 = (float) Math.hypot(dx0, dy0);

                float dx1 = e1.x1 - e1.x0;
                float dy1 = e1.y1 - e1.y0;
                float len1 = (float) Math.hypot(dx1, dy1);

                if (len0 < 1e-4f || len1 < 1e-4f) continue;

                float ux0 = dx0 / len0;
                float uy0 = dy0 / len0;
                float ux1 = dx1 / len1;
                float uy1 = dy1 / len1;

                float dot = ux0 * ux1 + uy0 * uy1;
                // Sharp corner if tangent turning angle > 45 degrees (dot < 0.7071)
                if (dot < 0.7071f) {
                    cornerIndices.add((i + 1) % n);
                }
            }

            int numCorners = cornerIndices.size();
            if (numCorners <= 1) {
                // Smooth contour without multiple sharp corners (e.g. 'O', 'o', '0', smooth counter-spaces, teardrops)
                // Color all edges WHITE (7) so all 3 channels share identical continuous true distance!
                for (Edge edge : edges) {
                    edge.color = 7;
                }
            } else if (numCorners == 2) {
                int c0 = cornerIndices.get(0);
                int c1 = cornerIndices.get(1);
                for (int i = 0; i < n; i++) {
                    int edgeIdx = (c0 + i) % n;
                    if (i < (c1 - c0 + n) % n) {
                        edges.get(edgeIdx).color = 3; // Yellow
                    } else {
                        edges.get(edgeIdx).color = 6; // Cyan (Yellow + Cyan share Green, ensuring green continuity across both corners)
                    }
                }
            } else {
                // 3 or more corners: assign distinct colors to each continuous span between corners
                for (int k = 0; k < numCorners; k++) {
                    int startIdx = cornerIndices.get(k);
                    int endIdx = cornerIndices.get((k + 1) % numCorners);
                    int spanColor = colorCycle[k % 3];

                    // If last span wraps around and collides with first span color, choose alternate
                    if (k == numCorners - 1 && spanColor == colorCycle[0]) {
                        int prevColor = edges.get((startIdx - 1 + n) % n).color;
                        for (int candidate : colorCycle) {
                            if (candidate != prevColor && candidate != colorCycle[0]) {
                                spanColor = candidate;
                                break;
                            }
                        }
                    }

                    int cur = startIdx;
                    while (cur != endIdx) {
                        edges.get(cur).color = spanColor;
                        cur = (cur + 1) % n;
                    }
                }
            }
        }
    }

    private static class Contour {
        List<Edge> edges = new ArrayList<>();
    }

    private static class Edge {
        float x0, y0, x1, y1;
        int color = 7;

        Edge(float x0, float y0, float x1, float y1) {
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
        }

        float distanceTo(float px, float py) {
            float dx = x1 - x0;
            float dy = y1 - y0;
            float lenSq = dx * dx + dy * dy;
            if (lenSq < 1e-6f) {
                return (float) Point2D.distance(px, py, x0, y0);
            }
            float t = ((px - x0) * dx + (py - y0) * dy) / lenSq;
            t = Math.max(0f, Math.min(1f, t));
            float projX = x0 + t * dx;
            float projY = y0 + t * dy;
            return (float) Point2D.distance(px, py, projX, projY);
        }
    }
}

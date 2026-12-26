package io.github.janedi.render;

import io.github.janedi.runtime.Sb3Project;
import io.github.janedi.runtime.Sb3Project.TileLayer;
import io.github.janedi.runtime.Sb3Project.Tilemap;
import io.github.janedi.runtime.Sb3Project.Tileset;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 把 Gandi 的 gandi.tilemap 正交瓦片地图栅格化为一张贴图。 */
public final class TilemapRasterizer {
    private static final int CHUNK_CELLS = 1024;
    private static final int CHUNK_MASK = 31;
    private static final int INDEX_MASK = 0xFFFF;
    private static final int SLOT_SHIFT = 16;
    private static final int SLOT_MASK = 0x3F;
    private static final int MAX_PIXELS = 64 * 1024 * 1024;

    private TilemapRasterizer() {
    }

    /** 渲染结果：合成后的图像与角色局部坐标中的旋转中心（像素，y 向下）。 */
    public record Result(BufferedImage image, float pivotX, float pivotY) {
    }

    public static Result rasterize(Sb3Project project, Sb3Project.Target target) throws IOException {
        Tilemap map = target.tilemap;
        if (map == null) return null;
        if (!"ortho".equals(map.orientation)) {
            throw new IOException("暂只支持正交瓦片地图，当前 orientation=" + map.orientation);
        }

        List<LayerEntry> decoded = new ArrayList<>();
        int minCol = 0;
        int minRow = 0;
        int maxCol = map.cols;
        int maxRow = map.rows;
        for (TileLayer layer : map.layers) {
            LayerData data = decode(layer.data);
            if (data == null || data.cells.isEmpty()) continue;
            decoded.add(new LayerEntry(layer, data));
            minCol = Math.min(minCol, data.minCol);
            minRow = Math.min(minRow, data.minRow);
            maxCol = Math.max(maxCol, data.maxCol + 1);
            maxRow = Math.max(maxRow, data.maxRow + 1);
        }

        long width = (long) (maxCol - minCol) * map.tileWidth;
        long height = (long) (maxRow - minRow) * map.tileHeight;
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384 || width * height > MAX_PIXELS) {
            throw new IOException("瓦片地图尺寸超出限制: " + width + "x" + height);
        }
        int imageWidth = (int) width;
        int imageHeight = (int) height;
        int[] pixels = new int[imageWidth * imageHeight];

        Map<Tileset, Atlas> atlases = new HashMap<>();
        for (LayerEntry entry : decoded) {
            TileLayer layer = entry.layer;
            if (!layer.visible || layer.opacity <= 0) continue;
            float layerAlpha = (float) layer.opacity;
            for (Map.Entry<Long, Integer> cell : entry.data.cells.entrySet()) {
                int value = cell.getValue();
                int slot = (value >>> SLOT_SHIFT) & SLOT_MASK;
                if (slot >= map.slots.length) continue;
                Tileset tileset = map.slots[slot];
                if (tileset == null) continue;
                Atlas atlas = atlases.get(tileset);
                if (atlas == null) {
                    atlas = buildAtlas(project, target, tileset);
                    atlases.put(tileset, atlas);
                }
                if (atlas == null) continue;
                int index = value & INDEX_MASK;
                if (index <= 0) continue;
                int bits = (value >>> 22) & 7;
                int[] tile = atlas.tile(index, bits);
                if (tile == null) continue;

                int col = (int) (cell.getKey() >>> 32);
                int row = (int) (long) cell.getKey();
                int destX = (col - minCol) * map.tileWidth;
                int destY = (row - minRow) * map.tileHeight;
                blit(pixels, imageWidth, imageHeight, destX, destY,
                    map.tileWidth, map.tileHeight, tile, layerAlpha);
            }
        }

        BufferedImage image = new BufferedImage(imageWidth, imageHeight, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, imageWidth, imageHeight, pixels, 0, imageWidth);
        float pivotX = (float) (map.originX() - minCol * (double) map.tileWidth);
        float pivotY = (float) (map.originY() - minRow * (double) map.tileHeight);
        return new Result(image, pivotX, pivotY);
    }

    private static void blit(int[] dst, int dstWidth, int dstHeight, int x0, int y0,
                             int width, int height, int[] tile, float alpha) {
        for (int y = 0; y < height; y++) {
            int dy = y0 + y;
            if (dy < 0 || dy >= dstHeight) continue;
            for (int x = 0; x < width; x++) {
                int dx = x0 + x;
                if (dx < 0 || dx >= dstWidth) continue;
                int src = tile[y * width + x];
                int srcAlpha = src >>> 24;
                if (srcAlpha == 0) continue;
                float sa = (srcAlpha / 255f) * alpha;
                if (sa <= 0) continue;
                int di = dy * dstWidth + dx;
                if (sa >= 1f) {
                    dst[di] = src;
                    continue;
                }
                int old = dst[di];
                int oldAlpha = old >>> 24;
                float da = oldAlpha / 255f;
                float outA = sa + da * (1 - sa);
                if (outA <= 0) continue;
                float sr = (src >>> 16) & 255;
                float sg = (src >>> 8) & 255;
                float sb = src & 255;
                float dr = (old >>> 16) & 255;
                float dg = (old >>> 8) & 255;
                float db = old & 255;
                int r = Math.round((sr * sa + dr * da * (1 - sa)) / outA);
                int g = Math.round((sg * sa + dg * da * (1 - sa)) / outA);
                int b = Math.round((sb * sa + db * da * (1 - sa)) / outA);
                dst[di] = (clamp(Math.round(outA * 255)) << 24) | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
            }
        }
    }

    private static int clamp(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static LayerData decode(String text) {
        if (text == null || text.isEmpty()) return null;
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (bytes.length < 7 || bytes[0] != 0x54 || bytes[1] != 0x4D) return null;
        int chunkCount = readInt(bytes, 3);
        if (chunkCount < 0 || chunkCount > 1_000_000) return null;
        LayerData layer = new LayerData();
        int at = 7;
        for (int chunk = 0; chunk < chunkCount; chunk++) {
            if (at + 6 > bytes.length) break;
            int cx = readShort(bytes, at);
            int cy = readShort(bytes, at + 2);
            int runs = readUShort(bytes, at + 4);
            at += 6;
            int cell = 0;
            for (int run = 0; run < runs && cell < CHUNK_CELLS; run++) {
                if (at + 6 > bytes.length) return layer;
                int length = Math.min(readUShort(bytes, at), CHUNK_CELLS - cell);
                int value = readInt(bytes, at + 2);
                at += 6;
                if (value != 0) {
                    for (int i = 0; i < length; i++) {
                        int index = cell + i;
                        int col = cx * 32 + (index & CHUNK_MASK);
                        int row = cy * 32 + (index >>> 5);
                        layer.put(col, row, value);
                    }
                }
                cell += length;
            }
        }
        return layer;
    }

    private static Atlas buildAtlas(Sb3Project project, Sb3Project.Target target, Tileset tileset) throws IOException {
        Sb3Project.Costume costume = null;
        for (Sb3Project.Costume candidate : target.costumes) {
            if (!tileset.costumeId.isEmpty() && tileset.costumeId.equals(candidate.id)) {
                costume = candidate;
                break;
            }
        }
        if (costume == null && !tileset.costumeName.isEmpty()) {
            for (Sb3Project.Costume candidate : target.costumes) {
                if (tileset.costumeName.equals(candidate.name)) {
                    costume = candidate;
                    break;
                }
            }
        }
        if (costume == null) return null;
        byte[] asset = project.asset(costume.md5ext);
        if (asset == null) return null;
        boolean svg = "svg".equalsIgnoreCase(costume.dataFormat);
        BufferedImage image;
        if (svg) {
            image = ImageIO.read(new ByteArrayInputStream(SvgRasterizer.png(asset)));
        } else {
            image = ImageIO.read(new ByteArrayInputStream(asset));
        }
        if (image == null) return null;
        int resolution = svg ? 2 : Math.max(1, Math.round(costume.bitmapResolution));
        if (svg) {
            // Gandi 按两倍密度栅格化矢量图块集，和位图造型保持同一像素密度。
            BufferedImage scaled = new BufferedImage(image.getWidth() * 2, image.getHeight() * 2,
                BufferedImage.TYPE_INT_ARGB);
            Graphics2D graphics = scaled.createGraphics();
            try {
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(image, 0, 0, scaled.getWidth(), scaled.getHeight(), null);
            } finally {
                graphics.dispose();
            }
            image = scaled;
        }
        return new Atlas(image, resolution, tileset);
    }

    private static int readInt(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | (bytes[offset + 1] & 255) << 8
            | (bytes[offset + 2] & 255) << 16 | (bytes[offset + 3] & 255) << 24;
    }

    private static int readUShort(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | (bytes[offset + 1] & 255) << 8;
    }

    private static int readShort(byte[] bytes, int offset) {
        return (short) readUShort(bytes, offset);
    }

    private record LayerEntry(TileLayer layer, LayerData data) {
    }

    private static final class LayerData {
        final Map<Long, Integer> cells = new HashMap<>();
        int minCol = Integer.MAX_VALUE;
        int minRow = Integer.MAX_VALUE;
        int maxCol = Integer.MIN_VALUE;
        int maxRow = Integer.MIN_VALUE;

        void put(int col, int row, int value) {
            cells.put(((long) col << 32) | (row & 0xFFFFFFFFL), value);
            if (col < minCol) minCol = col;
            if (col > maxCol) maxCol = col;
            if (row < minRow) minRow = row;
            if (row > maxRow) maxRow = row;
        }
    }

    private static final class Atlas {
        final BufferedImage image;
        final int columns;
        final int tilePixelWidth;
        final int tilePixelHeight;
        final int marginPixels;
        final int spacingPixels;
        final int count;
        final int outWidth;
        final int outHeight;
        final Map<Integer, int[]> tileCache = new HashMap<>();

        Atlas(BufferedImage image, int resolution, Tileset tileset) {
            this.image = image;
            tilePixelWidth = Math.max(1, Math.round(tileset.tileWidth * (float) resolution));
            tilePixelHeight = Math.max(1, Math.round(tileset.tileHeight * (float) resolution));
            marginPixels = Math.max(0, Math.round(tileset.margin * resolution));
            spacingPixels = Math.max(0, Math.round(tileset.spacing * resolution));
            columns = Math.max(0, (image.getWidth() - 2 * marginPixels + spacingPixels)
                / (tilePixelWidth + spacingPixels));
            int rows = Math.max(0, (image.getHeight() - 2 * marginPixels + spacingPixels)
                / (tilePixelHeight + spacingPixels));
            count = Math.min(65535, columns * rows);
            outWidth = Math.max(1, Math.round(tilePixelWidth / (float) resolution));
            outHeight = Math.max(1, Math.round(tilePixelHeight / (float) resolution));
        }

        int[] tile(int index, int bits) {
            if (index < 1 || index > count) return null;
            int key = (index << 3) | bits;
            int[] cached = tileCache.get(key);
            if (cached != null) return cached;
            int col = (index - 1) % columns;
            int row = (index - 1) / columns;
            int sx0 = marginPixels + col * (tilePixelWidth + spacingPixels);
            int sy0 = marginPixels + row * (tilePixelHeight + spacingPixels);
            boolean flipH = (bits & 1) != 0;
            boolean flipV = (bits & 2) != 0;
            boolean transpose = (bits & 4) != 0;
            int[] tile = new int[outWidth * outHeight];
            for (int y = 0; y < outHeight; y++) {
                for (int x = 0; x < outWidth; x++) {
                    float u = (x + 0.5f) / outWidth;
                    float v = (y + 0.5f) / outHeight;
                    if (transpose) {
                        float swap = u;
                        u = v;
                        v = swap;
                    }
                    if (flipH) u = 1f - u;
                    if (flipV) v = 1f - v;
                    int sx = sx0 + Math.min(tilePixelWidth - 1, Math.max(0, (int) (u * tilePixelWidth)));
                    int sy = sy0 + Math.min(tilePixelHeight - 1, Math.max(0, (int) (v * tilePixelHeight)));
                    tile[y * outWidth + x] = image.getRGB(sx, sy);
                }
            }
            tileCache.put(key, tile);
            return tile;
        }
    }
}

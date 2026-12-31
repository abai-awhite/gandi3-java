package io.github.janedi.runtime;

import io.github.janedi.render.SvgRasterizer;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 在工程舞台像素网格上维护造型轮廓。
 * 碰撞使用变换后的非透明像素，隐藏和透明度效果不会把角色从碰撞层移除。
 */
final class ScratchGeometry {
    private static final int MAX_DIMENSION = 4096;

    private final Sb3Project project;
    private final int width;
    private final int height;
    private final Map<String, BufferedImage> costumes = new HashMap<>();
    private final Set<String> unavailable = new HashSet<>();
    private final IdentityHashMap<Sb3Project.Target, Mask> masks = new IdentityHashMap<>();
    /** 舞台像素探针：画布矩形起点+宽高 → ARGB 行优先；null（headless）时颜色碰撞恒 false。 */
    private RectProbe probe;

    /** 渲染层注入的帧缓冲读取接口。 */
    public interface RectProbe {
        int[] rect(int minX, int minY, int width, int height);
    }

    ScratchGeometry(Sb3Project project) {
        this.project = project;
        this.width = project.stageWidth;
        this.height = project.stageHeight;
    }

    void setProbe(RectProbe probe) {
        this.probe = probe;
    }

    private int[] probeRect(int minX, int minY, int width, int height) {
        return probe == null ? null : probe.rect(minX, minY, width, height);
    }

    boolean touching(Sb3Project.Target first, Sb3Project.Target second) {
        Mask left = mask(first);
        Mask right = mask(second);
        if (!left.hasMask || !right.hasMask) return false;
        int minX = Math.max(left.minX, right.minX);
        int maxX = Math.min(left.maxX, right.maxX);
        int minY = Math.max(left.minY, right.minY);
        int maxY = Math.min(left.maxY, right.maxY);
        if (minX >= maxX || minY >= maxY) return false;
        int[] leftPixels = left.pixels;
        int[] rightPixels = right.pixels;
        for (int y = minY; y < maxY; y++) {
            int offset = y * width;
            for (int x = minX; x < maxX; x++) {
                int index = offset + x;
                if ((leftPixels[index] & 0xFF000000) != 0 && (rightPixels[index] & 0xFF000000) != 0) {
                    return true;
                }
            }
        }
        return false;
    }

    boolean touchingPoint(Sb3Project.Target target, double stageX, double stageY) {
        if (!Double.isFinite(stageX) || !Double.isFinite(stageY)) return false;
        Mask mask = mask(target);
        if (!mask.hasMask) return false;
        int x = (int) Math.floor(stageX + width / 2.0);
        int y = (int) Math.floor(height / 2.0 - stageY);
        if (x < mask.minX || x >= mask.maxX || y < mask.minY || y >= mask.maxY) return false;
        return (mask.pixels[y * width + x] & 0xFF000000) != 0;
    }

    boolean touchingEdge(Sb3Project.Target target) {
        Mask mask = mask(target);
        if (!mask.hasBounds) return false;
        return mask.left < -width / 2.0 || mask.right > width / 2.0
            || mask.top > height / 2.0 || mask.bottom < -height / 2.0;
    }

    /** 对齐 Gandi getBounds：旋转/缩放/翻转后的轴对齐包围盒；{left, right, top, bottom}，无则 null。 */
    public double[] bounds(Sb3Project.Target target) {
        Mask mask = mask(target);
        if (!mask.hasBounds) return null;
        return new double[]{mask.left, mask.right, mask.top, mask.bottom};
    }

    /**
     * 对齐 Gandi isTouchingColor：遍历角色非透明像素（掩膜），按画布坐标查询舞台像素。
     * probe 不可用（headless）时恒 false；bitmapResolution 换算在掩膜内已完成。
     */
    public boolean touchingColor(Sb3Project.Target target, int color) {
        Mask mask = mask(target);
        if (!mask.hasMask || mask.maxX <= mask.minX || mask.maxY <= mask.minY) return false;
        int[] stage = probeRect(mask.minX, mask.minY, mask.maxX - mask.minX, mask.maxY - mask.minY);
        if (stage == null) return false;
        int width = mask.maxX - mask.minX;
        for (int y = mask.minY; y < mask.maxY; y++) {
            for (int x = mask.minX; x < mask.maxX; x++) {
                if ((mask.pixels[(y - mask.minY) * width + (x - mask.minX)] >>> 24) == 0) continue;
                int stagePixel = stage[(y - mask.minY) * width + (x - mask.minX)];
                if (fuzzyColorMatch(stagePixel, color)) return true;
            }
        }
        return false;
    }

    /** 对齐 Gandi colorIsTouchingColor：角色像素色与舞台同位置色分别匹配目标色与遮罩色。 */
    public boolean colorIsTouchingColor(Sb3Project.Target target, int color, int maskColor) {
        Mask mask = mask(target);
        if (!mask.hasMask || mask.maxX <= mask.minX || mask.maxY <= mask.minY) return false;
        int[] stage = probeRect(mask.minX, mask.minY, mask.maxX - mask.minX, mask.maxY - mask.minY);
        if (stage == null) return false;
        int width = mask.maxX - mask.minX;
        for (int y = mask.minY; y < mask.maxY; y++) {
            for (int x = mask.minX; x < mask.maxX; x++) {
                int spritePixel = mask.pixels[(y - mask.minY) * width + (x - mask.minX)];
                if ((spritePixel >>> 24) == 0) continue;
                int stagePixel = stage[(y - mask.minY) * width + (x - mask.minX)];
                if ((stagePixel >>> 24) == 0) continue;
                if (fuzzyColorMatch(spritePixel, color) && fuzzyColorMatch(stagePixel, maskColor)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 每通道高 5 位近似匹配（抗锯齿边缘友好，语义与 Scratch 的 RGB 匹配一致）。 */
    private static boolean fuzzyColorMatch(int argb, int target) {
        return (argb & 0x00F8F8F8) == (target & 0x00F8F8F8);
    }

    /** 克隆删除时注销该目标的掩膜缓存。 */
    public void remove(Sb3Project.Target target) {
        masks.remove(target);
    }

    private Mask mask(Sb3Project.Target target) {
        Mask mask = masks.get(target);
        if (mask == null) {
            mask = new Mask();
            masks.put(target, mask);
        }
        mask.update(target);
        return mask;
    }

    private BufferedImage costumeImage(Sb3Project.Costume costume) {
        String key = costume.md5ext;
        BufferedImage cached = costumes.get(key);
        if (cached != null || unavailable.contains(key)) return cached;
        byte[] bytes = project.asset(key);
        if (bytes == null) {
            unavailable.add(key);
            return null;
        }
        try {
            String format = costume.dataFormat == null ? "" : costume.dataFormat.toLowerCase(java.util.Locale.ROOT);
            if (format.equals("svg")) bytes = SvgRasterizer.png(bytes);
            else if (!format.equals("png") && !format.equals("jpg") && !format.equals("jpeg")
                && !format.equals("bmp") && !format.equals("gif")) {
                unavailable.add(key);
                return null;
            }
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null || image.getWidth() < 1 || image.getHeight() < 1
                || image.getWidth() > MAX_DIMENSION || image.getHeight() > MAX_DIMENSION) {
                unavailable.add(key);
                return null;
            }
            if (costumes.size() >= 128) costumes.clear();
            costumes.put(key, image);
            return image;
        } catch (IOException | RuntimeException invalidAsset) {
            unavailable.add(key);
            return null;
        }
    }

    private final class Mask {
        final BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        final int[] pixels = ((DataBufferInt) canvas.getRaster().getDataBuffer()).getData();
        boolean hasMask;
        int minX;
        int minY;
        int maxX;
        int maxY;
        boolean hasBounds;
        double left;
        double right;
        double top;
        double bottom;
        private boolean initialized;
        private int costume;
        private int xBits;
        private int yBits;
        private int sizeBits;
        private int directionBits;
        private String rotationStyle;

        void update(Sb3Project.Target target) {
            int currentCostume = target.costumes.isEmpty() ? -1
                : Math.floorMod(target.currentCostume, target.costumes.size());
            if (initialized && currentCostume == costume && xBits == Float.floatToIntBits(target.x)
                && yBits == Float.floatToIntBits(target.y) && sizeBits == Float.floatToIntBits(target.size)
                && directionBits == Float.floatToIntBits(target.direction)
                && java.util.Objects.equals(rotationStyle, target.rotationStyle)) {
                return;
            }
            initialized = true;
            costume = currentCostume;
            xBits = Float.floatToIntBits(target.x);
            yBits = Float.floatToIntBits(target.y);
            sizeBits = Float.floatToIntBits(target.size);
            directionBits = Float.floatToIntBits(target.direction);
            rotationStyle = target.rotationStyle;

            if (hasMask) {
                for (int y = minY; y < maxY; y++) {
                    Arrays.fill(pixels, y * width + minX, y * width + maxX, 0);
                }
            }
            hasMask = false;
            hasBounds = false;
            if (target.isStage || currentCostume < 0) return;
            Sb3Project.Costume current = target.costumes.get(currentCostume);
            BufferedImage bitmap = costumeImage(current);
            if (bitmap == null) return;
            double resolution = Float.isFinite(current.bitmapResolution) && current.bitmapResolution > 0
                ? current.bitmapResolution : 1;
            float centerX = current.pixelCenterX(bitmap.getWidth());
            float centerY = current.pixelCenterY(bitmap.getHeight());
            if (!Double.isFinite(target.x) || !Double.isFinite(target.y)
                || !Double.isFinite(target.size) || !Double.isFinite(target.direction)
                || !Float.isFinite(centerX) || !Float.isFinite(centerY)
                || target.size <= 0) return;

            String style = target.rotationStyle == null ? "all around" : target.rotationStyle;
            // 渲染 scale = 大小 × 拉伸（Gandi size2d），x/y 各自缩放；负拉伸等价镜像。
            double scaleX = target.size * target.stretchX / 10000.0 / resolution;
            double scaleY = target.size * target.stretchY / 10000.0 / resolution;
            double angle;
            boolean flipX = false;
            if (style.equals("left-right")) {
                angle = 0;
                flipX = target.direction < 0;
            } else if (style.equals("don't rotate") || style.equals("do not rotate")) {
                angle = 0;
            } else {
                angle = Math.toRadians(90 - target.direction);
            }
            if (!Double.isFinite(angle) || !Double.isFinite(scaleX) || !Double.isFinite(scaleY)) return;

            // 输入为造型位图像素坐标：先转成以旋转中心为原点的舞台局部坐标，
            // 再应用缩放、左右翻转、旋转和角色位置，最后翻转成画布左上原点。
            AffineTransform transform = new AffineTransform();
            transform.translate(width / 2.0, height / 2.0);
            transform.scale(1, -1);
            transform.translate(target.x, target.y);
            transform.rotate(angle);
            transform.scale(scaleX, -scaleY);
            if (flipX) transform.scale(-1, 1);
            transform.translate(-centerX, -centerY);

            Rectangle2D bounds = transform.createTransformedShape(
                new Rectangle2D.Double(0, 0, bitmap.getWidth(), bitmap.getHeight())).getBounds2D();
            if (!Double.isFinite(bounds.getMinX()) || !Double.isFinite(bounds.getMinY())
                || !Double.isFinite(bounds.getMaxX()) || !Double.isFinite(bounds.getMaxY())) return;

            left = bounds.getMinX() - width / 2.0;
            right = bounds.getMaxX() - width / 2.0;
            top = height / 2.0 - bounds.getMinY();
            bottom = height / 2.0 - bounds.getMaxY();
            hasBounds = true;

            int clippedMinX = (int) Math.max(0, Math.floor(bounds.getMinX()));
            int clippedMinY = (int) Math.max(0, Math.floor(bounds.getMinY()));
            int clippedMaxX = (int) Math.min(width, Math.ceil(bounds.getMaxX()));
            int clippedMaxY = (int) Math.min(height, Math.ceil(bounds.getMaxY()));
            if (clippedMinX >= clippedMaxX || clippedMinY >= clippedMaxY) return;

            minX = clippedMinX;
            minY = clippedMinY;
            maxX = clippedMaxX;
            maxY = clippedMaxY;
            Graphics2D graphics = canvas.createGraphics();
            try {
                graphics.setComposite(AlphaComposite.SrcOver);
                graphics.setClip(minX, minY, maxX - minX, maxY - minY);
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.drawImage(bitmap, transform, null);
            } finally {
                graphics.dispose();
            }
            hasMask = true;
        }
    }
}

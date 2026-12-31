package io.github.janedi.runtime;

import io.github.janedi.render.SvgRasterizer;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** VM 的持久画笔层，坐标原点在舞台中心，图像的行从顶部开始。 */
public final class PenExtension {
    private static final int MAX_COSTUME_DIMENSION = 4096;
    private static final long MAX_RASTER_PIXELS = 16_777_216L;
    private static final int MAX_RASTER_DIMENSION = 8192;
    private static final int MAX_CACHED_COSTUMES = 256;
    private static final int MAX_SVG_LEVEL = 8;
    private static final long MAX_SVG_PIXELS = 16_777_216L;
    private static final long MAX_CACHED_PIXELS = 4096L * 4096;
    private static final double MAX_RASTER_COORDINATE = 1_000_000;

    private static final class State {
        boolean down;
        double hue = 66.66;
        double saturation = 100;
        double brightness = 100;
        double transparency;
        double shade = 50;
        double size = 1;
        int rgb = 0x0000FF;
    }

    private final Map<Sb3Project.Target, State> states = new IdentityHashMap<>();
    private final LinkedHashMap<String, BufferedImage> costumes = new LinkedHashMap<>(16, 0.75f, true);
    private final int width;
    private final int height;
    private BufferedImage layer;
    private int rasterWidth;
    private int rasterHeight;
    private double rasterScale = 1;
    private long cachedPixels;
    private long revision;

    public PenExtension(BlockRegistry registry) {
        this(registry, 480, 360);
    }

    public PenExtension(BlockRegistry registry, int width, int height) {
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        layer = new BufferedImage(this.width, this.height, BufferedImage.TYPE_INT_ARGB);
        rasterWidth = this.width;
        rasterHeight = this.height;
        registry.command("pen_clear", context -> clear());
        registry.command("pen_stamp", context -> stamp(context.project(), context.target()));
        registry.command("pen_stampSprite", this::stampSprite);
        registry.command("pen_penDown", context -> penDown(context.target()));
        registry.command("pen_penUp", context -> state(context.target()).down = false);
        registry.command("pen_setPenColorToColor", this::setColor);
        registry.command("pen_changePenColorParamBy", context -> setColorParam(context, true));
        registry.command("pen_setPenColorParamTo", context -> setColorParam(context, false));
        registry.command("pen_changePenSizeBy", context -> setSize(context, true));
        registry.command("pen_setPenSizeTo", context -> setSize(context, false));
        registry.command("pen_setPenShadeToNumber", context -> setShade(context, false));
        registry.command("pen_changePenShadeBy", context -> setShade(context, true));
        registry.command("pen_setPenHueToNumber", context -> setLegacyHue(context, false));
        registry.command("pen_changePenHueBy", context -> setLegacyHue(context, true));
        registry.reporter("pen_isPenDown", context -> state(context.target()).down);
        registry.reporter("pen_penParam", this::penParam);
        registry.reporter("pen_menu_colorParam", context -> context.text("colorParam"));
        registry.reporter("pen_menu_stampSprite", context -> context.text("stampSprite"));
        registry.reporter("pen_menu_penParam", context -> context.text("penParam"));
    }

    /** 供渲染器读取的共享图像，调用方应将其视为只读。 */
    public BufferedImage image() {
        return layer;
    }

    public long revision() {
        return revision;
    }

    public int logicalWidth() {
        return width;
    }

    public int logicalHeight() {
        return height;
    }

    public int rasterWidth() {
        return rasterWidth;
    }

    public int rasterHeight() {
        return rasterHeight;
    }

    public double rasterScale() {
        return rasterScale;
    }

    /**
     * 调整画笔位图相对舞台逻辑像素的采样倍率，使高分辨率窗口下的笔迹仍按
     * 实际显示列数绘制。已有笔迹会重采样保留。
     */
    public void setRasterScale(double scale) {
        if (!Double.isFinite(scale) || scale <= 0) return;
        double desired = Math.max(1.0, Math.min(8.0, scale));
        int nextWidth = (int) Math.max(1, Math.min(MAX_RASTER_DIMENSION, Math.round(width * desired)));
        int nextHeight = (int) Math.max(1, Math.min(MAX_RASTER_DIMENSION, Math.round(height * desired)));
        while ((long) nextWidth * nextHeight > MAX_RASTER_PIXELS && desired > 1.0) {
            desired = Math.max(1.0, desired * 0.9);
            nextWidth = (int) Math.max(1, Math.min(MAX_RASTER_DIMENSION, Math.round(width * desired)));
            nextHeight = (int) Math.max(1, Math.min(MAX_RASTER_DIMENSION, Math.round(height * desired)));
        }
        if (nextWidth == rasterWidth && nextHeight == rasterHeight) return;
        BufferedImage resized = new BufferedImage(nextWidth, nextHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = resized.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(layer, 0, 0, nextWidth, nextHeight, null);
        } finally {
            graphics.dispose();
        }
        layer = resized;
        rasterWidth = nextWidth;
        rasterHeight = nextHeight;
        rasterScale = nextWidth / (double) width;
        revision++;
    }

    private double scaleX() {
        return rasterWidth / (double) width;
    }

    private double scaleY() {
        return rasterHeight / (double) height;
    }

    private double mapX(double stageX) {
        return (stageX + width / 2.0) * scaleX();
    }

    private double mapY(double stageY) {
        return (height / 2.0 - stageY) * scaleY();
    }

    /** 克隆删除或绿旗重置时注销该目标的画笔状态（对齐 Gandi disposeTarget）。 */
    public void dispose(Sb3Project.Target target) {
        states.remove(target);
    }

    /** 对齐 Gandi makeClone：克隆继承本体的画笔状态（落笔、颜色、粗细等）。 */
    public void copyState(Sb3Project.Target source, Sb3Project.Target clone) {
        State state = states.get(source);
        if (state != null) {
            states.put(clone, copyOf(state));
        }
    }

    private static State copyOf(State state) {
        State copy = new State();
        copy.down = state.down;
        copy.hue = state.hue;
        copy.saturation = state.saturation;
        copy.brightness = state.brightness;
        copy.transparency = state.transparency;
        copy.shade = state.shade;
        copy.size = state.size;
        copy.rgb = state.rgb;
        return copy;
    }

    public boolean moved(Sb3Project.Target target, float oldX, float oldY) {        if (oldX == target.x && oldY == target.y) return false;
        State pen = states.get(target);
        if (pen != null && pen.down) {
            drawLine(pen, oldX, oldY, target.x, target.y);
            return true;
        }
        return false;
    }

    private State state(Sb3Project.Target target) {
        return states.computeIfAbsent(target, ignored -> new State());
    }

    private void clear() {
        Graphics2D graphics = layer.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.Clear);
            graphics.fillRect(0, 0, rasterWidth, rasterHeight);
        } finally {
            graphics.dispose();
        }
        revision++;
    }

    private void penDown(Sb3Project.Target target) {
        State pen = state(target);
        pen.down = true;
        drawLine(pen, target.x, target.y, target.x, target.y);
    }

    private void drawLine(State pen, double x0, double y0, double x1, double y1) {
        // Gandi 保留零粗细供读取，但渲染时使用默认的 1 像素直径。
        double diameter = pen.size == 0 ? 1 : pen.size;
        int alpha = (int) Math.round((1 - clamp(pen.transparency, 0, 100) / 100) * 255);
        if (alpha == 0 || !Double.isFinite(diameter) || !Double.isFinite(x0) || !Double.isFinite(y0)
            || !Double.isFinite(x1) || !Double.isFinite(y1)) return;

        double offset = diameter == 1 || diameter == 3 ? 0.5 : 0;
        double pixelScale = scaleX();
        double px0 = mapX(x0 + offset);
        double px1 = mapX(x1 + offset);
        double py0 = mapY(y0 + offset);
        double py1 = mapY(y1 + offset);
        double diameterPixels = diameter * pixelScale;
        double radius = diameterPixels / 2;
        if (Math.max(px0, px1) + radius < 0 || Math.min(px0, px1) - radius > rasterWidth
            || Math.max(py0, py1) + radius < 0 || Math.min(py0, py1) - radius > rasterHeight) return;
        if ((float) diameter == 0) return;

        Graphics2D graphics = layer.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.SrcOver);
            if (diameter > MAX_RASTER_COORDINATE || Math.abs(px0) > MAX_RASTER_COORDINATE
                || Math.abs(px1) > MAX_RASTER_COORDINATE || Math.abs(py0) > MAX_RASTER_COORDINATE
                || Math.abs(py1) > MAX_RASTER_COORDINATE) {
                drawLargeLine(graphics, px0, py0, px1, py1, radius, pen.rgb, alpha);
            } else {
                graphics.setColor(new Color(alpha << 24 | pen.rgb, true));
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                if (px0 == px1 && py0 == py1) {
                    graphics.fill(new Ellipse2D.Double(px0 - radius, py0 - radius, diameterPixels, diameterPixels));
                } else {
                    var stroke = new BasicStroke((float) diameterPixels, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
                    graphics.fill(stroke.createStrokedShape(new Line2D.Double(px0, py0, px1, py1)));
                }
            }
        } finally {
            graphics.dispose();
        }
        revision++;
    }

    /** 将极大的线限制在舞台大小的光栅中，避免把超大坐标传给 Java2D 的描边器。 */
    private void drawLargeLine(Graphics2D graphics, double x0, double y0, double x1, double y1,
                                      double radius, int rgb, int alpha) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        double length = Math.hypot(dx, dy);
        double ux = length == 0 ? 1 : dx / length;
        double uy = length == 0 ? 0 : dy / length;
        double normalOffset = x0 * uy - y0 * ux;
        BufferedImage stroke = new BufferedImage(rasterWidth, rasterHeight, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = ((DataBufferInt) stroke.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < rasterHeight; y++) {
            for (int x = 0; x < rasterWidth; x++) {
                double px = x + 0.5;
                double py = y + 0.5;
                double along = (px - x0) * ux + (py - y0) * uy;
                double distance;
                if (along <= 0) distance = Math.hypot(px - x0, py - y0);
                else if (along >= length) distance = Math.hypot(px - x1, py - y1);
                else distance = Math.abs(px * uy - py * ux - normalOffset);
                int coverage = (int) Math.round(alpha * clamp(radius + 0.5 - distance, 0, 1));
                if (coverage > 0) pixels[y * rasterWidth + x] = coverage << 24 | rgb;
            }
        }
        graphics.drawImage(stroke, 0, 0, null);
    }

    private void stampSprite(BlockRegistry.Context context) {
        String name = context.text("SPRITE");
        if ("_myself_".equals(name)) {
            stamp(context.project(), context.target());
            return;
        }
        for (Sb3Project.Target target : context.project().targets) {
            if (!target.isStage && target.name.equals(name)) {
                stamp(context.project(), target);
                return;
            }
        }
    }

    private void stamp(Sb3Project project, Sb3Project.Target target) {
        if (target.costumes.isEmpty()) return;
        Sb3Project.Costume costume = target.costumes.get(Math.floorMod(target.currentCostume, target.costumes.size()));
        double x = target.isStage ? 0 : target.x;
        double y = target.isStage ? 0 : target.y;
        double scale = target.isStage ? 1 : target.size / 100.0;
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(scale) || scale == 0) return;
        double resolution = Float.isFinite(costume.bitmapResolution) && costume.bitmapResolution > 0
            ? costume.bitmapResolution : 1;
        double rotation = 0;
        double flip = 1;
        if (!target.isStage) {
            if ("left-right".equals(target.rotationStyle)) {
                if (target.direction % 360 < 0) flip = -1;
            } else if (!("don't rotate".equals(target.rotationStyle) || "do not rotate".equals(target.rotationStyle))) {
                rotation = (target.direction % 360) - 90;
            }
        }
        if (!Double.isFinite(rotation)) return;

        boolean svg = "svg".equalsIgnoreCase(costume.dataFormat);
        int rasterLevel = svg ? svgRasterLevel(costume, scale) : 1;
        BufferedImage bitmap = costumeImage(project, costume, rasterLevel);
        if (bitmap == null) return;
        float centerX = costume.pixelCenterX(bitmap.getWidth());
        float centerY = costume.pixelCenterY(bitmap.getHeight());
        if (!Float.isFinite(centerX) || !Float.isFinite(centerY)) return;
        double logicalResolution = resolution * (svg ? rasterLevel : 1);
        AffineTransform transform = new AffineTransform();
        transform.scale(scaleX(), scaleY());
        transform.translate(width / 2.0 + x, height / 2.0 - y);
        transform.rotate(Math.toRadians(rotation));
        transform.scale(scale * flip / logicalResolution, scale / logicalResolution);
        transform.translate(-centerX, -centerY);
        var bounds = transform.createTransformedShape(new Rectangle2D.Double(0, 0, bitmap.getWidth(), bitmap.getHeight())).getBounds2D();
        if (!bounds.intersects(0, 0, rasterWidth, rasterHeight)) return;

        Graphics2D graphics = layer.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.SrcOver);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(bitmap, transform, null);
        } finally {
            graphics.dispose();
        }
        revision++;
    }

    private int svgRasterLevel(Sb3Project.Costume costume, double sizeScale) {
        if (!Double.isFinite(sizeScale) || sizeScale <= 0) return 1;
        double desired = sizeScale * Math.max(1.0, scaleX());
        int level = 1;
        while (level < MAX_SVG_LEVEL && level < desired) level <<= 1;
        if (costume.hasViewBox()) {
            double baseWidth = costume.viewBoxWidth();
            double baseHeight = costume.viewBoxHeight();
            while (level > 1 && (baseWidth * level > MAX_COSTUME_DIMENSION
                || baseHeight * level > MAX_COSTUME_DIMENSION
                || baseWidth * baseHeight * level * level > MAX_SVG_PIXELS)) {
                level >>= 1;
            }
        }
        return level;
    }

    private BufferedImage costumeImage(Sb3Project project, Sb3Project.Costume costume, int rasterLevel) {
        String key = costume.md5ext + "@" + rasterLevel;
        BufferedImage bitmap = costumes.get(key);
        if (bitmap != null || costumes.containsKey(key)) return bitmap;
        bitmap = decodeCostume(project, costume, rasterLevel);
        long pixels = pixelCount(bitmap);
        var entries = costumes.values().iterator();
        while (!costumes.isEmpty() && (costumes.size() >= MAX_CACHED_COSTUMES || cachedPixels + pixels > MAX_CACHED_PIXELS)) {
            cachedPixels -= pixelCount(entries.next());
            entries.remove();
        }
        costumes.put(key, bitmap);
        cachedPixels += pixels;
        return bitmap;
    }

    private static long pixelCount(BufferedImage bitmap) {
        return bitmap == null ? 0 : (long) bitmap.getWidth() * bitmap.getHeight();
    }

    private static BufferedImage decodeCostume(Sb3Project project, Sb3Project.Costume costume, int rasterLevel) {
        byte[] bytes = project.asset(costume.md5ext);
        if (bytes == null) return null;
        try {
            if ("svg".equalsIgnoreCase(costume.dataFormat)) bytes = SvgRasterizer.png(bytes, rasterLevel);
            else if (!"png".equalsIgnoreCase(costume.dataFormat)) return null;

            try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReadersByFormatName("png");
                if (!readers.hasNext()) return null;
                var reader = readers.next();
                try {
                    reader.setInput(input, true, true);
                    int width = reader.getWidth(0);
                    int height = reader.getHeight(0);
                    if (width < 1 || height < 1 || width > MAX_COSTUME_DIMENSION || height > MAX_COSTUME_DIMENSION) {
                        return null;
                    }
                    return reader.read(0);
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | RuntimeException invalidCostume) {
            return null;
        }
    }

    private Object penParam(BlockRegistry.Context context) {
        State pen = state(context.target());
        return switch (context.text("PARAM")) {
            case "color" -> pen.hue;
            case "saturation" -> pen.saturation;
            case "brightness" -> pen.brightness;
            case "opacity" -> 100 - pen.transparency;
            case "hex" -> "#" + Integer.toHexString(pen.rgb | 0x1000000).substring(1);
            case "size" -> pen.size;
            default -> 0;
        };
    }

    private void setSize(BlockRegistry.Context context, boolean change) {
        State pen = state(context.target());
        pen.size = Math.max(0, context.number("SIZE") + (change ? pen.size : 0));
    }

    private void setColor(BlockRegistry.Context context) {
        State pen = state(context.target());
        Object argument = context.argument("COLOR");
        int rgba;
        if (argument instanceof String text && text.startsWith("#")) {
            rgba = parseHexColor(text.substring(1));
        } else {
            double decimal = context.number("COLOR");
            if (argument instanceof String text) decimal = parseRadixNumber(text.strip(), decimal);
            double integer = decimal < 0 ? Math.ceil(decimal) : Math.floor(decimal);
            rgba = (int) (long) (integer % 0x1_0000_0000L);
        }
        int alpha = rgba >>> 24;
        pen.rgb = rgba & 0xFFFFFF;
        double[] hsv = rgbToHsv((rgba >>> 16) & 255, (rgba >>> 8) & 255, rgba & 255);
        pen.hue = hsv[0] / 360 * 100;
        pen.saturation = hsv[1] * 100;
        pen.brightness = hsv[2] * 100;
        pen.transparency = alpha == 0 ? 0 : 100 * (1 - alpha / 255.0);
        pen.shade = pen.brightness / 2;
    }

    private static int parseHexColor(String digits) {
        int length = digits.length();
        if (length != 3 && length != 6) return 0;
        // JS 的 parseInt 容许前导空白、符号以及数字后面的非十六进制字符。
        String text = digits.stripLeading();
        boolean negative = text.startsWith("-");
        if (negative || text.startsWith("+")) text = text.substring(1);
        if (text.startsWith("0x") || text.startsWith("0X")) text = text.substring(2);
        int parsed = 0;
        for (int i = 0; i < text.length(); i++) {
            int digit = hexDigit(text.charAt(i));
            if (digit < 0) break;
            parsed = parsed * 16 + digit;
        }
        if (negative) parsed = -parsed;
        if (length == 6) return parsed & 0xFFFFFF;
        return ((parsed >>> 8) & 15) * 0x110000 | ((parsed >>> 4) & 15) * 0x001100 | (parsed & 15) * 0x000011;
    }

    private static double parseRadixNumber(String text, double decimal) {
        if (text.length() < 2 || text.charAt(0) != '0') return decimal;
        int radix = switch (text.charAt(1)) {
            case 'x', 'X' -> 16;
            case 'o', 'O' -> 8;
            case 'b', 'B' -> 2;
            default -> 0;
        };
        if (radix == 0) return decimal;
        double parsed = 0;
        for (int i = 2; i < text.length(); i++) {
            int digit = hexDigit(text.charAt(i));
            if (digit < 0 || digit >= radix) return 0;
            parsed = parsed * radix + digit;
        }
        return parsed;
    }

    private static int hexDigit(char character) {
        if (character >= '0' && character <= '9') return character - '0';
        if (character >= 'a' && character <= 'f') return character - 'a' + 10;
        if (character >= 'A' && character <= 'F') return character - 'A' + 10;
        return -1;
    }

    private void setColorParam(BlockRegistry.Context context, boolean change) {
        State pen = state(context.target());
        String parameter = context.text("COLOR_PARAM");
        double value = context.number("VALUE");
        switch (parameter) {
            case "color" -> pen.hue = wrapHue(value + (change ? pen.hue : 0));
            case "saturation" -> pen.saturation = clamp(value + (change ? pen.saturation : 0), 0, 100);
            case "brightness" -> pen.brightness = clamp(value + (change ? pen.brightness : 0), 0, 100);
            case "transparency" -> pen.transparency = clamp(value + (change ? pen.transparency : 0), 0, 100);
            default -> { }
        }
        updateColor(pen);
    }

    private void setLegacyHue(BlockRegistry.Context context, boolean change) {
        State pen = state(context.target());
        pen.hue = wrapHue(context.number("HUE") / 2 + (change ? pen.hue : 0));
        if (!change) pen.transparency = 0;
        updateLegacyColor(pen);
    }

    private void setShade(BlockRegistry.Context context, boolean change) {
        State pen = state(context.target());
        double shade = context.number("SHADE") + (change ? pen.shade : 0);
        pen.shade = Double.isNaN(shade) ? 0 : shade % 200;
        if (pen.shade < 0) pen.shade += 200;
        updateLegacyColor(pen);
    }

    private static void updateLegacyColor(State pen) {
        int rgb = hsvToRgb(pen.hue * 360 / 100, 1, 1);
        double shade = pen.shade > 100 ? 200 - pen.shade : pen.shade;
        double r = (rgb >>> 16) & 255;
        double g = (rgb >>> 8) & 255;
        double b = rgb & 255;
        if (shade < 50) {
            double ratio = (10 + shade) / 60;
            r *= ratio;
            g *= ratio;
            b *= ratio;
        } else {
            double ratio = (shade - 50) / 60;
            r = (1 - ratio) * r + ratio * 255;
            g = (1 - ratio) * g + ratio * 255;
            b = (1 - ratio) * b + ratio * 255;
        }
        double[] hsv = rgbToHsv(r, g, b);
        pen.hue = 100 * hsv[0] / 360;
        pen.saturation = 100 * hsv[1];
        pen.brightness = 100 * hsv[2];
        updateColor(pen);
    }

    private static void updateColor(State pen) {
        pen.rgb = hsvToRgb(pen.hue * 360 / 100, pen.saturation / 100, pen.brightness / 100);
    }

    private static double wrapHue(double value) {
        // Scratch 的 wrapClamp 使用含两端的范围，周期为 101。
        return value - Math.floor(value / 101) * 101;
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(value, max));
    }

    private static int hsvToRgb(double hue, double saturation, double brightness) {
        hue %= 360;
        if (hue < 0) hue += 360;
        double s = clamp(saturation, 0, 1);
        double v = clamp(brightness, 0, 1);
        double sector = Math.floor(hue / 60);
        double fraction = hue / 60 - sector;
        double p = v * (1 - s);
        double q = v * (1 - s * fraction);
        double t = v * (1 - s * (1 - fraction));
        return switch ((int) sector) {
            case 1 -> packRgb(q, v, p);
            case 2 -> packRgb(p, v, t);
            case 3 -> packRgb(p, q, v);
            case 4 -> packRgb(t, p, v);
            case 5 -> packRgb(v, p, q);
            default -> packRgb(v, t, p);
        };
    }

    private static int packRgb(double r, double g, double b) {
        return (int) (r * 255) << 16 | (int) (g * 255) << 8 | (int) (b * 255);
    }

    private static double[] rgbToHsv(double r, double g, double b) {
        r /= 255;
        g /= 255;
        b /= 255;
        double min = Math.min(Math.min(r, g), b);
        double max = Math.max(Math.max(r, g), b);
        if (min == max) return new double[]{0, 0, max};
        double difference = r == min ? g - b : (g == min ? b - r : r - g);
        int sector = r == min ? 3 : (g == min ? 5 : 1);
        double hue = ((sector - difference / (max - min)) * 60) % 360;
        return new double[]{hue, (max - min) / max, max};
    }
}

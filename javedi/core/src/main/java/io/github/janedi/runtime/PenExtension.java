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
    private static final int WIDTH = 480;
    private static final int HEIGHT = 360;
    private static final int MAX_COSTUME_DIMENSION = 4096;
    private static final int MAX_CACHED_COSTUMES = 256;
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
    private final BufferedImage layer = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
    private long cachedPixels;
    private long revision;

    public PenExtension(BlockRegistry registry) {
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

    public void moved(Sb3Project.Target target, float oldX, float oldY) {
        if (oldX == target.x && oldY == target.y) return;
        State pen = states.get(target);
        if (pen != null && pen.down) drawLine(pen, oldX, oldY, target.x, target.y);
    }

    private State state(Sb3Project.Target target) {
        return states.computeIfAbsent(target, ignored -> new State());
    }

    private void clear() {
        Graphics2D graphics = layer.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.Clear);
            graphics.fillRect(0, 0, WIDTH, HEIGHT);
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
        x0 += WIDTH / 2.0 + offset;
        x1 += WIDTH / 2.0 + offset;
        y0 = HEIGHT / 2.0 - y0 - offset;
        y1 = HEIGHT / 2.0 - y1 - offset;
        double radius = diameter / 2;
        if (Math.max(x0, x1) + radius < 0 || Math.min(x0, x1) - radius > WIDTH
            || Math.max(y0, y1) + radius < 0 || Math.min(y0, y1) - radius > HEIGHT) return;
        if ((float) diameter == 0) return;

        Graphics2D graphics = layer.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.SrcOver);
            if (diameter > MAX_RASTER_COORDINATE || Math.abs(x0) > MAX_RASTER_COORDINATE
                || Math.abs(x1) > MAX_RASTER_COORDINATE || Math.abs(y0) > MAX_RASTER_COORDINATE
                || Math.abs(y1) > MAX_RASTER_COORDINATE) {
                drawLargeLine(graphics, x0, y0, x1, y1, radius, pen.rgb, alpha);
            } else {
                graphics.setColor(new Color(alpha << 24 | pen.rgb, true));
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
                if (x0 == x1 && y0 == y1) {
                    graphics.fill(new Ellipse2D.Double(x0 - radius, y0 - radius, diameter, diameter));
                } else {
                    var stroke = new BasicStroke((float) diameter, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
                    graphics.fill(stroke.createStrokedShape(new Line2D.Double(x0, y0, x1, y1)));
                }
            }
        } finally {
            graphics.dispose();
        }
        revision++;
    }

    /** 将极大的线限制在舞台大小的光栅中，避免把超大坐标传给 Java2D 的描边器。 */
    private static void drawLargeLine(Graphics2D graphics, double x0, double y0, double x1, double y1,
                                      double radius, int rgb, int alpha) {
        double dx = x1 - x0;
        double dy = y1 - y0;
        double length = Math.hypot(dx, dy);
        double ux = length == 0 ? 1 : dx / length;
        double uy = length == 0 ? 0 : dy / length;
        double normalOffset = x0 * uy - y0 * ux;
        BufferedImage stroke = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_ARGB);
        int[] pixels = ((DataBufferInt) stroke.getRaster().getDataBuffer()).getData();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double px = x + 0.5;
                double py = y + 0.5;
                double along = (px - x0) * ux + (py - y0) * uy;
                double distance;
                if (along <= 0) distance = Math.hypot(px - x0, py - y0);
                else if (along >= length) distance = Math.hypot(px - x1, py - y1);
                else distance = Math.abs(px * uy - py * ux - normalOffset);
                int coverage = (int) Math.round(alpha * clamp(radius + 0.5 - distance, 0, 1));
                if (coverage > 0) pixels[y * WIDTH + x] = coverage << 24 | rgb;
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
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(scale) || scale == 0
            || !Float.isFinite(costume.rotationCenterX) || !Float.isFinite(costume.rotationCenterY)) return;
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

        BufferedImage bitmap = costumeImage(project, costume);
        if (bitmap == null) return;
        var transform = AffineTransform.getTranslateInstance(WIDTH / 2.0 + x, HEIGHT / 2.0 - y);
        transform.rotate(Math.toRadians(rotation));
        transform.scale(scale * flip / resolution, scale / resolution);
        transform.translate(-costume.rotationCenterX, -costume.rotationCenterY);
        var bounds = transform.createTransformedShape(new Rectangle2D.Double(0, 0, bitmap.getWidth(), bitmap.getHeight())).getBounds2D();
        if (!bounds.intersects(0, 0, WIDTH, HEIGHT)) return;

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

    private BufferedImage costumeImage(Sb3Project project, Sb3Project.Costume costume) {
        String key = costume.md5ext;
        BufferedImage bitmap = costumes.get(key);
        if (bitmap != null || costumes.containsKey(key)) return bitmap;
        bitmap = decodeCostume(project, costume);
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

    private static BufferedImage decodeCostume(Sb3Project project, Sb3Project.Costume costume) {
        byte[] bytes = project.asset(costume.md5ext);
        if (bytes == null) return null;
        try {
            if ("svg".equalsIgnoreCase(costume.dataFormat)) bytes = SvgRasterizer.png(bytes);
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

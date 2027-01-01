package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonValue;
import io.github.janedi.render.SvgRasterizer;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * GandiUI 运行时：解析造型的 gandiUI.nodes 节点树，Java2D 合成 UI 图像，
 * 支持挂载/卸载/属性读写/点击命中/事件 ref（对齐 gandiUI 扩展语义）。
 */
public final class GandiUiRuntime {
    public static final class Node {
        String id = "";
        String name = "";
        String parent = "";
        String kind = "";          // image / label / button
        String text = "";
        String color = "#000000";
        String align = "left";
        String font = "";
        String bg = "transparent";
        String data = "";
        String hit = "pass";
        String artworkSvg = "";
        String sprite = "";
        String image = "";
        int fontSize = 16;
        boolean bold = false;
        boolean visible = true;
        float x, y, width, height, opacity = 100, radius = 0, padding = 0;
        Node parentNode;
        final List<Node> children = new ArrayList<>();
        // 世界坐标（UI 像素，y 向下；相对 UI 左上）
        float wx, wy;
    }

    private final List<Node> roots = new ArrayList<>();
    private final Map<String, Node> byName = new HashMap<>();
    private final Map<String, Node> byId = new LinkedHashMap<>();
    private final Map<String, BufferedImage> artworkCache = new HashMap<>();
    private Sb3Project project;
    private String rootId = "";
    private Node ref;
    private boolean dirty = true;
    private long revision;
    private int width = 480;
    private int height = 360;
    private BufferedImage composed;

    public boolean active() {
        return !roots.isEmpty();
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public long revision() {
        return revision;
    }

    public boolean dirty() {
        return dirty;
    }

    public int nodeCount() {
        return byId.size();
    }

    public List<Node> roots() {
        return roots;
    }

    private void markDirty() {
        dirty = true;
        revision++;
    }

    /** 清空当前 UI。 */
    public void clear() {
        roots.clear();
        byName.clear();
        byId.clear();
        artworkCache.clear();
        rootId = "";
        ref = null;
        composed = null;
        markDirty();
    }

    /** 挂载造型的 gandiUI 节点树为 UI 根（ID 为根名，如「台」）。 */
    public boolean mount(Sb3Project project, Sb3Project.Target target, String costumeName, String rootName) {
        this.project = project;
        return mount(target, costumeName, rootName);
    }

    public boolean mount(Sb3Project.Target target, String costumeName, String rootName) {
        Sb3Project.Costume found = null;
        for (Sb3Project.Costume costume : target.costumes) {
            if (costume.name.equals(costumeName)) {
                found = costume;
                break;
            }
        }
        if (found == null || found.gandiUi == null) return false;
        JsonValue ui = found.gandiUi;
        clear();
        rootId = rootName == null ? "" : rootName;
        width = Math.max(1, ui.getInt("width", 480));
        height = Math.max(1, ui.getInt("height", 360));
        JsonValue nodes = ui.get("nodes");
        if (nodes != null && nodes.isArray()) {
            for (JsonValue item : nodes) {
                Node node = parseNode(item);
                byId.put(node.id, node);
                if (!node.name.isEmpty()) byName.put(node.name, node);
            }
            for (Node node : byId.values()) {
                // parent 引用是节点名（如 "操作0"），兼容按 id 兜底。
                Node p = node.parent.isEmpty() ? null
                    : (byName.get(node.parent) != null ? byName.get(node.parent) : byId.get(node.parent));
                if (p != null) {
                    node.parentNode = p;
                    p.children.add(node);
                } else {
                    roots.add(node);
                }
            }
            for (Node root : roots) layout(root, width / 2f, height / 2f);
        }
        markDirty();
        return true;
    }

    private static Node parseNode(JsonValue item) {
        Node node = new Node();
        node.id = string(item, "id", "");
        node.name = string(item, "name", "");
        node.parent = string(item, "parent", "");
        node.kind = string(item, "kind", "");
        node.text = string(item, "text", "");
        node.color = string(item, "color", "#000000");
        node.align = string(item, "align", "left");
        node.font = string(item, "font", "");
        node.bg = string(item, "bg", "transparent");
        node.data = string(item, "data", "");
        node.hit = string(item, "hit", "pass");
        node.fontSize = item.getInt("fontSize", 16);
        node.bold = item.getBoolean("bold", false);
        node.visible = item.getBoolean("visible", true);
        node.x = item.getFloat("x", 0);
        node.y = item.getFloat("y", 0);
        node.width = item.getFloat("width", 0);
        node.height = item.getFloat("height", 0);
        node.opacity = item.getFloat("opacity", 100);
        // panel（如「黑幕」）是过场层：Gandi 运行时初始隐藏（opacity=0），由 animate/show 淡入淡出。
        if ("panel".equals(node.kind)) node.opacity = 0;
        node.radius = item.getFloat("radius", 0);
        node.padding = item.getFloat("padding", 0);
        node.sprite = string(item, "sprite", "");
        node.image = string(item, "image", "");
        JsonValue artwork = item.get("artwork");
        if (artwork != null && artwork.has("svg")) node.artworkSvg = artwork.getString("svg", "");
        return node;
    }

    private static String string(JsonValue item, String key, String fallback) {
        JsonValue value = item.get(key);
        if (value == null || value.isNull()) return fallback;
        return value.isString() ? value.asString() : "";
    }

    /** 语义对齐真实数据：节点 x/y 是相对父节点中心的偏移（y 向上为正），根节点相对 UI 中心。 */
    private void layout(Node node, float baseX, float baseY) {
        node.wx = baseX + node.x;
        node.wy = baseY - node.y;
        for (Node child : node.children) layout(child, node.wx, node.wy);
    }

    /** ID 支持「根/名」路径（如 台/标星光）或纯名。只匹配已挂载节点的 name。 */
    private Node resolve(String id) {
        if (id == null) return null;
        String path = id.trim();
        if (path.isEmpty() || path.equals(rootId)) return null;
        String[] parts = path.split("/");
        String name = parts[parts.length - 1].trim();
        Node node = byName.get(name);
        if (node == null) node = byId.get(name);
        return node;
    }

    public boolean remove(String id) {
        if (id == null || id.isEmpty() || id.equals(rootId) || id.equals("*")) {
            clear();
            return true;
        }
        Node node = resolve(id);
        if (node == null) return false;
        if (node.parentNode != null) {
            node.parentNode.children.remove(node);
        } else {
            roots.remove(node);
        }
        purge(node);
        markDirty();
        return true;
    }

    private void purge(Node node) {
        byName.remove(node.name);
        byId.remove(node.id);
        for (Node child : node.children) purge(child);
    }

    /** 设置节点属性（KEY=text/data/...）。 */
    public void set(String id, String key, String value) {
        Node node = resolve(id);
        if (node == null) return;
        String value0 = value == null ? "" : value;
        switch (key == null ? "" : key) {
            case "text" -> node.text = value0;
            case "data" -> node.data = value0;
            case "visible" -> node.visible = !(value0.equals("false") || value0.equals("0") || value0.isEmpty());
            case "color" -> node.color = value0;
            case "x" -> {
                node.x = parseFloat(value0, node.x);
                relayoutAll();
            }
            case "y" -> {
                node.y = parseFloat(value0, node.y);
                relayoutAll();
            }
            default -> node.data = value0;
        }
        markDirty();
    }

    private static float parseFloat(String value, float fallback) {
        try {
            return Float.parseFloat(value.trim());
        } catch (RuntimeException error) {
            return fallback;
        }
    }

    private void relayoutAll() {
        for (Node root : roots) layout(root, width / 2f, height / 2f);
    }

    /** gandiUI_show(ID, MODE=show|hide)：切换节点可见性。 */
    public void show(String id, String mode) {
        Node node = resolve(id);
        if (node == null) return;
        node.visible = !("hide".equalsIgnoreCase(mode) || "false".equalsIgnoreCase(mode));
        markDirty();
    }

    /** gandiUI_text(ID, TEXT)：设置节点文本。 */
    public void text(String id, String value) {
        set(id, "text", value);
    }

    public String get(String id, String key) {
        Node node = resolve(id);
        if (node == null) return "";
        return switch (key == null ? "" : key) {
            case "text" -> node.text == null ? "" : node.text;
            case "data" -> node.data == null ? "" : node.data;
            case "visible" -> String.valueOf(node.visible);
            default -> "";
        };
    }

    /** gandiUI_event(KEY=ref)：当前事件命中的节点名。 */
    public String ref() {
        return ref == null ? "" : (rootId.isEmpty() ? ref.name : rootId + "/" + ref.name);
    }

    /** 在 UI 树里设置当前事件 ref（测试/外部调用用）。 */
    public void setRef(String name) {
        ref = name == null || name.isEmpty() ? null : resolve(name);
    }

    /** 舞台坐标点击 → 命中底部（上层）按钮节点 → 设置 ref 并返回节点名。 */
    public String click(double stageX, double stageY, int stageW, int stageH) {
        if (roots.isEmpty()) return null;
        float ux = (float) ((stageX + stageW / 2.0) * width / stageW);
        float uy = (float) ((stageH / 2.0 - stageY) * height / stageH);
        for (int i = roots.size() - 1; i >= 0; i--) {
            Node hit = hitTest(roots.get(i), ux, uy);
            if (hit != null) {
                ref = hit;
                return ref();
            }
        }
        return null;
    }

    private Node hitTest(Node node, float ux, float uy) {
        if (!node.visible) return null;
        for (int i = node.children.size() - 1; i >= 0; i--) {
            Node hit = hitTest(node.children.get(i), ux, uy);
            if (hit != null) return hit;
        }
        if (!"button".equals(node.kind)) return null;
        float w = node.width;
        float h = node.height;
        if (w <= 0 || h <= 0) {
            float[] bounds = childBounds(node);
            w = bounds[2];
            h = bounds[3];
        }
        if (w <= 0 || h <= 0) w = h = 1;
        return Math.abs(ux - node.wx) <= w / 2f && Math.abs(uy - node.wy) <= h / 2f ? node : null;
    }

    private static float[] childBounds(Node node) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (Node child : node.children) {
            float w = Math.max(child.width, 1), h = Math.max(child.height, 1);
            minX = Math.min(minX, child.wx - w / 2f);
            minY = Math.min(minY, child.wy - h / 2f);
            maxX = Math.max(maxX, child.wx + w / 2f);
            maxY = Math.max(maxY, child.wy + h / 2f);
        }
        if (minX == Float.MAX_VALUE) return new float[] {0, 0, 0, 0};
        return new float[] {minX, minY, maxX - minX, maxY - minY};
    }

    // ---------------------------------------------------------------- 渲染

    /** 当前合成 UI 图像（缓存，dirty 时重画）。 */
    public BufferedImage image() {
        if (composed == null || dirty) {
            composed = render();
            dirty = false;
        }
        return composed;
    }

    public BufferedImage render() {
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        for (Node root : roots) paint(g, root);
        g.dispose();
        return canvas;
    }

    private void paint(Graphics2D g, Node node) {
        if (!node.visible) return;
        Composite previous = g.getComposite();
        float alpha = Math.max(0f, Math.min(1f, node.opacity / 100f));
        if (alpha < 1f) g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha));
        if (node.bg != null && !node.bg.isEmpty() && !"transparent".equalsIgnoreCase(node.bg)) {
            g.setColor(color(node.bg, Color.BLACK));
            int w = Math.round(node.width), h = Math.round(node.height);
            int rx = Math.round(node.radius * 2);
            g.fillRoundRect(Math.round(node.wx - node.width / 2f), Math.round(node.wy - node.height / 2f), w, h, rx, rx);
        }
        if ("image".equals(node.kind)) {
            BufferedImage art = artwork(node);
            if (art == null) art = costumeArtwork(node);
            if (art != null && node.width > 0 && node.height > 0) {
                g.drawImage(art, Math.round(node.wx - node.width / 2f), Math.round(node.wy - node.height / 2f),
                    Math.round(node.width), Math.round(node.height), null);
            }
        } else if ("label".equals(node.kind)) {
            drawLabel(g, node);
        }
        for (Node child : node.children) paint(g, child);
        g.setComposite(previous);
    }

    private void drawLabel(Graphics2D g, Node node) {
        if (node.text == null || node.text.isEmpty()) return;
        int style = node.bold ? Font.BOLD : Font.PLAIN;
        g.setFont(uiFont(node.font, style, node.fontSize));
        g.setColor(color(node.color, Color.WHITE));
        FontMetrics metrics = g.getFontMetrics();
        float tx;
        if ("center".equals(node.align)) {
            tx = node.wx - metrics.stringWidth(node.text) / 2f;
        } else if ("right".equals(node.align)) {
            tx = node.wx + node.width / 2f - metrics.stringWidth(node.text);
        } else {
            tx = node.wx - node.width / 2f;
        }
        float ty = node.wy + (metrics.getAscent() - metrics.getDescent()) / 2f;
        g.drawString(node.text, tx, ty);
    }

    private BufferedImage artwork(Node node) {
        if (node.artworkSvg == null || node.artworkSvg.isBlank()) return null;
        String key = node.id + ":" + node.artworkSvg.length();
        BufferedImage cached = artworkCache.get(key);
        if (cached != null) return cached;
        try {
            byte[] png = SvgRasterizer.png(node.artworkSvg.getBytes(StandardCharsets.UTF_8));
            BufferedImage image = png == null ? null : javax.imageio.ImageIO.read(new ByteArrayInputStream(png));
            if (image != null) artworkCache.put(key, image);
            return image;
        } catch (RuntimeException | java.io.IOException error) {
            return null;
        }
    }

    /** 按节点的 sprite + image 名称查找作品中的造型并光栅化（Gandi UI 常用造型引用）。 */
    private BufferedImage costumeArtwork(Node node) {
        if (project == null || node.image == null || node.image.isEmpty()) return null;
        String key = "costume:" + node.sprite + "/" + node.image;
        BufferedImage cached = artworkCache.get(key);
        if (cached != null) return cached;
        for (Sb3Project.Target target : project.targets) {
            if (!node.sprite.isEmpty() && !target.name.equals(node.sprite)) continue;
            for (Sb3Project.Costume costume : target.costumes) {
                if (!costume.name.equals(node.image)) continue;
                byte[] bytes = project.asset(costume.md5ext);
                if (bytes == null) return null;
                try {
                    String format = costume.dataFormat == null ? "" : costume.dataFormat.toLowerCase(java.util.Locale.ROOT);
                    if (format.equals("svg")) bytes = SvgRasterizer.png(bytes);
                    BufferedImage image = bytes == null ? null : javax.imageio.ImageIO.read(new ByteArrayInputStream(bytes));
                    if (image != null) artworkCache.put(key, image);
                    return image;
                } catch (RuntimeException | java.io.IOException error) {
                    return null;
                }
            }
        }
        return null;
    }

    /** gandiUI_animate(ID, KEY, TO, TIME)：简化为立即设置目标值（无缓动计时）。 */
    public int animateCalls;

    public void animate(String id, String key, String to) {
        animateCalls++;
        Node node = resolve(id);
        if (node == null) return;
        double value = 0;
        try {
            value = Double.parseDouble(String.valueOf(to).trim());
        } catch (NumberFormatException ignored) {
        }
        switch (key == null ? "" : key) {
            case "opacity" -> node.opacity = (float) value;
            case "dy" -> node.y = (float) value;
            case "dx" -> node.x = (float) value;
            case "text" -> node.text = String.valueOf(to);
            default -> { }
        }
        relayoutAll();
        markDirty();
    }

    private static Font baseFont;

    private static synchronized Font baseFont() {
        if (baseFont == null) {
            Font loaded = null;
            for (String path : new String[] {
                "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
                "/usr/share/fonts/noto-cjk/NotoSansCJK-Medium.ttc",
                "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            }) {
                File file = new File(path);
                if (!file.isFile()) continue;
                try {
                    loaded = Font.createFont(Font.TRUETYPE_FONT, file);
                    break;
                } catch (Exception ignored) {
                }
            }
            baseFont = loaded != null ? loaded : new Font(Font.SANS_SERIF, Font.PLAIN, 12);
        }
        return baseFont;
    }

    private static Font uiFont(String name, int style, int size) {
        Font base = baseFont();
        if (name != null && name.toLowerCase().contains("consolas")) {
            // 等宽字体近似：优先逻辑 Monospaced（回退 CJK 基准字体）。
            Font mono = new Font(Font.MONOSPACED, style, size);
            return mono.canDisplay('A') ? mono : base.deriveFont(style, (float) size);
        }
        return base.deriveFont(style, (float) size);
    }

    /** 解析 #rgb/#rrggbb/#rrggbbaa 与常用色名；失败回退 fallback。 */
    static Color color(String text, Color fallback) {
        if (text == null) return fallback;
        String s = text.trim();
        if (s.isEmpty() || "transparent".equalsIgnoreCase(s)) return fallback;
        if (s.startsWith("#")) {
            String hex = s.substring(1);
            try {
                if (hex.length() == 3) {
                    int r = Integer.parseInt(hex.substring(0, 1).repeat(2), 16);
                    int g = Integer.parseInt(hex.substring(1, 2).repeat(2), 16);
                    int b = Integer.parseInt(hex.substring(2, 3).repeat(2), 16);
                    return new Color(r, g, b);
                }
                if (hex.length() == 6 || hex.length() == 8) {
                    int r = Integer.parseInt(hex.substring(0, 2), 16);
                    int g = Integer.parseInt(hex.substring(2, 4), 16);
                    int b = Integer.parseInt(hex.substring(4, 6), 16);
                    int a = hex.length() == 8 ? Integer.parseInt(hex.substring(6, 8), 16) : 255;
                    return new Color(r, g, b, a);
                }
            } catch (RuntimeException ignored) {
            }
        }
        if ("white".equalsIgnoreCase(s)) return Color.WHITE;
        if ("black".equalsIgnoreCase(s)) return Color.BLACK;
        if ("red".equalsIgnoreCase(s)) return Color.RED;
        if ("blue".equalsIgnoreCase(s)) return Color.BLUE;
        if ("green".equalsIgnoreCase(s)) return Color.GREEN;
        if ("yellow".equalsIgnoreCase(s)) return Color.YELLOW;
        if ("gray".equalsIgnoreCase(s) || "grey".equalsIgnoreCase(s)) return Color.GRAY;
        return fallback;
    }
}

package io.github.janedi.render;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.glutils.HdpiUtils;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.ScreenUtils;
import com.badlogic.gdx.utils.viewport.FitViewport;
import io.github.janedi.runtime.Sb3Project;
import io.github.janedi.runtime.PenExtension;
import io.github.janedi.runtime.Sb3Project.Target;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class StageRenderer implements Disposable {
    /** 默认舞台逻辑尺寸；实际尺寸取自工程配置。 */
    public static final int WIDTH = 480;
    public static final int HEIGHT = 360;
    private final Sb3Project project;
    private List<Target> drawOrder;
    private final int stageWidth;
    private final int stageHeight;
    private final FitViewport viewport;
    private final MonitorLayer monitorLayer;
    private static final int MAX_SVG_LEVEL = 8;
    private static final long MAX_SVG_PIXELS = 16_000_000L;
    private final Map<String, SpriteTexture> textures = new HashMap<>();
    private final Map<Target, TileTexture> tileTextures = new HashMap<>();
    private final Set<Target> failedTilemaps = new HashSet<>();
    private final SpriteBatch batch = new SpriteBatch();
    private final PenExtension pen;
    private Texture penTexture;
    private final io.github.janedi.runtime.Vm vmRef;
    private Texture uiTexture;
    private long uiRevision = -1;
    private int[] uiArgb;
    private byte[] uiRgba;
    private long penRevision = -1;
    private int[] penArgb;
    private byte[] penRgba;
    private Texture monitorTexture;
    private long monitorRevision = -1;
    private int[] monitorArgb;
    private byte[] monitorRgba;
    /** 组合图形特效着色器；null 表示尚未创建（无 GL 上下文时不加载）。 */
    private com.badlogic.gdx.graphics.glutils.ShaderProgram effectsShader;
    /** 提问层：null 表示无 Vm 引用（headless/工具链）不渲染提问框。 */
    private final QuestionLayer questionLayer;
    private Texture questionTexture;
    private long questionRevision = -1;
    /** 说话/思考气泡层：null 表示无 Vm 引用。 */
    private final SpeechLayer speechLayer;
    private Texture speechTexture;
    private long speechRevision = -1;
    /** 帧内插值进度（0..1）；1 表示直接用当前值。由 ScratchApplication 按 FrameLoop 设置。 */
    private float interpolationAlpha = 1f;

    public void setInterpolationAlpha(float alpha) {
        interpolationAlpha = Float.isFinite(alpha) ? Math.max(0f, Math.min(1f, alpha)) : 1f;
    }

    public StageRenderer(Sb3Project project) {
        this(project, null);
    }

    public StageRenderer(Sb3Project project, PenExtension pen) {
        this(project, pen, null);
    }

    public StageRenderer(Sb3Project project, PenExtension pen, io.github.janedi.runtime.Vm vm) {
        this.project = project;
        this.pen = pen;
        this.vmRef = vm;
        this.questionLayer = vm == null ? null : new QuestionLayer(vm);
        this.speechLayer = vm == null ? null : new SpeechLayer(project);
        if (vm != null) vm.setColorProbe(this::readStageRect);
        this.stageWidth = project.stageWidth;
        this.stageHeight = project.stageHeight;
        this.viewport = new FitViewport(stageWidth, stageHeight);
        this.monitorLayer = new MonitorLayer(project);
        resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
    }

    /**
     * 颜色碰撞的帧缓冲读取：画布矩形坐标 → 设备像素矩形 → ARGB 行优先。
     * 读取与 libGDX Pixmap RGBA8888 打包对齐后转 ARGB（与角色掩膜同格式）。
     */
    private int[] readStageRect(int canvasMinX, int canvasMinY, int width, int height) {
        if (width <= 0 || height <= 0 || width > stageWidth || height > stageHeight) return null;
        double screenScale = viewport.getScreenWidth() / (double) stageWidth;
        double dpr = Gdx.graphics.getWidth() > 0
            ? Gdx.graphics.getBackBufferWidth() / (double) Math.max(1, Gdx.graphics.getWidth()) : 1.0;
        double scale = screenScale * Math.max(1.0, dpr);
        int x0 = HdpiUtils.toBackBufferX((int) Math.round(viewport.getScreenX() + canvasMinX * screenScale));
        int y0 = HdpiUtils.toBackBufferY((int) Math.round(viewport.getScreenY() + canvasMinY * screenScale));
        int w = Math.max(1, (int) Math.round(width * scale));
        int h = Math.max(1, (int) Math.round(height * scale));
        try {
            com.badlogic.gdx.graphics.Pixmap pm =
                com.badlogic.gdx.graphics.Pixmap.createFromFrameBuffer(x0, y0, w, h);
            int[] out = new int[width * height];
            for (int cy = 0; cy < height; cy++) {
                for (int cx = 0; cx < width; cx++) {
                    int px = (int) Math.min(w - 1, Math.round(cx * scale));
                    int py = (int) Math.min(h - 1, Math.round(cy * scale));
                    int rgba = pm.getPixel(px, py);
                    int a = rgba & 0xFF;
                    int b = (rgba >>> 8) & 0xFF;
                    int g = (rgba >>> 16) & 0xFF;
                    int r = (rgba >>> 24) & 0xFF;
                    out[cy * width + cx] = (a << 24) | (r << 16) | (g << 8) | b;
                }
            }
            pm.dispose();
            return out;
        } catch (Throwable error) {
            return null;
        }
    }

    public void resize(int width, int height) {
        viewport.update(width, height, true);
        if (pen != null) {
            double dpr = Gdx.graphics.getWidth() > 0
                ? Gdx.graphics.getBackBufferWidth() / (double) Math.max(1, Gdx.graphics.getWidth()) : 1.0;
            double scale = viewport.getScreenWidth() * Math.max(1.0, dpr) / (double) stageWidth;
            pen.setRasterScale(scale);
        }
    }

    /** 将窗口屏幕坐标转换为 Scratch 舞台中心原点坐标。 */
    public float stageX(int screenX, int screenY) {
        return viewport.unproject(new com.badlogic.gdx.math.Vector2(screenX, screenY)).x - stageWidth / 2f;
    }

    public float stageY(int screenX, int screenY) {
        return viewport.unproject(new com.badlogic.gdx.math.Vector2(screenX, screenY)).y - stageHeight / 2f;
    }

    /** 监视器滑块命中并开始拖动；坐标使用舞台中心原点。 */
    public boolean pointerDown(float stageX, float stageY) {
        return monitorLayer.beginDrag(stageX, stageY);
    }

    public void pointerMove(float stageX, float stageY) {
        monitorLayer.drag(stageX, stageY);
    }

    public boolean pointerUp(float stageX, float stageY) {
        return monitorLayer.endDrag(stageX, stageY);
    }

    /** 窗口失焦等打断指针操作时，取消监视器滑块拖动。 */
    public void cancelPointer() {
        monitorLayer.cancelDrag();
    }

    public void render() {
        // 舞台始终在角色后面，角色按实时 layerOrder 绘制（go to front/back 会改层序）。
        drawOrder = project.targets.stream()
            .sorted(Comparator.<Target, Boolean>comparing(target -> !target.isStage)
                .thenComparingInt(target -> target.layerOrder))
            .toList();
        ScreenUtils.clear(0.13f, 0.14f, 0.16f, 1f);
        viewport.apply();
        Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        HdpiUtils.glScissor(viewport.getScreenX(), viewport.getScreenY(), viewport.getScreenWidth(), viewport.getScreenHeight());
        try {
            ScreenUtils.clear(1, 1, 1, 1);
            updatePenTexture();
            updateMonitorTexture();
            updateQuestionTexture();
            updateSpeechTexture();
            updateUiTexture();
            batch.setProjectionMatrix(viewport.getCamera().combined);
            batch.begin();
            try {
                for (Target target : drawOrder) {
                    if (target.isStage) draw(target);
                }
                if (penTexture != null) batch.draw(penTexture, 0, 0, stageWidth, stageHeight);
                for (Target target : drawOrder) {
                    if (!target.isStage) draw(target);
                }
                if (speechTexture != null) batch.draw(speechTexture, 0, 0, stageWidth, stageHeight);
                if (monitorTexture != null) batch.draw(monitorTexture, 0, 0, stageWidth, stageHeight);
                if (questionTexture != null) batch.draw(questionTexture, 0, 0, stageWidth, stageHeight);
                if (uiTexture != null) batch.draw(uiTexture, 0, 0, stageWidth, stageHeight);
            } finally {
                batch.end();
            }
        } finally {
            Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        }
    }

    private void updatePenTexture() {
        if (pen == null) return;
        BufferedImage image = pen.image();
        int width = image.getWidth();
        int height = image.getHeight();
        boolean resized = penTexture != null
            && (penTexture.getWidth() != width || penTexture.getHeight() != height);
        if (penTexture != null && pen.revision() == penRevision && !resized) return;
        if (penArgb == null || penArgb.length != width * height) {
            penArgb = new int[width * height];
            penRgba = new byte[width * height * 4];
        }
        image.getRGB(0, 0, width, height, penArgb, 0, width);
        for (int index = 0; index < penArgb.length; index++) {
            int argb = penArgb[index];
            int offset = index * 4;
            penRgba[offset] = (byte) (argb >>> 16);
            penRgba[offset + 1] = (byte) (argb >>> 8);
            penRgba[offset + 2] = (byte) argb;
            penRgba[offset + 3] = (byte) (argb >>> 24);
        }
        Pixmap pixels = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            pixels.getPixels().put(penRgba).flip();
            if (penTexture == null || resized) {
                if (penTexture != null) penTexture.dispose();
                penTexture = new Texture(pixels);
                penTexture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            } else {
                penTexture.draw(pixels, 0, 0);
            }
            penRevision = pen.revision();
        } finally {
            pixels.dispose();
        }
    }

    private void updateUiTexture() {
        if (vmRef == null) return;
        io.github.janedi.runtime.GandiUiRuntime ui = vmRef.ui();
        if (!ui.active()) {
            if (uiTexture != null) {
                uiTexture.dispose();
                uiTexture = null;
            }
            uiRevision = -1;
            return;
        }
        if (uiTexture != null && ui.revision() == uiRevision) return;
        BufferedImage image = ui.image();
        if (image == null) return;
        int width = image.getWidth();
        int height = image.getHeight();
        boolean resized = uiTexture != null
            && (uiTexture.getWidth() != width || uiTexture.getHeight() != height);
        if (uiArgb == null || uiArgb.length != width * height) {
            uiArgb = new int[width * height];
            uiRgba = new byte[width * height * 4];
        }
        image.getRGB(0, 0, width, height, uiArgb, 0, width);
        for (int index = 0; index < uiArgb.length; index++) {
            int argb = uiArgb[index];
            int offset = index * 4;
            uiRgba[offset] = (byte) (argb >>> 16);
            uiRgba[offset + 1] = (byte) (argb >>> 8);
            uiRgba[offset + 2] = (byte) argb;
            uiRgba[offset + 3] = (byte) (argb >>> 24);
        }
        Pixmap pixels = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            pixels.getPixels().put(uiRgba).flip();
            if (uiTexture == null || resized) {
                if (uiTexture != null) uiTexture.dispose();
                uiTexture = new Texture(pixels);
                uiTexture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            } else {
                uiTexture.draw(pixels, 0, 0);
            }
            uiRevision = ui.revision();
        } finally {
            pixels.dispose();
        }
    }

    private void updateMonitorTexture() {
        BufferedImage image = monitorLayer.render(pen != null ? pen.rasterScale() : 1.0);
        int width = image.getWidth();
        int height = image.getHeight();
        boolean resized = monitorTexture != null
            && (monitorTexture.getWidth() != width || monitorTexture.getHeight() != height);
        if (monitorTexture != null && monitorLayer.revision() == monitorRevision && !resized) return;
        if (monitorArgb == null || monitorArgb.length != width * height) {
            monitorArgb = new int[width * height];
            monitorRgba = new byte[width * height * 4];
        }
        image.getRGB(0, 0, width, height, monitorArgb, 0, width);
        for (int index = 0; index < monitorArgb.length; index++) {
            int argb = monitorArgb[index];
            int offset = index * 4;
            monitorRgba[offset] = (byte) (argb >>> 16);
            monitorRgba[offset + 1] = (byte) (argb >>> 8);
            monitorRgba[offset + 2] = (byte) argb;
            monitorRgba[offset + 3] = (byte) (argb >>> 24);
        }
        Pixmap pixels = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            pixels.getPixels().put(monitorRgba).flip();
            if (monitorTexture == null || resized) {
                if (monitorTexture != null) monitorTexture.dispose();
                monitorTexture = new Texture(pixels);
                monitorTexture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            } else {
                monitorTexture.draw(pixels, 0, 0);
            }
            monitorRevision = monitorLayer.revision();
        } finally {
            pixels.dispose();
        }
    }

    /** 提问层纹理：无 Vm 引用或提问未激活时清空纹理。 */
    private void updateQuestionTexture() {
        if (questionLayer == null) return;
        double scale = pen != null ? pen.rasterScale() : 1.0;
        BufferedImage image = questionLayer.render(stageWidth, stageHeight, scale);
        int width = image.getWidth();
        int height = image.getHeight();
        if (questionLayer.revision() == questionRevision && questionTexture != null) return;
        byte[] rgba = new byte[width * height * 4];
        int[] argb = new int[width * height];
        image.getRGB(0, 0, width, height, argb, 0, width);
        for (int index = 0; index < argb.length; index++) {
            int argbPixel = argb[index];
            int offset = index * 4;
            rgba[offset] = (byte) (argbPixel >>> 16);
            rgba[offset + 1] = (byte) (argbPixel >>> 8);
            rgba[offset + 2] = (byte) argbPixel;
            rgba[offset + 3] = (byte) (argbPixel >>> 24);
        }
        Pixmap pixels = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            pixels.getPixels().put(rgba).flip();
            if (questionTexture == null || questionTexture.getWidth() != width
                || questionTexture.getHeight() != height) {
                if (questionTexture != null) questionTexture.dispose();
                questionTexture = new Texture(pixels);
                questionTexture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            } else {
                questionTexture.draw(pixels, 0, 0);
            }
            questionRevision = questionLayer.revision();
        } finally {
            pixels.dispose();
        }
    }

    /** 说话/思考气泡纹理：无 Vm 引用或无气泡时为空图像。 */
    private void updateSpeechTexture() {
        if (speechLayer == null) return;
        double scale = pen != null ? pen.rasterScale() : 1.0;
        BufferedImage image = speechLayer.render(stageWidth, stageHeight, scale);
        int width = image.getWidth();
        int height = image.getHeight();
        if (speechLayer.revision() == speechRevision && speechTexture != null) return;
        byte[] rgba = new byte[width * height * 4];
        int[] argb = new int[width * height];
        image.getRGB(0, 0, width, height, argb, 0, width);
        for (int index = 0; index < argb.length; index++) {
            int argbPixel = argb[index];
            int offset = index * 4;
            rgba[offset] = (byte) (argbPixel >>> 16);
            rgba[offset + 1] = (byte) (argbPixel >>> 8);
            rgba[offset + 2] = (byte) argbPixel;
            rgba[offset + 3] = (byte) (argbPixel >>> 24);
        }
        Pixmap pixels = new Pixmap(width, height, Pixmap.Format.RGBA8888);
        try {
            pixels.getPixels().put(rgba).flip();
            if (speechTexture == null || speechTexture.getWidth() != width
                || speechTexture.getHeight() != height) {
                if (speechTexture != null) speechTexture.dispose();
                speechTexture = new Texture(pixels);
                speechTexture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            } else {
                speechTexture.draw(pixels, 0, 0);
            }
            speechRevision = speechLayer.revision();
        } finally {
            pixels.dispose();
        }
    }

    public Pixmap screenshot() {
        int x = viewport.getScreenX();
        int y = viewport.getScreenY();
        return Pixmap.createFromFrameBuffer(
            HdpiUtils.toBackBufferX(x), HdpiUtils.toBackBufferY(y),
            HdpiUtils.toBackBufferX(x + viewport.getScreenWidth()) - HdpiUtils.toBackBufferX(x),
            HdpiUtils.toBackBufferY(y + viewport.getScreenHeight()) - HdpiUtils.toBackBufferY(y));
    }

    private void draw(Target target) {
        if (!target.isStage && !target.visible) return;
        if (!target.isStage && target.tilemap != null) {
            TileTexture tilemap = tileTexture(target);
            if (tilemap != null) {
                // 瓦片地图以逻辑尺寸 1:1 生成，pivotY 从顶部向下，转换为 SpriteBatch 的底部原点。
                RenderedState state = stateOf(target, tilemap.width, tilemap.height);
                if (state.ghost() >= 100) return;
                drawSprite(target, tilemap.texture, tilemap.width, tilemap.height,
                    tilemap.pivotX, tilemap.height - tilemap.pivotY, state);
                return;
            }
        }
        if (target.costumes.isEmpty()) return;
        Sb3Project.Costume costume = target.costumes.get(Math.floorMod(target.currentCostume, target.costumes.size()));
        boolean svg = "svg".equalsIgnoreCase(costume.dataFormat);
        int rasterLevel = svg ? svgRasterLevel(target, costume) : 1;
        SpriteTexture sprite = textures.computeIfAbsent(costume.md5ext + "@" + rasterLevel,
            key -> loadTexture(costume, rasterLevel));
        if (sprite == null) return;
        Texture texture = sprite.texture;

        float resolution = costume.bitmapResolution;
        if (!Float.isFinite(resolution) || resolution <= 0) resolution = 1;
        float width;
        float height;
        float originX;
        float originY;
        if (svg && costume.hasViewBox()) {
            // 矢量造型的逻辑尺寸与旋转中心只依赖 viewBox，与栅格纹理倍率无关。
            width = costume.viewBoxWidth() / resolution;
            height = costume.viewBoxHeight() / resolution;
            originX = costume.logicalCenterX() / resolution;
            // Scratch 的造型原点从顶部计算，SpriteBatch 从底部计算。
            originY = height - costume.logicalCenterY() / resolution;
        } else {
            float logicalResolution = resolution * sprite.rasterScale;
            width = texture.getWidth() / logicalResolution;
            height = texture.getHeight() / logicalResolution;
            originX = costume.pixelCenterX(texture.getWidth()) / logicalResolution;
            originY = height - costume.pixelCenterY(texture.getHeight()) / logicalResolution;
        }
        RenderedState state = stateOf(target, width, height);
        if (state.ghost() >= 100) return;
        drawSprite(target, texture, width, height, originX, originY, state);
    }

    /** 渲染时的角色视图：位置/方向/两轴缩放（大小×拉伸）与全套特效，可能是帧内插值结果。 */
    public record RenderedState(double x, double y, double scaleX, double scaleY, double direction,
                                 double ghost, double color, double brightness,
                                 double fisheye, double whirl, double pixelate, double mosaic) { }

    /** 对齐 Gandi tw-interpolate.interpolate：按帧内进度在步初快照与当前值之间插值。 */
    private RenderedState stateOf(Target target, double width, double height) {
        return stateOf(target, width, height, interpolationAlpha);
    }

    /** 纯函数版本供测试直接调用。 */
    public static RenderedState stateOf(Target target, double width, double height, double alpha) {
        double x = target.x;
        double y = target.y;
        double direction = target.direction;
        // Gandi 渲染 scale = size2d / 100 = 大小 × 拉伸 / 10000（x/y 各轴）。
        double scaleX = target.size * target.stretchX / 10000.0;
        double scaleY = target.size * target.stretchY / 10000.0;
        double ghost = clampEffect(target.ghost);
        double color = target.color;
        double brightness = target.brightness;
        double fisheye = target.fisheye;
        double whirl = target.whirl;
        double pixelate = target.pixelate;
        double mosaic = target.mosaic;
        if (alpha < 1f) {
            double dx = target.x - target.prevX;
            double dy = target.y - target.prevY;
            double distance = Math.sqrt(dx * dx + dy * dy);
            // Gandi toleranceOf：大于容差的位移多半是「瞬移」，直接用终点不补。
            double tolerance = Math.max(50, Math.min(240, 1.5 * (width + height)));
            if (distance > 0.1 && distance < tolerance) {
                x = target.prevX + dx * alpha;
                y = target.prevY + dy * alpha;
            }
            // 造型变了就不补方向与缩放（换装是离散变化）。
            if (target.prevCostume == target.currentCostume) {
                direction = interpolateDirection(target.prevDirection, target.direction, alpha);
                // Gandi 插值的是渲染 scale（size2d = 大小 × 拉伸），x/y 各自插值。
                scaleX = target.prevScaleX + (scaleX - target.prevScaleX) * alpha;
                scaleY = target.prevScaleY + (scaleY - target.prevScaleY) * alpha;
            }
            ghost = clampEffect(interpolateEffect(target.prevGhost, target.ghost, 25, alpha));
            color = interpolateEffect(target.prevColor, target.color, 50, alpha);
            brightness = interpolateEffect(target.prevBrightness, target.brightness, 50, alpha);
            fisheye = interpolateEffect(target.prevFisheye, target.fisheye, 50, alpha);
            whirl = interpolateEffect(target.prevWhirl, target.whirl, 180, alpha);
            pixelate = interpolateEffect(target.prevPixelate, target.pixelate, 25, alpha);
            mosaic = interpolateEffect(target.prevMosaic, target.mosaic, 25, alpha);
        }
        return new RenderedState(x, y, scaleX, scaleY, direction, ghost, color, brightness, fisheye, whirl, pixelate, mosaic);
    }

    /** Gandi 方向插值：两端都是 90 度整数角时不补；否则按角度向量加权，避免绕远路。 */
    public static double interpolateDirection(double from, double to, double alpha) {
        if (to % 90 == 0 && from % 90 == 0) return to;
        double current = Math.toRadians(to);
        double start = Math.toRadians(from);
        return Math.toDegrees(Math.atan2(
            Math.sin(current) * alpha + Math.sin(start) * (1 - alpha),
            Math.cos(current) * alpha + Math.cos(start) * (1 - alpha)));
    }

    /** Gandi 特效插值：变化量达到阈值视为瞬变，直接用终点。 */
    public static double interpolateEffect(double from, double to, double threshold, double alpha) {
        double change = to - from;
        if (change == 0 || Math.abs(change) >= threshold) return to;
        return from + change * alpha;
    }

    private static double clampEffect(double value) {
        return Double.isFinite(value) ? Math.max(0, Math.min(100, value)) : 0;
    }

    /**
     * 选择 SVG 纹理倍率：按角色当前显示尺寸与窗口像素密度向上取 2 的幂，
     * 再受单张纹理尺寸与显存像素预算约束；位图造型固定为 1。
     */
    private int svgRasterLevel(Target target, Sb3Project.Costume costume) {
        // 拉伸让两轴各自缩放：栅格倍率按较长轴取，保证高倍显示时不发糊。
        double sizeScale = target.isStage ? 1.0
            : Math.max(target.size * target.stretchX, target.size * target.stretchY) / 10000.0;
        if (!Double.isFinite(sizeScale) || sizeScale <= 0) return 1;
        double screenScale = viewport.getScreenWidth() / (double) stageWidth;
        double backBufferScale = Gdx.graphics.getBackBufferWidth() / (double) Math.max(1, Gdx.graphics.getWidth());
        double desired = sizeScale * Math.max(1.0, screenScale) * Math.max(1.0, backBufferScale);
        int level = 1;
        while (level < MAX_SVG_LEVEL && level < desired) level <<= 1;
        if (costume.hasViewBox()) {
            double baseWidth = costume.viewBoxWidth();
            double baseHeight = costume.viewBoxHeight();
            while (level > 1 && (baseWidth * level > SvgRasterizer.MAX_DIMENSION
                || baseHeight * level > SvgRasterizer.MAX_DIMENSION
                || baseWidth * baseHeight * level * level > MAX_SVG_PIXELS)) {
                level >>= 1;
            }
        }
        return level;
    }

    private void drawSprite(Target target, Texture texture, float width, float height,
                            float originX, float originY, RenderedState state) {
        if (!Float.isFinite(originX) || !Float.isFinite(originY)) return;
        float centerX = stageWidth / 2f;
        float centerY = stageHeight / 2f;
        float scaleX = 1;
        float scaleY = 1;
        float rotation = 0;
        if (!target.isStage) {
            centerX += (float) state.x();
            centerY += (float) state.y();
            float sizeScaleX = (float) state.scaleX();
            float sizeScaleY = (float) state.scaleY();
            // Gandi 语义：size 0（fencing 钳制前的非法值兜底）不可见；非有限值才回退默认。
            if (!Float.isFinite(sizeScaleX) || !Float.isFinite(sizeScaleY)) {
                sizeScaleX = 1;
                sizeScaleY = 1;
            }
            if (sizeScaleX == 0 || sizeScaleY == 0) return;
            scaleX = sizeScaleX;
            scaleY = sizeScaleY;
            if ("left-right".equals(target.rotationStyle)) {
                if (state.direction() % 360 < 0) scaleX = -scaleX;
            } else if (!("don't rotate".equals(target.rotationStyle) || "do not rotate".equals(target.rotationStyle))) {
                rotation = 90 - (float) state.direction();
            }
        }
        if (!Float.isFinite(centerX) || !Float.isFinite(centerY) || !Float.isFinite(scaleX) || !Float.isFinite(rotation)) return;
        if (width <= 0 || height <= 0) return;
        if (Boolean.getBoolean("javedi.debug.draw")) {
            System.err.printf(java.util.Locale.ROOT, "draw %s tex=%dx%d center=%.1f,%.1f origin=%.1f,%.1f size=%.1fx%.1f scale=%.2f pos=%.1f,%.1f rot=%.1f%n",
                target.name, texture.getWidth(), texture.getHeight(), centerX, centerY, originX, originY,
                width, height, scaleX, viewport.getWorldHeight(), centerX - originX, centerY - originY, rotation);
        }
        // 对齐 Gandi RenderWebGL：graphic effects 由 GPU 着色器逐特效施加，
        // 无特效时保持默认管线（ghost 走顶点色 alpha），避免切换 shader 的开销。
        boolean hasEffects = nonZero(state.mosaic()) || nonZero(state.pixelate()) || nonZero(state.whirl())
            || nonZero(state.fisheye()) || nonZero(state.color()) || nonZero(state.brightness());
        if (hasEffects) {
            if (effectsShader == null) effectsShader = createEffectsShader();
            if (effectsShader != null) {
                if (batch.getShader() != effectsShader) batch.setShader(effectsShader);
                // SpriteBatch 在 flush 时才绑定 uniform：上一个特效角色的批次先生效，再写入新 uniform。
                batch.flush();
                effectsShader.setUniformf("u_size", width, height);
                // uniform 转换逐项对齐 Gandi ShaderManager.EFFECT_INFO。
                double mosaic = Math.max(1, Math.min(512,
                    Math.round((Math.abs(safe(state.mosaic())) + 10) / 10)));
                effectsShader.setUniformf("u_mosaic", (float) mosaic);
                effectsShader.setUniformf("u_pixelate", (float) (Math.abs(safe(state.pixelate())) / 10));
                effectsShader.setUniformf("u_whirl", (float) (-Math.toRadians(safe(state.whirl()))));
                effectsShader.setUniformf("u_fisheye", (float) Math.max(0, (safe(state.fisheye()) + 100) / 100));
                effectsShader.setUniformf("u_color", (float) ((safe(state.color()) / 200) % 1));
                effectsShader.setUniformf("u_brightness",
                    (float) (Math.max(-100, Math.min(100, safe(state.brightness()))) / 100));
                effectsShader.setUniformf("u_ghost",
                    (float) (1 - Math.max(0, Math.min(100, state.ghost())) / 100));
                batch.setColor(1f, 1f, 1f, 1f);
                batch.draw(texture, centerX - originX, centerY - originY, originX, originY,
                    width, height, scaleX, scaleY, rotation, 0, 0, texture.getWidth(), texture.getHeight(), false, false);
                // 保持特效 shader 挂载：连续特效角色只做 flush，不再来回 setShader；
                // 下一个无特效绘制会切回默认管线。
                return;
            }
        }
        if (batch.getShader() != null) batch.setShader(null);
        batch.setColor(1f, 1f, 1f, (float) (1 - state.ghost() / 100.0));
        batch.draw(texture, centerX - originX, centerY - originY, originX, originY,
            width, height, scaleX, scaleY, rotation, 0, 0, texture.getWidth(), texture.getHeight(), false, false);
        batch.setColor(1f, 1f, 1f, 1f);
    }

    /** 任一需着色器的特效非零即返回 true（ghost 单独走顶点色，不参与判断）。 */
    public static boolean hasGraphicEffects(Target target) {
        return nonZero(target.mosaic) || nonZero(target.pixelate) || nonZero(target.whirl)
            || nonZero(target.fisheye) || nonZero(target.color) || nonZero(target.brightness);
    }

    private static boolean nonZero(double value) {
        return Double.isFinite(value) && value != 0;
    }

    private static double safe(double value) {
        return Double.isFinite(value) ? value : 0;
    }

    /** 对齐 Gandi RenderWebGL 特效组合的 GLSL：mosaic→pixelate→whirl→fisheye→采样→亮度→色调→ghost。 */
    private com.badlogic.gdx.graphics.glutils.ShaderProgram createEffectsShader() {
        String vertex = """
            attribute vec4 a_position;
            attribute vec4 a_color;
            attribute vec2 a_texCoord0;
            uniform mat4 u_projTrans;
            varying vec4 v_color;
            varying vec2 v_texCoords;
            void main() {
                v_color = a_color;
                v_texCoords = a_texCoord0;
                gl_Position = u_projTrans * a_position;
            }
            """;
        String fragment = """
            #ifdef GL_ES
            precision mediump float;
            #endif
            varying vec4 v_color;
            varying vec2 v_texCoords;
            uniform sampler2D u_texture;
            uniform vec2 u_size;
            uniform float u_mosaic;
            uniform float u_pixelate;
            uniform float u_whirl;
            uniform float u_fisheye;
            uniform float u_color;
            uniform float u_brightness;
            uniform float u_ghost;
            const vec2 kCenter = vec2(0.5, 0.5);
            const float epsilon = 1e-3;
            vec3 convertRGB2HSV(vec3 rgb) {
                const vec4 hueOffsets = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
                vec4 temp1 = rgb.b > rgb.g ? vec4(rgb.bg, hueOffsets.wz) : vec4(rgb.gb, hueOffsets.xy);
                vec4 temp2 = rgb.r > temp1.x ? vec4(rgb.r, temp1.yzx) : vec4(temp1.xyw, rgb.r);
                float m = min(temp2.y, temp2.w);
                float C = temp2.x - m;
                return vec3(abs(temp2.z + (temp2.w - temp2.y) / (6.0 * C + epsilon)),
                    C / (temp2.x + epsilon), temp2.x);
            }
            vec3 convertHue2RGB(float hue) {
                float r = abs(hue * 6.0 - 3.0) - 1.0;
                float g = 2.0 - abs(hue * 6.0 - 2.0);
                float b = 2.0 - abs(hue * 6.0 - 4.0);
                return clamp(vec3(r, g, b), 0.0, 1.0);
            }
            vec3 convertHSV2RGB(vec3 hsv) {
                float c = hsv.z * hsv.y;
                return convertHue2RGB(hsv.x) * c + hsv.z - c;
            }
            void main() {
                vec2 texcoord0 = v_texCoords;
                if (u_mosaic != 1.0) {
                    texcoord0 = fract(u_mosaic * texcoord0);
                }
                if (u_pixelate != 0.0) {
                    vec2 pixelTexelSize = u_size / u_pixelate;
                    texcoord0 = (floor(texcoord0 * pixelTexelSize) + kCenter) / pixelTexelSize;
                }
                if (u_whirl != 0.0) {
                    vec2 offset = texcoord0 - kCenter;
                    float offsetMagnitude = length(offset);
                    float whirlFactor = max(1.0 - (offsetMagnitude / 0.5), 0.0);
                    float whirlActual = u_whirl * whirlFactor * whirlFactor;
                    float sinWhirl = sin(whirlActual);
                    float cosWhirl = cos(whirlActual);
                    texcoord0 = mat2(cosWhirl, -sinWhirl, sinWhirl, cosWhirl) * offset + kCenter;
                }
                if (u_fisheye != 1.0) {
                    vec2 vec = (texcoord0 - kCenter) / kCenter;
                    float vecLength = length(vec);
                    float r = pow(min(vecLength, 1.0), u_fisheye) * max(1.0, vecLength);
                    texcoord0 = kCenter + r * (vec / vecLength) * kCenter;
                }
                vec4 texel = texture2D(u_texture, texcoord0);
                vec3 rgb = texel.rgb * v_color.rgb;
                #if 1
                if (u_color != 0.0) {
                    vec3 hsv = convertRGB2HSV(rgb);
                    const float minLightness = 0.11 / 2.0;
                    const float minSaturation = 0.09;
                    if (hsv.z < minLightness) {
                        hsv = vec3(0.0, 1.0, minLightness);
                    } else if (hsv.y < minSaturation) {
                        hsv = vec3(0.0, minSaturation, hsv.z);
                    }
                    hsv.x = mod(hsv.x + u_color, 1.0);
                    if (hsv.x < 0.0) hsv.x += 1.0;
                    rgb = convertHSV2RGB(hsv);
                }
                #endif
                rgb = clamp(rgb + vec3(u_brightness), vec3(0.0), vec3(1.0));
                float alpha = texel.a * u_ghost;
                gl_FragColor = vec4(clamp(rgb, 0.0, 1.0), clamp(alpha, 0.0, 1.0));
            }
            """;
        com.badlogic.gdx.graphics.glutils.ShaderProgram shader =
            new com.badlogic.gdx.graphics.glutils.ShaderProgram(vertex, fragment);
        if (!shader.isCompiled()) {
            System.err.println("effects shader compile failed: " + shader.getLog());
            return null;
        }
        return shader;
    }

    private TileTexture tileTexture(Target target) {
        TileTexture cached = tileTextures.get(target);
        if (cached != null) return cached;
        if (failedTilemaps.contains(target)) return null;
        try {
            TilemapRasterizer.Result result = TilemapRasterizer.rasterize(project, target);
            if (result == null) {
                failedTilemaps.add(target);
                return null;
            }
            BufferedImage image = result.image();
            int width = image.getWidth();
            int height = image.getHeight();
            int[] argb = new int[width * height];
            byte[] rgba = new byte[width * height * 4];
            image.getRGB(0, 0, width, height, argb, 0, width);
            for (int index = 0; index < argb.length; index++) {
                int value = argb[index];
                int offset = index * 4;
                rgba[offset] = (byte) (value >>> 16);
                rgba[offset + 1] = (byte) (value >>> 8);
                rgba[offset + 2] = (byte) value;
                rgba[offset + 3] = (byte) (value >>> 24);
            }
            Pixmap pixels = new Pixmap(width, height, Pixmap.Format.RGBA8888);
            Texture texture;
            try {
                pixels.getPixels().put(rgba).flip();
                texture = new Texture(pixels);
                texture.setFilter(Texture.TextureFilter.Nearest, Texture.TextureFilter.Nearest);
            } finally {
                pixels.dispose();
            }
            TileTexture loaded = new TileTexture(texture, width, height, result.pivotX(), result.pivotY());
            tileTextures.put(target, loaded);
            return loaded;
        } catch (IOException | RuntimeException e) {
            failedTilemaps.add(target);
            System.err.println("javedi: 瓦片地图 " + target.name + " 解析失败，回退普通造型: " + e.getMessage());
            return null;
        }
    }

    private record TileTexture(Texture texture, float width, float height, float pivotX, float pivotY) {
    }

    private SpriteTexture loadTexture(Sb3Project.Costume costume, int rasterLevel) {
        byte[] bytes = project.asset(costume.md5ext);
        if (bytes == null) throw new IllegalArgumentException("缺少造型资源 " + costume.md5ext);
        try {
            boolean svg = "svg".equalsIgnoreCase(costume.dataFormat);
            if (svg) {
                bytes = SvgRasterizer.png(bytes, rasterLevel);
            } else if (!"png".equalsIgnoreCase(costume.dataFormat)) {
                throw new IOException("不支持的造型格式 " + costume.dataFormat);
            }
            checkPngDimensions(bytes);
            Pixmap image = new Pixmap(bytes, 0, bytes.length);
            try {
                Texture texture = new Texture(image);
                texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
                return new SpriteTexture(texture, svg ? rasterLevel : 1);
            } finally {
                image.dispose();
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("加载造型 " + costume.name + " (" + costume.md5ext + ") 失败: " + e.getMessage(), e);
        }
    }

    private record SpriteTexture(Texture texture, float rasterScale) {
    }

    private static void checkPngDimensions(byte[] png) throws IOException {
        if (png.length < 24 || readInt(png, 0) != 0x89504e47 || readInt(png, 4) != 0x0d0a1a0a
            || readInt(png, 8) != 13 || readInt(png, 12) != 0x49484452) {
            throw new IOException("无效的 PNG 文件头");
        }
        int width = readInt(png, 16);
        int height = readInt(png, 20);
        if (width < 1 || height < 1 || width > SvgRasterizer.MAX_DIMENSION || height > SvgRasterizer.MAX_DIMENSION) {
            throw new IOException("PNG 造型尺寸必须介于 1 和 " + SvgRasterizer.MAX_DIMENSION + " 像素之间");
        }
    }

    private static int readInt(byte[] bytes, int offset) {
        return (bytes[offset] & 255) << 24 | (bytes[offset + 1] & 255) << 16
            | (bytes[offset + 2] & 255) << 8 | (bytes[offset + 3] & 255);
    }

    @Override
    public void dispose() {
        for (SpriteTexture texture : textures.values()) texture.texture.dispose();
        textures.clear();
        for (TileTexture texture : tileTextures.values()) texture.texture.dispose();
        tileTextures.clear();
        if (penTexture != null) penTexture.dispose();
        if (monitorTexture != null) monitorTexture.dispose();
        if (questionTexture != null) questionTexture.dispose();
        if (speechTexture != null) speechTexture.dispose();
        if (effectsShader != null) effectsShader.dispose();
        batch.dispose();
    }
}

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

import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public final class StageRenderer implements Disposable {
    public static final int WIDTH = 480;
    public static final int HEIGHT = 360;
    private final Sb3Project project;
    private final List<Target> drawOrder;
    private final FitViewport viewport = new FitViewport(WIDTH, HEIGHT);
    private final Map<String, Texture> textures = new HashMap<>();
    private final SpriteBatch batch = new SpriteBatch();
    private final PenExtension pen;
    private Texture penTexture;
    private long penRevision = -1;
    private int[] penArgb;
    private byte[] penRgba;

    public StageRenderer(Sb3Project project) {
        this(project, null);
    }

    public StageRenderer(Sb3Project project, PenExtension pen) {
        this.project = project;
        this.pen = pen;
        // 舞台始终在角色后面，同层角色按工程顺序绘制。
        drawOrder = project.targets.stream()
            .sorted(Comparator.<Target, Boolean>comparing(target -> !target.isStage)
                .thenComparingInt(target -> target.layerOrder))
            .toList();
        resize(Gdx.graphics.getWidth(), Gdx.graphics.getHeight());
    }

    public void resize(int width, int height) {
        viewport.update(width, height, true);
    }

    public void render() {
        ScreenUtils.clear(0.13f, 0.14f, 0.16f, 1f);
        viewport.apply();
        Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
        HdpiUtils.glScissor(viewport.getScreenX(), viewport.getScreenY(), viewport.getScreenWidth(), viewport.getScreenHeight());
        try {
            ScreenUtils.clear(1, 1, 1, 1);
            updatePenTexture();
            batch.setProjectionMatrix(viewport.getCamera().combined);
            batch.begin();
            try {
                for (Target target : drawOrder) {
                    if (target.isStage) draw(target);
                }
                if (penTexture != null) batch.draw(penTexture, 0, 0, WIDTH, HEIGHT);
                for (Target target : drawOrder) {
                    if (!target.isStage) draw(target);
                }
            } finally {
                batch.end();
            }
        } finally {
            Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
        }
    }

    private void updatePenTexture() {
        if (pen == null || pen.revision() == penRevision) return;
        if (penArgb == null) {
            penArgb = new int[WIDTH * HEIGHT];
            penRgba = new byte[WIDTH * HEIGHT * 4];
        }
        pen.image().getRGB(0, 0, WIDTH, HEIGHT, penArgb, 0, WIDTH);
        for (int index = 0; index < penArgb.length; index++) {
            int argb = penArgb[index];
            int offset = index * 4;
            penRgba[offset] = (byte) (argb >>> 16);
            penRgba[offset + 1] = (byte) (argb >>> 8);
            penRgba[offset + 2] = (byte) argb;
            penRgba[offset + 3] = (byte) (argb >>> 24);
        }
        Pixmap pixels = new Pixmap(WIDTH, HEIGHT, Pixmap.Format.RGBA8888);
        try {
            pixels.getPixels().put(penRgba).flip();
            if (penTexture == null) {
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

    public Pixmap screenshot() {
        int x = viewport.getScreenX();
        int y = viewport.getScreenY();
        return Pixmap.createFromFrameBuffer(
            HdpiUtils.toBackBufferX(x), HdpiUtils.toBackBufferY(y),
            HdpiUtils.toBackBufferX(x + viewport.getScreenWidth()) - HdpiUtils.toBackBufferX(x),
            HdpiUtils.toBackBufferY(y + viewport.getScreenHeight()) - HdpiUtils.toBackBufferY(y));
    }

    private void draw(Target target) {
        if ((!target.isStage && !target.visible) || target.costumes.isEmpty()) return;
        Sb3Project.Costume costume = target.costumes.get(Math.floorMod(target.currentCostume, target.costumes.size()));
        Texture texture = textures.computeIfAbsent(costume.md5ext, key -> loadTexture(costume));
        if (texture == null) return;

        float centerX = WIDTH / 2f;
        float centerY = HEIGHT / 2f;
        float scaleX = 1;
        float scaleY = 1;
        float rotation = 0;
        if (!target.isStage) {
            centerX += target.x;
            centerY += target.y;
            scaleX = scaleY = target.size / 100f;
            if ("left-right".equals(target.rotationStyle)) {
                if (target.direction % 360 < 0) scaleX = -scaleX;
            } else if (!("don't rotate".equals(target.rotationStyle) || "do not rotate".equals(target.rotationStyle))) {
                rotation = 90 - target.direction;
            }
        }
        if (!Float.isFinite(centerX) || !Float.isFinite(centerY) || !Float.isFinite(scaleX) || !Float.isFinite(rotation)) return;

        float resolution = costume.bitmapResolution;
        if (!Float.isFinite(resolution) || resolution <= 0) resolution = 1;
        float width = texture.getWidth() / resolution;
        float height = texture.getHeight() / resolution;
        float originX = costume.rotationCenterX / resolution;
        // Scratch 的造型原点从顶部计算，SpriteBatch 从底部计算。
        float originY = height - costume.rotationCenterY / resolution;
        if (!Float.isFinite(originX) || !Float.isFinite(originY)) return;
        batch.draw(texture, centerX - originX, centerY - originY, originX, originY,
            width, height, scaleX, scaleY, rotation, 0, 0, texture.getWidth(), texture.getHeight(), false, false);
    }

    private Texture loadTexture(Sb3Project.Costume costume) {
        byte[] bytes = project.asset(costume.md5ext);
        if (bytes == null) throw new IllegalArgumentException("缺少造型资源 " + costume.md5ext);
        try {
            if ("svg".equalsIgnoreCase(costume.dataFormat)) {
                bytes = SvgRasterizer.png(bytes);
            } else if (!"png".equalsIgnoreCase(costume.dataFormat)) {
                throw new IOException("不支持的造型格式 " + costume.dataFormat);
            }
            checkPngDimensions(bytes);
            Pixmap image = new Pixmap(bytes, 0, bytes.length);
            try {
                Texture texture = new Texture(image);
                texture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
                return texture;
            } finally {
                image.dispose();
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("加载造型 " + costume.name + " (" + costume.md5ext + ") 失败: " + e.getMessage(), e);
        }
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
        for (Texture texture : textures.values()) texture.dispose();
        textures.clear();
        if (penTexture != null) penTexture.dispose();
        batch.dispose();
    }
}

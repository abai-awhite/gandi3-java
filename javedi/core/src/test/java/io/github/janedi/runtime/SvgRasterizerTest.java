package io.github.janedi.runtime;

import io.github.janedi.render.SvgRasterizer;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class SvgRasterizerTest {
    private static byte[] rasterize(String content) throws IOException {
        return SvgRasterizer.png(content.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void acceptsInvalidScratchPaintAttributes() throws IOException {
        var image = rasterize("""
            <svg xmlns="http://www.w3.org/2000/svg" width="10" height="10">
              <g stroke-dasharray="" stroke-width="NaN"><rect width="10" height="10" fill="red"/></g>
            </svg>
            """);
        assertEquals(10, ImageIO.read(new ByteArrayInputStream(image)).getWidth());
    }

    @Test
    void acceptsEmbeddedPng() throws IOException {
        var image = rasterize("""
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="1" height="1">
              <image width="1" height="1" xlink:href="data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+/lX8AAAAASUVORK5CYII="/>
            </svg>
            """);
        assertNotNull(ImageIO.read(new ByteArrayInputStream(image)));
    }

    @Test
    void rasterizesAtDisplayScaleWithCrispEdges() throws IOException {
        byte[] source = """
            <svg xmlns="http://www.w3.org/2000/svg" width="10" height="10" viewBox="0 0 10 10">
              <rect x="0" y="0" width="10" height="5" fill="#ff0000"/>
              <rect x="0" y="5" width="10" height="5" fill="#0000ff"/>
            </svg>
            """.getBytes(StandardCharsets.UTF_8);
        var image = ImageIO.read(new ByteArrayInputStream(SvgRasterizer.png(source, 4f)));
        assertEquals(40, image.getWidth());
        assertEquals(40, image.getHeight());
        // 上半红、下半蓝；4 倍栅格化后分界线仍落在第 20 行，而不是低分辨率纹理放大后的模糊过渡。
        assertEquals(0xFF, (image.getRGB(20, 18) >> 16) & 0xFF, "分界线上方应为红");
        assertEquals(0x00, (image.getRGB(20, 18) >> 8) & 0xFF);
        assertEquals(0x00, (image.getRGB(20, 22) >> 16) & 0xFF, "分界线下方应为蓝");
        assertEquals(0xFF, (image.getRGB(20, 22) & 0xFF));
        assertEquals(0xFF, image.getRGB(1, 1) >>> 24, "矢量边缘应以不透明像素覆盖");
    }

    @Test
    void capsScaledRasterAtMaximumDimension() throws IOException {
        byte[] source = """
            <svg xmlns="http://www.w3.org/2000/svg" width="10" height="10" viewBox="0 0 10 10">
              <rect width="10" height="10" fill="black"/>
            </svg>
            """.getBytes(StandardCharsets.UTF_8);
        var image = ImageIO.read(new ByteArrayInputStream(SvgRasterizer.png(source, 1000f)));
        assertEquals(SvgRasterizer.MAX_DIMENSION, image.getWidth());
        assertEquals(SvgRasterizer.MAX_DIMENSION, image.getHeight());
    }

    @Test
    void rejectsExternalImage() {
        assertThrows(IOException.class, () -> rasterize("""
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="1" height="1">
              <image width="1" height="1" xlink:href="file:///etc/passwd"/>
            </svg>
            """));
    }
}

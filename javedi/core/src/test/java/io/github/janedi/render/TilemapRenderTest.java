package io.github.janedi.render;

import io.github.janedi.runtime.Sb3Project;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class TilemapRenderTest {
    private static Path testProject(String name) {
        Path direct = Path.of("../test/" + name);
        return Files.exists(direct) ? direct : Path.of("test/" + name);
    }

    private static Sb3Project.Target target(Sb3Project project, String name) {
        return project.targets.stream().filter(t -> t.name.equals(name)).findFirst().orElseThrow();
    }

    @Test
    void rasterizesGandiOrthogonalTilemapAcrossStage() throws Exception {
        Path path = testProject("sanb摆动.sb3");
        Assumptions.assumeTrue(Files.exists(path), "需要仓库内的 test/sanb摆动.sb3");
        Sb3Project project = Sb3Project.load(path);
        Sb3Project.Target map = target(project, "地图1");
        assertNotNull(map.tilemap);
        assertEquals(40, map.tilemap.cols);
        assertEquals(23, map.tilemap.rows);
        assertEquals(16, map.tilemap.tileWidth);

        TilemapRasterizer.Result result = TilemapRasterizer.rasterize(project, map);
        assertNotNull(result);
        assertEquals(640, result.image().getWidth());
        assertEquals(368, result.image().getHeight());
        assertEquals(320f, result.pivotX());
        assertEquals(184f, result.pivotY());
        for (int[] point : new int[][]{{0, 0}, {639, 0}, {0, 367}, {639, 367}, {320, 180}}) {
            int argb = result.image().getRGB(point[0], point[1]);
            assertEquals(255, argb >>> 24, "地图应铺满全部格子: " + point[0] + "," + point[1]);
            assertEquals(0, argb & 0xFFFFFF);
        }
    }

    @Test
    void convertsSvgRotationCenterFromViewBoxSpaceToRasterPixels() throws Exception {
        Path sanb = testProject("sanb摆动.sb3");
        Assumptions.assumeTrue(Files.exists(sanb), "需要仓库内的 test/sanb摆动.sb3");
        Sb3Project sanbProject = Sb3Project.load(sanb);
        Sb3Project.Costume legs = target(sanbProject, "角色3").costumes.get(0);
        assertEquals(320f, legs.pixelCenterX(640f), 1e-4);
        assertEquals(316f, legs.pixelCenterY(632f), 1e-4);
        // 高倍栅格纹理（如 4 倍）下旋转中心与逻辑尺寸应同步按倍率缩放。
        assertEquals(320f, legs.logicalCenterX(), 1e-4);
        assertEquals(316f, legs.logicalCenterY(), 1e-4);
        assertEquals(1280f, legs.pixelCenterX(2560f), 1e-4);
        assertEquals(1264f, legs.pixelCenterY(2528f), 1e-4);

        Path standard = testProject("test.sb3");
        Assumptions.assumeTrue(Files.exists(standard), "需要仓库内的 test/test.sb3");
        Sb3Project standardProject = Sb3Project.load(standard);
        Sb3Project.Costume centered = target(standardProject, "角色2").costumes.get(0);
        assertEquals(320f, centered.pixelCenterX(640f), 1e-4);
        assertEquals(180f, centered.pixelCenterY(360f), 1e-4);
    }

    @Test
    void rendersSyntheticTilemapWithSlotIndexAndFlips() throws Exception {
        BufferedImage tiles = new BufferedImage(4, 2, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 4; x++) tiles.setRGB(x, y, 0xFFFF0000);
        }
        // 单块瓦片左半红、右半蓝：水平翻转后应变成左蓝右红。
        for (int y = 0; y < 2; y++) {
            for (int x = 2; x < 4; x++) tiles.setRGB(x, y, 0xFF0000FF);
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(tiles, "png", png);

        ByteBuffer layer = ByteBuffer.allocate(7 + 6 + 4 * 6).order(ByteOrder.LITTLE_ENDIAN);
        layer.put((byte) 'T').put((byte) 'M').put((byte) 1);
        layer.putInt(1);
        layer.putShort((short) 0).putShort((short) 0).putShort((short) 4);
        // 块内固定 32x32 格：第 0 格放瓦片 1（水平翻转、槽 0），其余留空。
        layer.putShort((short) 1).putInt(1 | (1 << 22));
        layer.putShort((short) 1023).putInt(0);
        String data = Base64.getEncoder().encodeToString(layer.array());

        String json = """
            {"targets":[
              {"isStage":true,"name":"Stage","layerOrder":0,"blocks":{}},
              {"name":"Map","x":0,"y":0,"visible":true,"layerOrder":1,"currentCostume":0,"blocks":{},
               "gandi":{"tilemap":{
                 "current":0,
                 "tilesets":[{"id":"ts","name":"ts","costumeId":"c1","costumeName":"atlas",
                   "tileWidth":4,"tileHeight":2}],
                 "maps":[{"cols":1,"rows":1,"tileWidth":4,"tileHeight":2,"tilesets":["ts"],
                   "layers":[{"name":"ground","kind":"tiles","data":"DATA"}]}]
               }},
               "costumes":[{"id":"c1","name":"atlas","dataFormat":"png","md5ext":"tiles.png",
                 "bitmapResolution":1,"rotationCenterX":0,"rotationCenterY":0}]}
            ]}
            """.replace("DATA", data);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("tiles.png"));
            zip.write(png.toByteArray());
            zip.closeEntry();
        }
        Sb3Project project = Sb3Project.load(output.toByteArray());
        Sb3Project.Target map = target(project, "Map");
        assertNotNull(map.tilemap);
        TilemapRasterizer.Result result = TilemapRasterizer.rasterize(project, map);
        assertNotNull(result);
        assertEquals(4, result.image().getWidth());
        assertEquals(2, result.image().getHeight());
        assertEquals(2f, result.pivotX());
        assertEquals(1f, result.pivotY());
        assertEquals(0xFF0000FF, result.image().getRGB(0, 0), "水平翻转后瓦片左半是蓝色");
        assertEquals(0xFFFF0000, result.image().getRGB(3, 1), "水平翻转后瓦片右半是红色");
    }
}

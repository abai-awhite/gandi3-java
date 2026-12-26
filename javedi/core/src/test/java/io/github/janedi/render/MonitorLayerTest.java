package io.github.janedi.render;

import io.github.janedi.runtime.Sb3Project;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MonitorLayerTest {
    private static Sb3Project project(String json) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return Sb3Project.load(out.toByteArray());
    }

    private static Sb3Project sample() throws Exception {
        return project("""
            {"targets":[{"isStage":true,"name":"Stage","variables":{
                "fov":["FOV",60],"res":["Res",8]
              },"blocks":{}}],
             "monitors":[
              {"id":"m1","mode":"slider","opcode":"data_variable","params":{"VARIABLE":"fov"},
               "visible":true,"x":5,"y":5,"sliderMin":30,"sliderMax":120,"isDiscrete":true},
              {"id":"m2","mode":"slider","opcode":"data_variable","params":{"VARIABLE":"Res"},
               "visible":true,"x":5.5847,"y":55.6543,"sliderMin":4,"sliderMax":16,"isDiscrete":true},
              {"id":"m3","mode":"default","opcode":"data_variable","params":{"VARIABLE":"FOV"},
               "visible":false,"x":200,"y":200}
             ]}
            """);
    }

    private static Sb3Project.Variable variable(Sb3Project project, String name) {
        for (Sb3Project.Target target : project.targets) {
            for (Sb3Project.Variable variable : target.variables.values()) {
                if (variable.name.equals(name)) return variable;
            }
        }
        return null;
    }

    @Test
    void rendersVisibleMonitorsAboveStageAndSkipsHidden() throws Exception {
        Sb3Project project = sample();
        assertEquals(3, project.monitors.size());
        assertNotNull(project.monitors.get(0).variable, "支持按变量 ID 绑定监视器");
        assertNotNull(project.monitors.get(1).variable, "支持按变量名绑定监视器");
        MonitorLayer layer = new MonitorLayer(project);
        BufferedImage image = layer.render(1.0);
        assertEquals(480, image.getWidth());
        assertEquals(360, image.getHeight());
        assertTrue((image.getRGB(20, 15) >>> 24) != 0, "FOV 监视器应绘制在舞台左上");
        assertTrue((image.getRGB(20, 70) >>> 24) != 0, "Res 监视器应绘制在 FOV 下方");
        assertEquals(0, image.getRGB(220, 210) >>> 24, "隐藏监视器不应绘制");
        assertEquals(0, image.getRGB(400, 300) >>> 24);

        BufferedImage scaled = layer.render(2.0);
        assertEquals(960, scaled.getWidth());
        assertEquals(720, scaled.getHeight());
        assertTrue((scaled.getRGB(40, 30) >>> 24) != 0, "高分辨率输出应同步放大");
    }

    @Test
    void sliderDragUpdatesOnlyTargetVariableAndSnapsDiscrete() throws Exception {
        Sb3Project project = sample();
        Sb3Project.Variable fov = variable(project, "FOV");
        Sb3Project.Variable res = variable(project, "Res");
        MonitorLayer layer = new MonitorLayer(project);
        layer.render(1.0);

        // Res 监视器 x=5.5847,y=55.6543，轨道左右各内缩 10，高度 42。
        double resTrackRight = 5.5847 + MonitorLayer.SLIDER_WIDTH - 10;
        double resY = 55.6543 + 30;
        double stageX = resTrackRight - 240;
        double stageY = 180 - resY;
        assertTrue(layer.beginDrag(stageX, stageY));
        assertEquals(16.0, ((Number) res.value).doubleValue(), 0.001);
        assertEquals(60.0, ((Number) fov.value).doubleValue(), 0.001);

        // 拖到中点并松手：4..16 的离散中点为 10。
        double resTrackStart = 5.5847 + 10;
        double midX = (resTrackStart + resTrackRight) / 2 - 240;
        layer.drag(midX, stageY);
        assertEquals(10.0, ((Number) res.value).doubleValue(), 0.001);
        assertTrue(layer.endDrag(midX, stageY));
        double after = ((Number) res.value).doubleValue();
        layer.drag(midX + 100, stageY);
        assertEquals(after, ((Number) res.value).doubleValue(), 0.001, "松手后拖动不应继续改值");

        // FOV 轨道左端回到下限 30；点击舞台空白不应命中。
        double fovTrackStart = 5 + 10;
        assertFalse(layer.beginDrag(400 - 240, 180 - 300));
        assertTrue(layer.beginDrag(fovTrackStart - 240, 180 - (5 + 30)));
        assertEquals(30.0, ((Number) fov.value).doubleValue(), 0.001);

        long before = layer.revision();
        layer.render(1.0);
        assertTrue(layer.revision() > before, "变量变化后监视器图像应重渲染");
    }
}

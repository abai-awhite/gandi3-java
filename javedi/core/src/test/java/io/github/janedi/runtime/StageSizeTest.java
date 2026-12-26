package io.github.janedi.runtime;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StageSizeTest {
    private static byte[] zip(String json) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return out.toByteArray();
    }

    @Test
    void readsGandiStageSizeFromConfigComment() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
            {"targets":[{"isStage":true,"name":"Stage","comments":{
              "cfg":{"text":"Configuration for project\\n{\\"width\\":1096,\\"height\\":824} // _twconfig_"}
            },"blocks":{}}]}
            """));
        assertEquals(1096, project.stageWidth);
        assertEquals(824, project.stageHeight);
    }

    @Test
    void readsProjectFramerateAndRuntimeOptionsFromConfigComment() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
            {"targets":[{"isStage":true,"name":"Stage","comments":{
              "cfg":{"text":"Configuration for project\\n{\\"framerate\\":60,\\"turbo\\":true,\\"interpolation\\":true,\\"width\\":640} // _twconfig_"}
            },"blocks":{}}]}
            """));
        assertEquals(60, project.framerate);
        assertTrue(project.turbo);
        assertTrue(project.interpolation);
        assertEquals(640, project.stageWidth);
        assertEquals(30, Sb3Project.load(zip("{\"targets\":[{\"isStage\":true,\"blocks\":{}}]}")).framerate);
    }

    @Test
    void penDrawsAcross1096ColumnStageNotOnlyFirst480() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
            {"targets":[
              {"isStage":true,"name":"Stage","comments":{
                "cfg":{"text":"{\\"width\\":1096,\\"height\\":824} // _twconfig_"}
              },"variables":{},"blocks":{}},
              {"isStage":false,"name":"Pen","x":500,"y":0,"costumes":[],"variables":{},"blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"down"},
                "down":{"opcode":"pen_penDown"}
              }}
            ]}
            """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var image = vm.pen().image();
        assertEquals(1096, image.getWidth());
        assertEquals(824, image.getHeight());
        // 舞台中心 (548,412)，x=500 的落点位于第 1048 列，已超出旧固定 480 宽画布。
        boolean drawn = false;
        for (int y = 408; y <= 416; y++) {
            for (int x = 1040; x <= 1056; x++) {
                if ((image.getRGB(x, y) >>> 24) != 0) drawn = true;
            }
        }
        assertTrue(drawn, "光栅应在 480 列之后仍保留笔迹");
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void penRasterSupports1096ColumnsAtHighDpiScale() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
            {"targets":[
              {"isStage":true,"name":"Stage","variables":{},"blocks":{}},
              {"isStage":false,"name":"Pen","x":0,"y":0,"costumes":[],"variables":{},"blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"down"},
                "down":{"opcode":"pen_penDown"}
              }}
            ]}
            """));
        Vm vm = new Vm(project);
        vm.pen().setRasterScale(1096.0 / 480.0);
        vm.greenFlag();
        vm.step(0);
        var image = vm.pen().image();
        assertEquals(1096, image.getWidth());
        assertEquals(822, image.getHeight());
        boolean drawn = false;
        for (int y = 400; y <= 422; y++) {
            if ((image.getRGB(548, y) >>> 24) != 0) drawn = true;
        }
        assertTrue(drawn, "放大采样后中心落点应绘制在 1096 列位图中");
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }
}

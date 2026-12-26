package io.github.janedi.runtime;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 点击帽拾取、可拖动角色松开触发、失焦清空输入的通用语义回归。 */
class InputHatsTest {
    private static final String SOLID = """
        [{"name":"solid","dataFormat":"png","md5ext":"solid.png","rotationCenterX":5,"rotationCenterY":5,"bitmapResolution":1}]
        """;
    private static final String HALF = """
        [{"name":"half","dataFormat":"png","md5ext":"half.png","rotationCenterX":5,"rotationCenterY":5,"bitmapResolution":1}]
        """;

    private static byte[] solidPng() throws Exception {
        BufferedImage image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 10; y++) {
            for (int x = 0; x < 10; x++) image.setRGB(x, y, 0xFF336699);
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return png.toByteArray();
    }

    /** 左半边不透明、右半边透明的 10x10 图。 */
    private static byte[] halfPng() throws Exception {
        BufferedImage image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 10; y++) {
            for (int x = 0; x < 5; x++) image.setRGB(x, y, 0xFFCC5500);
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        return png.toByteArray();
    }

    private static Sb3Project project(String json) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            Map<String, byte[]> assets = new LinkedHashMap<>();
            assets.put("solid.png", solidPng());
            assets.put("half.png", halfPng());
            for (var entry : assets.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return Sb3Project.load(output.toByteArray());
    }

    private static double value(Sb3Project.Target target, String name) {
        return ((Number) target.variables.get(name).value).doubleValue();
    }

    private static void click(Vm vm, float x, float y) {
        vm.mousePosition(x, y);
        vm.mouseButton(true);
        vm.step(0);
        vm.mouseButton(false);
        vm.step(0);
    }

    @Test
    void clickHatsPickTopmostVisibleOpaqueSpriteOrStage() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"isStage":true,"name":"Stage","layerOrder":0,
               "variables":{"stageHits":["stageHits",0]},
               "blocks":{
                 "stageHat":{"opcode":"event_whenstageclicked","next":"stageInc"},
                 "stageInc":{"opcode":"data_changevariableby","next":null,"fields":{"VARIABLE":["stageHits","stageHits"]},"inputs":{"VALUE":[1,[4,"1"]]}}
               }},
              {"name":"A","x":0,"y":0,"visible":true,"draggable":false,"layerOrder":1,"costumes":SOLID,
               "variables":{"aHits":["aHits",0]},
               "blocks":{
                 "aHat":{"opcode":"event_whenthisspriteclicked","next":"aInc"},
                 "aInc":{"opcode":"data_changevariableby","next":null,"fields":{"VARIABLE":["aHits","aHits"]},"inputs":{"VALUE":[1,[4,"1"]]}}
               }},
              {"name":"B","x":0,"y":0,"visible":true,"draggable":false,"layerOrder":2,"costumes":HALF,
               "variables":{"bHits":["bHits",0]},
               "blocks":{
                 "bHat":{"opcode":"event_whenthisspriteclicked","next":"bInc"},
                 "bInc":{"opcode":"data_changevariableby","next":null,"fields":{"VARIABLE":["bHits","bHits"]},"inputs":{"VALUE":[1,[4,"1"]]}}
               }}
            ]}
            """.replace("SOLID", SOLID).replace("HALF", HALF));
        Sb3Project.Target stage = project.targets.get(0);
        Sb3Project.Target a = project.targets.get(1);
        Sb3Project.Target b = project.targets.get(2);
        Vm vm = new Vm(project);

        // B 在最上层且该像素不透明：只触发 B。
        click(vm, -2, 0);
        assertEquals(1, value(b, "bHits"));
        assertEquals(0, value(a, "aHits"));
        assertEquals(0, value(stage, "stageHits"));

        // 点到 B 的透明半边：穿透到后层 A。
        click(vm, 2, 0);
        assertEquals(1, value(b, "bHits"));
        assertEquals(1, value(a, "aHits"));
        assertEquals(0, value(stage, "stageHits"));

        // 空白处点到舞台。
        click(vm, 100, 100);
        assertEquals(1, value(stage, "stageHits"));

        // 隐藏角色不参与拾取，后层 A 命中。
        b.visible = false;
        click(vm, -2, 0);
        assertEquals(2, value(a, "aHits"));
        b.visible = true;

        // 完全透明的角色不参与拾取（Gandi pick 跳过 u_ghost==0）。
        b.ghost = 100;
        click(vm, -2, 0);
        assertEquals(3, value(a, "aHits"));
        b.ghost = 0;

        // 舞台范围外点击不触发任何点击帽。
        click(vm, 300, 0);
        assertEquals(3, value(a, "aHits"));
        assertEquals(1, value(b, "bHits"));
        assertEquals(1, value(stage, "stageHits"));
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void draggableSpriteFiresClickHatOnReleaseUnlessDragged() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"name":"D","x":0,"y":0,"visible":true,"draggable":true,"layerOrder":1,"costumes":SOLID,
               "variables":{"hits":["hits",0]},
               "blocks":{
                 "hat":{"opcode":"event_whenthisspriteclicked","next":"inc"},
                 "inc":{"opcode":"data_changevariableby","next":null,"fields":{"VARIABLE":["hits","hits"]},"inputs":{"VALUE":[1,[4,"1"]]}}
               }}
            ]}
            """.replace("SOLID", SOLID));
        Sb3Project.Target sprite = project.targets.get(0);
        Vm vm = new Vm(project);

        // 可拖动角色：按下不触发，未拖动松开才触发。
        vm.mousePosition(0, 0);
        vm.mouseButton(true);
        vm.step(0);
        assertEquals(0, value(sprite, "hits"));
        vm.mouseButton(false);
        vm.step(0);
        assertEquals(1, value(sprite, "hits"));

        // 拖动超过阈值后松开不触发点击帽。
        vm.mousePosition(0, 0);
        vm.mouseButton(true);
        vm.step(0);
        vm.mousePosition(10, 0);
        vm.mouseButton(false);
        vm.step(0);
        assertEquals(1, value(sprite, "hits"));

        // 再次原地点击仍可触发并重启旧线程。
        click(vm, 0, 0);
        assertEquals(2, value(sprite, "hits"));
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void clearInputReleasesKeysAndMouseWithoutClickHats() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"name":"D","x":0,"y":0,"visible":true,"draggable":true,"layerOrder":1,"costumes":SOLID,
               "variables":{"clicks":["clicks",0],"keys":["keys",0]},
               "blocks":{
                 "hat":{"opcode":"event_whenthisspriteclicked","next":"clickInc"},
                 "clickInc":{"opcode":"data_changevariableby","next":null,"fields":{"VARIABLE":["clicks","clicks"]},"inputs":{"VALUE":[1,[4,"1"]]}},
                 "keyHat":{"opcode":"event_whenkeypressed","next":"keyInc","fields":{"KEY_OPTION":["d",null]}},
                 "keyInc":{"opcode":"data_changevariableby","next":null,"fields":{"VARIABLE":["keys","keys"]},"inputs":{"VALUE":[1,[4,"1"]]}}
               }}
            ]}
            """.replace("SOLID", SOLID));
        Sb3Project.Target sprite = project.targets.get(0);
        Vm vm = new Vm(project);

        vm.keyDown("d");
        vm.step(0);
        assertEquals(1, value(sprite, "keys"));
        vm.clearInput();
        vm.keyDown("d");
        vm.step(0);
        assertEquals(2, value(sprite, "keys"), "清空后同一按键应可重新触发按键帽");

        vm.mousePosition(0, 0);
        vm.mouseButton(true);
        vm.step(0);
        assertEquals(0, value(sprite, "clicks"));
        vm.clearInput();
        assertFalse(vm.mouseDown(), "失焦清空后鼠标按下状态应复位");
        vm.mouseButton(false);
        vm.step(0);
        assertEquals(0, value(sprite, "clicks"), "被打断的按下松开时不应触发点击帽");
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }
}

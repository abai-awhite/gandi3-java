package io.github.janedi.runtime;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Gandi 手绘碰撞体（extensionStorage['gandi3.engine']）与层序积木的通用语义回归。 */
class HullCollisionTest {
    private static final String COSTUME = """
        [{"name":"shape","dataFormat":"png","md5ext":"shape.png","rotationCenterX":5,"rotationCenterY":5,"bitmapResolution":1}]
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

    private static Sb3Project project(String json) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("shape.png"));
            zip.write(solidPng());
            zip.closeEntry();
        }
        return Sb3Project.load(output.toByteArray());
    }

    private static String engine(String objects, String costumes) {
        return "\"extensionStorage\":{\"gandi3.engine\":{\"v\":1,\"marks\":[],\"objects\":"
            + objects + ",\"costumes\":" + costumes + "}}";
    }

    @Test
    void usesAuthoredCollisionHullsBeforePixels() throws Exception {
        String tinyCircle = "{\"items\":{\"hull\":[{\"on\":true,\"source\":\"circle\",\"dx\":0,\"dy\":0,\"radius\":2}]}}";
        Sb3Project project = project("""
            {"targets":[
              {"name":"A","x":0,"y":0,"visible":true,"costumes":COSTUME,"variables":{},"blocks":{},
               ENGINE_A},
              {"name":"B","x":5,"y":0,"visible":true,"costumes":COSTUME,"variables":{},"blocks":{},
               "extensionStorage":{"gandi3.engine":{"v":1,"marks":[],"objects":{},"costumes":{"shape":CIRCLE}}}}
            ]}
            """.replace("COSTUME", COSTUME)
            .replace("ENGINE_A", engine("{\"\":{\"items\":{\"hull\":[{\"on\":true,\"source\":\"circle\",\"dx\":0,\"dy\":0,\"radius\":2}]}}}", "{}"))
            .replace("CIRCLE", tinyCircle));
        Sb3Project.Target a = project.targets.get(0);
        Sb3Project.Target b = project.targets.get(1);
        Vm vm = new Vm(project);
        // 像素上两张 10x10 图相交（A 占 -5..5，B 占 0..10），但手绘碰撞体相距 5 > 2+2。
        assertFalse(vm.touching(a, "B"), "双方都有碰撞体时应走形状判定而不是像素");
        b.x = 3;
        assertTrue(vm.touching(a, "B"));
        b.x = 5;
        a.visible = false;
        assertFalse(vm.touching(a, "B"), "自己不可见时碰不到任何东西");
        a.visible = true;
        b.visible = false;
        assertFalse(vm.touching(a, "B"), "对方不可见时跳过");
        b.visible = true;
        b.x = 0;
        assertTrue(vm.touching(a, "B"));

        // 碰到鼠标同样优先形状：形状半径 2 之外的像素不再算碰。
        vm.mousePosition(1.5f, 0f);
        assertTrue(vm.touching(a, "_mouse_"));
        vm.mousePosition(3f, 0f);
        assertFalse(vm.touching(a, "_mouse_"));
        a.visible = false;
        vm.mousePosition(1.5f, 0f);
        assertFalse(vm.touching(a, "_mouse_"));
    }

    @Test
    void fallsBackToPixelsWhenEitherSideHasNoHullStore() throws Exception {
        Sb3Project mixed = project("""
            {"targets":[
              {"name":"A","x":0,"y":0,"visible":true,"costumes":COSTUME,"variables":{},"blocks":{},
               ENGINE_A},
              {"name":"B","x":5,"y":0,"visible":true,"costumes":COSTUME,"variables":{},"blocks":{}}
            ]}
            """.replace("COSTUME", COSTUME)
            .replace("ENGINE_A", engine("{\"\":{\"items\":{\"hull\":[{\"on\":true,\"source\":\"circle\",\"dx\":0,\"dy\":0,\"radius\":2}]}}}", "{}")));
        Vm mixedVm = new Vm(mixed);
        assertTrue(mixedVm.touching(mixed.targets.get(0), "B"),
            "只有一方有碰撞体时整对退回像素判定（像素上确实相交）");

        Sb3Project plain = project("""
            {"targets":[
              {"name":"A","x":0,"y":0,"visible":true,"costumes":COSTUME,"variables":{},"blocks":{}},
              {"name":"B","x":5,"y":0,"visible":true,"costumes":COSTUME,"variables":{},"blocks":{}}
            ]}
            """.replace("COSTUME", COSTUME));
        Vm plainVm = new Vm(plain);
        assertTrue(plainVm.touching(plain.targets.get(0), "B"));
    }

    @Test
    void resolvesEllipsePolygonScalingRotationAndCostumeFolder() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"name":"Carousel","x":0,"y":0,"visible":true,"costumes":[
                 {"name":"立体","folder":"造型","dataFormat":"png","md5ext":"shape.png"}],
               "variables":{},"blocks":{},
               "extensionStorage":{"gandi3.engine":{"v":1,"marks":[],"objects":{"":{"items":{"hull":[
                 {"on":true,"source":"circle","dx":0,"dy":0,"radius":42,"ry":17}
               ]}}},"costumes":{}}}},
              {"name":"Cylinder","x":0,"y":100,"visible":true,"costumes":[
                 {"name":"立体2","folder":"造型","dataFormat":"png","md5ext":"shape.png"}],
               "variables":{},"blocks":{},
               "extensionStorage":{"gandi3.engine":{"v":1,"marks":[],"objects":{},"costumes":{
                 "造型//立体2":{"items":{"hull":[
                   {"on":true,"source":"polygon","polygon":[[0,-10],[10,0],[0,10],[-10,0]]}
                 ]}}
               }}}},
              {"name":"Outline","x":0,"y":0,"visible":true,"costumes":[
                 {"name":"s","dataFormat":"png","md5ext":"shape.png"}],
               "variables":{},"blocks":{},
               "extensionStorage":{"gandi3.engine":{"v":1,"marks":[],"objects":{},"costumes":{
                 "s":{"items":{"hull":[{"on":true,"source":"costume"}]}}
               }}}}
            ]}
            """);
        Sb3Project.Target carousel = project.targets.get(0);
        Sb3Project.Target cylinder = project.targets.get(1);
        Sb3Project.Target outline = project.targets.get(2);
        Vm vm = new Vm(project);

        // 椭圆 rx=42, ry=17。
        vm.mousePosition(40f, 0f);
        assertTrue(vm.touching(carousel, "_mouse_"));
        vm.mousePosition(43f, 0f);
        assertFalse(vm.touching(carousel, "_mouse_"));
        vm.mousePosition(0f, 16f);
        assertTrue(vm.touching(carousel, "_mouse_"));
        vm.mousePosition(0f, 18f);
        assertFalse(vm.touching(carousel, "_mouse_"));

        // 菱形多边形按 造型//立体2 造型全名索引；两个角色相距 100，椭圆与菱形不相交。
        assertFalse(vm.touching(cylinder, "Carousel"));
        vm.mousePosition(0f, 100f);
        assertTrue(vm.touching(cylinder, "_mouse_"));
        vm.mousePosition(9f, 100f);
        assertTrue(vm.touching(cylinder, "_mouse_"));
        vm.mousePosition(11f, 100f);
        assertFalse(vm.touching(cylinder, "_mouse_"));
        cylinder.size = 200;
        vm.mousePosition(0f, 119f);
        assertTrue(vm.touching(cylinder, "_mouse_"));
        vm.mousePosition(0f, 121f);
        assertFalse(vm.touching(cylinder, "_mouse_"));
        cylinder.size = 100;
        cylinder.direction = 0;
        vm.mousePosition(0f, 110f);
        assertTrue(vm.touching(cylinder, "_mouse_"), "方向盘旋转后本地 x 轴指向世界 y 轴");
        vm.mousePosition(11f, 100f);
        assertFalse(vm.touching(cylinder, "_mouse_"));

        // 按造型轮廓/存档坏了：返回 null，交给调用方回退像素。
        CollisionShapes shapes = new CollisionShapes();
        assertNull(shapes.touchingPoint(outline, 0, 0));
        // 文件夹全名对不上时同样不命中（键是 造型//立体2，这里造型名为 立体）。
        Sb3Project.Target misnamed = project.targets.get(1);
        misnamed.costumes.set(0, new Sb3Project.Costume(
            new com.badlogic.gdx.utils.JsonReader().parse("{\"name\":\"立体\",\"folder\":\"造型\"}")));
        assertNull(shapes.touchingPoint(misnamed, 0, 100));
    }

    @Test
    void goToFrontBackReordersLayerAndGreenFlagRestoresIt() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"isStage":true,"name":"Stage","layerOrder":0,"blocks":{}},
              {"name":"A","x":0,"y":0,"visible":true,"layerOrder":1,"variables":{},"blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"toFront"},
                "toFront":{"opcode":"looks_gotofrontback","next":null,"fields":{"FRONT_BACK":["front",null]}}
              }},
              {"name":"B","x":0,"y":0,"visible":true,"layerOrder":2,"variables":{},"blocks":{}}
            ]}
            """);
        Sb3Project.Target a = project.targets.get(1);
        Sb3Project.Target b = project.targets.get(2);
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(2, a.layerOrder);
        assertEquals(1, b.layerOrder);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
        vm.greenFlag();
        assertEquals(1, a.layerOrder, "重新绿旗应恢复初始层序");
        assertEquals(2, b.layerOrder);
    }

    @Test
    void sample3DProjectMovesWithKeysUsingCollisionHullSemantics() throws Exception {
        Path path = Files.exists(Path.of("../test/3D.sb3")) ? Path.of("../test/3D.sb3") : Path.of("test/3D.sb3");
        Assumptions.assumeTrue(Files.exists(path), "需要仓库内的 test/3D.sb3");
        Sb3Project project = Sb3Project.load(path);
        Sb3Project.Target carousel = project.targets.stream().filter(t -> t.name.equals("角色1")).findFirst().orElseThrow();
        Sb3Project.Target cylinder = project.targets.stream().filter(t -> t.name.equals("角色2")).findFirst().orElseThrow();
        Vm vm = new Vm(project);
        vm.greenFlag();
        for (int i = 0; i < 5; i++) vm.step(1f / 32f);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
        assertEquals(0f, cylinder.x, 0.001f);
        assertEquals(100f, cylinder.y, 0.001f);
        assertEquals(1, cylinder.layerOrder, "y>=0 时剧本把角色移到最底层");
        assertEquals(2, carousel.layerOrder);

        // 向下会被手绘碰撞体（椭圆 ry=17 + 菱形半径约 14）挡住，停在 y=35；像素判定会因整图重叠而一开始就卡死。
        vm.keyDown("s");
        for (int i = 0; i < 40; i++) vm.step(1f / 32f);
        vm.keyUp("s");
        assertEquals(35f, cylinder.y, 0.001f);
        assertEquals(0f, cylinder.x, 0.001f);

        vm.keyDown("d");
        for (int i = 0; i < 4; i++) vm.step(1f / 32f);
        vm.keyUp("d");
        assertEquals(20f, cylinder.x, 0.001f);
        assertEquals(35f, cylinder.y, 0.001f);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }
}

package io.github.janedi.runtime;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreBlocksExtensionTest {
    private static Sb3Project project(String json) throws Exception {
        return projectWithAsset(json, null, null);
    }

    private static Sb3Project projectWithAsset(String json, String name, byte[] bytes) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("project.json"));
            zip.write(json.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            if (name != null) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(bytes);
                zip.closeEntry();
            }
        }
        return Sb3Project.load(output.toByteArray());
    }

    @Test
    void evaluatesMathOperationsInDegrees() throws Exception {
        Sb3Project project = project("""
            {"targets":[{"variables":{"sin":["sin",0],"cos":["cos",0],"tan":["tan",0],"root":["root",0],"bad":["bad",0],"garbage":["garbage",0]},"blocks":{
              "hat":{"opcode":"event_whenflagclicked","next":"sinSet"},
              "sinSet":{"opcode":"data_setvariableto","next":"cosSet","fields":{"VARIABLE":["sin","sin"]},"inputs":{"VALUE":[2,"sinBlock"]}},
              "sinBlock":{"opcode":"operator_mathop","fields":{"OPERATOR":["sin",null]},"inputs":{"NUM":[1,[4,"90"]]}},
              "cosSet":{"opcode":"data_setvariableto","next":"tanSet","fields":{"VARIABLE":["cos","cos"]},"inputs":{"VALUE":[2,"cosBlock"]}},
              "cosBlock":{"opcode":"operator_mathop","fields":{"OPERATOR":["cos",null]},"inputs":{"NUM":[1,[4,"180"]]}},
              "tanSet":{"opcode":"data_setvariableto","next":"rootSet","fields":{"VARIABLE":["tan","tan"]},"inputs":{"VALUE":[2,"tanBlock"]}},
              "tanBlock":{"opcode":"operator_mathop","fields":{"OPERATOR":["tan",null]},"inputs":{"NUM":[1,[4,"90"]]}},
              "rootSet":{"opcode":"data_setvariableto","next":"badSet","fields":{"VARIABLE":["root","root"]},"inputs":{"VALUE":[2,"rootBlock"]}},
              "rootBlock":{"opcode":"operator_mathop","fields":{"OPERATOR":["sqrt",null]},"inputs":{"NUM":[1,[4,"9"]]}},
              "badSet":{"opcode":"data_setvariableto","next":"garbageSet","fields":{"VARIABLE":["bad","bad"]},"inputs":{"VALUE":[2,"badBlock"]}},
              "badBlock":{"opcode":"operator_mathop","fields":{"OPERATOR":["unknown",null]},"inputs":{"NUM":[1,[4,"1"]]}},
              "garbageSet":{"opcode":"data_setvariableto","next":null,"fields":{"VARIABLE":["garbage","garbage"]},"inputs":{"VALUE":[2,"garbageBlock"]}},
              "garbageBlock":{"opcode":"operator_mathop","fields":{"OPERATOR":["cos",null]},"inputs":{"NUM":[1,[4,"garbage"]]}},
              "garbage":{"opcode":"text","fields":{"TEXT":["garbage",null]}}
            }}]}
            """);
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var variables = project.targets.get(0).variables;
        assertEquals(1.0, variables.get("sin").value);
        assertEquals(-1.0, variables.get("cos").value);
        assertEquals(Double.POSITIVE_INFINITY, variables.get("tan").value);
        assertEquals(3.0, variables.get("root").value);
        assertEquals(0, variables.get("bad").value);
        assertEquals(1.0, variables.get("garbage").value);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void readsTargetPropertiesVariablesAndMissingValues() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"isStage":true,"volume":33,"currentCostume":1,"costumes":[{"name":"backdrop one"},{"name":"backdrop two"}],"variables":{"global":["global",7]},"blocks":{}},
              {"name":"Sprite","x":12,"y":-4,"direction":45,"size":80,"volume":42,"currentCostume":0,"costumes":[{"name":"costume one"}],"variables":{"local":["local",5]},"blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"readX"},
                "readX":{"opcode":"data_setvariableto","next":"readCostume","fields":{"VARIABLE":["outX","outX"]},"inputs":{"VALUE":[2,"x"]}},
                "x":{"opcode":"sensing_of","fields":{"PROPERTY":["x position",null]},"inputs":{"OBJECT":[1,"object"]}},
                "object":{"opcode":"sensing_of_object_menu","fields":{"OBJECT":["Sprite",null]}},
                "readCostume":{"opcode":"data_setvariableto","next":"readBackdrop","fields":{"VARIABLE":["outCostume","outCostume"]},"inputs":{"VALUE":[2,"costume"]}},
                "costume":{"opcode":"sensing_of","fields":{"PROPERTY":["costume name",null]},"inputs":{"OBJECT":[1,"object"]}},
                "readBackdrop":{"opcode":"data_setvariableto","next":"readVolume","fields":{"VARIABLE":["outBackdrop","outBackdrop"]},"inputs":{"VALUE":[2,"backdrop"]}},
                "backdrop":{"opcode":"sensing_of","fields":{"PROPERTY":["backdrop #",null]},"inputs":{"OBJECT":[1,"stage"]}},
                "stage":{"opcode":"sensing_of_object_menu","fields":{"OBJECT":["_stage_",null]}},
                "readVolume":{"opcode":"data_setvariableto","next":"readLocal","fields":{"VARIABLE":["outVolume","outVolume"]},"inputs":{"VALUE":[2,"volume"]}},
                "volume":{"opcode":"sensing_of","fields":{"PROPERTY":["volume",null]},"inputs":{"OBJECT":[1,"object"]}},
                "readLocal":{"opcode":"data_setvariableto","next":"readGlobal","fields":{"VARIABLE":["outLocal","outLocal"]},"inputs":{"VALUE":[2,"local"]}},
                "local":{"opcode":"sensing_of","fields":{"PROPERTY":["local",null]},"inputs":{"OBJECT":[1,"object"]}},
                "readGlobal":{"opcode":"data_setvariableto","next":"readMissing","fields":{"VARIABLE":["outGlobal","outGlobal"]},"inputs":{"VALUE":[2,"global"]}},
                "global":{"opcode":"sensing_of","fields":{"PROPERTY":["global",null]},"inputs":{"OBJECT":[1,"object"]}},
                "readMissing":{"opcode":"data_setvariableto","next":null,"fields":{"VARIABLE":["outMissing","outMissing"]},"inputs":{"VALUE":[2,"missing"]}},
                "missing":{"opcode":"sensing_of","fields":{"PROPERTY":["missing",null]},"inputs":{"OBJECT":[1,"gone"]}},
                "gone":{"opcode":"sensing_of_object_menu","fields":{"OBJECT":["Gone",null]}}
              }}]}
            """);
        project.targets.get(1).variables.put("outX", new Sb3Project.Variable("outX", 0));
        project.targets.get(1).variables.put("outCostume", new Sb3Project.Variable("outCostume", ""));
        project.targets.get(1).variables.put("outBackdrop", new Sb3Project.Variable("outBackdrop", 0));
        project.targets.get(1).variables.put("outVolume", new Sb3Project.Variable("outVolume", 0));
        project.targets.get(1).variables.put("outLocal", new Sb3Project.Variable("outLocal", 0));
        project.targets.get(1).variables.put("outGlobal", new Sb3Project.Variable("outGlobal", 0));
        project.targets.get(1).variables.put("outMissing", new Sb3Project.Variable("outMissing", 0));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var values = project.targets.get(1).variables;
        assertEquals(12.0, ((Number) values.get("outX").value).doubleValue(), 0.001);
        assertEquals("costume one", values.get("outCostume").value);
        assertEquals(2.0, ((Number) values.get("outBackdrop").value).doubleValue(), 0.001);
        assertEquals(42.0, ((Number) values.get("outVolume").value).doubleValue(), 0.001);
        assertEquals(5.0, ((Number) values.get("outLocal").value).doubleValue(), 0.001);
        assertEquals(7.0, ((Number) values.get("outGlobal").value).doubleValue(), 0.001);
        assertEquals(0.0, ((Number) values.get("outMissing").value).doubleValue(), 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void changesRotationAndDragModeAndResetsState() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"isStage":true,"draggable":true,"volume":88,"blocks":{}},
              {"name":"Sprite","rotationStyle":"left-right","draggable":false,"blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"style"},
                "style":{"opcode":"motion_setrotationstyle","next":"drag","fields":{"STYLE":["don't rotate",null]}},
                "drag":{"opcode":"sensing_setdragmode","next":null,"fields":{"DRAG_MODE":["draggable",null]}}
              }}]}
            """);
        Sb3Project.Target stage = project.targets.get(0);
        Sb3Project.Target sprite = project.targets.get(1);
        assertFalse(sprite.draggable);
        assertEquals(100.0, sprite.volume);
        assertTrue(stage.draggable);
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals("don't rotate", sprite.rotationStyle);
        assertTrue(sprite.draggable);
        vm.greenFlag();
        assertEquals("left-right", sprite.rotationStyle);
        assertFalse(sprite.draggable);
        assertEquals(88.0, stage.volume);
        assertTrue(stage.draggable);
    }

    @Test
    void movesToSpriteMeasuresDistanceAndClampsGraphicEffects() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"name":"Player","x":30,"y":40,"costumes":[],"blocks":{}},
              {"name":"Sprite","x":0,"y":0,"variables":{"out":["out",0]},"costumes":[],"blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"setDist"},
                "setDist":{"opcode":"data_setvariableto","next":"go","fields":{"VARIABLE":["out","out"]},"inputs":{"VALUE":[3,"distance",[4,""]]}},
                "distance":{"opcode":"sensing_distanceto","inputs":{"DISTANCETOMENU":[1,"distanceMenu"]}},
                "distanceMenu":{"opcode":"sensing_distancetomenu","fields":{"DISTANCETOMENU":["Player",null]}},
                "go":{"opcode":"motion_goto","next":"setGhost","inputs":{"TO":[1,"gotoMenu"]}},
                "gotoMenu":{"opcode":"motion_goto_menu","fields":{"TO":["Player",null]}},
                "setGhost":{"opcode":"looks_seteffectto","next":"changeGhost","fields":{"EFFECT":["GHOST",null]},"inputs":{"VALUE":[1,[4,"150"]]}},
                "changeGhost":{"opcode":"looks_changeeffectby","next":"setBright","fields":{"EFFECT":["ghost",null]},"inputs":{"CHANGE":[1,[4,"-30"]]}},
                "setBright":{"opcode":"looks_seteffectto","next":"changeBright","fields":{"EFFECT":["BRIGHTNESS",null]},"inputs":{"VALUE":[1,[4,"-200"]]}},
                "changeBright":{"opcode":"looks_changeeffectby","fields":{"EFFECT":["brightness",null]},"inputs":{"CHANGE":[1,[4,"20"]]}}
              }}
            ]}
            """);
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(1);
        assertEquals(50.0, ((Number) sprite.variables.get("out").value).doubleValue(), 0.001);
        assertEquals(30.0, sprite.x, 0.001);
        assertEquals(40.0, sprite.y, 0.001);
        assertEquals(70.0, sprite.ghost, 0.001);
        assertEquals(-80.0, sprite.brightness, 0.001);
        assertEquals(0.0, sprite.color, 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void collisionMaskFollowsRotationStylesAndBitmapResolution() throws Exception {
        BufferedImage image = new BufferedImage(2, 4, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 4; y++) image.setRGB(0, y, 0xFF00FF00);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        byte[] bytes = png.toByteArray();

        BufferedImage hiRes = new BufferedImage(4, 8, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 8; y++) {
            hiRes.setRGB(0, y, 0xFF00FF00);
            hiRes.setRGB(1, y, 0xFF00FF00);
        }
        ByteArrayOutputStream hiResPng = new ByteArrayOutputStream();
        ImageIO.write(hiRes, "png", hiResPng);
        byte[] hiResBytes = hiResPng.toByteArray();

        String costume = """
            [{"name":"strip","dataFormat":"png","md5ext":"strip.png","rotationCenterX":1,"rotationCenterY":2,"bitmapResolution":1}]
            """;
        String hiResCostume = """
            [{"name":"strip2","dataFormat":"png","md5ext":"strip2.png","rotationCenterX":2,"rotationCenterY":4,"bitmapResolution":2}]
            """;
        String template = """
            {"targets":[
              {"isStage":true,"name":"Stage","blocks":{}},
              {"name":"Sprite","x":0,"y":0,"visible":true,"direction":90,"size":100,
               "rotationStyle":"all around","costumes":COSTUME,"blocks":{}}
            ]}
            """;
        Sb3Project project = projectWithAsset(template.replace("COSTUME", costume), "strip.png", bytes);
        Sb3Project.Target sprite = project.targets.get(1);
        ScratchGeometry geometry = new ScratchGeometry(project);

        // direction=90 不旋转：不透明列在角色中心左侧。
        assertTrue(geometry.touchingPoint(sprite, -0.5, 0));
        assertFalse(geometry.touchingPoint(sprite, 0.5, 0));

        // all around direction=0 逆时针 90 度：不透明半侧转到中心下方。
        sprite.direction = 0;
        assertTrue(geometry.touchingPoint(sprite, 0, -0.5));
        assertFalse(geometry.touchingPoint(sprite, 0, 0.5));
        assertTrue(geometry.touchingPoint(sprite, -1.5, -0.5));
        assertTrue(geometry.touchingPoint(sprite, 1.5, -0.5));

        // left-right 在负方向时水平翻转：不透明列转到中心右侧。
        sprite.rotationStyle = "left-right";
        sprite.direction = -90;
        assertTrue(geometry.touchingPoint(sprite, 0.5, 0));
        assertFalse(geometry.touchingPoint(sprite, -0.5, 0));

        // don't rotate 忽略方向，但保持默认朝右。
        sprite.rotationStyle = "don't rotate";
        assertTrue(geometry.touchingPoint(sprite, -0.5, 0));
        assertFalse(geometry.touchingPoint(sprite, 0.5, 0));

        // bitmapResolution=2 时 4x8 位图按一半尺度显示，占地与 2x4 相同。
        Sb3Project hiResProject = projectWithAsset(template.replace("COSTUME", hiResCostume), "strip2.png", hiResBytes);
        Sb3Project.Target hiResSprite = hiResProject.targets.get(1);
        ScratchGeometry hiResGeometry = new ScratchGeometry(hiResProject);
        assertTrue(hiResGeometry.touchingPoint(hiResSprite, -0.5, 0));
        assertFalse(hiResGeometry.touchingPoint(hiResSprite, -1.5, 0));
        assertFalse(hiResGeometry.touchingPoint(hiResSprite, 0.5, 0));

        // size=200 双倍放大。
        hiResSprite.size = 200;
        assertTrue(hiResGeometry.touchingPoint(hiResSprite, -1.5, 0));
        assertFalse(hiResGeometry.touchingPoint(hiResSprite, -2.5, 0));
        assertFalse(hiResGeometry.touchingPoint(hiResSprite, 0.5, 0));
    }

    @Test
    void mouseInputFeedsReportersGotoDistanceAndTouching() throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 2; x++) image.setRGB(x, y, 0xFFFFFFFF);
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        String costume = """
            [{"name":"shape","dataFormat":"png","md5ext":"shape.png","rotationCenterX":2,"rotationCenterY":2,"bitmapResolution":1}]
            """;
        Sb3Project project = projectWithAsset("""
            {"targets":[
              {"name":"Sprite","x":0,"y":0,"visible":true,"costumes":COSTUME,
               "variables":{"mx":["mx",0],"my":["my",0],"down":["down",0],"dist":["dist",0],"touch":["touch",0],"tw":["tw",0]},
               "blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"setMx"},
                "setMx":{"opcode":"data_setvariableto","next":"setMy","fields":{"VARIABLE":["mx","mx"]},"inputs":{"VALUE":[3,"mouseX",[10,"0"]]}},
                "mouseX":{"opcode":"sensing_mousex"},
                "setMy":{"opcode":"data_setvariableto","next":"setDown","fields":{"VARIABLE":["my","my"]},"inputs":{"VALUE":[3,"mouseY",[10,"0"]]}},
                "mouseY":{"opcode":"sensing_mousey"},
                "setDown":{"opcode":"data_setvariableto","next":"setDist","fields":{"VARIABLE":["down","down"]},"inputs":{"VALUE":[3,"mouseDown",[10,""]]}},
                "mouseDown":{"opcode":"sensing_mousedown"},
                "setDist":{"opcode":"data_setvariableto","next":"setTouch","fields":{"VARIABLE":["dist","dist"]},"inputs":{"VALUE":[3,"distance",[10,"0"]]}},
                "distance":{"opcode":"sensing_distanceto","inputs":{"DISTANCETOMENU":[1,"distMenu"]}},
                "distMenu":{"opcode":"sensing_distancetomenu","fields":{"DISTANCETOMENU":["_mouse_",null]}},
                "setTouch":{"opcode":"data_setvariableto","next":"go","fields":{"VARIABLE":["touch","touch"]},"inputs":{"VALUE":[3,"touchBlock",[10,""]]}},
                "touchBlock":{"opcode":"sensing_touchingobject","inputs":{"TOUCHINGOBJECTMENU":[1,"touchMenu"]}},
                "touchMenu":{"opcode":"sensing_touchingobjectmenu","fields":{"TOUCHINGOBJECTMENU":["_mouse_",null]}},
                "go":{"opcode":"motion_goto","next":"setTw","inputs":{"TO":[1,"goMenu"]}},
                "goMenu":{"opcode":"motion_goto_menu","fields":{"TO":["_mouse_",null]}},
                "setTw":{"opcode":"data_setvariableto","next":null,"fields":{"VARIABLE":["tw","tw"]},"inputs":{"VALUE":[3,"touchAfter",[10,""]]}},
                "touchAfter":{"opcode":"sensing_touchingobject","inputs":{"TOUCHINGOBJECTMENU":[1,"touchMenu2"]}},
                "touchMenu2":{"opcode":"sensing_touchingobjectmenu","fields":{"TOUCHINGOBJECTMENU":["_mouse_",null]}}
               }}]}
            """.replace("COSTUME", costume), "shape.png", png.toByteArray());
        Sb3Project.Target sprite = project.targets.get(0);
        Vm vm = new Vm(project);
        vm.mousePosition(-1.5f, 0);
        vm.mouseButton(true);
        vm.greenFlag();
        vm.step(0);
        assertEquals(-1.5, ((Number) sprite.variables.get("mx").value).doubleValue(), 0.001);
        assertEquals(0.0, ((Number) sprite.variables.get("my").value).doubleValue(), 0.001);
        assertEquals(true, sprite.variables.get("down").value);
        assertEquals(1.5, ((Number) sprite.variables.get("dist").value).doubleValue(), 0.001);
        assertEquals(true, sprite.variables.get("touch").value);
        assertEquals(-1.5, sprite.x, 0.001);
        assertEquals(0.0, sprite.y, 0.001);
        assertEquals(true, sprite.variables.get("tw").value);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());

        // 移到鼠标后鼠标点仍应命中原不透明像素；移到右侧透明区域后不命中。
        vm.mousePosition(30, 40);
        vm.mouseButton(false);
        vm.greenFlag();
        vm.step(0);
        assertEquals(30.0, ((Number) sprite.variables.get("mx").value).doubleValue(), 0.001);
        assertEquals(40.0, ((Number) sprite.variables.get("my").value).doubleValue(), 0.001);
        assertEquals(false, sprite.variables.get("down").value);
        assertEquals(50.0, ((Number) sprite.variables.get("dist").value).doubleValue(), 0.001);
        assertEquals(false, sprite.variables.get("touch").value);
        assertEquals(30.0, sprite.x, 0.001);
        assertEquals(40.0, sprite.y, 0.001);
        assertEquals(false, sprite.variables.get("tw").value);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void stageAndMissingTargetsFollowScratchDefaults() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"isStage":true,"name":"Stage","draggable":false,
               "variables":{"stageDist":["stageDist",0]},
               "blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"setDist"},
                "setDist":{"opcode":"data_setvariableto","next":"drag","fields":{"VARIABLE":["stageDist","stageDist"]},"inputs":{"VALUE":[2,"dist"]}},
                "dist":{"opcode":"sensing_distanceto","inputs":{"DISTANCETOMENU":[1,"menu"]}},
                "menu":{"opcode":"sensing_distancetomenu","fields":{"DISTANCETOMENU":["_mouse_",null]}},
                "drag":{"opcode":"sensing_setdragmode","next":"go","fields":{"DRAG_MODE":["draggable",null]}},
                "go":{"opcode":"motion_goto","next":null,"inputs":{"TO":[1,"goMenu"]}},
                "goMenu":{"opcode":"motion_goto_menu","fields":{"TO":["_mouse_",null]}}
               }},
              {"name":"Sprite","x":12,"y":34,"variables":{"out":["out",0]},"blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"setOut"},
                "setOut":{"opcode":"data_setvariableto","next":"go","fields":{"VARIABLE":["out","out"]},"inputs":{"VALUE":[2,"dist"]}},
                "dist":{"opcode":"sensing_distanceto","inputs":{"DISTANCETOMENU":[1,"menu"]}},
                "menu":{"opcode":"sensing_distancetomenu","fields":{"DISTANCETOMENU":["Gone",null]}},
                "go":{"opcode":"motion_goto","next":null,"inputs":{"TO":[1,"goMenu"]}},
                "goMenu":{"opcode":"motion_goto_menu","fields":{"TO":["Gone",null]}}
              }}]}
            """);
        Vm vm = new Vm(project);
        vm.mousePosition(10, 20);
        vm.greenFlag();
        vm.step(0);
        var stage = project.targets.get(0);
        var sprite = project.targets.get(1);
        assertEquals(10000.0, ((Number) stage.variables.get("stageDist").value).doubleValue(), 0.001);
        assertFalse(stage.draggable, "舞台应忽略拖动模式设置");
        assertEquals(10000.0, ((Number) sprite.variables.get("out").value).doubleValue(), 0.001);
        assertEquals(12.0, sprite.x, 0.001);
        assertEquals(34.0, sprite.y, 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void randomGotoStaysInsideStage() throws Exception {
        Sb3Project project = project("""
            {"targets":[
              {"isStage":true,"name":"Stage","blocks":{}},
              {"name":"Sprite","x":0,"y":0,"blocks":{
                "hat":{"opcode":"event_whenflagclicked","next":"go"},
                "go":{"opcode":"motion_goto","next":null,"inputs":{"TO":[1,"menu"]}},
                "menu":{"opcode":"motion_goto_menu","fields":{"TO":["_random_",null]}}
              }}]}
            """);
        Sb3Project.Target sprite = project.targets.get(1);
        Vm vm = new Vm(project);
        for (int i = 0; i < 30; i++) {
            vm.greenFlag();
            vm.step(0);
            assertTrue(sprite.x >= -240f && sprite.x <= 240f, "x=" + sprite.x);
            assertTrue(sprite.y >= -180f && sprite.y <= 180f, "y=" + sprite.y);
        }
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test
    void collisionUsesTransparentPixelsAndIgnoresVisibilityAndGhost() throws Exception {
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 2; x++) image.setRGB(x, y, 0xFFFFFFFF);
        }
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageIO.write(image, "png", png);
        String costume = """
            [{"name":"shape","dataFormat":"png","md5ext":"shape.png","rotationCenterX":2,"rotationCenterY":2,"bitmapResolution":1}]
            """;
        Sb3Project project = projectWithAsset("""
            {"targets":[
              {"name":"A","x":0,"y":0,"visible":true,"costumes":COSTUME,"variables":{},"blocks":{}},
              {"name":"B","x":3,"y":0,"visible":true,"costumes":COSTUME,"variables":{},"blocks":{}}
            ]}
            """.replace("COSTUME", costume), "shape.png", png.toByteArray());
        Sb3Project.Target a = project.targets.get(0);
        Sb3Project.Target b = project.targets.get(1);
        ScratchGeometry geometry = new ScratchGeometry(project);
        assertFalse(geometry.touching(a, b), "透明半侧不应仅因外接矩形相交而碰撞");
        b.x = 1;
        assertTrue(geometry.touching(a, b));
        a.visible = false;
        a.ghost = 100;
        assertTrue(geometry.touching(a, b), "隐藏和透明度效果不改变碰撞轮廓");
        assertTrue(geometry.touchingPoint(a, -1, 1));
        assertFalse(geometry.touchingPoint(a, 1, 1));
        a.x = 239;
        assertTrue(geometry.touchingEdge(a));
    }
}

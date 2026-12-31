package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.zip.*;
import static org.junit.jupiter.api.Assertions.*;

class VmTest {
    private byte[] zip(String json) throws IOException {
        return zip(json, new byte[]{1,2,3});
    }

    private byte[] zip(String json, byte[] asset) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("project.json")); zip.write(json.getBytes(StandardCharsets.UTF_8)); zip.closeEntry();
            zip.putNextEntry(new ZipEntry("asset.png")); zip.write(asset); zip.closeEntry();
        }
        return out.toByteArray();
    }
    @Test void loadsPathStreamAndCostumeMetadata(@TempDir Path directory) throws Exception {
        byte[] bytes = zip("""
        {"targets":[{"name":"Sprite","layerOrder":3,"rotationStyle":"left-right","costumes":[
          {"name":"first","md5ext":"asset.png","dataFormat":"png","bitmapResolution":2,"rotationCenterX":16,"rotationCenterY":20}
        ],"blocks":{}}]}
        """);
        Path file = directory.resolve("fixture.sb3");
        Files.write(file, bytes);
        Sb3Project fromPath = Sb3Project.load(file);
        Sb3Project fromStream = Sb3Project.load(new ByteArrayInputStream(bytes));
        assertEquals(3, fromPath.targets.get(0).layerOrder);
        assertEquals("left-right", fromStream.targets.get(0).rotationStyle);
        var costume = fromPath.targets.get(0).costumes.get(0);
        assertEquals("asset.png", costume.md5ext);
        assertEquals(2, costume.bitmapResolution, 0.001);
        assertEquals(16, costume.rotationCenterX, 0.001);
        assertEquals(20, costume.rotationCenterY, 0.001);
    }
    @Test void executesAndResets() throws Exception {
        String json = """
        {"targets":[{"name":"Sprite","isStage":false,"x":2,"variables":{"v":["score",0]},"costumes":[],"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"repeat"},
          "repeat":{"opcode":"control_repeat","next":"wait","inputs":{"TIMES":[1,[4,"3"]],"SUBSTACK":[2,"move"]}},
          "move":{"opcode":"motion_movesteps","next":"change","inputs":{"STEPS":[1,[4,"10"]]}},
          "change":{"opcode":"data_changevariableby","next":null,"inputs":{"VALUE":[1,[4,"2"]]},"fields":{"VARIABLE":["score","v"]}},
          "wait":{"opcode":"control_wait","next":"hide","inputs":{"DURATION":[1,[4,"1"]]}},
          "hide":{"opcode":"looks_hide","next":null}
        }}]}
        """;
        Sb3Project p = Sb3Project.load(zip(json)); assertArrayEquals(new byte[]{1,2,3},p.asset("asset.png"));
        Vm vm = new Vm(p); var sprite = p.targets.get(0); vm.greenFlag();
        vm.step(0); assertEquals(12,sprite.x,0.001); assertEquals(2.0,sprite.variables.get("v").value);
        vm.step(0); vm.step(0); vm.step(0); assertEquals(32,sprite.x,0.001); assertEquals(6.0,sprite.variables.get("v").value);
        assertTrue(sprite.visible); vm.step(.5f); assertTrue(sprite.visible); vm.step(.5f); assertFalse(sprite.visible);
        vm.greenFlag(); assertEquals(2,sprite.x,0.001); assertTrue(sprite.visible); assertEquals(0.0,sprite.variables.get("v").value);
    }
    @Test void foreverYieldsAndUnknownReported() throws Exception {
        String json = """
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"forever"},
          "forever":{"opcode":"control_forever","next":null,"inputs":{"SUBSTACK":[2,"unknown"]}},
          "unknown":{"opcode":"extension_thing","next":null}
        }}]}
        """;
        Vm vm = new Vm(Sb3Project.load(zip(json))); vm.greenFlag(); vm.step(0); vm.step(0);
        assertTrue(vm.unsupportedOpcodes.contains("extension_thing"));
    }
    @Test void emptyForeverNeverReachesContinuation() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"loop"},
          "loop":{"opcode":"control_forever","next":"hide","inputs":{}},
          "hide":{"opcode":"looks_hide","next":null}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        for (int i = 0; i < 10; i++) vm.step(0);
        assertTrue(project.targets.get(0).visible);
    }
    @Test void budgetExhaustionResumesAndOtherScriptsRun() throws Exception {
        // 非视觉的重复循环不请求重绘：一个逻辑步内调度器应多轮执行直到时间预算用完，
        // 其它脚本在同一轮里照常运行，状态跨逻辑步保留。
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"variables":{"v":["n",0]},"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"loop"},
          "loop":{"opcode":"control_forever","next":null,"inputs":{"SUBSTACK":[2,"inc"]}},
          "inc":{"opcode":"data_changevariableby","inputs":{"VALUE":[1,[4,"1"]]},"fields":{"VARIABLE":["n","v"]}},
          "second":{"opcode":"event_whenflagclicked","next":"hide"},
          "hide":{"opcode":"looks_hide","next":null}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        double first = ((Number) project.targets.get(0).variables.get("v").value).doubleValue();
        assertTrue(first > 1, "一个逻辑步应在一个时间预算内多轮执行循环，实际 " + first);
        assertFalse(project.targets.get(0).visible);
        vm.step(0);
        double second = ((Number) project.targets.get(0).variables.get("v").value).doubleValue();
        assertTrue(second > first, "下一逻辑步应继续累加");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }
    @Test void resolvesStageVariablesAndObscuredShadows() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"isStage":true,"variables":{"global":["score",7]},"blocks":{}},
          {"variables":{"local":["local",2]},"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"set"},
          "set":{"opcode":"data_setvariableto","next":"move","fields":{"VARIABLE":["score","global"]},"inputs":{"VALUE":[3,"add",[4,"99"]]}},
          "add":{"opcode":"operator_add","inputs":{"NUM1":[3,[12,"score","global"],[4,"100"]],"NUM2":[1,[4,"3"]]}},
          "move":{"opcode":"motion_setx","next":"y","inputs":{"X":[2,[12,"score","global"]]}},
          "y":{"opcode":"motion_sety","next":null,"inputs":{"Y":[3,null,[4,"6"]]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(10.0, project.targets.get(0).variables.get("global").value);
        assertEquals(10, project.targets.get(1).x, 0.001);
        assertEquals(6, project.targets.get(1).y, 0.001);
    }
    @Test void keyEdgesAndBroadcastsStartScripts() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "key":{"opcode":"event_whenkeypressed","next":"broadcast","fields":{"KEY_OPTION":["space",null]}},
          "broadcast":{"opcode":"event_broadcast","next":null,"inputs":{"BROADCAST_INPUT":[1,[11,"go","message-id"]]}},
          "receiver":{"opcode":"event_whenbroadcastreceived","next":"move","fields":{"BROADCAST_OPTION":["go","message-id"]}},
          "move":{"opcode":"motion_changexby","next":null,"inputs":{"DX":[1,[4,"1"]]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.keyDown("space");
        vm.keyDown("space");
        // 对齐 Gandi：按键边沿只触发一次，广播启动的接收脚本在同一步即被调度。
        vm.step(0);
        assertEquals(1, project.targets.get(0).x, 0.001);
        vm.step(0);
        assertEquals(1, project.targets.get(0).x, 0.001);
        vm.keyUp("space");
        vm.keyDown("space");
        vm.step(0);
        assertEquals(2, project.targets.get(0).x, 0.001);
    }
    @Test void zeroWaitYieldsAndGreenFlagClearsOldWait() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"wait"},
          "wait":{"opcode":"control_wait","next":"hide","inputs":{"DURATION":[1,[4,"0"]]}},
          "hide":{"opcode":"looks_hide","next":null}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag(); vm.step(0);
        assertTrue(project.targets.get(0).visible);
        vm.greenFlag(); vm.step(0);
        assertTrue(project.targets.get(0).visible);
        vm.step(0);
        assertFalse(project.targets.get(0).visible);
        assertThrows(IllegalArgumentException.class, () -> vm.step(-1));
        assertThrows(IllegalArgumentException.class, () -> vm.step(Float.NaN));
    }
    @Test void limitsActualDecompressedEntrySize() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream archive = new ZipOutputStream(bytes)) {
            archive.putNextEntry(new ZipEntry("large.bin"));
            byte[] chunk = new byte[8192];
            for (int i = 0; i < 4097; i++) archive.write(chunk);
            archive.closeEntry();
        }
        assertThrows(IOException.class, () -> Sb3Project.load(bytes.toByteArray()));
    }
    @Test void simpleIfIgnoresElseAndGreenFlagClearsDiagnostics() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"if"},
          "if":{"opcode":"control_if","next":"unknown","inputs":{"CONDITION":[1,[4,"0"]],"SUBSTACK2":[2,"hide"]}},
          "hide":{"opcode":"looks_hide","next":null},
          "unknown":{"opcode":"extension_thing","next":null}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertTrue(project.targets.get(0).visible);
        assertTrue(vm.unsupportedOpcodes.contains("extension_thing"));
        vm.greenFlag();
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }
    @Test void extensionArgumentsReportersAndWaitUseNormalScheduler() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"wait"},
          "wait":{"opcode":"test_wait","next":"move","inputs":{"SECONDS":[1,[4,"0"]]}},
          "move":{"opcode":"motion_setx","next":null,"inputs":{"X":[2,"twice"]}},
          "twice":{"opcode":"test_twice","inputs":{"VALUE":[2,"menu"]}},
          "menu":{"opcode":"test_menu","fields":{"CHOICE":["7",null]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.extensions().command("test_wait", context -> context.waitFor(context.number("SECONDS")));
        vm.extensions().reporter("test_twice", context -> context.number("VALUE") * 2);
        vm.extensions().reporter("test_menu", context -> context.text("CHOICE"));
        assertThrows(IllegalArgumentException.class,
            () -> vm.extensions().reporter("test_menu", context -> 0));
        vm.greenFlag();
        vm.step(0);
        assertEquals(0, project.targets.get(0).x, 0.001);
        vm.step(0);
        assertEquals(14, project.targets.get(0).x, 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void recursiveExtensionReporterSharesExpressionLimit() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"move"},
          "move":{"opcode":"motion_setx","next":null,"inputs":{"X":[2,"recursive"]}},
          "recursive":{"opcode":"test_recursive","inputs":{"VALUE":[2,"recursive"]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.extensions().reporter("test_recursive", context -> context.argument("VALUE"));
        vm.greenFlag();
        vm.step(0);
        assertTrue(vm.unsupportedOpcodes.contains("runtime_expression_limit"));
    }

    @Test void gandiPenDrawsReadsStateAndPreservesTrailAcrossGreenFlag() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"Sprite","blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"color"},
          "color":{"opcode":"pen_setPenColorToColor","next":"size","inputs":{"COLOR":[1,[9,"#ff0000"]]}},
          "size":{"opcode":"pen_setPenSizeTo","next":"down","inputs":{"SIZE":[1,[4,"6"]]}},
          "down":{"opcode":"pen_penDown","next":"move"},
          "move":{"opcode":"motion_setx","next":"up","inputs":{"X":[1,[4,"40"]]}},
          "up":{"opcode":"pen_penUp","next":"read"},
          "read":{"opcode":"motion_sety","next":null,"inputs":{"Y":[2,"sizeValue"]}},
          "sizeValue":{"opcode":"pen_penParam","fields":{"PARAM":["size",null]}},
          "clearHat":{"opcode":"event_whenbroadcastreceived","next":"clear","fields":{"BROADCAST_OPTION":["clear",null]}},
          "clear":{"opcode":"pen_clear","next":null}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(6, project.targets.get(0).y, 0.001);
        assertEquals(0xffff0000, vm.pen().image().getRGB(260, 180));
        assertTrue(vm.unsupportedOpcodes.isEmpty());
        vm.greenFlag();
        assertEquals(0xffff0000, vm.pen().image().getRGB(260, 180));
        vm.step(0);
        vm.broadcast("clear");
        vm.step(0);
        assertEquals(0, vm.pen().image().getRGB(260, 180));
    }

    @Test void penStampCapturesHiddenSpriteBeforeSubsequentMovement() throws Exception {
        var image = new java.awt.image.BufferedImage(4, 4, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 4; y++) {
            for (int x = 0; x < 4; x++) image.setRGB(x, y, 0xff00ff00);
        }
        var png = new ByteArrayOutputStream();
        javax.imageio.ImageIO.write(image, "png", png);
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"Sprite","visible":false,"costumes":[
          {"name":"square","md5ext":"asset.png","dataFormat":"png","rotationCenterX":2,"rotationCenterY":2}
        ],"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"stamp"},
          "stamp":{"opcode":"pen_stampSprite","next":"move","inputs":{"SPRITE":[1,"menu"]}},
          "menu":{"opcode":"pen_menu_stampSprite","fields":{"stampSprite":["_myself_",null]}},
          "move":{"opcode":"motion_setx","next":null,"inputs":{"X":[1,[4,"40"]]}}
        }}]}
        """, png.toByteArray()));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(0xff00ff00, vm.pen().image().getRGB(240, 180));
        assertEquals(0, vm.pen().image().getRGB(280, 180));
        assertFalse(project.targets.get(0).visible);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void penMenusPreserveTransparencyAndSubpixelSize() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"variables":{"hex":["hex",""],"opacity":["opacity",0],"size":["size",0]},"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"color"},
          "color":{"opcode":"pen_setPenColorToColor","next":"readHex","inputs":{"COLOR":[1,[9,"#336699"]]}},
          "alpha":{"opcode":"pen_setPenColorParamTo","next":"size","inputs":{"COLOR_PARAM":[1,"menu"],"VALUE":[1,[4,"50"]]}},
          "menu":{"opcode":"pen_menu_colorParam","fields":{"colorParam":["transparency",null]}},
          "size":{"opcode":"pen_setPenSizeTo","next":"readOpacity","inputs":{"SIZE":[1,[4,"0.2"]]}},
          "readHex":{"opcode":"data_setvariableto","next":"alpha","fields":{"VARIABLE":["hex","hex"]},"inputs":{"VALUE":[2,"hex"]}},
          "readOpacity":{"opcode":"data_setvariableto","next":"readSize","fields":{"VARIABLE":["opacity","opacity"]},"inputs":{"VALUE":[2,"opacity"]}},
          "readSize":{"opcode":"data_setvariableto","next":null,"fields":{"VARIABLE":["size","size"]},"inputs":{"VALUE":[2,"sizeValue"]}},
          "hex":{"opcode":"pen_penParam","fields":{"PARAM":["hex",null]}},
          "opacity":{"opcode":"pen_penParam","fields":{"PARAM":["opacity",null]}},
          "sizeValue":{"opcode":"pen_penParam","fields":{"PARAM":["size",null]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var variables = project.targets.get(0).variables;
        assertEquals("#336699", variables.get("hex").value);
        assertEquals(50.0, variables.get("opacity").value);
        assertEquals(0.2, ((Number) variables.get("size").value).doubleValue(), 0.0001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void procedureArgumentsUseIdsDefaultsAndBooleanReporters() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","next":"outside","mutation":{"proccode":"place %s %s %b","argumentids":"[\\"flag\\",\\"right\\",\\"left\\"]"},"inputs":{"right":[1,[4,"7"]],"flag":[2,"true"]}},
          "true":{"opcode":"operator_not","inputs":{"OPERAND":[1,[4,"0"]]}},
          "def":{"opcode":"procedures_definition","next":"x","inputs":{"custom_block":[1,"proto"]}},
          "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"place %s %s %b","argumentids":"[\\"left\\",\\"right\\",\\"flag\\"]","argumentnames":"[\\"left value\\",\\"right value\\",\\"enabled\\"]","argumentdefaults":"[12,34,false]","warp":"false"}},
          "x":{"opcode":"motion_setx","next":"y","inputs":{"X":[2,"left"]}},
          "y":{"opcode":"motion_sety","next":"if","inputs":{"Y":[2,"right"]}},
          "if":{"opcode":"control_if","inputs":{"CONDITION":[2,"flag"],"SUBSTACK":[2,"hide"]}},
          "hide":{"opcode":"looks_hide"},
          "left":{"opcode":"argument_reporter_string_number","fields":{"VALUE":["left value",null]}},
          "right":{"opcode":"argument_reporter_string_number","fields":{"VALUE":["right value",null]}},
          "flag":{"opcode":"argument_reporter_boolean","fields":{"VALUE":["enabled",null]}},
          "outside":{"opcode":"looks_setsizeto","inputs":{"SIZE":[2,"left"]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        assertEquals(12, sprite.x, 0.001);
        assertEquals(7, sprite.y, 0.001);
        assertFalse(sprite.visible);
        assertEquals(0, sprite.size, 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void procedureArgumentsUseInputsWhenCallArgumentIdsAreStale() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","mutation":{"proccode":"place %s","argumentids":[]},"inputs":{"value-id":[1,[4,"37"]]}},
          "def":{"opcode":"procedures_definition","next":"move","inputs":{"custom_block":[1,"proto"]}},
          "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"place %s","argumentids":["value-id"],"argumentnames":["value"],"argumentdefaults":[12]}},
          "move":{"opcode":"motion_setx","inputs":{"X":[2,"value"]}},
          "value":{"opcode":"argument_reporter_string_number","fields":{"VALUE":["value",null]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(37, project.targets.get(0).x, 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void nestedProceduresIsolateEmptyScopesAndResumeAfterWait() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","next":"hide","mutation":{"proccode":"outer %s","argumentids":["a"]},"inputs":{"a":[1,[4,"9"]]}},
          "hide":{"opcode":"looks_hide"},
          "outerDef":{"opcode":"procedures_definition","next":"innerCall","inputs":{"custom_block":[1,"outerProto"]}},
          "outerProto":{"opcode":"procedures_prototype","mutation":{"proccode":"outer %s","argumentids":["a"],"argumentnames":["value"],"argumentdefaults":[0]}},
          "innerCall":{"opcode":"procedures_call","next":"setY","mutation":{"proccode":"inner","argumentids":[]}},
          "setY":{"opcode":"motion_sety","inputs":{"Y":[2,"value"]}},
          "innerDef":{"opcode":"procedures_definition","next":"wait","inputs":{"custom_block":[1,"innerProto"]}},
          "innerProto":{"opcode":"procedures_prototype","mutation":{"proccode":"inner","argumentids":[],"argumentnames":[],"argumentdefaults":[]}},
          "wait":{"opcode":"control_wait","next":"setX","inputs":{"DURATION":[1,[4,"1"]]}},
          "setX":{"opcode":"motion_setx","inputs":{"X":[2,"value"]}},
          "value":{"opcode":"argument_reporter_string_number","fields":{"VALUE":["value",null]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        var sprite = project.targets.get(0);
        vm.greenFlag();
        vm.step(0);
        assertTrue(sprite.visible);
        vm.step(.5f);
        assertTrue(sprite.visible);
        vm.step(.5f);
        assertEquals(0, sprite.x, 0.001);
        assertEquals(9, sprite.y, 0.001);
        assertFalse(sprite.visible);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void warpProceduresRunFiniteLoopsWithinOneTickAndRestoreCallerMode() throws Exception {
        for (boolean warp : new boolean[]{false, true}) {
            Sb3Project project = Sb3Project.load(zip("""
            {"targets":[{"blocks":{
              "hat":{"opcode":"event_whenflagclicked","next":"call"},
              "call":{"opcode":"procedures_call","next":"outside","mutation":{"proccode":"loop","warp":false}},
              "def":{"opcode":"procedures_definition","next":"loop","inputs":{"custom_block":[1,"proto"]}},
              "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"loop","warp":WARP}},
              "loop":{"opcode":"control_repeat","inputs":{"TIMES":[1,[4,"3"]],"SUBSTACK":[2,"move"]}},
              "move":{"opcode":"motion_changexby","inputs":{"DX":[1,[4,"1"]]}},
              "outside":{"opcode":"control_repeat","next":"hide","inputs":{"TIMES":[1,[4,"2"]],"SUBSTACK":[2,"up"]}},
              "up":{"opcode":"motion_changeyby","inputs":{"DY":[1,[4,"1"]]}},
              "hide":{"opcode":"looks_hide"}
            }}]}
            """.replace("WARP", String.valueOf(warp))));
            Vm vm = new Vm(project);
            vm.greenFlag();
            vm.step(0);
            var sprite = project.targets.get(0);
            assertEquals(warp ? 3 : 1, sprite.x, 0.001);
            assertEquals(warp ? 1 : 0, sprite.y, 0.001);
            assertTrue(sprite.visible);
            for (int tick = 0; tick < 8; tick++) vm.step(0);
            assertEquals(3, sprite.x, 0.001);
            assertEquals(2, sprite.y, 0.001);
            assertFalse(sprite.visible);
            assertTrue(vm.unsupportedOpcodes.isEmpty());
        }
    }

    @Test void recursiveProcedureYieldsAndRestoresEachCallArguments() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","mutation":{"proccode":"count %s","argumentids":["n"]},"inputs":{"n":[1,[4,"3"]]}},
          "def":{"opcode":"procedures_definition","next":"if","inputs":{"custom_block":[1,"proto"]}},
          "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"count %s","argumentids":["n"],"argumentnames":["number"],"argumentdefaults":[0]}},
          "if":{"opcode":"control_if","inputs":{"CONDITION":[2,"positive"],"SUBSTACK":[2,"move"]}},
          "positive":{"opcode":"operator_gt","inputs":{"OPERAND1":[2,"number"],"OPERAND2":[1,[4,"0"]]}},
          "move":{"opcode":"motion_changexby","next":"recur","inputs":{"DX":[2,"number"]}},
          "recur":{"opcode":"procedures_call","next":"up","mutation":{"proccode":"count %s","argumentids":["n"]},"inputs":{"n":[2,"less"]}},
          "less":{"opcode":"operator_subtract","inputs":{"NUM1":[2,"number"],"NUM2":[1,[4,"1"]]}},
          "up":{"opcode":"motion_changeyby","inputs":{"DY":[2,"number"]}},
          "number":{"opcode":"argument_reporter_string_number","fields":{"VALUE":["number",null]}},
          "otherHat":{"opcode":"event_whenflagclicked","next":"hide"},
          "hide":{"opcode":"looks_hide"}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        assertEquals(3, sprite.x, 0.001);
        assertEquals(0, sprite.y, 0.001);
        assertFalse(sprite.visible);
        vm.step(0);
        assertEquals(5, sprite.x, 0.001);
        vm.step(0);
        vm.step(0);
        assertEquals(6, sprite.x, 0.001);
        assertEquals(6, sprite.y, 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void repeatUntilRechecksAtTickBoundariesAndHandlesEmptyBody() throws Exception {
        for (boolean empty : new boolean[]{false, true}) {
            Sb3Project project = Sb3Project.load(zip("""
            {"targets":[{"blocks":{
              "hat":{"opcode":"event_whenflagclicked","next":"until"},
              "until":{"opcode":"control_repeat_until","next":"hide","inputs":{"CONDITION":[2,"done"],"SUBSTACK":[2,"BODY"]}},
              "move":{"opcode":"motion_changexby","inputs":{"DX":[1,[4,"1"]]}},
              "done":{"opcode":"operator_gt","inputs":{"OPERAND1":[2,"x"],"OPERAND2":[1,[4,"2"]]}},
              "x":{"opcode":"motion_xposition"},
              "hide":{"opcode":"looks_hide"}
            }}]}
            """.replace("BODY", empty ? "missing" : "move")));
            Vm vm = new Vm(project);
            vm.greenFlag();
            var sprite = project.targets.get(0);
            for (int tick = 0; tick < 3; tick++) {
                vm.step(0);
                assertTrue(sprite.visible);
                assertEquals(empty ? 0 : tick + 1, sprite.x, 0.001);
            }
            if (empty) sprite.x = 3;
            vm.step(0);
            assertFalse(sprite.visible);
            assertTrue(vm.unsupportedOpcodes.isEmpty());
        }
    }

    @Test void waitUntilRechecksAfterOtherScriptsAndImmediateTrueDoesNotYield() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"waitUntil"},
          "waitUntil":{"opcode":"control_wait_until","next":"immediate","inputs":{"CONDITION":[2,"x"]}},
          "immediate":{"opcode":"control_wait_until","next":"hide","inputs":{"CONDITION":[2,"x"]}},
          "x":{"opcode":"motion_xposition"},
          "hide":{"opcode":"looks_hide"},
          "otherHat":{"opcode":"event_whenflagclicked","next":"wait"},
          "wait":{"opcode":"control_wait","next":"move","inputs":{"DURATION":[1,[4,"0"]]}},
          "move":{"opcode":"motion_setx","inputs":{"X":[1,[4,"1"]]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertTrue(project.targets.get(0).visible);
        vm.step(0);
        assertTrue(project.targets.get(0).visible);
        vm.step(0);
        assertFalse(project.targets.get(0).visible);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void globalProceduresUseDefinitionBlocksAndRestoreCallerBlocks() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"Library","blocks":{
          "globalDef":{"opcode":"procedures_definition","next":"helperCall","inputs":{"custom_block":[1,"globalProto"]}},
          "globalProto":{"opcode":"procedures_prototype","mutation":{"proccode":"global %s","isglobal":"true","argumentids":["arg"],"argumentnames":["amount"],"argumentdefaults":[5]}},
          "helperCall":{"opcode":"procedures_call","next":"move","mutation":{"proccode":"helper"}},
          "helperDef":{"opcode":"procedures_definition","next":"up","inputs":{"custom_block":[1,"helperProto"]}},
          "helperProto":{"opcode":"procedures_prototype","mutation":{"proccode":"helper"}},
          "up":{"opcode":"motion_sety","inputs":{"Y":[1,[4,"8"]]}},
          "move":{"opcode":"motion_setx","inputs":{"X":[2,"value"]}},
          "value":{"opcode":"argument_reporter_string_number","fields":{"VALUE":["amount",null]}},
          "pickDef":{"opcode":"procedures_definition","next":"hide","inputs":{"custom_block":[1,"pickProto"]}},
          "pickProto":{"opcode":"procedures_prototype","mutation":{"proccode":"pick","isglobal":true}},
          "hide":{"opcode":"looks_hide"}
        }},{"name":"Caller","blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","next":"size","mutation":{"proccode":"global %s","isglobal":"true","argumentids":["arg"]},"inputs":{"arg":[1,[4,"21"]]}},
          "size":{"opcode":"looks_setsizeto","next":"pickCall","inputs":{"SIZE":[2,"value"]}},
          "value":{"opcode":"math_number","fields":{"NUM":["42",null]}},
          "pickCall":{"opcode":"procedures_call","next":"missingCall","mutation":{"proccode":"pick","isglobal":true}},
          "pickDef":{"opcode":"procedures_definition","next":"turn","inputs":{"custom_block":[1,"pickProto"]}},
          "pickProto":{"opcode":"procedures_prototype","mutation":{"proccode":"pick"}},
          "turn":{"opcode":"motion_pointindirection","inputs":{"DIRECTION":[1,[4,"30"]]}},
          "helperDef":{"opcode":"procedures_definition","next":"hide","inputs":{"custom_block":[1,"helperProto"]}},
          "helperProto":{"opcode":"procedures_prototype","mutation":{"proccode":"helper"}},
          "hide":{"opcode":"looks_hide"},
          "missingCall":{"opcode":"procedures_call","mutation":{"proccode":"missing","isglobal":true}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var owner = project.targets.get(0);
        var caller = project.targets.get(1);
        assertEquals(0, owner.x, 0.001);
        assertEquals(0, owner.y, 0.001);
        assertEquals(21, caller.x, 0.001);
        assertEquals(8, caller.y, 0.001);
        assertEquals(42, caller.size, 0.001);
        // 全局 pick 按项目顺序先在 Library 找到定义；积木动作仍作用在调用线程的 Caller 上。
        assertEquals(90, caller.direction, 0.001);
        assertFalse(caller.visible);
        assertTrue(owner.visible);
        assertEquals(java.util.Set.of("procedures_call_missing_definition"), vm.unsupportedOpcodes);
    }

    @Test void procedureLookupUsesProjectOrderForGlobalCallsAndCurrentTargetForLocalCalls() throws Exception {
        for (boolean globalCall : new boolean[]{false, true}) {
            for (boolean callerFirst : new boolean[]{false, true}) {
                for (boolean globalDefinition : new boolean[]{false, true}) {
                    String library = """
                    {"name":"Library","blocks":{
                      "def":{"opcode":"procedures_definition","next":"move","inputs":{"custom_block":[1,"proto"]}},
                      "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"pick %s","isglobal":GLOBAL_DEFINITION,"argumentids":["remote-id"],"argumentnames":["remote value"],"argumentdefaults":[3]}},
                      "move":{"opcode":"motion_setx","inputs":{"X":[2,"value"]}},
                      "value":{"opcode":"argument_reporter_string_number","fields":{"VALUE":["remote value",null]}}
                    }}
                    """.replace("GLOBAL_DEFINITION", String.valueOf(globalDefinition));
                    String caller = """
                    {"name":"Caller","blocks":{
                      "hat":{"opcode":"event_whenflagclicked","next":"call"},
                      "call":{"opcode":"procedures_call","mutation":{"proccode":"pick %s","isglobal":"%s"},"inputs":{"remote-id":[1,[4,"17"]],"local-id":[1,[4,"29"]]}},
                      "def":{"opcode":"procedures_definition","next":"move","inputs":{"custom_block":[1,"proto"]}},
                      "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"pick %s","argumentids":["local-id"],"argumentnames":["local value"],"argumentdefaults":[5]}},
                      "move":{"opcode":"motion_setx","inputs":{"X":[2,"value"]}},
                      "value":{"opcode":"argument_reporter_string_number","fields":{"VALUE":["local value",null]}}
                    }}
                    """.replace("\"isglobal\":\"%s\"", "\"isglobal\":\"" + globalCall + "\"");
                    String targets = callerFirst ? caller + "," + library : library + "," + caller;
                    Sb3Project project = Sb3Project.load(zip("{\"targets\":[" + targets + "]}"));
                    Vm vm = new Vm(project);
                    vm.greenFlag();
                    vm.step(0);
                    var callerTarget = project.targets.get(callerFirst ? 0 : 1);
                    var libraryTarget = project.targets.get(callerFirst ? 1 : 0);
                    String scenario = "globalCall=" + globalCall + ", callerFirst=" + callerFirst
                        + ", globalDefinition=" + globalDefinition;
                    assertEquals(globalCall && !callerFirst ? 17 : 29, callerTarget.x, 0.001, scenario);
                    assertEquals(0, libraryTarget.x, 0.001, scenario);
                    assertTrue(vm.unsupportedOpcodes.isEmpty(), scenario);
                }
            }
        }
    }

    @Test void warpUntilCompletesInOneTickAndExplicitWaitStillYields() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","next":"hide","mutation":{"proccode":"until"}},
          "def":{"opcode":"procedures_definition","next":"until","inputs":{"custom_block":[1,"proto"]}},
          "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"until","warp":true}},
          "until":{"opcode":"control_repeat_until","next":"wait","inputs":{"CONDITION":[2,"done"],"SUBSTACK":[2,"move"]}},
          "move":{"opcode":"motion_changexby","inputs":{"DX":[1,[4,"1"]]}},
          "done":{"opcode":"operator_gt","inputs":{"OPERAND1":[2,"x"],"OPERAND2":[1,[4,"2"]]}},
          "x":{"opcode":"motion_xposition"},
          "wait":{"opcode":"control_wait_until","inputs":{"CONDITION":[2,"key"]}},
          "key":{"opcode":"sensing_keypressed","inputs":{"KEY_OPTION":[1,[10,"space"]]}},
          "hide":{"opcode":"looks_hide"}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(3, project.targets.get(0).x, 0.001);
        assertTrue(project.targets.get(0).visible);
        vm.step(0);
        assertTrue(project.targets.get(0).visible);
        vm.keyDown("space");
        vm.step(0);
        assertFalse(project.targets.get(0).visible);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void unsupportedProcedureVariantsAreDiagnosedWithoutExecutingBody() throws Exception {
        for (String mutation : new String[]{"\"async\":true", "\"isreporter\":true", "\"returntype\":\"string\""}) {
            Sb3Project project = Sb3Project.load(zip("""
            {"targets":[{"blocks":{
              "hat":{"opcode":"event_whenflagclicked","next":"call"},
              "call":{"opcode":"procedures_call","next":"reporter","mutation":{"proccode":"unsupported"}},
              "def":{"opcode":"procedures_definition","next":"hide","inputs":{"custom_block":[1,"proto"]}},
              "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"unsupported",MUTATION}},
              "hide":{"opcode":"looks_hide"},
              "reporter":{"opcode":"motion_setx","inputs":{"X":[2,"value"]}},
              "value":{"opcode":"procedures_call_with_return","mutation":{"proccode":"unsupported"}}
            }}]}
            """.replace("MUTATION", mutation)));
            Vm vm = new Vm(project);
            vm.greenFlag();
            vm.step(0);
            assertTrue(project.targets.get(0).visible);
            assertEquals(java.util.Set.of("procedures_call_unsupported_mutation", "procedures_call_with_return"),
                vm.unsupportedOpcodes);
        }
    }

    @Test void warpRecursionRetainsStackLimitAndOtherScriptsRun() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","mutation":{"proccode":"recursive"}},
          "def":{"opcode":"procedures_definition","next":"call","inputs":{"custom_block":[1,"proto"]}},
          "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"recursive","warp":"true"}},
          "otherHat":{"opcode":"event_whenflagclicked","next":"hide"},
          "hide":{"opcode":"looks_hide"}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertTrue(vm.unsupportedOpcodes.contains("runtime_stack_limit"));
        assertFalse(project.targets.get(0).visible);
    }

    @Test void warpInfiniteLoopRetainsTimeBudgetAndResumesNextTick() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","mutation":{"proccode":"loop"}},
          "def":{"opcode":"procedures_definition","next":"loop","inputs":{"custom_block":[1,"proto"]}},
          "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"loop","warp":true}},
          "loop":{"opcode":"control_forever","inputs":{"SUBSTACK":[2,"move"]}},
          "move":{"opcode":"motion_changexby","inputs":{"DX":[1,[4,"1"]]}},
          "otherHat":{"opcode":"event_whenflagclicked","next":"hide"},
          "hide":{"opcode":"looks_hide"}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        float first = project.targets.get(0).x;
        // 对齐 Gandi Sequencer.WARP_TIME（500ms）：warp 不再受旧 opcode 固定上限截断，
        // 但仍会在时间上限处让出并在下一 tick 继续。
        assertTrue(first > 1000);
        assertFalse(project.targets.get(0).visible);
        vm.step(0);
        assertTrue(project.targets.get(0).x > first);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void warpCompletesWorkBeyondOldFixedBudgetWithinOneTick() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","mutation":{"proccode":"big"}},
          "def":{"opcode":"procedures_definition","next":"loop","inputs":{"custom_block":[1,"proto"]}},
          "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"big","warp":true}},
          "loop":{"opcode":"control_repeat","inputs":{"TIMES":[1,[6,"150000"]],"SUBSTACK":[2,"move"]}},
          "move":{"opcode":"motion_changexby","inputs":{"DX":[1,[4,"1"]]}},
          "otherHat":{"opcode":"event_whenflagclicked","next":"hide"},
          "hide":{"opcode":"looks_hide"}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        // 旧固定 200000 opcode 预算会在中途截断；时间预算内应完成全部 150000 次迭代。
        assertEquals(150000, project.targets.get(0).x, 0.001);
        assertFalse(project.targets.get(0).visible);
        assertTrue(vm.unsupportedOpcodes.isEmpty(), vm.unsupportedOpcodes.toString());
    }

    @Test void warpProcedureCompletesLargeFiniteLoopWithinOneTick() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"call"},
          "call":{"opcode":"procedures_call","mutation":{"proccode":"big"}},
          "def":{"opcode":"procedures_definition","next":"loop","inputs":{"custom_block":[1,"proto"]}},
          "proto":{"opcode":"procedures_prototype","mutation":{"proccode":"big","warp":true}},
          "loop":{"opcode":"control_repeat","inputs":{"TIMES":[1,[6,"30000"]],"SUBSTACK":[2,"move"]}},
          "move":{"opcode":"motion_changexby","inputs":{"DX":[1,[4,"1"]]}},
          "otherHat":{"opcode":"event_whenflagclicked","next":"hide"},
          "hide":{"opcode":"looks_hide"}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(30000, project.targets.get(0).x, 0.001);
        assertFalse(project.targets.get(0).visible);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void broadcastAndWaitBlocksUntilStartedScriptsFinish() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"bw"},
          "bw":{"opcode":"event_broadcastandwait","next":"hide",
                "inputs":{"BROADCAST_INPUT":[1,[11,"go","msg-id"]]}},
          "hide":{"opcode":"looks_hide"},
          "receiver":{"opcode":"event_whenbroadcastreceived","next":"wait",
                      "fields":{"BROADCAST_OPTION":["go","msg-id"]}},
          "wait":{"opcode":"control_wait","next":"move","inputs":{"DURATION":[1,[4,"1"]]}},
          "move":{"opcode":"motion_changexby","inputs":{"DX":[1,[4,"7"]]}}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertTrue(project.targets.get(0).visible, "广播并等待应阻塞到子脚本完成");
        assertEquals(0, project.targets.get(0).x, 0.001);
        vm.step(1.0f);
        assertEquals(7, project.targets.get(0).x, 0.001);
        assertTrue(project.targets.get(0).visible);
        // 子脚本移动请求重绘，按 Gandi redrawRequested 本步收束，父线程在下一逻辑步继续。
        vm.step(0);
        assertFalse(project.targets.get(0).visible, "子脚本等待结束后应继续执行隐藏");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void broadcastAndWaitWithNoReceiverContinuesImmediately() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"bw"},
          "bw":{"opcode":"event_broadcastandwait","next":"hide",
                "inputs":{"BROADCAST_INPUT":[1,[11,"nobody","msg-id"]]}},
          "hide":{"opcode":"looks_hide"}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertFalse(project.targets.get(0).visible);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void timerAndGlideFollowStepClock() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"costumes":[{"name":"a","assetId":"a","dataFormat":"svg"}],"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"glide"},
          "glide":{"opcode":"motion_glidesecstoxy","next":"save","inputs":{"SECS":[1,[4,"2"]],"X":[1,[4,"100"]],"Y":[1,[4,"50"]]}},
          "save":{"opcode":"data_setvariableto","inputs":{"VALUE":[2,"elapsed"]},"fields":{"VARIABLE":["t","t-id"]}},
          "elapsed":{"opcode":"sensing_timer"}
        },"variables":{"t-id":["t",0]}}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        var sprite = project.targets.get(0);
        vm.step(1.0f);
        assertEquals(50, sprite.x, 0.001);
        assertEquals(25, sprite.y, 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
        vm.step(1.0f);
        assertEquals(100, sprite.x, 0.001);
        assertEquals(50, sprite.y, 0.001);
        assertEquals(2.0, ((Number) sprite.variables.get("t-id").value).doubleValue(), 0.001);
    }

    @Test void backdropSwitchTriggersHatAndReportsName() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"isStage":true,"costumes":[{"name":"a","assetId":"a","dataFormat":"svg"},
          {"name":"b","assetId":"b","dataFormat":"svg"}],"blocks":{
          "stageHat":{"opcode":"event_whenflagclicked","next":"switch"},
          "switch":{"opcode":"looks_nextbackdrop"}
        }},{"name":"s","isStage":false,"visible":true,"blocks":{
          "bgHat":{"opcode":"event_whenbackdropswitchesto","next":"hide",
                   "fields":{"BACKDROP":["b",null]}},
          "hide":{"opcode":"looks_hide"}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(1, project.targets.get(0).currentCostume);
        assertFalse(project.targets.get(1).visible, "切换背景应触发对应名字的背景切换帽");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void clonesInheritStateOwnVariablesAndStartCloneHats() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,"x":10,"y":20,"layerOrder":2,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "variables":{"vid":["v",1]},
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"setv"},
            "setv":{"opcode":"data_setvariableto","next":"clone",
                    "inputs":{"VALUE":[1,[4,"2"]]},"fields":{"VARIABLE":["v","vid"]}},
            "clone":{"opcode":"control_create_clone_of","next":"setv3",
                     "inputs":{"CLONE_OPTION":[1,"menu"]}},
            "menu":{"opcode":"control_create_clone_of_menu","fields":{"CLONE_OPTION":["_myself_",null]}},
            "setv3":{"opcode":"data_setvariableto","next":null,
                     "inputs":{"VALUE":[1,[4,"3"]]},"fields":{"VARIABLE":["v","vid"]}},
            "cloneHat":{"opcode":"control_start_as_clone","next":"moveByV"},
            "moveByV":{"opcode":"motion_changexby","inputs":{"DX":[2,"vrep"]}},
            "vrep":{"opcode":"data_variable","fields":{"VARIABLE":["v","vid"]}}
          }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        assertEquals(2, project.targets.size(), "应创建一个克隆");
        var clone = project.targets.get(1);
        assertTrue(!clone.isOriginal);
        assertTrue(clone.visible && clone.y == 20, "克隆继承本体状态（克隆帽已把 x 移到 12）");
        assertEquals(3, ((Number) sprite.variables.get("vid").value).doubleValue(), 0.001);
        assertEquals(2, ((Number) clone.variables.get("vid").value).doubleValue(), 0.001,
            "克隆的局部变量是创建时刻的独立副本");
        assertEquals(12, clone.x, 0.001, "克隆帽脚本用克隆自己的变量移动");
        assertEquals(10, sprite.x, 0.001, "本体不受克隆帽影响");
        assertEquals(2, clone.layerOrder, "克隆贴在本体原层序");
        assertEquals(3, sprite.layerOrder, "本体上移一层");
        vm.greenFlag();
        assertEquals(1, project.targets.size(), "绿旗应清除全部克隆");
        assertEquals(10, project.targets.get(0).x, 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void deleteCloneStopsItsThreadsAndStageIgnoresCloneLimit() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,"x":0,"y":0,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"spawn"},
            "spawn":{"opcode":"control_create_clone_of","next":"deleteSelf",
                     "inputs":{"CLONE_OPTION":[1,"menu"]}},
            "menu":{"opcode":"control_create_clone_of_menu","fields":{"CLONE_OPTION":["_myself_",null]}},
            "deleteSelf":{"opcode":"control_delete_this_clone"},
            "cloneHat":{"opcode":"control_start_as_clone","next":"grow"},
            "grow":{"opcode":"motion_changexby","next":"gone","inputs":{"DX":[1,[4,"5"]]}},
            "gone":{"opcode":"control_delete_this_clone"}
          }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(1, project.targets.size(), "克隆已自删");
        assertEquals(0, project.targets.get(0).x, 0.001, "本体执行删除克隆积木无效");
        // 克隆帽移动请求重绘后本步收束，克隆线程与自删在下一逻辑步完成。
        vm.step(0);
        assertEquals(1, project.targets.size());
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void cloneCreationStopsAtGandiLimit() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":false,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"loop"},
            "loop":{"opcode":"control_repeat","next":null,
                    "inputs":{"TIMES":[1,[6,"310"]],"SUBSTACK":[2,"spawn"]}},
            "spawn":{"opcode":"control_create_clone_of","inputs":{"CLONE_OPTION":[1,"menu"]}},
            "menu":{"opcode":"control_create_clone_of_menu","fields":{"CLONE_OPTION":["_myself_",null]}}
          }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertEquals(301, project.targets.size(), "对齐 Gandi MAX_CLONES=300：本体 + 300 克隆");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void listBlocksFollowGandiSemantics() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "lists":{"lid":["l",["a","b"]]},
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"step1"},
            "step1":{"opcode":"data_addtolist","next":"step2",
                     "inputs":{"ITEM":[1,[10,"c"]]},"fields":{"LIST":["l","lid"]}},
            "step2":{"opcode":"data_insertatlist","next":"step3",
                     "inputs":{"INDEX":[1,[4,"1"]],"ITEM":[1,[10,"z"]]},"fields":{"LIST":["l","lid"]}},
            "step3":{"opcode":"data_replaceitemoflist","next":"step4",
                     "inputs":{"INDEX":[1,[4,"3"]],"ITEM":[1,[10,"B"]]},"fields":{"LIST":["l","lid"]}},
            "step4":{"opcode":"data_deleteoflist","next":"step5",
                     "inputs":{"INDEX":[1,[10,"all"]]},"fields":{"LIST":["l","lid"]}},
            "step5":{"opcode":"data_addtolist","next":"step6",
                     "inputs":{"ITEM":[1,[4,"123"]]},"fields":{"LIST":["l","lid"]}},
            "step6":{"opcode":"data_addtolist","next":"step7",
                     "inputs":{"ITEM":[1,[10,"123"]]},"fields":{"LIST":["l","lid"]}},
            "step7":{"opcode":"data_setvariableto","next":null,
                     "inputs":{"VALUE":[2,"report"]},"fields":{"VARIABLE":["r","rid"]}},
            "item":{"opcode":"data_itemoflist","inputs":{"INDEX":[1,[4,"1"]]},"fields":{"LIST":["l","lid"]}},
            "num":{"opcode":"data_itemnumoflist","inputs":{"ITEM":[1,[4,"123"]]},"fields":{"LIST":["l","lid"]}},
            "contains":{"opcode":"data_listcontainsitem","inputs":{"ITEM":[1,[10,"x"]]},"fields":{"LIST":["l","lid"]}},
            "len":{"opcode":"data_lengthoflist","fields":{"LIST":["l","lid"]}},
            "report":{"opcode":"operator_join","inputs":{"STRING1":[2,"item"],"STRING2":[2,"num"]}}
          },
          "variables":{"rid":["r",""]}
        }]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        var list = sprite.lists.get("lid");
        // 步骤 1-3 后 [z, a, B, c]，步骤 4 清空，步骤 5-6 加入数字 123 与字符串 "123"。
        assertEquals(2, list.value.size());
        assertEquals(123, ((Number) list.value.get(0)).doubleValue(), 0.001);
        assertEquals("123", list.value.get(1));
        // r = join(第 1 项, 第几项 123) = join(123, 1) = "1231"；Scratch 比较认为 123 与 "123" 相等。
        assertEquals("1231", sprite.variables.get("rid").value);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void listContentsJoinsLikeGandi() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "lists":{"lid":["l",["h","e","l","l","o"]],"lid2":["l2",["hello","world"]]},
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"join"},
            "join":{"opcode":"data_setvariableto","next":null,
                    "inputs":{"VALUE":[2,"single"]},"fields":{"VARIABLE":["r","rid"]}},
            "single":{"opcode":"data_listcontents","fields":{"LIST":["l","lid"]}},
            "other":{"opcode":"data_listcontents","fields":{"LIST":["l2","lid2"]}}
          },
          "variables":{"rid":["r",""]}
        }]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        assertEquals("hello", sprite.variables.get("rid").value, "全单字符列表无分隔连接");
        var lists = sprite.lists;
        assertEquals("hello world", Vm.listContents(lists.get("lid2")), "普通列表空格连接");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void graphicEffectsToggleShaderPipeline() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{"dummy":{"opcode":"looks_hide"}}}]}
        """));
        var target = project.targets.get(0);
        assertFalse(io.github.janedi.render.StageRenderer.hasGraphicEffects(target), "无特效走默认管线");
        target.whirl = 50;
        assertTrue(io.github.janedi.render.StageRenderer.hasGraphicEffects(target));
        target.whirl = 0;
        target.brightness = -60;
        assertTrue(io.github.janedi.render.StageRenderer.hasGraphicEffects(target));
        target.brightness = 0;
        assertFalse(io.github.janedi.render.StageRenderer.hasGraphicEffects(target));
        target.ghost = 50;
        assertFalse(io.github.janedi.render.StageRenderer.hasGraphicEffects(target),
            "ghost 单独走顶点色 alpha，不触发 shader 切换");
    }

    @Test void interpolationSnapshotFeedsRenderLerp() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,"x":0,"y":0,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"},
                      {"name":"c2","assetId":"c2","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"move"},
            "move":{"opcode":"motion_movesteps","inputs":{"STEPS":[1,[4,"10"]]}}
          }}]}
        """));
        Vm vm = new Vm(project);
        vm.setInterpolation(true);
        vm.greenFlag();
        var sprite = project.targets.get(0);
        sprite.x = 0;
        vm.step(0);
        // 快照记录步初位置：步前 x=0，步后角色移动到 10。
        assertEquals(0, sprite.prevX, 0.001);
        assertEquals(10, sprite.x, 0.001);
        assertEquals(0, sprite.prevY, 0.001);
        // 插值函数按 Gandi 语义：方向 90→100 按向量加权，45 处取中点。
        double mid = io.github.janedi.render.StageRenderer.interpolateDirection(90, 100, 0.5);
        assertEquals(95, mid, 0.01);
        // 两端都是 90 度整数角不插值。
        assertEquals(180, io.github.janedi.render.StageRenderer.interpolateDirection(90, 180, 0.5), 0.001);
        // 特效变化达到阈值（>=）视为瞬变；未达阈值按帧内进度插值。
        assertEquals(80, io.github.janedi.render.StageRenderer.interpolateEffect(0, 80, 50, 0.5), 0.001);
        assertEquals(20, io.github.janedi.render.StageRenderer.interpolateEffect(0, 40, 50, 0.5), 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void listMonitorBindsAndTracksRevision() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "lists":{"lid":["l",[]]},
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"add"},
            "add":{"opcode":"data_addtolist","inputs":{"ITEM":[1,[10,"x"]]},"fields":{"LIST":["l","lid"]}}
          }}],
        "monitors":[{"id":"m","mode":"list","opcode":"data_listcontents","visible":true,
          "x":5,"y":5,"params":{"LIST":"l","list":"lid"},"spriteName":"s","width":0,"height":0,
          "sliderMin":0,"sliderMax":100,"isDiscrete":true}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        var monitor = project.monitors.get(0);
        var list = project.targets.get(0).lists.get("lid");
        assertTrue(monitor.list == list, "列表监视器应绑定到目标列表");
        long before = list.revision;
        vm.step(0);
        assertEquals(1, list.value.size());
        assertTrue(list.revision > before, "列表修改应推进版本号供监视器重绘");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void edgeHatsFireOnceOnRisingCondition() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "edge":{"opcode":"event_whentrue","next":"move","inputs":{"CONDITION":[2,"cond"]}},
            "cond":{"opcode":"sensing_keypressed","inputs":{"KEY_OPTION":[1,[10,"space"]]}},
            "move":{"opcode":"motion_changexby","next":null,"inputs":{"DX":[1,[4,"1"]]}},
            "greater":{"opcode":"event_whengreaterthan","next":"move2",
                       "fields":{"WHENGREATERTHANMENU":["timer",null]},
                       "inputs":{"VALUE":[1,[4,"0.1"]]}},
            "move2":{"opcode":"motion_changeyby","next":null,"inputs":{"DY":[1,[4,"2"]]}}
          }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        assertEquals(0, sprite.x, 0.001);
        // 按住不放：假→真触发一次，条件保持为真不再触发。
        vm.keyDown("space");
        vm.step(0.2f);
        assertEquals(1, sprite.x, 0.001, "条件首次为真应触发");
        assertEquals(2, sprite.y, 0.001, "计时器大于 0.1 应触发");
        vm.step(0.2f);
        assertEquals(1, sprite.x, 0.001, "条件保持为真不得重复触发");
        vm.step(0.2f);
        assertEquals(1, sprite.x, 0.001);
        vm.keyUp("space");
        vm.step(0.2f);
        assertEquals(1, sprite.x, 0.001);
        vm.keyDown("space");
        vm.step(0.2f);
        assertEquals(2, sprite.x, 0.001, "假→真的新边沿再次触发");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void ifOnEdgeBounceFlipsDirectionAtStageEdge() throws Exception {
        java.awt.image.BufferedImage image =
            new java.awt.image.BufferedImage(100, 100, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        java.awt.image.BufferedImage opaque = new java.awt.image.BufferedImage(
            100, 100, java.awt.image.BufferedImage.TYPE_INT_RGB);
        opaque.createGraphics().fillRect(0, 0, 100, 100);
        java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(opaque, "png", png);
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,"x":228,"y":0,"direction":90,
          "costumes":[{"name":"c1","assetId":"asset","md5ext":"asset.png","dataFormat":"png",
                       "rotationCenterX":50,"rotationCenterY":50,"bitmapResolution":1}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"loop"},
            "loop":{"opcode":"control_forever","next":null,"inputs":{"SUBSTACK":[2,"bounce"]}},
            "bounce":{"opcode":"motion_ifonedgebounce","next":"walk"},
            "walk":{"opcode":"motion_movesteps","inputs":{"STEPS":[1,[4,"8"]]}}
          }}]}
        """, png.toByteArray()));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        // 100px 宽不透明造型在 x=228 已越过右缘（480/2 - 50 = 190）：反弹后方向应指向左。
        assertTrue(sprite.direction < 90, "direction=" + sprite.direction);
        assertTrue(sprite.x <= 240, "x=" + sprite.x);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void layerAndMonitorVisibilityBlocksWork() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"isStage":true,"name":"Stage",
          "costumes":[{"name":"bg","assetId":"bg","dataFormat":"svg"}],"blocks":{}},
         {"name":"A","isStage":false,"visible":true,"layerOrder":1,
          "costumes":[{"name":"c","assetId":"c","dataFormat":"svg"}],
          "blocks":{"hat":{"opcode":"event_whenflagclicked","next":"hidev"},
                    "hidev":{"opcode":"data_hidevariable","next":null,"fields":{"VARIABLE":["score","vid"]}}},
          "variables":{"vid":["score","5"]}},
         {"name":"B","isStage":false,"visible":true,"layerOrder":2,
          "costumes":[{"name":"c","assetId":"c","dataFormat":"svg"}],
          "blocks":{"hat":{"opcode":"event_whenflagclicked","next":"tolayer"},
                    "tolayer":{"opcode":"looks_gotolayer","next":null,
                               "fields":{"LAYER_NAME":["back",null]}}}}],
        "monitors":[{"id":"vid","mode":"default","opcode":"data_variable","visible":true,
          "x":5,"y":5,"params":{"VARIABLE":"score"},"spriteName":null,
          "width":0,"height":0,"sliderMin":0,"sliderMax":100,"isDiscrete":true}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var a = project.targets.get(1);
        var b = project.targets.get(2);
        assertEquals(1, b.layerOrder, "回到最底层");
        assertEquals(2, a.layerOrder);
        assertFalse(project.monitors.get(0).visible, "A 隐藏变量监视器");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void soundBlocksParseAndRunHeadless() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "sounds":[{"name":"meow","assetId":"meow","md5ext":"meow.wav","dataFormat":"wav",
                     "rate":22050,"sampleCount":44100}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"vol"},
            "vol":{"opcode":"sound_setvolumeto","next":"play","inputs":{"VOLUME":[1,[4,"40"]]}},
            "play":{"opcode":"sound_playuntildone","next":"louder","inputs":{"SOUND_MENU":[1,"menu"]}},
            "menu":{"opcode":"sound_sounds_menu","fields":{"SOUND_MENU":["meow",null]}},
            "louder":{"opcode":"sound_changevolumeby","next":"check","inputs":{"VOLUME":[1,[4,"30"]]}},
            "check":{"opcode":"data_setvariableto","next":null,
                     "inputs":{"VALUE":[2,"volrep"]},"fields":{"VARIABLE":["r","rid"]}},
            "volrep":{"opcode":"sound_volume"}
          },
          "variables":{"rid":["r",""]}}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        var sprite = project.targets.get(0);
        assertEquals(1, sprite.sounds.size());
        assertEquals(2000, sprite.sounds.get(0).durationMs(), "44100 采样 / 22050Hz = 2 秒");
        // headless 无音频后端：播放失败时 playuntildone 不等待，本步直接走完。
        vm.step(0);
        assertEquals(70, sprite.volume, 0.001, "音量 40+30 且 clamp 0..100");
        assertEquals(70, ((Number) sprite.variables.get("rid").value).doubleValue(), 0.001);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void askAndWaitSuspendsUntilSubmittedAnswer() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"ask"},
            "ask":{"opcode":"sensing_askandwait","next":"save","inputs":{"QUESTION":[1,[10,"名字?"]]}},
            "save":{"opcode":"data_setvariableto","next":null,
                    "inputs":{"VALUE":[2,"ans"]},"fields":{"VARIABLE":["r","rid"]}},
            "ans":{"opcode":"sensing_answer"}
          },
          "variables":{"rid":["r",""]}}]}
        """));
        Vm vm = new Vm(project);
        java.util.List<String> asked = new java.util.ArrayList<>();
        vm.setAnswerListener((question, asker) -> asked.add(question));
        vm.greenFlag();
        var sprite = project.targets.get(0);
        vm.step(0);
        assertTrue(vm.questionActive(), "提问激活后脚本挂起");
        assertEquals(1, asked.size());
        assertEquals("名字?", asked.get(0));
        assertTrue(vm.questionAsker() == sprite);
        vm.typeIntoAnswer("javedi");
        vm.submitAnswer();
        assertFalse(vm.questionActive());
        // 本步内提交后挂起线程在下一轮继续执行 save。
        vm.step(0);
        assertEquals("javedi", vm.answer());
        assertEquals("javedi", sprite.variables.get("rid").value);
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void askAndWaitReturnsImmediatelyWithoutListener() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"ask"},
            "ask":{"opcode":"sensing_askandwait","next":"hide","inputs":{"QUESTION":[1,[10,"在吗?"]]}},
            "hide":{"opcode":"looks_hide"}
          }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertFalse(vm.questionActive(), "无监听器时不挂起");
        assertFalse(project.targets.get(0).visible, "askAndWait 立即返回后继续执行");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void soundEnhancementsReportDurationAndPlayState() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "sounds":[{"name":"meow","assetId":"meow","md5ext":"meow.wav","dataFormat":"wav",
                     "rate":22050,"sampleCount":44100}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"from"},
            "from":{"opcode":"sound_playfrom","next":"check","inputs":{"SOUND_MENU":[1,"menu"],"SECONDS":[1,[4,"0.5"]]}},
            "menu":{"opcode":"sound_sounds_menu","fields":{"SOUND_MENU":["meow",null]}},
            "check":{"opcode":"data_setvariableto","next":null,
                     "inputs":{"VALUE":[2,"dur"]},"fields":{"VARIABLE":["r","rid"]}},
            "dur":{"opcode":"sound_duration","inputs":{"SOUND_MENU":[1,"menu"]}}
          },
          "variables":{"rid":["r",""]}}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        assertEquals(2.0, ((Number) sprite.variables.get("rid").value).doubleValue(), 0.001,
            "sound_duration = 采样数/采样率");
        assertFalse(vm.soundPlayer.isPlaying(sprite, "meow"), "headless 无音频时无播放状态");
        assertFalse(vm.soundPlayer.isPlaying(sprite, "_all_"));
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void bubblesAndSensingUtilitiesWork() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"say"},
            "say":{"opcode":"looks_sayforsecs","next":"clear",
                   "inputs":{"MESSAGE":[1,[10,"你好"]],"SECS":[1,[4,"0.5"]]}},
            "clear":{"opcode":"looks_say","next":"point",
                     "inputs":{"MESSAGE":[1,[10,""]]}},
            "point":{"opcode":"motion_pointtowards","next":"think",
                     "inputs":{"TOWARDS":[1,"menu"]}},
            "menu":{"opcode":"motion_pointtowards_menu","fields":{"TOWARDS":["_mouse_",null]}},
            "think":{"opcode":"looks_think","next":"check","inputs":{"MESSAGE":[1,[10,"嗯…"]]}},
            "check":{"opcode":"data_setvariableto","next":null,
                     "inputs":{"VALUE":[2,"day"]},"fields":{"VARIABLE":["r","rid"]}},
            "day":{"opcode":"sensing_dayssince2000"}
          },
          "variables":{"rid":["r",""]}}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        assertTrue("你好".equals(sprite.sayText) && !sprite.sayThink, "sayforsecs 显示说话气泡");
        vm.step(0.5f);
        vm.step(0.5f);
        double days = ((Number) sprite.variables.get("rid").value).doubleValue();
        assertTrue(days > 9000 && days < 20000, "dayssince2000 返回 2000 年至今的天数: " + days);
        vm.step(0);
        assertEquals("嗯…", sprite.sayText);
        assertTrue(sprite.sayThink, "think 使用思考样式");
        assertTrue(sprite.direction >= -180 && sprite.direction <= 180, "pointtowards _random_ 方向在范围内");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void colorSensingFallsBackToFalseWithoutProbe() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "variables":{"rid":["r",""]},
          "blocks":{"hat":{"opcode":"event_whenflagclicked","next":"check"},
            "check":{"opcode":"data_setvariableto","next":null,
                     "inputs":{"VALUE":[2,"touch"]},"fields":{"VARIABLE":["r","rid"]}},
            "touch":{"opcode":"sensing_touchingcolor","inputs":{"COLOR":[1,[9,"#ff0000"]]}}}
          }]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        assertFalse((Boolean) project.targets.get(0).variables.get("rid").value,
            "headless 无帧缓冲探针时颜色碰撞恒 false");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void stretchBlocksScaleRenderedSizePerAxis() throws Exception {
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"name":"s","isStage":false,"visible":true,"size":100,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"set"},
            "set":{"opcode":"looks_setstretch","next":"checkX",
                   "inputs":{"X":[1,[4,"150"]],"Y":[1,[4,"60"]]}},
            "checkX":{"opcode":"data_setvariableto","next":"change",
                      "inputs":{"VALUE":[2,"stx"]},"fields":{"VARIABLE":["r","rid"]}},
            "stx":{"opcode":"looks_stretch","inputs":{"AXIS":[1,"ax"]}},
            "ax":{"opcode":"looks_stretch_menu","fields":{"AXIS":["x",null]}},
            "change":{"opcode":"looks_changestretchy","next":null,"inputs":{"DY":[1,[4,"40"]]}}
          },
          "variables":{"rid":["r",""]}}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(0);
        assertEquals(150, sprite.stretchX, 0.001);
        assertEquals(150, ((Number) sprite.variables.get("rid").value).doubleValue(), 0.001, "stretch x 报告器");
        vm.step(0);
        assertEquals(100, sprite.stretchY, 0.001, "changestretchy 从 60 加 40");
        // 渲染 scale = 大小 × 拉伸 / 10000。
        var state = io.github.janedi.render.StageRenderer.stateOf(sprite, 100.0, 100.0, 1.0);
        assertEquals(1.5, state.scaleX(), 0.001, "100% × 150% = 1.5 倍");
        assertEquals(1.0, state.scaleY(), 0.001, "100% × 100% = 1 倍");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void jsExtensionFromSb3RunsDirectly() throws Exception {
        // 对齐 examples/java-blocks/editor-extension.js 的作品级 JS 扩展：
        // data URL 存在 extensionURLs，GraalJS 直接执行，无需任何 Java 移植。
        String js = """
            (function (Scratch) {
                'use strict';
                class ExampleExtension {
                    getInfo () {
                        return {
                            id: 'example',
                            name: 'Java 示例',
                            blocks: [
                                {
                                    opcode: 'double',
                                    blockType: Scratch.BlockType.REPORTER,
                                    text: '[VALUE] 的两倍',
                                    arguments: {VALUE: {type: Scratch.ArgumentType.NUMBER, defaultValue: 21}}
                                },
                                {
                                    opcode: 'move',
                                    blockType: Scratch.BlockType.COMMAND,
                                    text: 'x 坐标增加 [DX]',
                                    arguments: {DX: {type: Scratch.ArgumentType.NUMBER, defaultValue: 5}}
                                },
                                {
                                    opcode: 'wait',
                                    blockType: Scratch.BlockType.COMMAND,
                                    text: '等待 [SECONDS] 秒',
                                    arguments: {SECONDS: {type: Scratch.ArgumentType.NUMBER, defaultValue: 0}}
                                }
                            ]
                        };
                    }
                    double (args) {
                        return Scratch.Cast.toNumber(args.VALUE) * 2;
                    }
                    move (args, util) {
                        util.target.setXY(util.target.x + Scratch.Cast.toNumber(args.DX), util.target.y);
                    }
                    wait (args, util) {
                        if (util.stackTimerNeedsInit()) {
                            util.startStackTimer(Math.max(0, Scratch.Cast.toNumber(args.SECONDS)) * 1000);
                            util.yield();
                        } else if (!util.stackTimerFinished()) {
                            util.yield();
                        }
                    }
                }
                Scratch.extensions.register(new ExampleExtension());
            })(Scratch);
            """;
        String dataUrl = "data:text/javascript,"
            + java.net.URLEncoder.encode(js, java.nio.charset.StandardCharsets.UTF_8);
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"isStage":true,"name":"Stage","blocks":{}},
         {"name":"s","isStage":false,"visible":true,
          "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"move"},
            "move":{"opcode":"example_move","next":"wait","inputs":{"DX":[1,[4,"47"]]}},
            "wait":{"opcode":"example_wait","next":"check","inputs":{"SECONDS":[1,[4,"0.3"]]}},
            "check":{"opcode":"data_setvariableto","next":null,
                     "inputs":{"VALUE":[2,"dbl"]},"fields":{"VARIABLE":["r","rid"]}},
            "dbl":{"opcode":"example_double","inputs":{"VALUE":[1,[4,"21"]]}}
          },
          "variables":{"rid":["r",""]}}],
        "extensions":["example"],
        "extensionURLs":{"example":"DATAURL"}}
        """.replace("DATAURL", dataUrl)));
        assertEquals(1, project.extensionSources.size(), "JS 扩展源码已从 data URL 解码");
        Vm vm = new Vm(project);
        vm.greenFlag();
        var sprite = project.targets.get(1);
        // move(47) → wait(0.3s) → check：JS 命令让出语义与原生块一致。
        vm.step(0);
        System.err.println("DBG jsExt unsupported=" + vm.unsupportedOpcodes);
        System.err.println("DBG x=" + sprite.x);
        assertEquals(47, sprite.x, 0.001, "JS 扩展 move 命令执行");
        vm.step(0.3f);
        vm.step(0.3f);
        assertEquals(47, sprite.x, 0.001);
        assertEquals(42, ((Number) sprite.variables.get("rid").value).doubleValue(), 0.001,
            "JS 扩展 reporter 返回 21×2");
        assertFalse(vm.unsupportedOpcodes.contains("example_move"), "JS 扩展块不再算 unsupported");
        assertFalse(vm.unsupportedOpcodes.contains("example_double"));
        assertFalse(vm.unsupportedOpcodes.contains("example_wait"));
    }

    @Test void gandiTilemapQueriesMatchGandiSemantics() throws Exception {
        // 复刻秋夜水镇2 的瓦片地图结构：Stage.gandi.tilemap + 地图角色 + 主角查询。
        // tags：自定义「水」；tileset：1 号实心、2 号带「水」标签、3 号名叫石板。
        // 地图 4x4 格、tile 32；地图角色 (0,0) size=100 direction=90。
        // DATA1（石板层 collide=true）：格(0,3)=瓦片1（实心）。
        // DATA2（装饰层 collide=true）：格(0,3)=瓦片3（石板）、格(1,1)=瓦片2（水）。
        String json = "{\"targets\": [{\"isStage\": true, \"name\": \"Stage\", \"blocks\": {}, \"gandi\": {\"tilemap\": {\"v\": 2, \"tags\": [{\"id\": \"tag-water\", \"name\": \"水\"}], \"tilesets\": [{\"id\": \"ts1\", \"name\": \"秋夜\", \"costumeId\": \"\", \"costumeName\": \"瓦片\", \"tileWidth\": 32, \"tileHeight\": 32, \"tiles\": {\"1\": {\"collide\": \"solid\"}, \"2\": {\"tags\": [\"tag-water\"]}, \"3\": {\"name\": \"石板\"}}}], \"maps\": [{\"id\": \"m1\", \"name\": \"水镇\", \"tileWidth\": 32, \"tileHeight\": 32, \"cols\": 4, \"rows\": 4, \"tilesets\": [\"ts1\"], \"layers\": [{\"id\": \"L1\", \"name\": \"石板\", \"kind\": \"tiles\", \"collide\": true, \"data\": \"DATA1\"}, {\"id\": \"L2\", \"name\": \"装饰\", \"kind\": \"tiles\", \"collide\": true, \"data\": \"DATA2\"}]}]}}}, {\"name\": \"地图\", \"isStage\": false, \"visible\": true, \"x\": 0, \"y\": 0, \"size\": 100, \"direction\": 90, \"costumes\": [{\"name\": \"c\", \"assetId\": \"c\", \"dataFormat\": \"svg\"}], \"blocks\": {}}, {\"name\": \"主角\", \"isStage\": false, \"visible\": true, \"x\": 0, \"y\": 0, \"size\": 100, \"costumes\": [{\"name\": \"c2\", \"assetId\": \"c2\", \"dataFormat\": \"svg\"}], \"blocks\": {\"hat\": {\"opcode\": \"event_whenflagclicked\", \"next\": \"c2\"}, \"c0\": {\"opcode\": \"gandiTilemap_cellAt\", \"inputs\": {\"X\": [1, [4, \"-15\"]], \"Y\": [1, [4, \"31\"]]}, \"fields\": {\"AXIS\": \"col\"}}, \"c1\": {\"opcode\": \"gandiTilemap_cellAt\", \"inputs\": {\"X\": [1, [4, \"-15\"]], \"Y\": [1, [4, \"31\"]]}, \"fields\": {\"AXIS\": \"row\"}}, \"c2\": {\"opcode\": \"data_setvariableto\", \"next\": \"c3\", \"inputs\": {\"VALUE\": [3, \"c0\"]}, \"fields\": {\"VARIABLE\": [\"r\", \"rid\"]}}, \"col\": {\"opcode\": \"sensing_timer\"}, \"c3\": {\"opcode\": \"data_setvariableto\", \"next\": null, \"inputs\": {\"VALUE\": [3, \"c1\"]}, \"fields\": {\"VARIABLE\": [\"r\", \"rid2\"]}}, \"tag\": {\"opcode\": \"gandiTilemap_isTagAt\", \"inputs\": {\"X\": [1, [4, \"-15\"]], \"Y\": [1, [4, \"31\"]], \"TAG\": [1, \"tagMenu\"]}}, \"tagMenu\": {\"opcode\": \"gandiTilemap_menu_tags\", \"fields\": {\"tags\": \"_solid_\"}}}, \"variables\": {\"rid\": [\"r\", \"\"], \"rid2\": [\"r\", \"\"]}}]}";
        Sb3Project project = Sb3Project.load(zip(json));
        replaceAssetData(project, "DATA1",
            tileData(new int[][]{{0, 3, 1}}));
        replaceAssetData(project, "DATA2",
            tileData(new int[][]{{0, 3, 3}, {1, 1, 2}}));

        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(2);
        // 舞台 (-15, 31) → 地图坐标 (49, 33) → 格 (1, 1)。
        assertEquals(1.0, ((Number) sprite.variables.get("rid").value).doubleValue(), 0.001, "cellAt col");
        assertEquals(1.0, ((Number) sprite.variables.get("rid2").value).doubleValue(), 0.001, "cellAt row");
        // 脚本里的 isTagAt(-15, 31, _solid_)：格(1,1) 石板层空 → false。
        assertFalse((Boolean) evalReporter(vm, "主角", "gandiTilemap_isTagAt",
            java.util.Map.of("X", -15.0, "Y", 31.0, "TAG", "_solid_")), "空格非实心");
        assertTrue((Boolean) evalReporter(vm, "主角", "gandiTilemap_isTagAt",
            java.util.Map.of("X", -59.0, "Y", -46.0, "TAG", "_solid_")), "石板格实心");
        assertTrue((Boolean) evalReporter(vm, "主角", "gandiTilemap_isTagAt",
            java.util.Map.of("X", -16.0, "Y", 16.0, "TAG", "水")), "自定义标签按位命中");
        assertFalse((Boolean) evalReporter(vm, "主角", "gandiTilemap_isTagAt",
            java.util.Map.of("X", -59.0, "Y", -46.0, "TAG", "危险")), "未命中标签为假");
        // tileAt：有名报名字，无名报号，空格报空。
        assertEquals("1", evalReporter(vm, "主角", "gandiTilemap_tileAt",
            java.util.Map.of("LAYER", "石板", "COL", 0.0, "ROW", 3.0)));
        assertEquals("石板", evalReporter(vm, "主角", "gandiTilemap_tileAt",
            java.util.Map.of("LAYER", "装饰", "COL", 0.0, "ROW", 3.0)));
        assertEquals("2", evalReporter(vm, "主角", "gandiTilemap_tileAt",
            java.util.Map.of("LAYER", "装饰", "COL", 1.0, "ROW", 1.0)));
        assertEquals("", evalReporter(vm, "主角", "gandiTilemap_tileAt",
            java.util.Map.of("LAYER", "石板", "COL", 1.0, "ROW", 1.0)));
        assertEquals(1.0, (Double) evalReporter(vm, "主角", "gandiTilemap_tileCount",
            java.util.Map.of("LAYER", "石板", "TILE", "1")), 0.001, "tileCount");
        // cellPoint：格 (1,1) 中心 → 地图 (48,48) → 舞台 (-16,16)。
        assertEquals(-16.0, (Double) evalReporter(vm, "主角", "gandiTilemap_cellPoint",
            java.util.Map.of("COL", 1.0, "ROW", 1.0, "XY", "x")), 0.001, "cellPoint x");
        assertEquals(16.0, (Double) evalReporter(vm, "主角", "gandiTilemap_cellPoint",
            java.util.Map.of("COL", 1.0, "ROW", 1.0, "XY", "y")), 0.001, "cellPoint y");
        assertTrue(vm.unsupportedOpcodes.stream().noneMatch(op -> op.startsWith("gandiTilemap")),
            "tilemap 积木不再 unsupported");
    }

    /** 构造 TM 格子数据（小端，与 Gandi codec 一致）：单 chunk，placements 展开成 RLE。 */
    private static byte[] tileData(int[][] placements) {
        int[][] sorted = placements.clone();
        java.util.Arrays.sort(sorted, java.util.Comparator.comparingInt(p -> (p[0] & 31) + ((p[1] & 31) << 5)));
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int index = 0;
        int runs = sorted.length * 2 + 1;
        out.write(0x54);
        out.write(0x4D);
        out.write(1);
        writeLeInt(out, 1);
        writeLeShort(out, 0);
        writeLeShort(out, 0);
        writeLeShort(out, runs);
        for (int[] placement : sorted) {
            int targetIndex = (placement[0] & 31) + ((placement[1] & 31) << 5);
            if (targetIndex > index) {
                writeLeShort(out, targetIndex - index);
                writeLeInt(out, 0);
            }
            writeLeShort(out, 1);
            writeLeInt(out, placement[2]);
            index = targetIndex + 1;
        }
        if (index < 1024) {
            writeLeShort(out, 1024 - index);
            writeLeInt(out, 0);
        }
        return out.toByteArray();
    }

    private static void writeLeShort(java.io.ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
    }

    private static void writeLeInt(java.io.ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    private static void replaceAssetData(Sb3Project project, String marker, byte[] data) {
        String base64 = java.util.Base64.getEncoder().encodeToString(data);
        for (Sb3Project.Target target : project.targets) {
            if (target.tilemap == null) continue;
            for (Sb3Project.TileLayer layer : target.tilemap.layers) {
                if ("DATA1".equals(layer.data) && marker.equals("DATA1")) {
                    replaceLayerData(layer, base64);
                } else if ("DATA2".equals(layer.data) && marker.equals("DATA2")) {
                    replaceLayerData(layer, base64);
                }
            }
        }
    }

    private static void replaceLayerData(Sb3Project.TileLayer layer, String base64) {
        try {
            java.lang.reflect.Field field = Sb3Project.TileLayer.class.getDeclaredField("data");
            field.setAccessible(true);
            field.set(layer, base64);
            java.lang.reflect.Field cells = Sb3Project.TileLayer.class.getDeclaredField("cells");
            cells.setAccessible(true);
            cells.set(layer, null);
        } catch (ReflectiveOperationException ignored) {
        }
    }

    private static Object evalReporter(Vm vm, String spriteName, String opcode, java.util.Map<String, Object> inputs) {
        Sb3Project.Target target = null;
        for (Sb3Project.Target candidate : vm.project.targets) {
            if (candidate.name.equals(spriteName)) target = candidate;
        }
        JsonValue block = new JsonValue(JsonValue.ValueType.object);
        block.addChild("opcode", new JsonValue(opcode));
        JsonValue blockInputs = new JsonValue(JsonValue.ValueType.object);
        for (java.util.Map.Entry<String, Object> entry : inputs.entrySet()) {
            JsonValue descriptor = new JsonValue(JsonValue.ValueType.array);
            descriptor.addChild(new JsonValue(1));
            if (entry.getValue() instanceof Number number) {
                descriptor.addChild(new JsonValue(number.doubleValue()));
            } else if (entry.getValue() instanceof Boolean flag) {
                descriptor.addChild(new JsonValue(flag));
            } else {
                descriptor.addChild(new JsonValue(String.valueOf(entry.getValue())));
            }
            blockInputs.addChild(entry.getKey(), descriptor);
        }
        block.addChild("inputs", blockInputs);
        block.addChild("fields", new JsonValue(JsonValue.ValueType.object));
        BlockRegistry.Context context = new BlockRegistry.Context(vm.project, target, block,
            name -> inputs.get(name) != null ? inputs.get(name) : "");
        var reporter = vm.extensions.reporter(opcode);
        return reporter == null ? null : reporter.apply(context);
    }

    @Test void setSizeFencingMatchesGandi() throws Exception {
        // Gandi RenderedTarget.setSize：fencing 钳制 min=5px 比例、max=1.5×舞台比例；
        // 猴子造型（nano-d）199.96×203.93 → min = min(1, 5/199.96) = 0.025 → 下限 2.5%。
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"isStage":true,"name":"Stage","blocks":{}},
         {"name":"s","isStage":false,"visible":true,"size":100,
          "costumes":[{"name":"nano","assetId":"c1","dataFormat":"svg"}],
          "blocks":{
            "hat":{"opcode":"event_whenflagclicked","next":"neg"},
            "neg":{"opcode":"looks_setsizeto","next":"w1","inputs":{"SIZE":[1,[4,"-25.34"]]}},
            "w1":{"opcode":"control_wait","next":"big","inputs":{"DURATION":[1,[4,"0"]]}},
            "big":{"opcode":"looks_setsizeto","next":"w2","inputs":{"SIZE":[1,[4,"99999"]]}},
            "w2":{"opcode":"control_wait","next":"tiny","inputs":{"DURATION":[1,[4,"0"]]}},
            "tiny":{"opcode":"looks_setsizeto","next":"w3","inputs":{"SIZE":[1,[4,"0.1"]]}},
            "w3":{"opcode":"control_wait","next":"chk","inputs":{"DURATION":[1,[4,"0"]]}},
            "chk":{"opcode":"looks_setsizeto","next":null,"inputs":{"SIZE":[1,[4,"225"]]}}
          }}]}
        """));
        // 给造型注入 skin 尺寸（模拟 SVG viewBox 解析结果）。
        Sb3Project.Costume costume = project.targets.get(1).costumes.get(0);
        java.lang.reflect.Field w = Sb3Project.Costume.class.getDeclaredField("skinWidth");
        java.lang.reflect.Field h = Sb3Project.Costume.class.getDeclaredField("skinHeight");
        w.setAccessible(true);
        h.setAccessible(true);
        w.set(costume, 199.96f);
        h.set(costume, 203.93f);

        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        var sprite = project.targets.get(1);
        // setsize(-25.34)：fencing 下限 = min(1, max(5/199.96, 5/203.93)) × 100 = 2.5005。
        assertEquals(2.5005, sprite.size, 0.001, "负 size 钳到 5px 比例下限（Gandi fencing）");
        vm.step(0);
        // setsize(99999)：上限 = min(1.5×480/199.96, 1.5×360/203.93) × 100 = min(360.07, 264.78) = 264.78。
        assertEquals(540.0 / 203.93 * 100, sprite.size, 0.01, "超大 size 钳到 1.5×舞台比例上限");
        vm.step(0);
        // setsize(0.1)：下限 2.5 → 钳回。
        assertEquals(2.5005, sprite.size, 0.001, "过小 size 钳回下限");
        vm.step(0);
        assertEquals(225.0, sprite.size, 0.001, "正常范围不钳");
        // 渲染 scale：size × stretch / 10000。
        var state = io.github.janedi.render.StageRenderer.stateOf(sprite, 100.0, 100.0, 1.0);
        assertEquals(2.25, state.scaleX(), 0.001, "225% 渲染倍数");
        assertTrue(vm.unsupportedOpcodes.isEmpty());
    }

    @Test void rejectsInvalidPackages() throws Exception {
        assertThrows(IOException.class, () -> Sb3Project.load(new byte[]{1,2,3}));
        assertThrows(IOException.class, () -> Sb3Project.load(zip("{")));
    }
}

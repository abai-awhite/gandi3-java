package io.github.janedi.runtime;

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
        Sb3Project project = Sb3Project.load(zip("""
        {"targets":[{"blocks":{
          "hat":{"opcode":"event_whenflagclicked","next":"move"},
          "move":{"opcode":"motion_changexby","next":"move","inputs":{"DX":[1,[4,"1"]]}},
          "second":{"opcode":"event_whenflagclicked","next":"hide"},
          "hide":{"opcode":"looks_hide","next":null}
        }}]}
        """));
        Vm vm = new Vm(project);
        vm.greenFlag();
        vm.step(0);
        float first = project.targets.get(0).x;
        assertTrue(first > 0 && first <= 10000);
        assertFalse(project.targets.get(0).visible);
        vm.step(0);
        assertTrue(project.targets.get(0).x > first);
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
        vm.step(0);
        assertEquals(0, project.targets.get(0).x, 0.001);
        vm.step(0);
        assertEquals(1, project.targets.get(0).x, 0.001);
        vm.keyUp("space");
        vm.keyDown("space");
        vm.step(0);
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

    @Test void rejectsInvalidPackages() throws Exception {
        assertThrows(IOException.class, () -> Sb3Project.load(new byte[]{1,2,3}));
        assertThrows(IOException.class, () -> Sb3Project.load(zip("{")));
    }
}

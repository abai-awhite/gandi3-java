package io.github.janedi.runtime;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/** gandiUI 运行时：以星冻潮汐作品的 UI 数据做集成测试（mount/set/get/click/ref）。 */
class GandiUiRuntimeTest {
    private static Path locateTest(String name) {
        Path local = Path.of("test").resolve(name);
        if (java.nio.file.Files.isRegularFile(local)) return local;
        return Path.of(System.getProperty("user.dir")).resolveSibling("test").resolve(name);
    }

    @Test
    void starTideUiMountsAndMutates() throws Exception {
        Path sb3 = locateTest("星冻潮汐.sb3");
        if (!java.nio.file.Files.isRegularFile(sb3)) return;
        Sb3Project project = Sb3Project.load(sb3);
        Sb3Project.Target xiaoqi = null;
        for (Sb3Project.Target target : project.targets) {
            if ("小栖".equals(target.name)) xiaoqi = target;
        }
        assertNotNull(xiaoqi, "小栖 target");
        GandiUiRuntime ui = new GandiUiRuntime();
        assertTrue(ui.mount(xiaoqi, "仪表", "台"), "挂载仪表 UI");
        assertEquals(768, ui.width());
        assertEquals(432, ui.height());
        assertEquals(41, ui.nodeCount());

        // 读初始文本与 set/get。
        assertEquals("星光  开", ui.get("台/标星光", "text"));
        assertEquals("星冻潮汐", ui.get("台/e4", "text"), "按 name(e4) 读取标题");
        ui.set("台/标星光", "text", "星光  关");
        assertEquals("星光  关", ui.get("台/标星光", "text"));

        // 合成图像：非空且有透明像素（UI 不是全屏实心）。
        java.awt.image.BufferedImage image = ui.image();
        assertEquals(768, image.getWidth());
        assertEquals(432, image.getHeight());
        int opaque = 0;
        for (int y = 0; y < image.getHeight(); y += 4) {
            for (int x = 0; x < image.getWidth(); x += 4) {
                if ((image.getRGB(x, y) >>> 24) > 0) opaque++;
            }
        }
        assertTrue(opaque > 0, "UI 有可见像素");

        // 点击按钮节点（操作0 的 data=跃起）：用节点世界坐标反推舞台坐标。
        GandiUiRuntime.Node button = null;
        for (GandiUiRuntime.Node node : ui.roots()) button = findButton(node, button);
        assertNotNull(button, "存在按钮节点");
        float ux = button.wx, uy = button.wy;
        double stageX = (ux * project.stageWidth / (double) ui.width()) - project.stageWidth / 2.0;
        double stageY = project.stageHeight / 2.0 - (uy * project.stageHeight / (double) ui.height());
        String hit = ui.click(stageX, stageY, project.stageWidth, project.stageHeight);
        assertNotNull(hit, "点击命中按钮");
        assertTrue(hit.endsWith("/" + button.name) || hit.equals(button.name), "命中的是同一按钮节点");
        assertEquals(hit, ui.ref(), "ref 指向命中节点");
        assertEquals("跃起", ui.get(hit, "data"), "命中节点 data=跃起");

        // remove：卸载后清空。
        ui.remove("台");
        assertFalse(ui.active());
    }

    @Test
    void gandiLightingEngineExtensionLoads() throws Exception {
        Path source = Path.of(System.getProperty("user.dir")).resolveSibling("sourse/gandi3-main/packages/editor/public/engine/gandi-lighting.js");
        if (!java.nio.file.Files.isRegularFile(source)) return;
        String real = java.nio.file.Files.readString(source);
        String stub = Sb3Project.builtinEngineSource("/engine/gandi-lighting.js");
        assertFalse(stub.isBlank(), "引擎路径映射到桩源码");
        assertTrue(stub.contains("switchLight"), "桩包含代表性 opcode");
        assertTrue(real.length() > 1000, "真实引擎源码存在（供将来接入）");
        Vm vm = new Vm(load(zip("""
            {"targets":[{"isStage":true,"name":"Stage","blocks":{}},
             {"name":"s","isStage":false,"visible":true,"blocks":{}}]}
            """)));
        int before = vm.extensions().opcodes().size();
        vm.loadJsSources(java.util.Map.of("gandiLighting", stub));
        int after = vm.extensions().opcodes().size();
        assertTrue(after - before >= 30, "gandi lighting 注册全部积木");
    }

    @Test
    void town2UiRendersWithoutBlackout() throws Exception {
        Path sb3 = locateTest("秋夜水镇2.sb3");
        if (!java.nio.file.Files.isRegularFile(sb3)) return;
        Sb3Project project = Sb3Project.load(sb3);
        Vm vm = new Vm(project);
        vm.greenFlag();
        for (int i = 0; i < 120; i++) vm.step(1f / 30f);
        assertTrue(vm.ui().active(), "秋夜水镇2 UI 挂载成功");
        assertEquals(42, vm.ui().nodeCount(), "42 个 UI 节点");
        // panel（黑幕）默认隐藏，避免开局全黑
        for (GandiUiRuntime.Node root : vm.ui().roots()) {
            GandiUiRuntime.Node curtain = findByName(root, "黑幕");
            if (curtain != null) assertEquals(0f, curtain.opacity, "黑幕默认透明");
        }
        assertEquals("提灯旅人", findByNameText(vm), "任务栏玩家名正确");
    }

    private static String findByNameText(Vm vm) {
        for (GandiUiRuntime.Node root : vm.ui().roots()) {
            GandiUiRuntime.Node hit = findLabel(root, "提灯旅人");
            if (hit != null) return hit.text;
        }
        return "";
    }

    private static GandiUiRuntime.Node findLabel(GandiUiRuntime.Node node, String text) {
        if (text.equals(node.text)) return node;
        for (GandiUiRuntime.Node child : node.children) {
            GandiUiRuntime.Node hit = findLabel(child, text);
            if (hit != null) return hit;
        }
        return null;
    }

    private static GandiUiRuntime.Node findByName(GandiUiRuntime.Node node, String name) {
        if (name.equals(node.name)) return node;
        for (GandiUiRuntime.Node child : node.children) {
            GandiUiRuntime.Node hit = findByName(child, name);
            if (hit != null) return hit;
        }
        return null;
    }

    private static java.io.ByteArrayOutputStream zip(String json) throws Exception {
        var out = new java.io.ByteArrayOutputStream();
        try (var zipOut = new java.util.zip.ZipOutputStream(out)) {
            zipOut.putNextEntry(new java.util.zip.ZipEntry("project.json"));
            zipOut.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            zipOut.closeEntry();
        }
        return out;
    }

    private static Sb3Project load(java.io.ByteArrayOutputStream out) throws Exception {
        return Sb3Project.load(new java.io.ByteArrayInputStream(out.toByteArray()));
    }

    private static GandiUiRuntime.Node findButton(GandiUiRuntime.Node node, GandiUiRuntime.Node found) {
        if (found != null) return found;
        if ("button".equals(node.kind)) {
            float w = node.width > 0 ? node.width : 1, h = node.height > 0 ? node.height : 1;
            if (w >= 60 && h >= 20) return node;
        }
        for (GandiUiRuntime.Node child : node.children) {
            GandiUiRuntime.Node hit = findButton(child, found);
            if (hit != null) return hit;
        }
        return null;
    }
}

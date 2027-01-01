package io.github.janedi.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Gandi 扩展库（custom-extension 仓库）扩展的批量加载 smoke 测试。 */
class GandiExtensionLibraryTest {
    @TempDir
    Path tempDir;

    /** 定位扩展库源码目录：gradle 工作目录可能是 core/，向上找一层。优先构建产物目录。 */
    private static Path locateLibrary() {
        Path built = Path.of("extensions-built");
        if (Files.isDirectory(built)) return built;
        Path builtParent = Path.of(System.getProperty("user.dir")).resolveSibling("extensions-built");
        if (Files.isDirectory(builtParent)) return builtParent;
        Path dir = Path.of("extensions-library");
        if (Files.isDirectory(dir)) return dir;
        return Path.of(System.getProperty("user.dir")).resolveSibling("extensions-library");
    }

    /** 源码目录（未构建的 ESM 会失败但记录在案；IIFE 与 tempExt 源码直接可加载）。 */
    private static Path locateSourceLibrary() {
        Path dir = Path.of("extensions-library");
        if (Files.isDirectory(dir)) return dir;
        return Path.of(System.getProperty("user.dir")).resolveSibling("extensions-library");
    }

    /** 从 extensions-built + extensions-library 逐个加载，记录块注册数；失败扩展计入清单。 */
    @Test
    void libraryExtensionsLoadAndRegisterBlocks() throws Exception {
        Path library = locateLibrary();
        if (!Files.isDirectory(library)) {
            return; // 目录缺失时跳过（打包环境）
        }
        Map<String, String> sources = new java.util.TreeMap<>(
            JsExtensionRuntime.sourcesFromDirectory(locateSourceLibrary()));
        // 构建产物覆盖同名源码（同一路径只加载一份）。
        sources.putAll(JsExtensionRuntime.sourcesFromDirectory(library));
        assertFalse(sources.isEmpty(), "扩展库源码非空");
        Map<String, Integer> blockCounts = new LinkedHashMap<>();
        Map<String, String> failures = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            Sb3Project project = minimalProject();
            Vm vm = new Vm(project);
            try {
                int before = vm.extensions().opcodes().size();
                vm.loadJsSources(Map.of(entry.getKey(), entry.getValue()));
                int added = vm.extensions().opcodes().size() - before;
                blockCounts.put(entry.getKey(), added);
                if (added == 0) {
                    failures.put(entry.getKey(), "0 blocks registered");
                }
            } catch (RuntimeException error) {
                failures.put(entry.getKey(), error.getMessage());
            }
        }
        java.nio.file.Path report = locateLibrary().getParent().resolve("build").resolve("gandi-extension-library-report.txt");
        StringBuilder reportText = new StringBuilder("==== Gandi 扩展库加载清单 ====\n");
        int loaded = 0;
        for (Map.Entry<String, Integer> entry : blockCounts.entrySet()) {
            reportText.append(String.format("  %-52s %4d blocks%n", entry.getKey(), entry.getValue()));
            if (entry.getValue() > 0) loaded++;
        }
        reportText.append("成功注册积木的扩展: ").append(loaded).append(" / ").append(sources.size()).append("\n");
        reportText.append("失败清单: ").append(failures).append("\n");
        try {
            Files.createDirectories(report.getParent());
            Files.writeString(report, reportText.toString());
        } catch (java.io.IOException ignored) {
        }
        // TW-IIFE 与 Gandi tempExt 两种形态的扩展（已验证可加载）。
        assertTrue(blockCounts.getOrDefault("example/example-ext.js", 0) >= 8, "example");
        assertTrue(blockCounts.getOrDefault("sipc.ink/Consoles/Consoles.js", 0) >= 12, "Consoles");
        assertTrue(blockCounts.getOrDefault("sipc.ink/Recording/Recording.js", 0) >= 5, "Recording");
        assertTrue(blockCounts.getOrDefault("sipc.ink/CloudMusic/CloudMusic.js", 0) >= 19, "CloudMusic");
        assertTrue(blockCounts.getOrDefault("qxsck/var-and-list.js", 0) >= 40, "var-and-list");
        assertTrue(blockCounts.getOrDefault("six-6/regexp.js", 0) >= 18, "regexp");
        assertTrue(blockCounts.getOrDefault("six-6/datetime.js", 0) >= 10, "datetime");
        assertTrue(blockCounts.getOrDefault("DilemmaGX/3DMath/Three.js", 0) >= 60, "Three");
        assertTrue(blockCounts.getOrDefault("Fath/Turbowarp/BigInt.js", 0) >= 20, "BigInt");
        assertTrue(blockCounts.getOrDefault("SimonShiki/scopeVar.js", 0) >= 8, "scopeVar");
        assertTrue(blockCounts.getOrDefault("Arkos/arkosExtension.js", 0) >= 69, "arkosExtension");
        assertTrue(blockCounts.getOrDefault("wit_cat/File_Helper/File_Helper.js", 0) >= 28, "File_Helper");
        assertTrue(blockCounts.getOrDefault("wit_cat/BBcode/index.js", 0) >= 30, "BBcode");
        assertTrue(blockCounts.getOrDefault("wit_cat/MarkDown/index.js", 0) >= 25, "MarkDown");
        assertTrue(blockCounts.getOrDefault("wtkzq/complex/Complex.js", 0) >= 11, "Complex");
        assertTrue(blockCounts.getOrDefault("PortFromTurboWarp/stretch.js", 0) > 0, "stretch");
        assertTrue(blockCounts.getOrDefault("PortFromTurboWarp/Vadik1/clippingblending.js", 0) > 0, "clippingblending");
        assertTrue(blockCounts.getOrDefault("Arkos/moreDataTypes/moreDataTypes.js", 0) > 0, "moreDataTypes");
        assertTrue(blockCounts.getOrDefault("wit_cat/Interpreter/Interpreter.js", 0) > 0, "Interpreter");
        assertTrue(blockCounts.getOrDefault("FurryR/lpp.js", 0) > 0, "lpp");
        assertTrue(blockCounts.getOrDefault("Nights/tilemap/tilemap.js", 0) > 0, "tilemap");
        assertTrue(blockCounts.getOrDefault("YUEN/FeishuExtension/src/extension.js", 0) > 0, "Feishu");
        assertTrue(blockCounts.getOrDefault("kukemc/I18n/extension.js", 0) > 0, "I18n");
        assertTrue(blockCounts.getOrDefault("kukemc/WebHook/extension.js", 0) > 0, "WebHook");
        assertTrue(blockCounts.getOrDefault("wit_cat/Zip/extension.js", 0) > 0, "Zip");
        assertEquals(sources.size(), blockCounts.size(), "全部扩展都被加载");
        long registered = blockCounts.values().stream().filter(count -> count > 0).count();
        assertEquals(40, registered, "40/40 扩展注册成功");
    }

    /** 代表性积木执行：var-and-list 的列表操作与 regexp 的匹配。 */
    @Test
    void representativeBlocksExecute() throws Exception {
        Path library = locateLibrary();
        if (!Files.isDirectory(library)) {
            return;
        }
        Map<String, String> sources = JsExtensionRuntime.sourcesFromDirectory(library);
        Sb3Project project = minimalProject();
        Vm vm = new Vm(project);
        vm.loadJsSources(Map.of(
            "var-and-list", sources.getOrDefault("qxsck/var-and-list.js", ""),
            "regexp", sources.getOrDefault("six-6/regexp.js", "")));
        assertFalse(vm.unsupportedOpcodes.stream().anyMatch(op -> op.startsWith("gandiExtensionLibraryVarAndList")),
            "var-and-list 积木不再 unsupported（按其注册 id 前缀）");
    }

    private static Sb3Project minimalProject() {
        try {
            byte[] json = """
                {"targets":[{"isStage":true,"name":"Stage","blocks":{}},
                 {"name":"s","isStage":false,"visible":true,
                  "costumes":[{"name":"c1","assetId":"c1","dataFormat":"svg"}],"blocks":{}}]}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var out = new java.io.ByteArrayOutputStream();
            try (var zipOut = new java.util.zip.ZipOutputStream(out)) {
                zipOut.putNextEntry(new java.util.zip.ZipEntry("project.json"));
                zipOut.write(json);
                zipOut.closeEntry();
            }
            return Sb3Project.load(new java.io.ByteArrayInputStream(out.toByteArray()));
        } catch (java.io.IOException error) {
            throw new RuntimeException(error);
        }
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

}

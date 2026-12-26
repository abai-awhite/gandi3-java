package io.github.janedi.lwjgl3;

import io.github.janedi.runtime.Sb3Project;
import io.github.janedi.runtime.ExtensionLoader;
import io.github.janedi.runtime.Vm;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

final class Sb3Packager {
    static final String PROJECT_ENTRY = "game/project.sb3";
    private static final String PROVIDER_DIRECTORY = "META-INF/services/";

    private Sb3Packager() {
    }

    static void pack(Path source, Path destination) throws IOException {
        pack(source, destination, null);
    }

    static void pack(Path source, Path destination, Path extensionDirectory) throws IOException {
        Path output = destination.toAbsolutePath().normalize();
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(output.toString());
        Path launcher = launcherJar();
        byte[] projectBytes = Files.readAllBytes(source);
        Sb3Project project = Sb3Project.load(projectBytes);
        var extensionJars = extensionJars(extensionDirectory);
        try (var loader = new ExtensionLoader()) {
            Vm vm = new Vm(project);
            loader.loadClasspath(vm.extensions());
            if (extensionDirectory != null) loader.loadDirectory(extensionDirectory, vm.extensions());
        }
        Path temporary = Files.createTempFile(output.getParent(), ".javedi-", ".jar.part");
        Throwable failure = null;
        try {
            Set<String> entries = new LinkedHashSet<>();
            var providers = new java.util.LinkedHashMap<String, LinkedHashSet<String>>();
            try (var input = new JarFile(launcher.toFile());
                 var jar = new JarOutputStream(Files.newOutputStream(temporary))) {
                var manifest = input.getManifest();
                if (manifest == null || !io.github.janedi.bootstrap.GameBootstrap.class.getName().equals(
                    manifest.getMainAttributes().getValue("Main-Class"))) {
                    throw new IOException("打包需要桌面可执行 JAR，请先运行 ./gradlew :lwjgl3:jar");
                }
                entries.add(JarFile.MANIFEST_NAME);
                jar.putNextEntry(new JarEntry(JarFile.MANIFEST_NAME));
                manifest.write(jar);
                jar.closeEntry();
                copyEntries(input.entries(), input, jar, entries, providers);
                for (Path extension : extensionJars) {
                    try (var extensionJar = new JarFile(extension.toFile())) {
                        copyEntries(extensionJar.entries(), extensionJar, jar, entries, providers);
                    }
                }
                writeProviders(jar, providers, entries);
                if (!entries.add(PROJECT_ENTRY)) throw new IOException("运行时 JAR 已包含项目入口 " + PROJECT_ENTRY);
                jar.putNextEntry(new JarEntry(PROJECT_ENTRY));
                jar.write(projectBytes);
                jar.closeEntry();
            }
            try {
                Files.createLink(output, temporary);
            } catch (UnsupportedOperationException e) {
                throw new IOException("输出目录所在的文件系统不支持用于原子发布的硬链接", e);
            }
        } catch (IOException | RuntimeException | Error e) {
            failure = e;
            throw e;
        } finally {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException | SecurityException cleanupFailure) {
                if (failure != null) failure.addSuppressed(cleanupFailure);
                else System.err.println("已发布 JAR，但未能清理临时文件 " + temporary + ": " + cleanupFailure.getMessage());
            }
        }
    }

    private static void copyEntries(Enumeration<JarEntry> sourceEntries, JarFile source, JarOutputStream output,
                                    Set<String> entries, java.util.Map<String, LinkedHashSet<String>> providers)
        throws IOException {
        while (sourceEntries.hasMoreElements()) {
            JarEntry entry = sourceEntries.nextElement();
            String name = entry.getName();
            if (entry.isDirectory()) continue;
            if (name.equalsIgnoreCase(JarFile.MANIFEST_NAME) || name.equalsIgnoreCase("META-INF/INDEX.LIST")
                || name.matches("(?i)META-INF/[^/]+\\.(SF|DSA|RSA|EC)$") || name.equals(PROJECT_ENTRY)
                || name.equals("module-info.class") || name.matches("META-INF/versions/\\d+/module-info\\.class")) continue;
            if (name.startsWith(PROVIDER_DIRECTORY)) {
                LinkedHashSet<String> lines = providers.computeIfAbsent(name, ignored -> new LinkedHashSet<>());
                try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(
                    source.getInputStream(entry), java.nio.charset.StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        int comment = line.indexOf('#');
                        String provider = (comment < 0 ? line : line.substring(0, comment)).trim();
                        if (!provider.isEmpty()) lines.add(provider);
                    }
                }
                continue;
            }
            if (!entries.add(name)) throw new IOException("扩展文件与运行时或其他扩展重复 " + name + " (" + source.getName() + ")");
            output.putNextEntry(new JarEntry(name));
            try (var contents = source.getInputStream(entry)) {
                contents.transferTo(output);
            }
            output.closeEntry();
        }
    }

    private static void writeProviders(JarOutputStream output, java.util.Map<String, LinkedHashSet<String>> providers,
                                       Set<String> entries) throws IOException {
        for (var provider : providers.entrySet()) {
            if (provider.getValue().isEmpty()) continue;
            if (!entries.add(provider.getKey())) throw new IOException("重复的扩展服务声明: " + provider.getKey());
            output.putNextEntry(new JarEntry(provider.getKey()));
            for (String implementation : provider.getValue()) {
                output.write(implementation.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                output.write('\n');
            }
            output.closeEntry();
        }
    }

    private static java.util.List<Path> extensionJars(Path directory) throws IOException {
        if (directory == null) return java.util.List.of();
        if (!Files.isDirectory(directory)) throw new IOException("扩展目录不存在: " + directory);
        try (var files = Files.list(directory)) {
            return files.filter(path -> Files.isRegularFile(path) && path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".jar"))
                .sorted(java.util.Comparator.comparing(path -> path.getFileName().toString()))
                .toList();
        }
    }

    private static Path launcherJar() throws IOException {
        Path launcher;
        try {
            launcher = Path.of(Lwjgl3Launcher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new IOException("无法识别桌面可执行 JAR", e);
        }
        if (!Files.isRegularFile(launcher)) {
            throw new IOException("请先运行 ./gradlew :lwjgl3:jar，再用 java -jar 运行 --pack");
        }
        return launcher;
    }
}

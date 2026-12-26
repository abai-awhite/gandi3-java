package io.github.janedi.lwjgl3;

import io.github.janedi.runtime.Sb3Project;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;

final class Sb3Packager {
    static final String PROJECT_ENTRY = "game/project.sb3";

    private Sb3Packager() {
    }

    static void pack(Path source, Path destination) throws IOException {
        Path output = destination.toAbsolutePath().normalize();
        if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(output.toString());
        Path launcher = launcherJar();
        byte[] projectBytes = Files.readAllBytes(source);
        Sb3Project.load(projectBytes);
        Path temporary = Files.createTempFile(output.getParent(), ".javedi-", ".jar.part");
        Throwable failure = null;
        try {
            try (var input = new JarFile(launcher.toFile());
                 var jar = new JarOutputStream(Files.newOutputStream(temporary))) {
                var manifest = input.getManifest();
                if (manifest == null || !Lwjgl3Launcher.class.getName().equals(
                    manifest.getMainAttributes().getValue("Main-Class"))) {
                    throw new IOException("打包需要桌面可执行 JAR，请先运行 ./gradlew :lwjgl3:jar");
                }
                var entries = input.entries();
                while (entries.hasMoreElements()) {
                    JarEntry entry = entries.nextElement();
                    if (PROJECT_ENTRY.equals(entry.getName())) continue;
                    JarEntry copy = new JarEntry(entry.getName());
                    if (entry.getTime() != -1) copy.setTime(entry.getTime());
                    jar.putNextEntry(copy);
                    if (!entry.isDirectory()) {
                        try (var contents = input.getInputStream(entry)) {
                            contents.transferTo(jar);
                        }
                    }
                    jar.closeEntry();
                }
                jar.putNextEntry(new JarEntry(PROJECT_ENTRY));
                jar.write(projectBytes);
                jar.closeEntry();
            }
            // 原子发布完整文件，并保证目标即使在打包过程中被创建也不会被覆盖。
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

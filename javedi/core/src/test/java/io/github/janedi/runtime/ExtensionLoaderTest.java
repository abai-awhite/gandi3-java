package io.github.janedi.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class ExtensionLoaderTest {
    @TempDir Path temporary;

    @Test
    void loadsProviderWithSeparateDependencyAndContextResources() throws Exception {
        Path dependency = compile("dependency", "sample.Numbers", """
            package sample;
            public final class Numbers {
                public static double twice(double value) { return value * 2; }
            }
            """, "");
        Path provider = compile("provider", "sample.CustomBlocks", """
            package sample;
            import io.github.janedi.runtime.*;
            public final class CustomBlocks implements BlockExtension {
                public void register(BlockRegistry registry) {
                    if (Thread.currentThread().getContextClassLoader().getResource("sample/data.txt") == null)
                        throw new IllegalStateException("context resource missing");
                    registry.reporter("sample_double", context -> Numbers.twice(context.number("VALUE")));
                    registry.command("sample_wait", context -> context.waitFor(context.number("SECONDS")));
                }
            }
            """, dependency.toString());
        Path extensions = Files.createDirectory(temporary.resolve("extensions"));
        jar(extensions.resolve("numbers.JAR"), dependency, null);
        jar(extensions.resolve("blocks.jar"), provider, "sample.CustomBlocks # author extension\n");
        BlockRegistry registry = new BlockRegistry();
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (var loader = new ExtensionLoader()) {
            assertEquals(0, loader.loadClasspath(registry));
            assertEquals(1, loader.loadDirectory(extensions, registry));
            assertSame(previous, Thread.currentThread().getContextClassLoader());
            var block = new com.badlogic.gdx.utils.JsonReader().parse("{\"inputs\":{\"VALUE\":[1,[4,\"21\"]]}}");
            var context = new BlockRegistry.Context(null, null, block, name -> 21);
            assertEquals(42.0, registry.reporter("sample_double").apply(context));
            assertNotNull(registry.command("sample_wait"));
            assertNotNull(loader.classLoader().getResource("sample/data.txt"));
        }
    }

    @Test
    void reportsRegistrationFailureAndRestoresContextLoader() throws Exception {
        Path provider = compile("broken", "sample.Broken", """
            package sample;
            import io.github.janedi.runtime.*;
            public final class Broken implements BlockExtension {
                public void register(BlockRegistry registry) { throw new IllegalArgumentException("bad opcode"); }
            }
            """, "");
        Path extensions = Files.createDirectory(temporary.resolve("broken-extensions"));
        jar(extensions.resolve("broken.jar"), provider, "sample.Broken\n");
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (var loader = new ExtensionLoader()) {
            IOException error = assertThrows(IOException.class,
                () -> loader.loadDirectory(extensions, new BlockRegistry()));
            assertTrue(error.getMessage().contains("sample.Broken"));
            assertTrue(error.getMessage().contains("bad opcode"));
            assertSame(previous, Thread.currentThread().getContextClassLoader());
        }
    }

    @Test
    void reportsInvalidProviderDeclaration() throws Exception {
        Path extensions = Files.createDirectory(temporary.resolve("invalid"));
        jar(extensions.resolve("invalid.jar"), null, "sample.Missing\n");
        try (var loader = new ExtensionLoader()) {
            IOException error = assertThrows(IOException.class,
                () -> loader.loadDirectory(extensions, new BlockRegistry()));
            assertTrue(error.getMessage().contains("sample.Missing"));
        }
    }

    @Test
    void acceptsEmptyDirectoryAndRejectsMissingDirectoryOrFile() throws Exception {
        try (var loader = new ExtensionLoader()) {
            assertEquals(0, loader.loadDirectory(temporary, new BlockRegistry()));
            assertThrows(IOException.class,
                () -> loader.loadDirectory(temporary.resolve("missing"), new BlockRegistry()));
            Path file = Files.createFile(temporary.resolve("file"));
            assertThrows(IOException.class, () -> loader.loadDirectory(file, new BlockRegistry()));
        }
    }

    private Path compile(String directory, String className, String source, String extraClasspath) throws Exception {
        Path root = Files.createDirectory(temporary.resolve(directory));
        Path file = root.resolve(className.replace('.', '/') + ".java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        Path classes = Files.createDirectory(root.resolve("classes"));
        String classpath = String.join(java.io.File.pathSeparator,
            Path.of(BlockExtension.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            Path.of(com.badlogic.gdx.utils.JsonValue.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
            extraClasspath);
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "-proc:none", "-classpath", classpath, "-d", classes.toString(), file.toString());
        assertEquals(0, result, "fixture compilation");
        return classes;
    }

    private void jar(Path destination, Path classes, String provider) throws IOException {
        try (var output = new JarOutputStream(Files.newOutputStream(destination))) {
            if (classes != null) {
                try (var files = Files.walk(classes)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) {
                        output.putNextEntry(new JarEntry(classes.relativize(file).toString().replace('\\', '/')));
                        Files.copy(file, output);
                        output.closeEntry();
                    }
                }
            }
            if (provider != null) {
                output.putNextEntry(new JarEntry("META-INF/services/"));
                output.closeEntry();
                output.putNextEntry(new JarEntry("META-INF/services/" + BlockExtension.class.getName()));
                output.write(provider.getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
            output.putNextEntry(new JarEntry("sample/data.txt"));
            output.write("fixture".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
    }
}

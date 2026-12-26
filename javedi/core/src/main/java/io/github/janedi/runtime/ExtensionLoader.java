package io.github.janedi.runtime;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;

/** Loads author block extensions. Keep open until the VM has finished using their classes and resources. */
public final class ExtensionLoader implements AutoCloseable {
    private final List<URLClassLoader> classLoaders = new ArrayList<>();
    private final Map<BlockRegistry, Set<Class<?>>> registered = new IdentityHashMap<>();

    /** Context loader for extension resources and dependency service discovery during VM execution. */
    public ClassLoader classLoader() {
        return classLoaders.isEmpty() ? BlockExtension.class.getClassLoader() : classLoaders.getLast();
    }

    public int loadClasspath(BlockRegistry registry) throws IOException {
        return register(BlockExtension.class.getClassLoader(), registry);
    }

    public int loadDirectory(Path directory, BlockRegistry registry) throws IOException {
        if (!Files.isDirectory(directory)) throw new IOException("扩展目录不存在: " + directory);
        List<Path> jars;
        try (var files = Files.list(directory)) {
            jars = files.filter(path -> Files.isRegularFile(path)
                    && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                .toList();
        }
        if (jars.isEmpty()) return 0;
        URL[] urls = new URL[jars.size()];
        for (int i = 0; i < jars.size(); i++) urls[i] = jars.get(i).toUri().toURL();
        // One loader lets an extension use dependency JARs from the same directory.
        URLClassLoader loader = new URLClassLoader(urls, BlockExtension.class.getClassLoader());
        classLoaders.add(loader);
        return register(loader, registry);
    }

    private int register(ClassLoader loader, BlockRegistry registry) throws IOException {
        Set<Class<?>> providers = registered.computeIfAbsent(registry, ignored -> new HashSet<>());
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(loader);
            var iterator = ServiceLoader.load(BlockExtension.class, loader).stream().iterator();
            int count = 0;
            while (iterator.hasNext()) {
                var provider = iterator.next();
                Class<?> type = provider.type();
                if (providers.contains(type)) continue;
                try {
                    provider.get().register(registry);
                } catch (RuntimeException | LinkageError | ServiceConfigurationError exception) {
                    throw new IOException("Java 积木扩展注册失败 " + type.getName() + ": " + exception.getMessage(), exception);
                }
                providers.add(type);
                count++;
            }
            return count;
        } catch (RuntimeException | LinkageError | ServiceConfigurationError exception) {
            throw new IOException("Java 积木扩展发现失败: " + exception.getMessage(), exception);
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    @Override
    public void close() throws IOException {
        IOException failure = null;
        for (URLClassLoader loader : classLoaders) {
            try {
                loader.close();
            } catch (IOException exception) {
                if (failure == null) failure = exception;
                else failure.addSuppressed(exception);
            }
        }
        classLoaders.clear();
        registered.clear();
        if (failure != null) throw failure;
    }
}

package io.github.janedi.bootstrap;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;
import io.github.janedi.lwjgl3.StartupHelper;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.service.MixinService;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.jar.JarFile;

/** Starts an already packed game with optional player-installed Mods before game classes are defined. */
public final class GameBootstrap {
    private record Mod(String id, Path jar, List<String> mixins) {}

    private GameBootstrap() {}

    public static void main(String[] args) {
        try {
            launch(args);
        } catch (Throwable failure) {
            System.err.println("javedi: " + failure.getClass().getSimpleName() + " " + failure.getMessage());
            failure.printStackTrace(System.err);
            System.exit(2);
        }
    }

    private static void launch(String[] args) throws Throwable {
        URL application = GameBootstrap.class.getProtectionDomain().getCodeSource().getLocation();
        Path location = Path.of(application.toURI());
        Path directory = Files.isRegularFile(location) ? location.getParent().resolve("mods") : Path.of("mods");
        List<String> gameArgs = new ArrayList<>();
        boolean disabled = false;
        boolean explicitDirectory = false;
        boolean pack = args.length > 0 && args[0].equals("--pack");
        for (int i = 0; i < args.length; i++) {
            if (!pack && args[i].equals("--mods")) {
                if (explicitDirectory || ++i == args.length || args[i].startsWith("--"))
                    throw new IllegalArgumentException("--mods 需要一个 Mod 目录");
                directory = Path.of(args[i]);
                explicitDirectory = true;
            } else if (!pack && args[i].equals("--no-mods")) {
                disabled = true;
            } else {
                gameArgs.add(args[i]);
            }
        }
        if (disabled && explicitDirectory) throw new IllegalArgumentException("--mods 与 --no-mods 不能同时使用");
        boolean help = gameArgs.size() == 1 && (gameArgs.getFirst().equals("--help") || gameArgs.getFirst().equals("-h"));
        if (!pack && !help && !gameArgs.contains("--headless") && StartupHelper.startNewJvmIfRequired(args)) return;
        List<Mod> mods = disabled || pack || help ? List.of() : discover(directory, explicitDirectory);
        if (mods.isEmpty()) {
            invokeGame(GameBootstrap.class.getClassLoader(), gameArgs);
        } else {
            List<URL> urls = new ArrayList<>();
            urls.add(application);
            // Gradle/IDE runs may keep the core runtime in separate classpath locations.
            for (String entry : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
                URL url = Path.of(entry).toUri().toURL();
                if (!urls.contains(url)) urls.add(url);
            }
            for (Mod mod : mods) urls.add(mod.jar().toUri().toURL());
            try (var loader = new GameClassLoader(urls.toArray(URL[]::new))) {
                Thread thread = Thread.currentThread();
                ClassLoader previous = thread.getContextClassLoader();
                try {
                    thread.setContextClassLoader(loader);
                    GameMixinService.attach(loader);
                    MixinBootstrap.init();
                    MixinEnvironment.getDefaultEnvironment().setSide(MixinEnvironment.Side.CLIENT);
                    for (Mod mod : mods) {
                        for (String config : mod.mixins()) {
                            var resources = loader.getResources(config);
                            if (!resources.hasMoreElements()) throw new IOException("找不到 Mixin 配置 " + config);
                            resources.nextElement();
                            if (resources.hasMoreElements()) throw new IOException("多个 JAR 提供了同名 Mixin 配置 " + config);
                            Mixins.addConfiguration(config);
                            if (Mixins.getConfigs().stream().noneMatch(registered -> registered.getName().equals(config)))
                                System.err.println("javedi: Mixin 可选配置未启用 " + config + " (" + mod.jar() + ")");
                        }
                        System.err.println("javedi: 加载 Mod " + mod.id() + " (" + mod.jar().getFileName() + ")");
                    }
                    GameMixinService service = (GameMixinService) MixinService.getService();
                    service.enterDefaultPhase();
                    loader.setTransformer(service.createTransformer());
                    invokeGame(loader, gameArgs);
                } finally {
                    thread.setContextClassLoader(previous);
                }
            }
        }
        if (help) System.out.println("  [--mods Mod目录 | --no-mods] 默认加载游戏 JAR 旁的 mods/，打包时不加载玩家 Mod。");
    }

    private static List<Mod> discover(Path directory, boolean required) throws IOException {
        if (!Files.exists(directory) && !required) return List.of();
        if (!Files.isDirectory(directory)) throw new IOException("Mod 目录不存在或不是目录 " + directory);
        List<Path> jars;
        try (var files = Files.list(directory)) {
            jars = files.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                .sorted().toList();
        }
        List<Mod> mods = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<String> configurations = new HashSet<>();
        for (Path file : jars) {
            try (var jar = new JarFile(file.toFile())) {
                var entry = jar.getJarEntry("javedi.mod.json");
                if (entry == null) throw new IOException("Mod 缺少 javedi.mod.json " + file);
                JsonValue metadata;
                try (var input = jar.getInputStream(entry)) {
                    byte[] bytes = input.readNBytes(65537);
                    if (bytes.length > 65536) throw new IOException("Mod 描述超过 64 KiB " + file);
                    metadata = new JsonReader().parse(new String(bytes, StandardCharsets.UTF_8));
                } catch (RuntimeException error) {
                    throw new IOException("Mod 描述无效 " + file + ": " + error.getMessage(), error);
                }
                if (!metadata.isObject()) throw new IOException("Mod 描述必须是 JSON 对象 " + file);
                JsonValue identifier = metadata.get("id");
                if (identifier == null || !identifier.isString()) throw new IOException("Mod id 必须是字符串 " + file);
                String id = identifier.asString();
                if (!id.matches("[a-z][a-z0-9_-]{0,63}")) throw new IOException("Mod id 无效 " + file);
                if (!ids.add(id)) throw new IOException("重复的 Mod id " + id);
                JsonValue configs = metadata.get("mixins");
                if (configs == null || !configs.isArray() || configs.size == 0)
                    throw new IOException("Mod 需要非空 mixins 配置数组 " + file);
                List<String> names = new ArrayList<>();
                for (JsonValue config : configs) {
                    if (!config.isString()) throw new IOException("Mixin 配置名必须是字符串 " + file);
                    String name = config.asString();
                    if (name.isBlank() || name.startsWith("/") || name.contains("..") || jar.getJarEntry(name) == null)
                        throw new IOException("Mod 缺少或使用无效 Mixin 配置 " + name + " (" + file + ")");
                    if (GameBootstrap.class.getClassLoader().getResource(name) != null || !configurations.add(name))
                        throw new IOException("重复的 Mixin 配置路径 " + name);
                    names.add(name);
                }
                mods.add(new Mod(id, file, names));
            }
        }
        return mods;
    }

    private static void invokeGame(ClassLoader loader, List<String> args) throws Throwable {
        try {
            Class.forName("io.github.janedi.lwjgl3.Lwjgl3Launcher", true, loader)
                .getMethod("main", String[].class).invoke(null, (Object) args.toArray(String[]::new));
        } catch (InvocationTargetException exception) {
            throw exception.getCause();
        }
    }
}

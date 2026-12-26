package io.github.janedi.lwjgl3;

import com.badlogic.gdx.backends.lwjgl3.Lwjgl3Application;
import com.badlogic.gdx.backends.lwjgl3.Lwjgl3ApplicationConfiguration;
import com.badlogic.gdx.scenes.scene2d.utils.UIUtils;
import com.badlogic.gdx.utils.GdxRuntimeException;
import com.badlogic.gdx.utils.JsonWriter;
import io.github.janedi.render.ScratchApplication;
import io.github.janedi.render.StageRenderer;
import io.github.janedi.runtime.ExtensionLoader;
import io.github.janedi.runtime.Sb3Project;
import io.github.janedi.runtime.Vm;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Path;

/** 桌面运行与打包入口。 */
public final class Lwjgl3Launcher {
    private static final String USAGE = """
        用法
          java -jar javedi.jar [项目.sb3] [--extensions 扩展目录] [--frames N] [--screenshot 路径.png] [--state]
          java -jar javedi.jar [项目.sb3] [--extensions 扩展目录] --headless --frames N [--state]
          java -jar javedi.jar --pack 项目.sb3 输出.jar [--extensions 扩展目录]
        省略项目路径时，使用 JAR 内嵌的 SB3 项目。扩展目录中放置实现 BlockExtension 的扩展 JAR。
        """;

    public static void main(String[] args) {
        try {
            run(args);
        } catch (IOException | IllegalArgumentException | GdxRuntimeException e) {
            System.err.println("javedi: " + e.getMessage());
            System.err.print(USAGE);
            System.exit(2);
        }
    }

    private static void run(String[] args) throws IOException {
        if (args.length == 1 && ("--help".equals(args[0]) || "-h".equals(args[0]))) {
            System.out.print(USAGE);
            return;
        }
        if (args.length > 0 && "--pack".equals(args[0])) {
            if (args.length != 3 && args.length != 5) {
                throw new IllegalArgumentException("--pack 需要 SB3 输入路径、JAR 输出路径和可选的 --extensions 扩展目录");
            }
            Path extensions = args.length == 5 ? parseExtensionsOption(args[3], args[4]) : null;
            Path output = Path.of(args[2]);
            Sb3Packager.pack(Path.of(args[1]), output, extensions);
            System.out.println("已打包 " + output);
            return;
        }

        Options options = Options.parse(args);
        if (!options.headless() && StartupHelper.startNewJvmIfRequired(args)) return;
        Sb3Project project = loadProject(options.project());
        try (ExtensionLoader loader = new ExtensionLoader()) {
            Vm vm = new Vm(project);
            loader.loadClasspath(vm.extensions());
            if (options.extensions() != null) loader.loadDirectory(options.extensions(), vm.extensions());
            Thread thread = Thread.currentThread();
            ClassLoader previous = thread.getContextClassLoader();
            try {
                thread.setContextClassLoader(loader.classLoader());
                runProject(options, project, vm);
            } finally {
                thread.setContextClassLoader(previous);
            }
        }
    }

    private static void runProject(Options options, Sb3Project project, Vm vm) {
        if (options.headless()) {
            vm.greenFlag();
            for (int i = 0; i < options.frames(); i++) vm.step(ScratchApplication.FIXED_DELTA);
        } else {
            if (UIUtils.isLinux) {
                String wayland = System.getenv("WAYLAND_DISPLAY");
                String display = System.getenv("DISPLAY");
                if (wayland != null && !wayland.isEmpty() && GLFW.glfwPlatformSupported(GLFW.GLFW_PLATFORM_WAYLAND)) {
                    GLFW.glfwInitHint(GLFW.GLFW_PLATFORM, GLFW.GLFW_PLATFORM_WAYLAND);
                } else if (display != null && !display.isEmpty()) {
                    GLFW.glfwInitHint(GLFW.GLFW_PLATFORM, GLFW.GLFW_PLATFORM_X11);
                }
            }
            Lwjgl3ApplicationConfiguration configuration = new Lwjgl3ApplicationConfiguration();
            configuration.setTitle("javedi");
            configuration.setWindowedMode(StageRenderer.WIDTH, StageRenderer.HEIGHT);
            configuration.setWindowIcon("libgdx128.png", "libgdx64.png", "libgdx32.png", "libgdx16.png");
            configuration.useVsync(options.frames() == 0);
            configuration.setForegroundFPS(options.frames() == 0 ? 60 : 0);
            configuration.disableAudio(true);
            new Lwjgl3Application(new ScratchApplication(project, vm, options.frames(), options.screenshot()), configuration);
        }
        if (options.state()) {
            try {
                printState(project, vm);
            } catch (IOException exception) {
                throw new GdxRuntimeException("无法输出 VM 状态", exception);
            }
        }
    }

    private static Path parseExtensionsOption(String option, String directory) {
        if (!"--extensions".equals(option)) throw new IllegalArgumentException("预期选项 --extensions");
        return Path.of(directory);
    }

    private static Sb3Project loadProject(Path path) throws IOException {
        if (path != null) return Sb3Project.load(path);
        try (var input = Lwjgl3Launcher.class.getResourceAsStream("/" + Sb3Packager.PROJECT_ENTRY)) {
            if (input == null) throw new IllegalArgumentException("请指定 SB3 项目路径，当前 JAR 未内嵌项目");
            return Sb3Project.load(input);
        }
    }

    private static void printState(Sb3Project project, Vm vm) throws IOException {
        var output = new StringWriter();
        try (var json = new JsonWriter(output)) {
            json.setOutputType(JsonWriter.OutputType.json);
            json.object().array("targets");
            for (var target : project.targets) {
                json.object()
                    .set("name", target.name)
                    .set("isStage", target.isStage)
                    .set("x", jsonScalar(target.x))
                    .set("y", jsonScalar(target.y))
                    .set("direction", jsonScalar(target.direction))
                    .set("size", jsonScalar(target.size))
                    .set("visible", target.visible)
                    .set("rotationStyle", target.rotationStyle)
                    .set("currentCostume", target.currentCostume)
                    .set("layerOrder", target.layerOrder)
                    .object("variables");
                for (var entry : target.variables.entrySet()) {
                    var variable = entry.getValue();
                    json.object(entry.getKey()).set("name", variable.name)
                        .set("value", jsonScalar(variable.value)).pop();
                }
                json.pop().pop();
            }
            json.pop().array("unsupportedOpcodes");
            for (String opcode : vm.unsupportedOpcodes) json.value(opcode);
            json.pop().pop();
        }
        System.out.println(output);
    }

    private static Object jsonScalar(Object value) {
        return value instanceof Number number && !Double.isFinite(number.doubleValue()) ? number.toString() : value;
    }

    private record Options(Path project, Path extensions, int frames, Path screenshot, boolean state, boolean headless) {
        static Options parse(String[] args) {
            Path project = null;
            Path extensions = null;
            int frames = 0;
            Path screenshot = null;
            boolean state = false;
            boolean headless = false;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--extensions" -> {
                        if (extensions != null || ++i == args.length || args[i].startsWith("--")) {
                            throw new IllegalArgumentException("--extensions 需要一个扩展目录");
                        }
                        extensions = Path.of(args[i]);
                    }
                    case "--frames" -> {
                        if (frames != 0 || ++i == args.length) throw new IllegalArgumentException("--frames 需要一个正整数");
                        frames = Integer.parseInt(args[i]);
                        if (frames <= 0) throw new IllegalArgumentException("--frames 需要一个正整数");
                    }
                    case "--screenshot" -> {
                        if (screenshot != null || ++i == args.length || args[i].startsWith("--")) {
                            throw new IllegalArgumentException("--screenshot 需要一个 PNG 输出路径");
                        }
                        screenshot = Path.of(args[i]);
                    }
                    case "--state" -> state = true;
                    case "--headless" -> headless = true;
                    default -> {
                        if (args[i].startsWith("-")) throw new IllegalArgumentException("未知选项 " + args[i]);
                        if (project != null) throw new IllegalArgumentException("只接受一个 SB3 项目路径");
                        project = Path.of(args[i]);
                    }
                }
            }
            if (headless && frames == 0) throw new IllegalArgumentException("--headless 需要 --frames N");
            if (headless && screenshot != null) throw new IllegalArgumentException("--screenshot 需要桌面窗口");
            return new Options(project, extensions, frames, screenshot, state, headless);
        }
    }
}

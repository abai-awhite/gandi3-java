package org.javedi.probe.launch;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.objectweb.asm.ClassReader;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.service.MixinService;

public final class ProbeLauncher {
    private static final String TARGET = "org.javedi.probe.fixture.Dummy";

    private ProbeLauncher() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            throw new IllegalArgumentException("此验证程序不接受参数");
        }
        Path mod = Files.createTempFile("javedi-hello-mixin-", ".jar");
        try {
            try (InputStream input = ProbeLauncher.class.getResourceAsStream("/mods/hello-mixin-mod.jar")) {
                if (input == null) {
                    throw new IllegalStateException("缺少内嵌示例 mod jar");
                }
                Files.copy(input, mod, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            try (ProbeClassLoader loader = new ProbeClassLoader(mod.toUri().toURL())) {
                verify(loader);
            }
        } finally {
            Files.deleteIfExists(mod);
        }
    }

    private static void verify(ProbeClassLoader loader) throws Exception {
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        Thread.currentThread().setContextClassLoader(loader);
        try {
            byte[] original = loader.classBytes(TARGET);
            int majorVersion = new ClassReader(original).readUnsignedShort(6);
            require(majorVersion == 69, "目标 classfile 必须为 Java25 的 69，实际为 " + majorVersion);
            ProbeMixinService.attach(loader);
            MixinBootstrap.init();
            MixinEnvironment.getDefaultEnvironment().setSide(MixinEnvironment.Side.CLIENT);
            Mixins.addConfiguration("hello-mixin.mixins.json");
            ProbeMixinService service = (ProbeMixinService) MixinService.getService();
            service.enterDefaultPhase();
            loader.setTransformer(service.createTransformer());
            require(!loader.isClassLoaded(TARGET), "目标类在注入前已被加载");
            Class<?> target = Class.forName(TARGET, true, loader);
            Object dummy = target.getDeclaredConstructor().newInstance();
            Object first = target.getMethod("step").invoke(dummy);
            Object second = target.getMethod("step").invoke(dummy);
            require("Hello Mixin #1".equals(first), "第一次调用注入结果错误 " + first);
            require("Hello Mixin #2".equals(second), "第二次调用注入结果错误 " + second);
            require(target.getClassLoader() == loader, "目标类未由自定义加载器定义");
            require(loader.transformedClasses() == 1, "目标类变换数量错误 " + loader.transformedClasses());
            System.out.println("验证通过 Java " + Runtime.version().feature() + " / classfile " + majorVersion
                    + " / " + first + " / " + second + " / 独立内嵌 mod jar");
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}

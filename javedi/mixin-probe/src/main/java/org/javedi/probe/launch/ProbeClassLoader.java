package org.javedi.probe.launch;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.HashSet;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

public final class ProbeClassLoader extends URLClassLoader {
    private final Set<String> invalidClasses = new HashSet<>();
    private IMixinTransformer transformer;
    private int transformedClasses;

    public ProbeClassLoader(URL modUrl) {
        super(new URL[] {modUrl}, ProbeClassLoader.class.getClassLoader());
    }

    public void setTransformer(IMixinTransformer transformer) {
        this.transformer = transformer;
    }

    public int transformedClasses() {
        return transformedClasses;
    }

    public synchronized void registerInvalidClass(String name) {
        invalidClasses.add(name);
    }

    public synchronized boolean isClassLoaded(String name) {
        return findLoadedClass(name) != null;
    }

    public byte[] classBytes(String name) throws IOException, ClassNotFoundException {
        String resource = name.replace('.', '/').concat(".class");
        try (InputStream input = getResourceAsStream(resource)) {
            if (input == null) {
                throw new ClassNotFoundException(name);
            }
            return input.readAllBytes();
        }
    }

    @Override
    protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (invalidClasses.contains(name) || name.startsWith("org.javedi.probe.mod.")) {
            throw new ClassNotFoundException("Mixin 类仅供变换器读取字节码 " + name);
        }
        if (!name.startsWith("org.javedi.probe.fixture.")) {
            return super.loadClass(name, resolve);
        }
        Class<?> loaded = findLoadedClass(name);
        if (loaded == null) {
            if (transformer == null) {
                throw new IllegalStateException("必须先初始化 Mixin 变换器");
            }
            try {
                byte[] original = classBytes(name);
                byte[] transformed = transformer.transformClass(MixinEnvironment.getDefaultEnvironment(), name, original);
                if (new ClassReader(transformed).readUnsignedShort(6) != 69) {
                    throw new AssertionError("Mixin 变换后必须保留 Java25 classfile 69");
                }
                if (!java.util.Arrays.equals(original, transformed)) {
                    transformedClasses++;
                }
                loaded = defineClass(name, transformed, 0, transformed.length);
            } catch (IOException exception) {
                throw new ClassNotFoundException(name, exception);
            }
        }
        if (resolve) {
            resolveClass(loaded);
        }
        return loaded;
    }
}

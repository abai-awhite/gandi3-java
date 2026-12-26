package io.github.janedi.bootstrap;

import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.HashSet;
import java.util.Set;

/** Defines game and Mod classes after Mixin registration, sharing platform libraries with the launcher. */
public final class GameClassLoader extends URLClassLoader {
    private final Set<String> invalidClasses = new HashSet<>();
    private IMixinTransformer transformer;

    public GameClassLoader(URL[] sources) {
        super(sources, GameClassLoader.class.getClassLoader());
    }

    public void setTransformer(IMixinTransformer transformer) {
        this.transformer = transformer;
    }

    public synchronized void registerInvalidClass(String name) {
        invalidClasses.add(name);
    }

    public synchronized boolean isClassLoaded(String name) {
        return findLoadedClass(name) != null;
    }

    public byte[] classBytes(String name) throws IOException, ClassNotFoundException {
        String resource = name.replace('.', '/') + ".class";
        URL location = findResource(resource);
        if (location == null) location = getParent().getResource(resource);
        if (location == null) throw new ClassNotFoundException(name);
        try (var input = location.openStream()) {
            return input.readAllBytes();
        }
    }

    @Override
    protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (invalidClasses.contains(name)) throw new ClassNotFoundException("Mixin 实现类不可直接加载 " + name);
        Class<?> loaded = findLoadedClass(name);
        if (loaded == null) {
            boolean shared = name.startsWith("java.") || name.startsWith("javax.")
                || name.startsWith("jdk.") || name.startsWith("sun.") || name.startsWith("com.sun.")
                || name.startsWith("org.w3c.") || name.startsWith("org.xml.")
                || name.startsWith("com.badlogic.gdx.") || name.startsWith("org.lwjgl.")
                || (name.startsWith("org.spongepowered.") && !name.startsWith("org.spongepowered.asm.synthetic."))
                || name.startsWith("org.objectweb.asm.")
                || name.startsWith("io.github.janedi.bootstrap.")
                || name.equals("io.github.janedi.lwjgl3.StartupHelper");
            if (shared) {
                loaded = super.loadClass(name, false);
            } else {
                try {
                    byte[] transformed;
                    try {
                        byte[] original = classBytes(name);
                        transformed = transformer == null ? original
                            : transformer.transformClass(MixinEnvironment.getDefaultEnvironment(), name, original);
                    } catch (ClassNotFoundException missing) {
                        // Mixin may generate @Args and other synthetic classes without an original resource.
                        transformed = transformer == null ? null
                            : transformer.generateClass(MixinEnvironment.getDefaultEnvironment(), name);
                        if (transformed == null) throw missing;
                    }
                    loaded = defineClass(name, transformed, 0, transformed.length,
                        new java.security.CodeSource(getURLs()[0], (java.security.cert.Certificate[]) null));
                } catch (IOException exception) {
                    throw new ClassNotFoundException(name, exception);
                }
            }
        }
        if (resolve) resolveClass(loaded);
        return loaded;
    }
}

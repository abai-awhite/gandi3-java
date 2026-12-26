package io.github.janedi.bootstrap;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collection;
import java.util.List;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.launch.platform.container.ContainerHandleVirtual;
import org.spongepowered.asm.launch.platform.container.IContainerHandle;
import org.spongepowered.asm.logging.ILogger;
import org.spongepowered.asm.logging.Level;
import org.spongepowered.asm.logging.LoggerAdapterConsole;
import org.spongepowered.asm.mixin.MixinEnvironment.CompatibilityLevel;
import org.spongepowered.asm.mixin.MixinEnvironment.Phase;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.IMixinTransformerFactory;
import org.spongepowered.asm.service.IAdviceProvider;
import org.spongepowered.asm.service.IClassBytecodeProvider;
import org.spongepowered.asm.service.IClassProvider;
import org.spongepowered.asm.service.IClassTracker;
import org.spongepowered.asm.service.IFeatureValidator;
import org.spongepowered.asm.service.IMixinAuditTrail;
import org.spongepowered.asm.service.ITransformer;
import org.spongepowered.asm.service.ITransformerProvider;
import org.spongepowered.asm.service.MixinServiceAbstract;
import org.spongepowered.asm.util.IConsumer;

public final class GameMixinService extends MixinServiceAbstract
        implements IClassProvider, IClassBytecodeProvider, IClassTracker, ITransformerProvider {
    private static GameClassLoader loader;
    private IConsumer<Phase> phaseConsumer;

    @Override
    public void wire(Phase phase, IConsumer<Phase> phaseConsumer) {
        super.wire(phase, phaseConsumer);
        this.phaseConsumer = phaseConsumer;
    }

    public void enterDefaultPhase() {
        phaseConsumer.accept(Phase.DEFAULT);
    }

    public static void attach(GameClassLoader classLoader) {
        loader = classLoader;
    }

    public IMixinTransformer createTransformer() {
        IMixinTransformerFactory factory = getInternal(IMixinTransformerFactory.class);
        if (factory == null) {
            throw new IllegalStateException("Mixin 未提供变换器工厂");
        }
        return factory.createTransformer();
    }

    @Override
    public String getName() {
        return "Javedi-Game";
    }

    @Override
    public boolean isValid() {
        return loader != null;
    }

    @Override
    public CompatibilityLevel getMinCompatibilityLevel() {
        return CompatibilityLevel.JAVA_25;
    }

    @Override
    public CompatibilityLevel getMaxCompatibilityLevel() {
        return CompatibilityLevel.JAVA_25;
    }

    @Override
    public IClassProvider getClassProvider() {
        return this;
    }

    @Override
    public IClassBytecodeProvider getBytecodeProvider() {
        return this;
    }

    @Override
    public ITransformerProvider getTransformerProvider() {
        return this;
    }

    @Override
    public IClassTracker getClassTracker() {
        return this;
    }

    @Override
    public IMixinAuditTrail getAuditTrail() {
        return null;
    }

    @Override
    public IFeatureValidator getFeatureValidator() {
        return IFeatureValidator.ALLOW_ALL;
    }

    @Override
    public IAdviceProvider getAdviceProvider() {
        return IAdviceProvider.GENERIC;
    }

    @Override
    public Collection<String> getPlatformAgents() {
        return List.of();
    }

    @Override
    public IContainerHandle getPrimaryContainer() {
        return new ContainerHandleVirtual("javedi-game");
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        return loader.getResourceAsStream(name);
    }

    @Override
    protected ILogger createLogger(String name) {
        return new StderrLogger(name);
    }

    @Override
    public URL[] getClassPath() {
        return loader.getURLs();
    }

    @Override
    public Class<?> findClass(String name) throws ClassNotFoundException {
        return findClass(name, true);
    }

    @Override
    public Class<?> findClass(String name, boolean initialize) throws ClassNotFoundException {
        return Class.forName(name, initialize, loader);
    }

    @Override
    public Class<?> findAgentClass(String name, boolean initialize) throws ClassNotFoundException {
        return Class.forName(name, initialize, getClass().getClassLoader());
    }

    @Override
    public ClassNode getClassNode(String name) throws ClassNotFoundException, IOException {
        return getClassNode(name, true);
    }

    @Override
    public ClassNode getClassNode(String name, boolean runTransformers) throws ClassNotFoundException, IOException {
        return getClassNode(name, runTransformers, 0);
    }

    @Override
    public ClassNode getClassNode(String name, boolean runTransformers, int readerFlags)
            throws ClassNotFoundException, IOException {
        ClassNode node = new ClassNode();
        new ClassReader(loader.classBytes(name)).accept(node, readerFlags);
        return node;
    }

    @Override
    public void registerInvalidClass(String name) {
        loader.registerInvalidClass(name);
    }

    @Override
    public boolean isClassLoaded(String name) {
        return loader.isClassLoaded(name);
    }

    @Override
    public String getClassRestrictions(String name) {
        return "";
    }

    @Override
    public Collection<ITransformer> getTransformers() {
        return List.of();
    }

    @Override
    public Collection<ITransformer> getDelegatedTransformers() {
        return List.of();
    }

    @Override
    public void addTransformerExclusion(String name) {
    }

    private static final class StderrLogger extends LoggerAdapterConsole {
        private StderrLogger(String name) {
            super(name);
        }

        @Override
        public void log(Level level, String message, Object... parameters) {
            if (level == Level.INFO) {
                FormattedMessage formatted = new FormattedMessage(message, parameters);
                System.err.printf("[%s/%s] %s%n", getId(), level, formatted);
                if (formatted.hasThrowable()) {
                    formatted.getThrowable().printStackTrace(System.err);
                }
                return;
            }
            super.log(level, message, parameters);
        }

        @Override
        public void log(Level level, String message, Throwable throwable) {
            if (level == Level.INFO) {
                System.err.printf("[%s/%s] %s%n", getId(), level, message);
                throwable.printStackTrace(System.err);
                return;
            }
            super.log(level, message, throwable);
        }
    }
}

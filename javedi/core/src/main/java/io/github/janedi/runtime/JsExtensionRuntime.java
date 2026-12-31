package io.github.janedi.runtime;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;

import java.io.Closeable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 直接运行 Gandi/Scratch 作品携带的 JS 扩展（extensionURLs）：作品的 extension.js
 * 以 data URL 存在 SB3 里，这里用 GraalJS 执行并把 getInfo() 声明的块注册进
 * BlockRegistry——作者写扩展无需任何移植，语义与 Gandi 编辑器一致。
 *
 * <p>支持的作品级扩展 API（tw/scratch 风格）：
 * <ul>
 *   <li>{@code Scratch.extensions.register(instance)} 注册扩展实例</li>
 *   <li>{@code getInfo()} 声明 blocks（command / reporter / boolean）与 arguments</li>
 *   <li>util：target（属性读写 + setXY/setDirection/setSize/say）、yield、
 *       stackTimer 三件套（状态存 stackFrame，跨让出持久）、ioQuery、startBranch、
 *       stackFrame 对象、runtime.requestRedraw</li>
 *   <li>Scratch.Cast：toNumber / toString / toBoolean；BlockType/ArgumentType 常量</li>
 * </ul>
 * 命令的让出语义：JS 侧调用 util.yield() 后当前块让出，下一次重入同一块继续；
 * stackTimer 状态存 util.stackFrame，与 Gandi/tw 的「同步让出」模型一致。
 * 引擎级扩展（依赖完整 renderer 的 gandi-physics 等）不在本层支持范围。
 */
public final class JsExtensionRuntime implements BlockExtension, Closeable {
    private final Context context;
    private final Vm vm;
    private final Map<String, JsBlock> jsBlocks = new LinkedHashMap<>();
    private final Map<String, List<String>> jsBlockArguments = new HashMap<>();

    private record JsBlock(Value instance, Value method, boolean reporter) { }

    public JsExtensionRuntime(Vm vm, Map<String, String> sources) {
        this.vm = vm;
        context = Context.newBuilder("js").allowAllAccess(true).build();
        context.getBindings("js").putMember("Scratch", new ScratchBridge());
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            try {
                context.eval("js", entry.getValue());
            } catch (RuntimeException error) {
                System.err.println("JS 扩展 " + entry.getKey() + " 加载失败: " + error.getMessage());
            }
        }
    }

    @Override
    public void register(BlockRegistry registry) {
        for (Map.Entry<String, JsBlock> entry : jsBlocks.entrySet()) {
            JsBlock block = entry.getValue();
            if (block.reporter()) {
                registry.reporter(entry.getKey(), context -> invoke(block, context, false));
            } else {
                registry.command(entry.getKey(), context -> invoke(block, context, true));
            }
        }
    }

    /** JS 扩展声明的 opcode，供诊断展示。 */
    public Set<String> opcodes() {
        return Set.copyOf(jsBlocks.keySet());
    }

    public boolean isEmpty() {
        return jsBlocks.isEmpty();
    }

    private Object invoke(JsBlock block, BlockRegistry.Context context, boolean command) {
        Value method = block.method();
        if (method == null || !method.canExecute()) return null;
        Map<String, Object> args = new LinkedHashMap<>();
        for (String name : jsBlockArguments.getOrDefault(context.opcode(), List.of())) {
            Object value = context.argument(name);
            if (value instanceof Boolean || value instanceof Number || value instanceof String) {
                args.put(name, value);
            } else {
                args.put(name, String.valueOf(value));
            }
        }
        Object result = method.invokeMember("call", block.instance(),
            ProxyObject.fromMap(args), new JsUtil(context)).as(Object.class);
        if (result instanceof Boolean || result instanceof Number || result instanceof String) {
            return result;
        }
        return result == null ? null : String.valueOf(result);
    }

    /** Scratch 全局对象桥：extensions.register + BlockType/ArgumentType/Cast。 */
    public final class ScratchBridge implements ProxyObject {
        @Override
        public Object getMember(String key) {
            return switch (key) {
                case "extensions" -> new ExtensionsBridge();
                case "BlockType" -> ProxyObject.fromMap(Map.of(
                    "COMMAND", "command", "REPORTER", "reporter", "BOOLEAN", "boolean",
                    "CONDITIONAL", "conditional", "HAT", "hat"));
                case "ArgumentType" -> ProxyObject.fromMap(Map.ofEntries(
                    Map.entry("ANGLE", "angle"), Map.entry("BOOLEAN", "boolean"),
                    Map.entry("COLOR", "color"), Map.entry("NUMBER", "number"),
                    Map.entry("STRING", "string"), Map.entry("MATRIX", "matrix"),
                    Map.entry("NOTEDIVIDER", "note-divider"), Map.entry("NOTE", "note")));
                case "Cast" -> new CastBridge();
                default -> null;
            };
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"extensions", "BlockType", "ArgumentType", "Cast"};
        }

        @Override
        public boolean hasMember(String key) {
            return switch (key) {
                case "extensions", "BlockType", "ArgumentType", "Cast" -> true;
                default -> false;
            };
        }

        @Override
        public void putMember(String key, Value value) {
        }

        @Override
        public boolean removeMember(String key) {
            return false;
        }
    }

    /** Scratch.extensions 的宿主视图：register(instance) 捕获扩展实例并解析块声明。 */
    public final class ExtensionsBridge implements ProxyObject {
        @Override
        public Object getMember(String key) {
            return "register".equals(key) ? (ProxyExecutable) arguments -> {
                if (arguments.length > 0) {
                    doRegister(arguments[0]);
                }
                return null;
            } : null;
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"register"};
        }

        @Override
        public boolean hasMember(String key) {
            return key.equals("register");
        }

        @Override
        public void putMember(String key, Value value) {
        }

        @Override
        public boolean removeMember(String key) {
            return false;
        }

        private void doRegister(Object instance) {
            Value instanceValue = context.asValue(instance);
            Value info = instanceValue.getMember("getInfo").execute();
            if (info == null || !info.hasMembers()) return;
            // sb3 序列化时积木 opcode 带「扩展 id_」前缀（example_double）。
            String extensionId = textOf(info.getMember("id"));
            Value blocks = info.getMember("blocks");
            if (blocks == null || !blocks.hasArrayElements()) return;
            for (long index = 0; index < blocks.getArraySize(); index++) {
                Value block = blocks.getArrayElement(index);
                if (block == null || !block.hasMembers()) continue;
                String opcode = textOf(block.getMember("opcode"));
                if (opcode == null || opcode.isBlank()) continue;
                String declaredType = textOf(block.getMember("blockType"));
                String type = declaredType == null ? "" : declaredType.toLowerCase();
                // tw 用字符串（command/reporter/boolean），scratch-vm 用数字（1/2/3）。
                boolean reporter = type.equals("reporter") || type.equals("boolean")
                    || type.equals("2") || type.equals("3");
                List<String> argumentOrder = new ArrayList<>();
                Value arguments = block.getMember("arguments");
                if (arguments != null && arguments.hasMembers()) {
                    for (String name : arguments.getMemberKeys()) {
                        argumentOrder.add(name);
                    }
                }
                Value method = instanceValue.getMember(opcode);
                String sb3Opcode = opcode;
                if (extensionId != null && !extensionId.isBlank()
                    && opcode.indexOf('_') != 0 && !opcode.startsWith(extensionId + "_")) {
                    sb3Opcode = extensionId + "_" + opcode;
                }
                jsBlocks.put(sb3Opcode, new JsBlock(instanceValue, method, reporter));
                jsBlockArguments.put(sb3Opcode, argumentOrder);
                System.err.println("DBG-JS registered " + sb3Opcode + " reporter=" + reporter
                    + " canExecute=" + (method != null && method.canExecute()));
            }
        }
    }

    /** Scratch.Cast：与 scratch-vm Cast 语义一致的最小集合。 */
    public static final class CastBridge implements ProxyObject {
        @Override
        public Object getMember(String key) {
            return switch (key) {
                case "toNumber" -> (ProxyExecutable) arguments -> {
                    if (arguments.length == 0 || arguments[0] == null) return 0.0;
                    Object value = arguments[0];
                    if (value instanceof Boolean flag) return flag ? 1.0 : 0.0;
                    if (value instanceof Number number) return number.doubleValue();
                    try {
                        return Double.parseDouble(String.valueOf(value).trim());
                    } catch (NumberFormatException ignored) {
                        return 0.0;
                    }
                };
                case "toString" -> (ProxyExecutable) arguments ->
                    arguments.length == 0 || arguments[0] == null ? "" : String.valueOf(arguments[0]);
                case "toBoolean" -> (ProxyExecutable) arguments -> {
                    if (arguments.length == 0 || arguments[0] == null) return false;
                    return Vm.bool(arguments[0]);
                };
                default -> null;
            };
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"toNumber", "toString", "toBoolean"};
        }

        @Override
        public boolean hasMember(String key) {
            return key.equals("toNumber") || key.equals("toString") || key.equals("toBoolean");
        }

        @Override
        public void putMember(String key, Value value) {
        }

        @Override
        public boolean removeMember(String key) {
            return false;
        }
    }

    /**
     * JS 调用的 util 对象（Gandi/tw 风格）。stackTimer 状态与 stackFrame 存在
     * BlockRegistry.Context 的跨让出槽里，重入同一块时恢复。
     */
    public final class JsUtil implements ProxyObject {
        private final BlockRegistry.Context context;
        private final Map<String, Object> stackFrame;
        private boolean yielded;

        @SuppressWarnings("unchecked")
        JsUtil(BlockRegistry.Context context) {
            this.context = context;
            Object persisted = context.state();
            this.stackFrame = persisted instanceof Map<?, ?> map ? (Map<String, Object>) map : new HashMap<>();
        }

        private void saveStackFrame() {
            context.state(stackFrame);
        }

        private double now() {
            return System.currentTimeMillis();
        }

        @Override
        public Object getMember(String key) {
            return switch (key) {
                case "target" -> new TargetProxy(context.target());
                case "stackFrame" -> ProxyObject.fromMap(stackFrame);
                case "runtime" -> new RuntimeProxy();
                case "yield" -> (ProxyExecutable) arguments -> {
                    yielded = true;
                    saveStackFrame();
                    return null;
                };
                case "stackTimerNeedsInit" -> (ProxyExecutable) arguments -> stackFrame.get("__timerStart") == null;
                case "startStackTimer" -> (ProxyExecutable) arguments -> {
                    double ms = arguments.length > 0 && arguments[0].isNumber()
                        ? arguments[0].asDouble() : toDoubleValues(arguments, 0);
                    stackFrame.put("__timerStart", now());
                    stackFrame.put("__timerMs", ms);
                    saveStackFrame();
                    // startStackTimer 自带一次让出：时长到之前每轮重入本块。
                    context.waitFor(ms / 1000.0);
                    yielded = true;
                    return null;
                };
                case "stackTimerFinished" -> (ProxyExecutable) arguments -> {
                    Object start = stackFrame.get("__timerStart");
                    Object duration = stackFrame.get("__timerMs");
                    return start instanceof Number started && duration instanceof Number limit
                        && now() - started.doubleValue() >= limit.doubleValue();
                };
                case "startBranch" -> (ProxyExecutable) arguments -> {
                    // 作品级扩展极少用分支控制：记录为让出，交由下一次重入近似。
                    yielded = true;
                    saveStackFrame();
                    return null;
                };
                case "startFrame" -> (ProxyExecutable) arguments -> null;
                case "ioQuery" -> (ProxyExecutable) arguments -> ioQuery(arguments);
                default -> null;
            };
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"target", "stackFrame", "runtime"};
        }

        @Override
        public boolean hasMember(String key) {
            return switch (key) {
                case "target", "stackFrame", "runtime", "yield", "stackTimerNeedsInit",
                     "startStackTimer", "stackTimerFinished", "startBranch", "startFrame",
                     "ioQuery" -> true;
                default -> false;
            };
        }

        @Override
        public void putMember(String key, Value value) {
            // util 自身属性不开放写入；stackFrame 的写走 ProxyObject.fromMap。
        }

        @Override
        public boolean removeMember(String key) {
            return false;
        }

        /** GraalJS 通过反射识别 invokeMember 方法来支持 ProxyObject 的方法调用。 */
        public Object invokeMember(String name, Object... arguments) {
            Object member = getMember(name);
            if (member instanceof ProxyExecutable executable) {
                Value[] values = new Value[arguments.length];
                for (int index = 0; index < arguments.length; index++) {
                    values[index] = Value.asValue(arguments[index]);
                }
                return executable.execute(values);
            }
            return member;
        }

        private Object ioQuery(Object[] arguments) {
            if (arguments.length < 2) return null;
            String device = String.valueOf(arguments[0]);
            String method = String.valueOf(arguments[1]);
            return switch (device + "." + method) {
                case "keyboard.getKeyIsDown" -> {
                    if (arguments.length > 2) {
                        String key = String.valueOf(arguments[2]);
                        yield key.equalsIgnoreCase("any")
                            ? !vm.keys.isEmpty() : vm.keys.contains(key.toLowerCase());
                    }
                    yield false;
                }
                case "mouse.getScratchX" -> vm.mouseX;
                case "mouse.getScratchY" -> vm.mouseY;
                case "mouse.getMousePressed" -> vm.mouseDown;
                default -> null;
            };
        }
    }

    /** util.target 的属性与方法视图：x/y/size/direction/visible/name + setXY/setDirection/setSize/say。 */
    public final class TargetProxy implements ProxyObject {
        private final Sb3Project.Target target;

        TargetProxy(Sb3Project.Target target) {
            this.target = target;
        }

        @Override
        public Object getMember(String key) {
            return switch (key) {
                case "x" -> target.x;
                case "y" -> target.y;
                case "size" -> target.size;
                case "direction" -> target.direction;
                case "visible" -> target.visible;
                case "name" -> target.name;
                case "setXY" -> (ProxyExecutable) arguments -> {
                    if (arguments.length > 1) {
                        target.x = (float) toDouble(arguments, 0);
                        target.y = (float) toDouble(arguments, 1);
                        if (target.visible) vm.redrawRequested = true;
                    }
                    return null;
                };
                case "setDirection" -> (ProxyExecutable) arguments -> {
                    if (arguments.length > 0) {
                        target.direction = (float) toDouble(arguments, 0);
                        if (target.visible) vm.redrawRequested = true;
                    }
                    return null;
                };
                case "setSize" -> (ProxyExecutable) arguments -> {
                    if (arguments.length > 0) {
                        target.size = (float) toDouble(arguments, 0);
                        if (target.visible) vm.redrawRequested = true;
                    }
                    return null;
                };
                case "say" -> (ProxyExecutable) arguments -> {
                    String text = arguments.length > 0 ? String.valueOf(arguments[0]) : "";
                    vm.setBubble(target, text.isEmpty() ? null : text, false);
                    return null;
                };
                case "getCostumeNumber" -> (ProxyExecutable) arguments -> target.currentCostume + 1;
                default -> null;
            };
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"x", "y", "size", "direction", "visible", "name",
                "setXY", "setDirection", "setSize", "say", "getCostumeNumber"};
        }

        @Override
        public boolean hasMember(String key) {
            return switch (key) {
                case "x", "y", "size", "direction", "visible", "name",
                     "setXY", "setDirection", "setSize", "say", "getCostumeNumber" -> true;
                default -> false;
            };
        }

        @Override
        public void putMember(String key, Value value) {
            switch (key) {
                case "x" -> target.x = (float) value.asDouble();
                case "y" -> target.y = (float) value.asDouble();
                case "size" -> target.size = (float) value.asDouble();
                case "direction" -> target.direction = (float) value.asDouble();
                default -> { }
            }
        }

        @Override
        public boolean removeMember(String key) {
            return false;
        }

        /** GraalJS 通过反射识别 invokeMember 方法来支持 ProxyObject 的方法调用。 */
        public Object invokeMember(String name, Object... arguments) {
            Object member = getMember(name);
            if (member instanceof ProxyExecutable executable) {
                Value[] values = new Value[arguments.length];
                for (int index = 0; index < arguments.length; index++) {
                    values[index] = Value.asValue(arguments[index]);
                }
                return executable.execute(values);
            }
            return member;
        }
    }

    /** util.runtime 的最小视图：宽高、目标数、请求重绘。 */
    public final class RuntimeProxy implements ProxyObject {
        @Override
        public Object getMember(String key) {
            return switch (key) {
                case "stageWidth" -> vm.project.stageWidth;
                case "stageHeight" -> vm.project.stageHeight;
                case "targetCount" -> vm.project.targets.size();
                case "requestRedraw" -> (ProxyExecutable) arguments -> {
                    vm.redrawRequested = true;
                    return null;
                };
                default -> null;
            };
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"stageWidth", "stageHeight", "targetCount"};
        }

        @Override
        public boolean hasMember(String key) {
            return switch (key) {
                case "stageWidth", "stageHeight", "targetCount", "requestRedraw" -> true;
                default -> false;
            };
        }

        @Override
        public void putMember(String key, Value value) {
        }

        @Override
        public boolean removeMember(String key) {
            return false;
        }

        /** GraalJS 通过反射识别 invokeMember 方法来支持 ProxyObject 的方法调用。 */
        public Object invokeMember(String name, Object... arguments) {
            Object member = getMember(name);
            if (member instanceof ProxyExecutable executable) {
                Value[] values = new Value[arguments.length];
                for (int index = 0; index < arguments.length; index++) {
                    values[index] = Value.asValue(arguments[index]);
                }
                return executable.execute(values);
            }
            return member;
        }
    }

    private static double toDouble(Object[] arguments, int index) {
        if (index >= arguments.length) return 0;
        Object value = arguments[index];
        if (value instanceof Number number) return number.doubleValue();
        if (value instanceof Boolean flag) return flag ? 1 : 0;
        try {
            return Double.parseDouble(String.valueOf(value).trim());
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static double toDoubleValues(Value[] arguments, int index) {
        if (index >= arguments.length) return 0;
        Value value = arguments[index];
        if (value.isNumber()) return value.asDouble();
        if (value.isBoolean()) return value.asBoolean() ? 1 : 0;
        try {
            return Double.parseDouble(value.as(String.class).trim());
        } catch (RuntimeException ignored) {
            return 0;
        }
    }

    private static String textOf(Value value) {
        if (value == null) return null;
        try {
            return value.as(String.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    @Override
    public void close() {
        context.close();
    }
}

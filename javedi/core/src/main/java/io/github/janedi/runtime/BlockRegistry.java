package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonValue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/** SB3 opcode 到 Java 实现的映射。每个 VM 持有自己的注册表和扩展状态。 */
public final class BlockRegistry {
    @FunctionalInterface
    public interface Command {
        void execute(Context context);
    }

    public static final class Context {
        private final Sb3Project project;
        private final Sb3Project.Target target;
        private final JsonValue block;
        private final Function<String, Object> inputs;
        private final Map<String, Object> arguments = new LinkedHashMap<>();
        private boolean yielded;
        private double waitSeconds;
        private Object state;

        Context(Sb3Project project, Sb3Project.Target target, JsonValue block,
                Function<String, Object> inputs) {
            this.project = project;
            this.target = target;
            this.block = block;
            this.inputs = inputs;
        }

        public String opcode() {
            return block.getString("opcode", "");
        }

        public JsonValue block() {
            return block;
        }

        /** 跨让出的块级状态槽（JS 扩展的 util.stackFrame 由此持久化）。 */
        public Object state() {
            return state;
        }

        public void state(Object value) {
            state = value;
        }

        public Sb3Project project() {
            return project;
        }

        public Sb3Project.Target target() {
            return target;
        }

        /** 同一参数只求值一次，保留随机数等 reporter 的执行语义。 */
        public Object argument(String name) {
            return arguments.computeIfAbsent(name, key -> {
                JsonValue values = block.get("inputs");
                if (values != null && values.has(key)) {
                    return inputs.apply(key);
                }
                JsonValue fields = block.get("fields");
                JsonValue field = fields == null ? null : fields.get(key);
                return field == null || field.size == 0 ? "" : Sb3Project.scalar(field.get(0));
            });
        }

        public String text(String name) {
            return String.valueOf(argument(name));
        }

        public double number(String name) {
            return Vm.num(argument(name));
        }

        /** 让出本帧，即使 seconds 为零也在下一次 step 才继续。 */
        public void waitFor(double seconds) {
            yielded = true;
            waitSeconds = Double.isNaN(seconds) ? 0 : Math.max(0, seconds);
        }

        boolean yielded() {
            return yielded;
        }

        double waitSeconds() {
            return waitSeconds;
        }
    }

    private final Map<String, Command> commands = new LinkedHashMap<>();
    private final Map<String, Function<Context, Object>> reporters = new LinkedHashMap<>();

    public void command(String opcode, Command implementation) {
        requireAvailable(opcode);
        commands.put(opcode, Objects.requireNonNull(implementation));
    }

    public void reporter(String opcode, Function<Context, Object> implementation) {
        requireAvailable(opcode);
        reporters.put(opcode, Objects.requireNonNull(implementation));
    }

    /** 是否已有该 opcode（Java 内置实现优先于 JS 扩展注册）。 */
    public boolean contains(String opcode) {
        return commands.containsKey(opcode) || reporters.containsKey(opcode);
    }

    public Set<String> opcodes() {
        var result = new java.util.LinkedHashSet<>(commands.keySet());
        result.addAll(reporters.keySet());
        return Set.copyOf(result);
    }

    private void requireAvailable(String opcode) {
        if (opcode == null || opcode.isBlank()) {
            throw new IllegalArgumentException("opcode must not be blank");
        }
        if (commands.containsKey(opcode) || reporters.containsKey(opcode)) {
            throw new IllegalArgumentException("Duplicate extension opcode: " + opcode);
        }
    }

    Command command(String opcode) {
        return commands.get(opcode);
    }

    Function<Context, Object> reporter(String opcode) {
        return reporters.get(opcode);
    }
}

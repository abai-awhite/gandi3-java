package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonValue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

public final class Vm {
    private static final int BUDGET = 10000;
    private final Sb3Project project;
    private final List<ThreadState> threads = new ArrayList<>();
    private final Set<String> keys = new HashSet<>();
    public final Set<String> unsupportedOpcodes = new LinkedHashSet<>();
    private final Random random = new Random();
    private final BlockRegistry extensions = new BlockRegistry();
    private final PenExtension pen = new PenExtension(extensions);
    private int evaluationBudget;

    private static final class Frame {
        String next;
        String body;
        int remaining;
        boolean forever;
        boolean loop;

        Frame(String next) {
            this.next = next;
        }
    }

    private static final class ThreadState {
        final Sb3Project.Target target;
        final Deque<Frame> stack = new ArrayDeque<>();
        double wait;
        boolean stopped;

        ThreadState(Sb3Project.Target target, String next) {
            this.target = target;
            stack.push(new Frame(next));
        }
    }

    public Vm(Sb3Project project) {
        this.project = Objects.requireNonNull(project);
        new StringsExtension(extensions);
        new ComparisonsExtension(extensions);
    }

    public BlockRegistry extensions() {
        return extensions;
    }

    public PenExtension pen() {
        return pen;
    }

    public void greenFlag() {
        threads.clear();
        keys.clear();
        unsupportedOpcodes.clear();
        for (Sb3Project.Target target : project.targets) {
            target.reset();
        }
        startHats("event_whenflagclicked", null);
    }

    public void keyDown(String key) {
        String normalized = key.toLowerCase(Locale.ROOT);
        if (keys.add(normalized)) {
            startHats("event_whenkeypressed", normalized);
        }
    }

    public void keyUp(String key) {
        keys.remove(key.toLowerCase(Locale.ROOT));
    }

    public void broadcast(String message) {
        startHats("event_whenbroadcastreceived", message);
    }

    private void startHats(String opcode, String value) {
        for (Sb3Project.Target target : project.targets) {
            for (JsonValue block : target.blocks.values()) {
                if (!opcode.equals(block.getString("opcode", ""))) {
                    continue;
                }
                String fieldName = opcode.equals("event_whenkeypressed") ? "KEY_OPTION" : "BROADCAST_OPTION";
                String option = field(block, fieldName, 0);
                boolean anyKey = opcode.equals("event_whenkeypressed") && option.equalsIgnoreCase("any");
                if (value != null && !option.equalsIgnoreCase(value) && !anyKey) {
                    continue;
                }
                String next = block.getString("next", null);
                if (next != null) {
                    threads.add(new ThreadState(target, next));
                }
            }
        }
    }

    public void step(float delta) {
        if (!Float.isFinite(delta) || delta < 0) {
            throw new IllegalArgumentException("delta must be finite and non-negative");
        }
        int budget = BUDGET;
        int scheduled = threads.size();
        for (int index = 0; index < scheduled && budget > 0; index++) {
            ThreadState thread = threads.get(index);
            if (thread.wait > 0) {
                thread.wait -= delta;
                if (thread.wait > 0) {
                    continue;
                }
            }
            int threadBudget = Math.max(1, budget / (scheduled - index));
            while (!thread.stopped && !thread.stack.isEmpty() && budget > 0 && threadBudget > 0) {
                budget--;
                threadBudget--;
                if (thread.stack.size() > 1024) {
                    unsupportedOpcodes.add("runtime_stack_limit");
                    thread.stopped = true;
                    break;
                }
                Frame frame = thread.stack.peek();
                if (frame.next == null) {
                    if (frame.forever || --frame.remaining > 0) {
                        frame.next = frame.body;
                        break;
                    }
                    thread.stack.pop();
                    if (frame.loop) {
                        break;
                    }
                    continue;
                }
                JsonValue block = thread.target.blocks.get(frame.next);
                if (block == null) {
                    frame.next = null;
                    continue;
                }
                frame.next = block.getString("next", null);
                evaluationBudget = 1000;
                if (execute(thread, block)) {
                    break;
                }
            }
        }
        threads.removeIf(thread -> thread.stopped || thread.stack.isEmpty());
    }

    private boolean execute(ThreadState thread, JsonValue block) {
        Sb3Project.Target target = thread.target;
        String opcode = block.getString("opcode", "");
        float oldX = target.x;
        float oldY = target.y;
        switch (opcode) {
            case "motion_movesteps" -> {
                double steps = num(input(thread, block, "STEPS"));
                target.x += (float) (Math.sin(Math.toRadians(target.direction)) * steps);
                target.y += (float) (Math.cos(Math.toRadians(target.direction)) * steps);
            }
            case "motion_turnright" -> target.direction = direction(target.direction + num(input(thread, block, "DEGREES")));
            case "motion_turnleft" -> target.direction = direction(target.direction - num(input(thread, block, "DEGREES")));
            case "motion_pointindirection" -> target.direction = direction(num(input(thread, block, "DIRECTION")));
            case "motion_gotoxy" -> {
                target.x = (float) num(input(thread, block, "X"));
                target.y = (float) num(input(thread, block, "Y"));
            }
            case "motion_changexby" -> target.x += (float) num(input(thread, block, "DX"));
            case "motion_setx" -> target.x = (float) num(input(thread, block, "X"));
            case "motion_changeyby" -> target.y += (float) num(input(thread, block, "DY"));
            case "motion_sety" -> target.y = (float) num(input(thread, block, "Y"));
            case "looks_show" -> target.visible = true;
            case "looks_hide" -> target.visible = false;
            case "looks_setsizeto" -> target.size = (float) Math.max(0, num(input(thread, block, "SIZE")));
            case "looks_changesizeby" -> target.size = (float) Math.max(0, target.size + num(input(thread, block, "CHANGE")));
            case "looks_nextcostume" -> {
                if (!target.costumes.isEmpty()) {
                    target.currentCostume = Math.floorMod(target.currentCostume + 1, target.costumes.size());
                }
            }
            case "looks_switchcostumeto" -> costume(target, input(thread, block, "COSTUME"));
            case "data_setvariableto", "data_changevariableby" -> {
                Sb3Project.Variable variable = variable(target, field(block, "VARIABLE", 1), field(block, "VARIABLE", 0));
                if (variable != null) {
                    Object value = input(thread, block, "VALUE");
                    variable.value = opcode.equals("data_setvariableto") ? value : num(variable.value) + num(value);
                }
            }
            case "control_wait" -> {
                thread.wait = Math.max(0, num(input(thread, block, "DURATION")));
                return true;
            }
            case "control_repeat", "control_forever" -> {
                Frame loop = new Frame(reference(block, "SUBSTACK"));
                loop.body = loop.next;
                loop.loop = true;
                loop.forever = opcode.equals("control_forever");
                double times = Math.floor(num(input(thread, block, "TIMES")) + .5);
                loop.remaining = (int) Math.max(0, Math.min(Integer.MAX_VALUE, times));
                if (loop.forever || loop.remaining > 0) {
                    thread.stack.push(loop);
                }
            }
            case "control_if", "control_if_else" -> {
                String branch = null;
                if (bool(input(thread, block, "CONDITION"))) {
                    branch = reference(block, "SUBSTACK");
                } else if (opcode.equals("control_if_else")) {
                    branch = reference(block, "SUBSTACK2");
                }
                if (branch != null) {
                    thread.stack.push(new Frame(branch));
                }
            }
            case "control_stop" -> {
                String mode = field(block, "STOP_OPTION", 0);
                if (mode.equals("all")) {
                    for (ThreadState other : threads) {
                        other.stopped = true;
                    }
                } else if (mode.equals("other scripts in sprite")) {
                    for (ThreadState other : threads) {
                        if (other != thread && other.target == target) {
                            other.stopped = true;
                        }
                    }
                } else {
                    thread.stopped = true;
                }
            }
            case "event_broadcast" -> broadcast(String.valueOf(input(thread, block, "BROADCAST_INPUT")));
            default -> {
                BlockRegistry.Command command = extensions.command(opcode);
                if (command == null) {
                    unsupportedOpcodes.add(opcode);
                } else {
                    var context = new BlockRegistry.Context(project, target, block,
                        name -> input(thread, block, name));
                    command.execute(context);
                    if (target.x != oldX || target.y != oldY) pen.moved(target, oldX, oldY);
                    if (context.yielded()) {
                        thread.wait = context.waitSeconds();
                        return true;
                    }
                    return false;
                }
            }
        }
        if (target.x != oldX || target.y != oldY) pen.moved(target, oldX, oldY);
        return false;
    }

    private Object input(ThreadState thread, JsonValue block, String name) {
        JsonValue inputs = block.get("inputs");
        JsonValue descriptor = inputs == null ? null : inputs.get(name);
        if (descriptor == null || descriptor.size < 2) {
            return "";
        }
        return evaluate(thread, inputValue(descriptor), 0);
    }

    private static JsonValue inputValue(JsonValue descriptor) {
        JsonValue active = descriptor.get(1);
        return active.isNull() && descriptor.size > 2 ? descriptor.get(2) : active;
    }

    private Object evaluate(ThreadState thread, JsonValue value, int depth) {
        if (depth > 100 || evaluationBudget-- <= 0) {
            unsupportedOpcodes.add("runtime_expression_limit");
            return "";
        }
        if (value == null || value.isNull()) {
            return "";
        }
        if (value.isArray()) {
            if (value.size < 2) {
                return "";
            }
            int type = value.getInt(0);
            if (type == 12) {
                String id = value.size > 2 ? value.getString(2) : "";
                Sb3Project.Variable variable = variable(thread.target, id, value.getString(1));
                return variable == null ? 0 : variable.value;
            }
            if (type < 4 || type > 11) {
                unsupportedOpcodes.add(type == 13 ? "data_listcontents" : "input_primitive_" + type);
                return "";
            }
            return Sb3Project.scalar(value.get(1));
        }
        if (!value.isString()) {
            return Sb3Project.scalar(value);
        }
        JsonValue block = thread.target.blocks.get(value.asString());
        if (block == null) {
            return "";
        }
        String opcode = block.getString("opcode", "");
        return switch (opcode) {
            case "math_number", "math_integer", "math_whole_number", "math_positive_number", "math_angle" -> field(block, "NUM", 0);
            case "text" -> field(block, "TEXT", 0);
            case "event_broadcast_menu" -> field(block, "BROADCAST_OPTION", 0);
            case "looks_costume" -> field(block, "COSTUME", 0);
            case "data_variable" -> {
                Sb3Project.Variable variable = variable(thread.target, field(block, "VARIABLE", 1), field(block, "VARIABLE", 0));
                yield variable == null ? 0 : variable.value;
            }
            case "motion_xposition" -> thread.target.x;
            case "motion_yposition" -> thread.target.y;
            case "motion_direction" -> thread.target.direction;
            case "operator_add" -> num(nested(thread, block, "NUM1", depth)) + num(nested(thread, block, "NUM2", depth));
            case "operator_subtract" -> num(nested(thread, block, "NUM1", depth)) - num(nested(thread, block, "NUM2", depth));
            case "operator_multiply" -> num(nested(thread, block, "NUM1", depth)) * num(nested(thread, block, "NUM2", depth));
            case "operator_divide" -> num(nested(thread, block, "NUM1", depth)) / num(nested(thread, block, "NUM2", depth));
            case "operator_mod" -> {
                double dividend = num(nested(thread, block, "NUM1", depth));
                double divisor = num(nested(thread, block, "NUM2", depth));
                yield ((dividend % divisor) + divisor) % divisor;
            }
            case "operator_round" -> Math.floor(num(nested(thread, block, "NUM", depth)) + .5);
            case "operator_random" -> {
                double from = num(nested(thread, block, "FROM", depth));
                double to = num(nested(thread, block, "TO", depth));
                double low = Math.min(from, to);
                double high = Math.max(from, to);
                if (from == Math.rint(from) && to == Math.rint(to)) {
                    yield Math.floor(random.nextDouble() * (high - low + 1)) + low;
                }
                yield random.nextDouble() * (high - low) + low;
            }
            case "operator_equals" -> compare(nested(thread, block, "OPERAND1", depth), nested(thread, block, "OPERAND2", depth)) == 0;
            case "operator_gt" -> compare(nested(thread, block, "OPERAND1", depth), nested(thread, block, "OPERAND2", depth)) > 0;
            case "operator_lt" -> compare(nested(thread, block, "OPERAND1", depth), nested(thread, block, "OPERAND2", depth)) < 0;
            case "operator_and" -> bool(nested(thread, block, "OPERAND1", depth)) && bool(nested(thread, block, "OPERAND2", depth));
            case "operator_or" -> bool(nested(thread, block, "OPERAND1", depth)) || bool(nested(thread, block, "OPERAND2", depth));
            case "operator_not" -> !bool(nested(thread, block, "OPERAND", depth));
            default -> {
                var reporter = extensions.reporter(opcode);
                if (reporter == null) {
                    unsupportedOpcodes.add(opcode);
                    yield "";
                }
                var context = new BlockRegistry.Context(project, thread.target, block,
                    name -> nested(thread, block, name, depth));
                Object result = reporter.apply(context);
                yield result == null ? "" : result;
            }
        };
    }

    private Object nested(ThreadState thread, JsonValue block, String name, int depth) {
        JsonValue inputs = block.get("inputs");
        JsonValue descriptor = inputs == null ? null : inputs.get(name);
        return descriptor == null || descriptor.size < 2 ? "" : evaluate(thread, inputValue(descriptor), depth + 1);
    }

    private static String reference(JsonValue block, String name) {
        JsonValue inputs = block.get("inputs");
        JsonValue descriptor = inputs == null ? null : inputs.get(name);
        return descriptor != null && descriptor.size > 1 && descriptor.get(1).isString() ? descriptor.getString(1) : null;
    }

    private static String field(JsonValue block, String name, int index) {
        JsonValue fields = block.get("fields");
        JsonValue field = fields == null ? null : fields.get(name);
        return field != null && field.size > index && !field.get(index).isNull() ? field.get(index).asString() : "";
    }

    private Sb3Project.Variable variable(Sb3Project.Target target, String id, String name) {
        Sb3Project.Variable variable = target.variables.get(id);
        if (variable != null) {
            return variable;
        }
        for (Sb3Project.Target candidate : project.targets) {
            if (candidate.isStage) {
                variable = candidate.variables.get(id);
                if (variable != null) {
                    return variable;
                }
            }
        }
        if (id.isEmpty()) {
            for (Sb3Project.Variable candidate : target.variables.values()) {
                if (candidate.name.equals(name)) {
                    return candidate;
                }
            }
            for (Sb3Project.Target stage : project.targets) {
                if (stage.isStage) {
                    for (Sb3Project.Variable candidate : stage.variables.values()) {
                        if (candidate.name.equals(name)) {
                            return candidate;
                        }
                    }
                }
            }
        }
        return null;
    }

    static double num(Object value) {
        try {
            double number = Double.parseDouble(String.valueOf(value).trim());
            return Double.isNaN(number) ? 0 : number;
        } catch (NumberFormatException ignored) {
            return value instanceof Boolean && (Boolean) value ? 1 : 0;
        }
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean booleanValue) {
            return booleanValue;
        }
        if (value instanceof Number number) {
            return number.doubleValue() != 0 && !Double.isNaN(number.doubleValue());
        }
        String text = String.valueOf(value);
        return !text.isEmpty() && !text.equals("0") && !text.equalsIgnoreCase("false");
    }

    private static int compare(Object left, Object right) {
        try {
            String leftText = String.valueOf(left).trim();
            String rightText = String.valueOf(right).trim();
            if (!leftText.isEmpty() && !rightText.isEmpty()) {
                return Double.compare(Double.parseDouble(leftText), Double.parseDouble(rightText));
            }
        } catch (NumberFormatException ignored) {
        }
        return String.valueOf(left).compareToIgnoreCase(String.valueOf(right));
    }

    private static float direction(double value) {
        return (float) (((value + 180) % 360 + 360) % 360 - 180);
    }

    private static void costume(Sb3Project.Target target, Object value) {
        if (target.costumes.isEmpty()) {
            return;
        }
        String name = String.valueOf(value);
        for (int index = 0; index < target.costumes.size(); index++) {
            if (target.costumes.get(index).name.equals(name)) {
                target.currentCostume = index;
                return;
            }
        }
        try {
            int number = (int) Math.floor(Double.parseDouble(name));
            target.currentCostume = Math.floorMod(number - 1, target.costumes.size());
        } catch (NumberFormatException ignored) {
        }
    }
}

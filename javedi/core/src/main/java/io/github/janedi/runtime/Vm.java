package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

public final class Vm {
    private static final int BUDGET = 10000;
    /** 按下后指针移动超过该舞台距离即视为拖动，松开时不再触发点击帽。 */
    private static final double DRAG_THRESHOLD = 2.0;
    /** 对齐 Gandi Sequencer.WARP_TIME：warp 线程单次运行最多占用 500ms。 */
    private static final long WARP_TIME_NANOS = 500_000_000L;
    private static final int WARP_SAFETY_OPS = 20_000_000;
    private final Sb3Project project;
    private final List<ThreadState> threads = new ArrayList<>();
    private final Set<String> keys = new HashSet<>();
    public final Set<String> unsupportedOpcodes = new LinkedHashSet<>();
    private final Random random = new Random();
    private final BlockRegistry extensions = new BlockRegistry();
    private final PenExtension pen;
    private final ScratchGeometry geometry;
    private final CollisionShapes collisionShapes;
    private int evaluationBudget;
    private double mouseX;
    private double mouseY;
    private boolean mouseDown;
    private Sb3Project.Target mousePressTarget;
    private double mousePressX;
    private double mousePressY;
    private boolean mouseDragged;

    private static final class Frame {
        String next;
        String body;
        int remaining;
        boolean forever;
        boolean loop;
        boolean warp;
        JsonValue condition;
        boolean checkCondition;
        Sb3Project.Target blockTarget;
        Map<String, Object> parameters;
        String procedure;

        Frame(String next, Sb3Project.Target blockTarget) {
            this.next = next;
            this.blockTarget = blockTarget;
            parameters = Map.of();
        }

        Frame(String next, Frame parent) {
            this(next, parent.blockTarget);
            parameters = parent.parameters;
            warp = parent.warp;
        }
    }

    private static final class ThreadState {
        final Sb3Project.Target target;
        final String hatOpcode;
        final Deque<Frame> stack = new ArrayDeque<>();
        double wait;
        boolean stopped;

        ThreadState(Sb3Project.Target target, String next, String hatOpcode) {
            this.target = target;
            this.hatOpcode = hatOpcode;
            stack.push(new Frame(next, target));
        }
    }

    public Vm(Sb3Project project) {
        this.project = Objects.requireNonNull(project);
        this.pen = new PenExtension(extensions, project.stageWidth, project.stageHeight);
        this.geometry = new ScratchGeometry(project);
        this.collisionShapes = new CollisionShapes();
        new StringsExtension(extensions);
        new ComparisonsExtension(extensions);
        new CoreBlocksExtension(extensions, this);
    }

    public BlockRegistry extensions() {
        return extensions;
    }

    public PenExtension pen() {
        return pen;
    }

    public void mousePosition(float x, float y) {
        if (!Float.isFinite(x) || !Float.isFinite(y)) return;
        if (mouseDown && !mouseDragged) {
            double dx = x - mousePressX;
            double dy = y - mousePressY;
            if (dx * dx + dy * dy > DRAG_THRESHOLD * DRAG_THRESHOLD) mouseDragged = true;
        }
        mouseX = x;
        mouseY = y;
    }

    /** 左键按下/松开；按 Gandi Mouse 语义在点击位置触发角色/舞台点击帽。 */
    public void mouseButton(boolean down) {
        boolean wasDown = mouseDown;
        mouseDown = down;
        if (down && !wasDown) {
            mousePressX = mouseX;
            mousePressY = mouseY;
            mouseDragged = false;
            mousePressTarget = pickTarget(mouseX, mouseY);
            // 不可拖动角色在按下时触发；可拖动角色等松开且未拖动时再触发。
            if (mousePressTarget != null && !mousePressTarget.draggable) {
                activateClickHats(mousePressTarget);
            }
        } else if (!down && wasDown) {
            Sb3Project.Target pressed = mousePressTarget;
            boolean dragged = mouseDragged;
            mousePressTarget = null;
            mouseDragged = false;
            if (pressed != null && pressed.draggable && !dragged && insideStage()) {
                activateClickHats(pressed);
            }
        }
    }

    /** 窗口失焦、暂停等场景清空输入状态，且不触发点击帽。 */
    public void clearInput() {
        keys.clear();
        mouseDown = false;
        mousePressTarget = null;
        mouseDragged = false;
    }

    private boolean insideStage() {
        return mouseX >= -project.stageWidth / 2.0 && mouseX <= project.stageWidth / 2.0
            && mouseY >= -project.stageHeight / 2.0 && mouseY <= project.stageHeight / 2.0;
    }

    /** 舞台最上层可见角色（按 layerOrder，与绘制顺序一致）；没点到角色则返回舞台。 */
    private Sb3Project.Target pickTarget(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !insideStage()) return null;
        Sb3Project.Target stage = null;
        Sb3Project.Target best = null;
        for (Sb3Project.Target target : project.targets) {
            if (target.isStage) {
                if (stage == null) stage = target;
                continue;
            }
            if (!target.visible || target.costumes.isEmpty()) continue;
            double ghost = Double.isFinite(target.ghost) ? Math.max(0, Math.min(100, target.ghost)) : 0;
            if (ghost >= 100) continue;
            if (best != null && target.layerOrder < best.layerOrder) continue;
            // 对齐 Gandi renderer.pick：按可见像素轮廓选取，不用手绘碰撞体。
            if (geometry.touchingPoint(target, x, y)) best = target;
        }
        return best != null ? best : stage;
    }

    /** Gandi Mouse._activateClickHats：两种点击帽都只在该 target 上启动并重启旧线程。 */
    private void activateClickHats(Sb3Project.Target target) {
        startHats("event_whenthisspriteclicked", null, target, true);
        startHats("event_whenstageclicked", null, target, true);
    }

    public double mouseX() {
        return mouseX;
    }

    public double mouseY() {
        return mouseY;
    }

    public boolean mouseDown() {
        return mouseDown;
    }

    boolean touching(Sb3Project.Target target, String menu) {
        if ("_edge_".equals(menu)) return geometry.touchingEdge(target);
        // Gandi 碰撞索引语义：自己不可见一律碰不到；对方不可见也跳过。
        if (!target.visible) return false;
        if ("_mouse_".equals(menu)) {
            Boolean shapes = collisionShapes.touchingPoint(target, mouseX, mouseY);
            return shapes != null ? shapes : geometry.touchingPoint(target, mouseX, mouseY);
        }
        Sb3Project.Target other = null;
        for (Sb3Project.Target candidate : project.targets) {
            if (!candidate.isStage && candidate.name.equals(menu)) {
                other = candidate;
                break;
            }
        }
        if (other == null || !other.visible) return false;
        // 双方都有作者手绘碰撞体时按形状判定（Gandi 快路径），否则回退像素判定。
        Boolean shapes = collisionShapes.touching(target, other);
        return shapes != null ? shapes : geometry.touching(target, other);
    }

    public void greenFlag() {
        threads.clear();
        keys.clear();
        mousePressTarget = null;
        mouseDragged = false;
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
        startHats(opcode, value, null, false);
    }

    private void startHats(String opcode, String value, Sb3Project.Target only, boolean restart) {
        for (Sb3Project.Target target : project.targets) {
            if (only != null && target != only) {
                continue;
            }
            boolean cleared = false;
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
                    if (restart && !cleared) {
                        threads.removeIf(thread -> thread.target == target && opcode.equals(thread.hatOpcode));
                        cleared = true;
                    }
                    threads.add(new ThreadState(target, next, opcode));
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
            long warpDeadline = 0;
            int warpOps = 0;
            while (!thread.stopped && !thread.stack.isEmpty()) {
                Frame frame = thread.stack.peek();
                if (frame.warp) {
                    if (warpOps == 0) warpDeadline = System.nanoTime() + WARP_TIME_NANOS;
                    if ((warpOps & 0xFF) == 0
                        && (warpOps >= WARP_SAFETY_OPS || System.nanoTime() >= warpDeadline)) break;
                    warpOps++;
                } else {
                    if (budget <= 0 || threadBudget <= 0) break;
                    budget--;
                    threadBudget--;
                }
                if (thread.stack.size() > 1024) {
                    unsupportedOpcodes.add("runtime_stack_limit");
                    thread.stopped = true;
                    break;
                }
                if (frame.next == null) {
                    if (frame.condition != null) {
                        if (frame.checkCondition) {
                            evaluationBudget = 1000;
                            if (bool(input(thread, frame.condition, "CONDITION"))) {
                                thread.stack.pop();
                                continue;
                            }
                            if (!frame.loop) {
                                break;
                            }
                            frame.next = frame.body;
                            frame.checkCondition = false;
                            continue;
                        }
                        frame.checkCondition = true;
                        if (!frame.warp) {
                            break;
                        }
                        continue;
                    }
                    if (frame.forever || --frame.remaining > 0) {
                        frame.next = frame.body;
                        if (!frame.warp) {
                            break;
                        }
                        continue;
                    }
                    thread.stack.pop();
                    if (frame.loop && !frame.warp) {
                        break;
                    }
                    continue;
                }
                JsonValue block = frame.blockTarget.blocks.get(frame.next);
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
            case "procedures_call" -> {
                return callProcedure(thread, block);
            }
            case "control_repeat_until", "control_wait_until" -> {
                if (!bool(input(thread, block, "CONDITION"))) {
                    Frame frame = new Frame(reference(block, "SUBSTACK"), thread.stack.peek());
                    frame.loop = opcode.equals("control_repeat_until");
                    frame.body = frame.loop ? frame.next : null;
                    frame.next = frame.body;
                    frame.condition = block;
                    frame.checkCondition = !frame.loop;
                    thread.stack.push(frame);
                    return !frame.loop;
                }
            }
            case "control_repeat", "control_forever" -> {
                Frame loop = new Frame(reference(block, "SUBSTACK"), thread.stack.peek());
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
                    thread.stack.push(new Frame(branch, thread.stack.peek()));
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

    private record Procedure(Sb3Project.Target target, JsonValue definition, JsonValue mutation) { }

    private Procedure findProcedure(Sb3Project.Target target, String code) {
        for (JsonValue definition : target.blocks.values()) {
            if (!definition.getString("opcode", "").equals("procedures_definition")) {
                continue;
            }
            JsonValue prototype = target.blocks.get(reference(definition, "custom_block"));
            JsonValue mutation = prototype == null ? null : prototype.get("mutation");
            if (mutation != null && mutation.getString("proccode", "").equals(code)) {
                return new Procedure(target, definition, mutation);
            }
        }
        return null;
    }

    private boolean callProcedure(ThreadState thread, JsonValue block) {
        JsonValue callMutation = block.get("mutation");
        String code = callMutation == null ? "" : callMutation.getString("proccode", "");
        Frame caller = thread.stack.peek();
        Procedure procedure = null;
        if (mutationFlag(callMutation, "isglobal")) {
            // Gandi 全局过程按 runtime.targets 顺序查找，不检查定义上的 isglobal 标记。
            for (Sb3Project.Target target : project.targets) {
                procedure = findProcedure(target, code);
                if (procedure != null) break;
            }
        } else {
            procedure = findProcedure(caller.blockTarget, code);
        }
        if (procedure == null) {
            unsupportedOpcodes.add("procedures_call_missing_definition");
            return false;
        }
        JsonValue mutation = procedure.mutation;
        if (mutationFlag(mutation, "async") || mutationFlag(mutation, "isreporter")
            || mutation.getString("returntype", "").equals("string")
            || mutation.getString("returntype", "").equals("boolean")
            || code.matches("(?s).*%[cp].*")) {
            unsupportedOpcodes.add("procedures_call_unsupported_mutation");
            return false;
        }
        JsonValue ids = mutationArray(mutation, "argumentids");
        JsonValue names = mutationArray(mutation, "argumentnames");
        JsonValue defaults = mutationArray(mutation, "argumentdefaults");
        if (ids == null || names == null || defaults == null) {
            return false;
        }
        Map<String, Object> parameters = new LinkedHashMap<>();
        JsonValue inputs = block.get("inputs");
        for (int index = 0; index < ids.size && index < names.size; index++) {
            String id = ids.getString(index);
            JsonValue descriptor = inputs == null ? null : inputs.get(id);
            Object value = descriptor == null || descriptor.size < 2
                ? index < defaults.size ? Sb3Project.scalar(defaults.get(index)) : ""
                : input(thread, block, id);
            parameters.put(names.getString(index), value);
        }
        Frame frame = new Frame(procedure.definition.getString("next", null), procedure.target);
        frame.parameters = parameters;
        frame.procedure = code;
        frame.warp = caller.warp || mutationFlag(mutation, "warp");
        boolean recursive = false;
        for (Frame ancestor : thread.stack) {
            if (code.equals(ancestor.procedure) && ancestor.blockTarget == procedure.target) {
                recursive = true;
                break;
            }
        }
        thread.stack.push(frame);
        return recursive && !frame.warp;
    }

    private JsonValue mutationArray(JsonValue mutation, String name) {
        JsonValue value = mutation.get(name);
        if (value == null) {
            return new JsonValue(JsonValue.ValueType.array);
        }
        try {
            JsonValue array = value.isString() ? new JsonReader().parse(value.asString()) : value;
            if (array.isArray()) {
                return array;
            }
        } catch (RuntimeException ignored) {
        }
        unsupportedOpcodes.add("procedures_call_invalid_mutation");
        return null;
    }

    private static boolean mutationFlag(JsonValue mutation, String name) {
        return mutation != null && mutation.getString(name, "false").equalsIgnoreCase("true");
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
        JsonValue block = thread.stack.peek().blockTarget.blocks.get(value.asString());
        if (block == null) {
            return "";
        }
        String opcode = block.getString("opcode", "");
        return switch (opcode) {
            case "math_number", "math_integer", "math_whole_number", "math_positive_number", "math_angle" -> field(block, "NUM", 0);
            case "text" -> field(block, "TEXT", 0);
            case "argument_reporter_string_number", "argument_reporter_boolean" ->
                thread.stack.peek().parameters.getOrDefault(field(block, "VALUE", 0), 0);
            case "sensing_keyoptions" -> field(block, "KEY_OPTION", 0);
            case "sensing_keypressed" -> {
                String key = String.valueOf(nested(thread, block, "KEY_OPTION", depth)).toLowerCase(Locale.ROOT);
                yield key.equals("any") ? !keys.isEmpty() : keys.contains(key);
            }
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

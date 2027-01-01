package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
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
    /** 按下后指针移动超过该舞台距离即视为拖动，松开时不再触发点击帽。 */
    private static final double DRAG_THRESHOLD = 2.0;
    /** 对齐 Gandi Sequencer.WARP_TIME：warp 线程单次运行最多占用 500ms。 */
    private static final long WARP_TIME_NANOS = 500_000_000L;
    private static final int WARP_SAFETY_OPS = 20_000_000;
    /** 对齐 Gandi Runtime.MAX_CLONES：克隆数量上限。 */
    private static final int MAX_CLONES = 300;
    /** 对齐 Gandi Scratch3DataBlocks.LIST_ITEM_LIMIT：非云列表条目上限。 */
    private static final int LIST_ITEM_LIMIT = 200_000;
    /** 对齐 Gandi Cast.toListIndex 的无效标记。 */
    private static final int LIST_INVALID = -1;
    private static final int LIST_ALL = -2;
    final Sb3Project project;
    private final List<ThreadState> threads = new ArrayList<>();
    final Set<String> keys = new HashSet<>();
    public final Set<String> unsupportedOpcodes = new LinkedHashSet<>();
    private final Random random = new Random();
    final BlockRegistry extensions = new BlockRegistry();
    private final PenExtension pen;
    private final ScratchGeometry geometry;
    private final CollisionShapes collisionShapes;
    /** 当前作品帧率对应的单步时长（秒）；WORK_TIME = 0.75 × 单步时长，对齐 Gandi Sequencer。 */
    private double stepSeconds = 1.0 / 30.0;
    private boolean turboMode;
    private double currentMs;
    /** 本逻辑步开始时的时钟，供滑行等积木以步起点计算插值。 */
    private double stepStartMs;
    private double timerStartMs;
    private long stepCounter;
    /** 本逻辑步内新启动线程计数，确保同一步新触发的帽子能被调度到。 */
    private long spawnCounter;
    boolean redrawRequested;
    private int evaluationBudget;
    double mouseX;
    double mouseY;
    boolean mouseDown;
    /** Gandi 相机/着色器引擎的读数状态（无 WebGL 管线时的近似值）。 */
    double engineTilt;
    int procReturnDepth;
    /** GandiUI 运行时（UI 节点树/合成/事件）。 */
    final GandiUiRuntime gandiUi = new GandiUiRuntime();
    private Sb3Project.Target mousePressTarget;
    private double mousePressX;
    private double mousePressY;
    private boolean mouseDragged;
    /** 对齐 Gandi interpolationEnabled：开启时每逻辑步开始先拍帧初快照供渲染层插值。 */
    private boolean interpolationEnabled;
    /** 边沿 hat 的旧条件值缓存（target → 块 id → 上一帧条件值），对齐 _edgeActivatedHatValues。 */
    private final java.util.IdentityHashMap<Sb3Project.Target, HashMap<String, Boolean>> edgeValues =
        new java.util.IdentityHashMap<>();
    /** 音频设备：headless 环境降级为 no-op。 */
    final SoundPlayer soundPlayer;
    /** 作品携带的 JS 扩展运行时列表（SB3 内嵌 + --extensions 目录）。 */
    final List<JsExtensionRuntime> jsRuntimes = new ArrayList<>();

    /** 颜色碰撞的舞台像素探针（渲染层注入；headless 为 null 时颜色碰撞恒 false）。 */
    public void setColorProbe(ScratchGeometry.RectProbe probe) {
        geometry.setProbe(probe);
    }

    /** 最近一次回答（sensing_answer）。 */
    private String answer = "";
    /** 当前提问状态：questionActive 为 true 时等待 UI 提交。 */
    private String questionText = "";
    private String questionInput = "";
    private Sb3Project.Target questionAsker;
    private boolean questionActive;
    /** 桌面 UI 的回答监听；null 时 askAndWait 立即返回（headless 不挂起）。 */
    private AnswerListener answerListener;

    /** 对齐 Gandi sensing.ANSWER 事件：UI 收到用户提交后回调 Vm。 */
    public interface AnswerListener {
        void onQuestion(String question, Sb3Project.Target asker);
    }

    public void setAnswerListener(AnswerListener listener) {
        answerListener = listener;
    }

    public boolean questionActive() {
        return questionActive;
    }

    public String questionText() {
        return questionText;
    }

    public String questionInput() {
        return questionInput;
    }

    public Sb3Project.Target questionAsker() {
        return questionAsker;
    }

    public String answer() {
        return answer;
    }

    /** 提问激活时接收用户输入的字符（输入法字符由桌面层 keyTyped 转发）。 */
    public void typeIntoAnswer(String text) {
        if (questionActive && text != null) questionInput += text;
    }

    public void backspaceAnswer() {
        if (questionActive && !questionInput.isEmpty()) {
            questionInput = questionInput.substring(0, questionInput.length() - 1);
        }
    }

    /** 用户提交回答：更新 answer 并唤醒等待中的线程。 */
    public void submitAnswer() {
        if (!questionActive) return;
        answer = questionInput;
        questionActive = false;
        questionInput = "";
        for (ThreadState thread : threads) {
            thread.waitingForAnswer = false;
        }
        redrawRequested = true;
    }
    /** 当前存活克隆数，对齐 Gandi MAX_CLONES = 300。 */
    private int cloneCount;

    private static final class Frame {
        String next;
        /** 当前正在执行的积木 id，供让出型积木（如广播并等待）重新检查自身。 */
        String current;
        String body;
        /** 跨让出保存的积木执行状态（glide 等），按积木 id 索引。 */
        Map<String, Object> scratch;
        /** event_broadcastandwait 当前等待的子线程；null 表示尚未启动。 */
        List<ThreadState> broadcastChildren;
        int remaining;
        boolean forever;
        boolean loop;
        boolean warp;
        JsonValue condition;
        boolean checkCondition;
        boolean conditionWhile;
        String forEachVariable;
        String forEachId;
        int forEachLimit;
        int forEachIndex;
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

        Object scratch(String id) {
            return scratch == null ? null : scratch.get(id);
        }

        void scratch(String id, Object value) {
            if (scratch == null) scratch = new HashMap<>();
            scratch.put(id, value);
        }
    }

    private enum ThreadStatus {
        /** 正常执行；stepThread 返回后保持此状态即对应 Gandi STATUS_YIELD（同一逻辑步下一轮重跑）。 */
        RUNNING,
        /** 对齐 Gandi STATUS_YIELD_TICK：让出到下一逻辑步。 */
        YIELD_TICK,
        DONE
    }

    private static final class ThreadState {
        final Sb3Project.Target target;
        final String hatOpcode;
        final Deque<Frame> stack = new ArrayDeque<>();
        /** wait 积木的绝对截止时刻（runtime 毫秒）；NaN 表示未在等待。 */
        double waitUntilMs = Double.NaN;
        /** 发起等待的逻辑步编号，保证本步剩余轮次不再调度该线程。 */
        long waitStep = -1;
        /** YIELD_TICK 在线程被重新排入下一逻辑步前不再执行。 */
        ThreadStatus status = ThreadStatus.RUNNING;
        /** execute 显式要求让出后仍在同一逻辑步的下一轮继续（Gandi STATUS_YIELD）。 */
        boolean yieldSameStep;
        /** askAndWait 的 Promise 等待：UI 提交回答后才继续。 */
        boolean waitingForAnswer;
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
        soundPlayer = new SoundPlayer(md5ext -> project.asset(md5ext));
        new StringsExtension(extensions);
        new ComparisonsExtension(extensions);
        new CoreBlocksExtension(extensions, this);
        new GandiTilemapExtension().register(extensions);
        if (!project.extensionSources.isEmpty()) {
            // 作品携带的 JS 扩展（extension.js）：GraalJS 直接执行，无需移植。
            loadJsSources(project.extensionSources);
        }
        setFramerate(project.framerate);
        setTurboMode(project.turbo);
        setInterpolation(project.interpolation);
    }

    /** 对齐 Gandi Runtime.setFramerate：0 表示跟随屏幕刷新（按 60Hz 步长）。 */
    public void setFramerate(int framerate) {
        if (framerate > 250) framerate = 250;
        if (framerate < 0) framerate = 1;
        stepSeconds = framerate == 0 ? 1.0 / 60.0 : 1.0 / framerate;
    }

    public void setTurboMode(boolean turboMode) {
        this.turboMode = turboMode;
    }

    public boolean turboMode() {
        return turboMode;
    }

    /** Gandi RenderedTarget.setEffect 等视觉状态变化请求的重绘入口。 */
    public void requestRedraw() {
        redrawRequested = true;
    }

    public void setInterpolation(boolean interpolationEnabled) {
        this.interpolationEnabled = interpolationEnabled;
    }

    /** 注册一批 JS 扩展源码（id → JS 文本）；空扩展自动关闭。 */
    public void loadJsSources(java.util.Map<String, String> sources) {
        JsExtensionRuntime jsRuntime = new JsExtensionRuntime(this, sources);
        if (!jsRuntime.isEmpty()) {
            jsRuntime.register(extensions);
            jsRuntimes.add(jsRuntime);
        } else {
            jsRuntime.close();
        }
    }

    /** 从目录加载 .js 扩展（Gandi 扩展库源码缓存等），含子目录。 */
    public void loadJsExtensionDirectory(java.nio.file.Path directory) throws java.io.IOException {
        java.util.Map<String, String> sources = JsExtensionRuntime.sourcesFromDirectory(directory);
        loadJsSources(sources);
    }

    /** 停止全部线程（Gandi runtime.stopAll / control_stop all 的运行时入口）。 */
    public void stopAllThreads() {
        for (ThreadState thread : threads) {
            thread.stopped = true;
        }
    }

    /** 对齐 Gandi tw-interpolate.setupInitialState：逻辑步开始前记录各角色帧初状态。 */
    private void snapshotInterpolation() {
        for (Sb3Project.Target target : project.targets) {
            target.prevX = target.x;
            target.prevY = target.y;
            target.prevDirection = target.direction;
            target.prevSize = target.size;
            target.prevScaleX = target.size * target.stretchX / 10000.0;
            target.prevScaleY = target.size * target.stretchY / 10000.0;
            target.prevCostume = target.currentCostume;
            target.prevColor = target.color;
            target.prevBrightness = target.brightness;
            target.prevGhost = target.ghost;
            target.prevFisheye = target.fisheye;
            target.prevWhirl = target.whirl;
            target.prevPixelate = target.pixelate;
            target.prevMosaic = target.mosaic;
        }
    }

    private static final String[] EDGE_HATS = {
        "event_whengreaterthan", "event_whentrue", "event_whentouchingobject"
    };

    /** 对齐 Gandi _step 的边沿 hat 轮询：条件由假变真的那一帧启动脚本（单线程帽不重启旧线程）。 */
    private void pollEdgeHats() {
        for (Sb3Project.Target target : project.targets) {
            for (Map.Entry<String, JsonValue> entry : target.blocks.entrySet()) {
                JsonValue block = entry.getValue();
                String opcode = block.getString("opcode", "");
                boolean edge = opcode.equals("event_whengreaterthan") || opcode.equals("event_whentrue")
                    || opcode.equals("event_whentouchingobject");
                if (!edge || block.getString("next", null) == null) continue;
                if (hasLiveThread(target, opcode)) continue;
                boolean value;
                try {
                    ThreadState probe = new ThreadState(target, null, opcode);
                    evaluationBudget = 1000;
                    value = execute(probe, block);
                } catch (RuntimeException exception) {
                    value = false;
                }
                Map<String, Boolean> values = edgeValues.computeIfAbsent(target, key -> new HashMap<>());
                Boolean hasOld = values.put(entry.getKey(), value);
                // Gandi：有旧值时假→真触发；无旧值时真即触发。
                if (hasOld != null ? !hasOld && value : value) {
                    startHats(opcode, null, target, false);
                }
            }
        }
    }

    private boolean hasLiveThread(Sb3Project.Target target, String opcode) {
        for (ThreadState thread : threads) {
            if (thread.target == target && opcode.equals(thread.hatOpcode)
                && !thread.stopped && thread.status != ThreadStatus.DONE && !thread.stack.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** 对齐 Gandi motion._ifOnEdgeBounce + _bounceOffEdge：量包围盒找最近边，翻转方向并拉回舞台。 */
    private void ifOnEdgeBounce(Sb3Project.Target target) {
        if (target.isStage || target.costumes.isEmpty()) return;
        double[] bounds = geometry.bounds(target);
        if (bounds == null) return;
        double left = bounds[0];
        double right = bounds[1];
        double top = bounds[2];
        double bottom = bounds[3];
        double distLeft = Math.max(0, stageWidth() / 2.0 + left);
        double distTop = Math.max(0, stageHeight() / 2.0 - top);
        double distRight = Math.max(0, stageWidth() / 2.0 - right);
        double distBottom = Math.max(0, stageHeight() / 2.0 + bottom);
        String edge = null;
        double min = Double.POSITIVE_INFINITY;
        if (distLeft < min) { min = distLeft; edge = "left"; }
        if (distTop < min) { min = distTop; edge = "top"; }
        if (distRight < min) { min = distRight; edge = "right"; }
        if (distBottom < min) { min = distBottom; edge = "bottom"; }
        if (min > 0) return;
        double radians = Math.toRadians(90 - target.direction);
        double dx = Math.cos(radians);
        double dy = -Math.sin(radians);
        switch (edge) {
            case "left" -> dx = Math.max(0.2, Math.abs(dx));
            case "top" -> dy = Math.max(0.2, Math.abs(dy));
            case "right" -> dx = -Math.max(0.2, Math.abs(dx));
            case "bottom" -> dy = -Math.max(0.2, Math.abs(dy));
        }
        target.direction = direction(Math.toDegrees(Math.atan2(dy, dx)) + 90);
        if (target.visible) redrawRequested = true;
        // keepInFence：按反弹后的新方向重新量包围盒，把角色拉回舞台内。
        double[] fenced = geometry.bounds(target);
        if (fenced == null) return;
        double newLeft = fenced[0];
        double newRight = fenced[1];
        double newTop = fenced[2];
        double newBottom = fenced[3];
        if (newLeft < -stageWidth() / 2.0) {
            target.x += -stageWidth() / 2.0 - newLeft;
        } else if (newRight > stageWidth() / 2.0) {
            target.x += stageWidth() / 2.0 - newRight;
        }
        if (newTop > stageHeight() / 2.0) {
            target.y += stageHeight() / 2.0 - newTop;
        } else if (newBottom < -stageHeight() / 2.0) {
            target.y += -stageHeight() / 2.0 - newBottom;
        }
    }

    private float stageWidth() {
        return project.stageWidth;
    }

    private float stageHeight() {
        return project.stageHeight;
    }

    public double currentStepSeconds() {
        return stepSeconds;
    }

    public BlockRegistry extensions() {
        return extensions;
    }

    public PenExtension pen() {
        return pen;
    }

    /** GandiUI 运行时（渲染器读 UI 图像用）。 */
    public GandiUiRuntime ui() {
        return gandiUi;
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
            // gandiUI：命中按钮节点 → 设置 ref 并触发 when(EVENT=click) 帽。
            String uiHit = gandiUi.click(mouseX, mouseY, project.stageWidth, project.stageHeight);
            if (uiHit != null) {
                startHats("gandiUI_when", uiHit);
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
        // 对齐 Gandi 绿旗语义：先删除所有克隆并停止其线程，再重置本体并启动绿旗帽。
        List<Sb3Project.Target> clones = new ArrayList<>();
        for (Sb3Project.Target target : project.targets) {
            if (!target.isOriginal) clones.add(target);
        }
        for (Sb3Project.Target clone : clones) disposeClone(clone);
        cloneCount = 0;
        threads.clear();
        keys.clear();
        mousePressTarget = null;
        mouseDragged = false;
        timerStartMs = currentMs;
        unsupportedOpcodes.clear();
        questionActive = false;
        questionInput = "";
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

    /** 停止目标全部线程并注销画笔与几何缓存；线程列表交由每轮 compactThreads 清理，
     * 避免在 stepThread 执行期间修改线程列表（对齐 Gandi disposeTarget + stopForTarget）。 */
    private void disposeClone(Sb3Project.Target clone) {
        for (ThreadState thread : threads) {
            if (thread.target == clone) thread.stopped = true;
        }
        project.targets.remove(clone);
        edgeValues.remove(clone);
        pen.dispose(clone);
        geometry.remove(clone);
        collisionShapes.remove(clone);
        cloneCount = Math.max(0, cloneCount - 1);
    }

    /** 对齐 Gandi _createClone：克隆本体并启动克隆帽；超过上限或目标是舞台时静默失败。 */
    private void createClone(String option, Sb3Project.Target requester) {
        Sb3Project.Target original = "_myself_".equals(option)
            ? requester
            : findOriginal(option);
        if (original == null || original.isStage) return;
        if (cloneCount >= MAX_CLONES) return;
        Sb3Project.Target clone = new Sb3Project.Target(original);
        // Gandi goBehindOther：克隆贴在本体正下方一层——克隆拿本体原层序，本体上移一层。
        clone.layerOrder = original.layerOrder;
        original.layerOrder++;
        // 插到本体后面：同名查找优先命中本体，执行顺序也紧跟本体（Gandi setExecutablePosition）。
        project.targets.add(project.targets.indexOf(original) + 1, clone);
        cloneCount++;
        pen.copyState(original, clone);
        startHats("control_start_as_clone", null, clone, false);
    }

    private Sb3Project.Target findOriginal(String name) {
        for (Sb3Project.Target target : project.targets) {
            if (target.isOriginal && !target.isStage && target.name.equals(name)) return target;
        }
        return null;
    }

    void startHats(String opcode, String value) {
        startHats(opcode, value, null, false);
    }

    private List<ThreadState> startHats(String opcode, String value, Sb3Project.Target only, boolean restart) {
        List<ThreadState> started = new ArrayList<>();
        for (Sb3Project.Target target : project.targets) {
            if (only != null && target != only) {
                continue;
            }
            boolean cleared = false;
            for (JsonValue block : target.blocks.values()) {
                if (!opcode.equals(block.getString("opcode", ""))) {
                    continue;
                }
                if (opcode.equals("gandiUI_when")) {
                    if (!"click".equalsIgnoreCase(field(block, "EVENT", 0))) continue;
                    String idOption = field(block, "ID", 0);
                    boolean idMatch = value == null || "*".equals(idOption)
                        || idOption.equalsIgnoreCase(value)
                        || idOption.equalsIgnoreCase(gandiUi.ref())
                        || value.endsWith("/" + idOption)
                        || idOption.endsWith("/" + value);
                    if (!idMatch) continue;
                    String uiNext = block.getString("next", null);
                    if (uiNext != null) {
                        ThreadState stream = new ThreadState(target, uiNext, opcode);
                        threads.add(stream);
                        started.add(stream);
                        spawnCounter++;
                    }
                    continue;
                }
                String fieldName = opcode.equals("event_whenkeypressed") ? "KEY_OPTION"
                    : opcode.equals("event_whenbackdropswitchesto") ? "BACKDROP"
                    : "BROADCAST_OPTION";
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
                    ThreadState created = new ThreadState(target, next, opcode);
                    threads.add(created);
                    started.add(created);
                    spawnCounter++;
                }
            }
        }
        return started;
    }

    public void step(float delta) {
        for (JsExtensionRuntime jsRuntime : jsRuntimes) {
            jsRuntime.fireTimers();
        }
        if (!Float.isFinite(delta) || delta < 0) {
            throw new IllegalArgumentException("delta must be finite and non-negative");
        }
        stepStartMs = currentMs;
        currentMs += delta * 1000.0;
        stepCounter++;
        redrawRequested = false;
        if (interpolationEnabled) snapshotInterpolation();
        pollEdgeHats();
        for (ThreadState thread : threads) {
            if (thread.status == ThreadStatus.YIELD_TICK) {
                thread.status = ThreadStatus.RUNNING;
            }
        }

        // Gandi Sequencer.stepThreads：每步最多占用 0.75 × 单步时长，多轮调度所有线程；
        // 视觉积木请求重绘后本步提前结束，或加速模式下跑满工作预算。
        long workNanos = Math.max(1_000_000L, (long) (0.75 * stepSeconds * 1_000_000_000.0));
        long deadline = System.nanoTime() + workNanos;
        int passes = 0;
        while (true) {
            compactThreads();
            if (threads.isEmpty()) break;
            if (passes > 0) {
                if (!turboMode && redrawRequested) break;
                if (System.nanoTime() >= deadline) break;
            }
            int scheduled = threads.size();
            long spawnedBefore = spawnCounter;
            boolean timeSliced = false;
            boolean runnable = false;
            for (int index = 0; index < scheduled; index++) {
                ThreadState thread = threads.get(index);
                if (thread.stopped || thread.status == ThreadStatus.DONE
                    || thread.status == ThreadStatus.YIELD_TICK || thread.stack.isEmpty()) {
                    continue;
                }
                if (waiting(thread)) continue;
                if (stepThread(thread, deadline)) {
                    // 时间片用完：本轮仍继续调度其余线程，让同一轮里所有脚本至少各走一次，
                    // 与 Gandi 在轮次边界检查 WORK_TIME 的行为一致。
                    timeSliced = true;
                    continue;
                }
                if (!thread.stopped && thread.status == ThreadStatus.RUNNING
                    && !thread.stack.isEmpty() && !waiting(thread)) {
                    runnable = true;
                }
            }
            passes++;
            if (timeSliced) break;
            // 本轮新启动的帽子线程（如背景切换帽）需在下一轮调度，与 Gandi numActiveThreads 一致。
            if (!runnable && spawnCounter == spawnedBefore) break;
            if (!turboMode && redrawRequested) break;
            if (System.nanoTime() >= deadline) break;
        }
        compactThreads();
    }

    private void compactThreads() {
        threads.removeIf(thread -> thread.stopped || thread.status == ThreadStatus.DONE || thread.stack.isEmpty());
    }

    private boolean waiting(ThreadState thread) {
        if (thread.waitingForAnswer) return true;
        if (Double.isNaN(thread.waitUntilMs)) return false;
        if (thread.waitStep == stepCounter) return true;
        if (currentMs + 1e-9 < thread.waitUntilMs) return true;
        thread.waitUntilMs = Double.NaN;
        thread.waitStep = -1;
        return false;
    }

    private void scheduleWait(ThreadState thread, double seconds) {
        double durationMs = Math.max(0, Double.isFinite(seconds) ? seconds : 0) * 1000.0;
        thread.waitUntilMs = currentMs + durationMs;
        thread.waitStep = stepCounter;
    }

    /**
     * 执行一条线程直到它让出：循环体跑完一轮、等待积木、递归自制积木让出、结束或时间片用尽。
     * 返回 true 表示本步工作预算已用尽，调度器应结束本步、下一帧继续。
     */
    private boolean stepThread(ThreadState thread, long deadline) {
        long warpDeadline = 0;
        int warpOps = 0;
        int ops = 0;
        while (!thread.stopped && !thread.waitingForAnswer && !thread.stack.isEmpty()) {
            Frame frame = thread.stack.peek();
            if (frame.warp) {
                if (warpOps == 0) warpDeadline = System.nanoTime() + WARP_TIME_NANOS;
                if ((warpOps & 0xFF) == 0
                    && (warpOps >= WARP_SAFETY_OPS || System.nanoTime() >= warpDeadline)) {
                    // warp 过程跑满 500ms 后让出一帧，下一逻辑步继续。
                    thread.status = ThreadStatus.YIELD_TICK;
                    return false;
                }
                warpOps++;
            } else {
                // 至少执行一块才检查全局工作预算，避免轮次末尾接手的线程还没跑就因上一条
                // 线程耗尽的预算被跳过（Gandi 只在轮次边界判 WORK_TIME）。
                if (ops > 0 && (ops & 0x3F) == 0 && System.nanoTime() >= deadline) return true;
                ops++;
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
                        boolean cond = bool(input(thread, frame.condition, "CONDITION"));
                        if (frame.conditionWhile ? !cond : cond) {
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
                        return false;
                    }
                    continue;
                }
                if (frame.forEachVariable != null) {
                    if (++frame.forEachIndex <= frame.forEachLimit) {
                        setForEachVariable(thread, frame);
                        frame.next = frame.body;
                        if (!frame.warp) return false;
                        continue;
                    }
                } else if (frame.forever || --frame.remaining > 0) {
                    frame.next = frame.body;
                    if (!frame.warp) {
                        return false;
                    }
                    continue;
                }
                thread.stack.pop();
                if (frame.loop && !frame.warp) {
                    return false;
                }
                continue;
            }
            JsonValue block = frame.blockTarget.blocks.get(frame.next);
            if (block == null) {
                frame.next = null;
                continue;
            }
            frame.current = frame.next;
            frame.next = block.getString("next", null);
            evaluationBudget = 1000;
            if (execute(thread, block)) {
                if (thread.yieldSameStep) {
                    // 对齐 Gandi STATUS_YIELD：同一逻辑步下一轮继续（warp 内立即重跑）。
                    thread.yieldSameStep = false;
                } else if (Double.isNaN(thread.waitUntilMs)) {
                    thread.status = ThreadStatus.YIELD_TICK;
                }
                return false;
            }
        }
        return false;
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
            case "looks_show" -> {
                target.visible = true;
                // Gandi RenderedTarget.setVisible：只有变为可见时才 requestRedraw。
                if (target.visible && !target.isStage) redrawRequested = true;
            }
            case "looks_hide" -> target.visible = false;
            case "looks_setsizeto" -> setFencedSize(target, num(input(thread, block, "SIZE")));
            case "gandiUI_mountCostume" -> gandiUi.mount(project, target,
                text(input(thread, block, "COSTUME")), text(input(thread, block, "ID")));
            case "gandiUI_remove" -> gandiUi.remove(text(input(thread, block, "ID")));
            case "gandiUI_set" -> gandiUi.set(text(input(thread, block, "ID")),
                field(block, "KEY", 0), text(input(thread, block, "VALUE")));
            case "gandiUI_show" -> gandiUi.show(text(input(thread, block, "ID")), field(block, "MODE", 0));
            case "gandiUI_text" -> gandiUi.text(text(input(thread, block, "ID")), text(input(thread, block, "TEXT")));
            case "gandiUI_animate" -> gandiUi.animate(text(input(thread, block, "ID")),
                field(block, "KEY", 0), text(input(thread, block, "TO")));
            case "gandiUI_when" -> { /* 事件帽：由 gandiUi.click 触发 */ }
            case "looks_backdrops" -> {
                Sb3Project.Target stage = stage();
                if (stage != null) setBackdrop(stage, field(block, "BACKDROP", 0));
            }
            case "sound_seteffectto" -> { /* 声音特效：javedi 无音频特效管线，静默 */ }
            case "gandiCamera_follow", "gandiCamera_lean", "gandiCamera_ground",
                 "gandiCamera_pose", "gandiCamera_lift", "gandiCamera_setCamera",
                 "gandiCamera_cutTo", "gandiCamera_giveBack", "gandiCamera_punch" -> {
                // Gandi 2.5D 相机参数：javedi 渲染器无对应相机管线，记录 tilt 等读数供表达式读取。
                if (opcode.equals("gandiCamera_lean")) {
                    Object tilt = input(thread, block, "TILT");
                    engineTilt = num(tilt);
                }
            }
            case "gandiShader_attach", "gandiShader_attachPart",
                 "gandiShader_setParameter", "gandiShader_setShared",
                 "gandiShader_setScreen", "gandiShader_setScreenColor" -> {
                // Gandi WebGL 着色器管线：javedi 渲染器无对应实现，静默记录。
            }
            case "control_while" -> {
                if (bool(input(thread, block, "CONDITION"))) {
                    Frame frame = new Frame(reference(block, "SUBSTACK"), thread.stack.peek());
                    frame.body = frame.next;
                    frame.next = frame.body;
                    frame.loop = true;
                    frame.condition = block;
                    frame.checkCondition = true;
                    frame.conditionWhile = true;
                    thread.stack.push(frame);
                }
            }
            case "control_for_each" -> {
                Frame frame = new Frame(reference(block, "SUBSTACK"), thread.stack.peek());
                frame.body = frame.next;
                frame.next = frame.body;
                frame.loop = true;
                frame.forEachVariable = field(block, "VARIABLE", 1);
                frame.forEachId = field(block, "VARIABLE", 0);
                frame.forEachLimit = Math.max(0, (int) Math.floor(num(input(thread, block, "VALUE"))));
                frame.forEachIndex = 0;
                if (frame.forEachLimit > 0) {
                    setForEachVariable(thread, frame);
                    thread.stack.push(frame);
                }
            }
            case "procedures_call_with_return" -> {
                return callProcedure(thread, block);
            }
            // 对齐 Gandi setStretch 系列：拉伸百分比乘进渲染 scale（x/y 各轴），舞台不可用。
            case "looks_setstretch" -> setStretch(target, num(input(thread, block, "X")), num(input(thread, block, "Y")), 0, 0);
            case "looks_changestretch" -> setStretch(target, target.stretchX, target.stretchY, num(input(thread, block, "X")), num(input(thread, block, "Y")));
            case "looks_setstretchx" -> setStretch(target, num(input(thread, block, "X")), target.stretchY, 0, 0);
            case "looks_changestretchx" -> setStretch(target, target.stretchX, target.stretchY, num(input(thread, block, "DX")), 0);
            case "looks_setstretchy" -> setStretch(target, target.stretchX, num(input(thread, block, "Y")), 0, 0);
            case "looks_changestretchy" -> setStretch(target, target.stretchX, target.stretchY, 0, num(input(thread, block, "DY")));
            case "looks_changesizeby" -> setFencedSize(target, target.size + num(input(thread, block, "CHANGE")));
            case "looks_nextcostume" -> {
                if (!target.costumes.isEmpty()) {
                    target.currentCostume = Math.floorMod(target.currentCostume + 1, target.costumes.size());
                    if (target.visible) redrawRequested = true;
                }
            }
            case "looks_switchcostumeto" -> {
                costume(target, input(thread, block, "COSTUME"));
                if (target.visible) redrawRequested = true;
            }
            case "data_setvariableto", "data_changevariableby" -> {
                Sb3Project.Variable variable = variable(target, field(block, "VARIABLE", 1), field(block, "VARIABLE", 0));
                if (variable != null) {
                    Object value = input(thread, block, "VALUE");
                    variable.value = opcode.equals("data_setvariableto") ? value : num(variable.value) + num(value);
                }
            }
            case "control_wait" -> {
                scheduleWait(thread, Math.max(0, num(input(thread, block, "DURATION"))));
                // Gandi control_wait 初始化计时器时 requestRedraw。
                redrawRequested = true;
                return true;
            }
            case "sensing_resettimer" -> timerStartMs = currentMs;
            case "looks_switchbackdropto", "looks_nextbackdrop" -> {
                Sb3Project.Target stage = stage();
                if (stage != null && !stage.costumes.isEmpty()) {
                    Object value = opcode.equals("looks_nextbackdrop")
                        ? stage.currentCostume + 2
                        : input(thread, block, "BACKDROP");
                    setBackdrop(stage, value);
                }
            }
            case "sound_play", "sound_playuntildone" -> {
                long durationMs = soundPlayer.play(target, target.sound(field(block, "SOUND_MENU", 0)));
                if (opcode.endsWith("untildone") && durationMs >= 0) {
                    // Gandi playSoundAndWait：播放成功才等待播完（时长来自声音元数据）。
                    scheduleWait(thread, durationMs / 1000.0);
                    redrawRequested = true;
                    return true;
                }
            }
            case "sound_stopallsounds" -> soundPlayer.stopAll();
            case "sound_playfrom" -> {
                // Gandi _playFrom：越界不播。libGDX Sound 无 seek，起点大于 0 时从头播放近似。
                Sb3Project.Sound sound = target.sound(field(block, "SOUND_MENU", 0));
                double seconds = num(input(thread, block, "SECONDS"));
                long durationMs = sound == null ? -1 : sound.durationMs();
                if (durationMs < 0 || seconds * 1000.0 < durationMs) {
                    soundPlayer.playFrom(target, sound, seconds);
                }
            }
            case "sensing_askandwait" -> {
                String question = String.valueOf(input(thread, block, "QUESTION"));
                if (answerListener == null) {
                    // 无 UI 层（headless/打包运行）：无回答监听即立即返回，避免挂死。
                    break;
                }
                questionText = question;
                questionAsker = target;
                questionInput = "";
                questionActive = true;
                thread.waitingForAnswer = true;
                redrawRequested = true;
                answerListener.onQuestion(question, target);
                return true;
            }
            case "sound_setvolumeto" -> {
                target.volume = Math.max(0, Math.min(100, num(input(thread, block, "VOLUME"))));
            }
            case "sound_changevolumeby" -> {
                target.volume = Math.max(0, Math.min(100, target.volume + num(input(thread, block, "VOLUME"))));
            }
            case "motion_ifonedgebounce" -> ifOnEdgeBounce(target);
            case "motion_pointtowards" -> {
                String destination = String.valueOf(input(thread, block, "TOWARDS"));
                double targetX;
                double targetY;
                if ("_mouse_".equals(destination)) {
                    targetX = mouseX;
                    targetY = mouseY;
                } else if ("_random_".equals(destination)) {
                    target.direction = direction(Math.round(random.nextDouble() * 360) - 180);
                    if (target.visible) redrawRequested = true;
                    break;
                } else {
                    Sb3Project.Target other = findNamedTarget(destination);
                    if (other == null) break;
                    targetX = other.x;
                    targetY = other.y;
                }
                double dx = targetX - target.x;
                double dy = targetY - target.y;
                target.direction = direction(90 - Math.toDegrees(Math.atan2(dy, dx)));
                if (target.visible) redrawRequested = true;
            }
            case "looks_say", "looks_think" -> {
                String text = String.valueOf(input(thread, block, "MESSAGE"));
                setBubble(target, text.isEmpty() ? null : text, opcode.startsWith("looks_think"));
            }
            case "looks_sayforsecs", "looks_thinkforsecs" -> {
                Frame frame = thread.stack.peek();
                @SuppressWarnings("unchecked")
                Map<String, Object> state = (Map<String, Object>) frame.scratch(frame.current);
                if (state == null) {
                    String text = String.valueOf(input(thread, block, "MESSAGE"));
                    setBubble(target, text.isEmpty() ? null : text, opcode.startsWith("looks_think"));
                    scheduleWait(thread, num(input(thread, block, "SECS")));
                    state = new HashMap<>();
                    state.put("bubble", Boolean.TRUE);
                    frame.scratch(frame.current, state);
                    if (!target.isStage && target.visible) redrawRequested = true;
                    return true;
                }
                // 时长走完：清气泡再继续（Gandi sayforsecs 的收尾）。
                setBubble(target, null, false);
                frame.scratch(frame.current, null);
                if (!target.isStage && target.visible) redrawRequested = true;
            }
            // 边沿 hat 谓词（Gandi 老路：执行 hat 块取布尔返回值）；只由 pollEdgeHats 的探针线程调用。
            case "event_whengreaterthan" -> {
                // Gandi hatGreaterThanPredicate：仅支持计时器；响度无音频引擎恒为 false。
                String option = field(block, "WHENGREATERTHANMENU", 0).toLowerCase(Locale.ROOT);
                double reference = num(input(thread, block, "VALUE"));
                return option.equals("timer") && (currentMs - timerStartMs) / 1000.0 > reference;
            }
            case "event_whentrue" -> {
                return bool(input(thread, block, "CONDITION"));
            }
            case "event_whentouchingobject" -> {
                return touching(target, field(block, "TOUCHINGOBJECTMENU", 0));
            }
            case "motion_glideto" -> {
                String destination = String.valueOf(input(thread, block, "TO"));
                double endX;
                double endY;
                if ("_mouse_".equals(destination)) {
                    endX = mouseX;
                    endY = mouseY;
                } else if ("_random_".equals(destination)) {
                    endX = Math.round(project.stageWidth * (random.nextDouble() - 0.5));
                    endY = Math.round(project.stageHeight * (random.nextDouble() - 0.5));
                } else {
                    Sb3Project.Target other = findNamedTarget(destination);
                    if (other == null) break;
                    endX = other.x;
                    endY = other.y;
                }
                glideTo(thread, block, target, endX, endY);
            }
            case "motion_glidesecstoxy" ->
                glideTo(thread, block, target, num(input(thread, block, "X")), num(input(thread, block, "Y")));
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
            case "control_create_clone_of" ->
                createClone(String.valueOf(input(thread, block, "CLONE_OPTION")), target);
            case "control_delete_this_clone" -> {
                // Gandi deleteClone：本体不受影响；克隆注销自身并停止其全部线程。
                if (!target.isOriginal) disposeClone(target);
            }
            case "data_addtolist" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                if (list != null && list.value.size() < LIST_ITEM_LIMIT) {
                    list.value.add(input(thread, block, "ITEM"));
                    list.revision++;
                }
            }
            case "data_deleteoflist" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                if (list == null) break;
                int index = toListIndex(input(thread, block, "INDEX"), list.value.size(), true);
                if (index == LIST_ALL) {
                    list.value.clear();
                } else if (index != LIST_INVALID) {
                    list.value.remove(index - 1);
                }
                if (index != LIST_INVALID) list.revision++;
            }
            case "data_deletealloflist" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                if (list != null) {
                    list.value.clear();
                    list.revision++;
                }
            }
            case "data_insertatlist" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                if (list == null) break;
                int index = toListIndex(input(thread, block, "INDEX"), list.value.size() + 1, false);
                if (index != LIST_INVALID && list.value.size() < LIST_ITEM_LIMIT) {
                    list.value.add(index - 1, input(thread, block, "ITEM"));
                    list.revision++;
                }
            }
            case "data_replaceitemoflist" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                if (list == null) break;
                int index = toListIndex(input(thread, block, "INDEX"), list.value.size(), false);
                if (index != LIST_INVALID) {
                    list.value.set(index - 1, input(thread, block, "ITEM"));
                    list.revision++;
                }
            }
            case "data_showlist", "data_hidelist", "data_showvariable", "data_hidevariable" -> {
                boolean show = opcode.startsWith("data_show");
                boolean variable = opcode.endsWith("variable");
                String id = variable ? field(block, "VARIABLE", 1) : field(block, "LIST", 1);
                String name = variable ? field(block, "VARIABLE", 0) : field(block, "LIST", 0);
                setMonitorVisible(thread.target, id, name, show);
                if (!variable) scratchList(thread, block);
            }
            case "event_broadcast" -> broadcast(String.valueOf(input(thread, block, "BROADCAST_INPUT")));
            case "event_broadcastandwait" -> {
                String message = String.valueOf(input(thread, block, "BROADCAST_INPUT"));
                Frame frame = thread.stack.peek();
                if (frame.broadcastChildren == null) {
                    frame.broadcastChildren = startHats("event_whenbroadcastreceived", message, null, true);
                    // Gandi Scratch3EventBlocks.broadcastAndWait：无接收脚本则直接继续；
                    // 刚启动的子线程一律先让出一步再检查是否结束。
                    if (frame.broadcastChildren.isEmpty()) {
                        frame.broadcastChildren = List.of();
                    } else {
                        frame.next = frame.current;
                        thread.yieldSameStep = true;
                        return true;
                    }
                }
                boolean waiting = false;
                boolean allStalled = !frame.broadcastChildren.isEmpty();
                for (ThreadState child : frame.broadcastChildren) {
                    if (child.stopped || child.status == ThreadStatus.DONE || child.stack.isEmpty()
                        || !threads.contains(child)) {
                        continue;
                    }
                    waiting = true;
                    // 子线程在本逻辑步已无法再推进（YIELD_TICK 或计时器等待）时，
                    // 父线程直接让出到下一逻辑步；否则在同一逻辑步多轮检查。
                    boolean stalled = child.status == ThreadStatus.YIELD_TICK
                        || (!Double.isNaN(child.waitUntilMs)
                            && (child.waitStep == stepCounter || currentMs + 1e-9 < child.waitUntilMs));
                    if (!stalled) allStalled = false;
                }
                if (waiting) {
                    frame.next = frame.current;
                    thread.yieldSameStep = !allStalled;
                    return true;
                }
                frame.broadcastChildren = null;
            }
            default -> {
                BlockRegistry.Command command = extensions.command(opcode);
                if (command == null) {
                    unsupportedOpcodes.add(opcode);
                } else {
                    Frame caller = thread.stack.peek();
                    var context = new BlockRegistry.Context(project, target, block,
                        name -> input(thread, block, name));
                    context.state(caller.scratch(frameCurrent(caller)));
                    command.execute(context);
                    caller.scratch(frameCurrent(caller), context.state());
                    if (target.x != oldX || target.y != oldY) {
                        if (pen.moved(target, oldX, oldY)) redrawRequested = true;
                    }
                    if (opcode.equals("pen_clear") || opcode.equals("pen_stamp")
                        || opcode.equals("pen_stampSprite") || opcode.equals("pen_penDown")) {
                        // 对齐 Gandi scratch3_pen：清空、图章、落笔以及落笔时移动会 requestRedraw。
                        redrawRequested = true;
                    }
                    if (context.yielded()) {
                        scheduleWait(thread, context.waitSeconds());
                        return true;
                    }
                    return false;
                }
            }
        }
        if (opcode.startsWith("motion_") && !target.isStage && target.visible) {
            // Gandi RenderedTarget.setXY/setDirection 等在角色可见时 requestRedraw。
            redrawRequested = true;
        }
        if (target.x != oldX || target.y != oldY) {
            if (pen.moved(target, oldX, oldY)) redrawRequested = true;
        }
        return false;
    }

    /** 当前正在执行的块 id：跨让出的块级状态（JS 扩展 stackFrame）以此为键。 */
    private static String frameCurrent(Frame frame) {
        return frame.current;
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

    /**
     * Gandi procedures_call_with_return：带返回值的自定义过程（同步内联求值）。
     * 压入带参数的临时 Frame，过程体内 argument_reporter 读取参数；
     * 顺序扫描块链（支持 control_if / data_setvariableto），遇 procedures_return 返回值。
     */
    private Object callProcedureReturn(ThreadState thread, JsonValue block, int depth) {
        if (procReturnDepth > 8) return "";
        procReturnDepth++;
        try {
            JsonValue callMutation = block.get("mutation");
            String code = callMutation == null ? "" : callMutation.getString("proccode", "");
            Frame caller = thread.stack.peek();
            Procedure procedure = null;
            if (mutationFlag(callMutation, "isglobal")) {
                for (Sb3Project.Target target : project.targets) {
                    procedure = findProcedure(target, code);
                    if (procedure != null) break;
                }
            } else {
                procedure = findProcedure(caller.blockTarget, code);
            }
            if (procedure == null) {
                unsupportedOpcodes.add("procedures_call_missing_definition");
                return "";
            }
            JsonValue mutation = procedure.mutation;
            JsonValue ids = mutationArray(mutation, "argumentids");
            JsonValue names = mutationArray(mutation, "argumentnames");
            JsonValue defaults = mutationArray(mutation, "argumentdefaults");
            Map<String, Object> parameters = new LinkedHashMap<>();
            JsonValue inputs = block.get("inputs");
            if (ids != null && names != null) {
                for (int i = 0; i < ids.size && i < names.size; i++) {
                    String id = ids.getString(i);
                    JsonValue descriptor = inputs == null ? null : inputs.get(id);
                    Object value = descriptor == null || descriptor.size < 2
                        ? (defaults != null && i < defaults.size ? Sb3Project.scalar(defaults.get(i)) : "")
                        : evaluate(thread, inputValue(descriptor), depth + 1);
                    parameters.put(names.getString(i), value);
                }
            }
            Frame frame = new Frame(null, procedure.target);
            frame.parameters = parameters;
            thread.stack.push(frame);
            try {
                Object value = evalReturnChain(thread, procedure.target.blocks,
                    procedure.definition.getString("next", null), depth + 1);
                return value == null ? "" : value;
            } finally {
                thread.stack.pop();
            }
        } finally {
            procReturnDepth--;
        }
    }

    /** 同步扫描带返回值过程的块链，返回 procedures_return 的值。 */
    private Object evalReturnChain(ThreadState thread, java.util.Map<String, JsonValue> blocks,
                                   String start, int depth) {
        String cursor = start;
        int steps = 0;
        while (cursor != null && steps++ < 500) {
            JsonValue block = blocks.get(cursor);
            if (block == null) break;
            String opcode = block.getString("opcode", "");
            if (opcode.equals("procedures_return")) {
                return nested(thread, block, "RETURN", depth);
            }
            if (opcode.equals("control_if")) {
                if (bool(nested(thread, block, "CONDITION", depth))) {
                    Object inside = evalReturnChain(thread, blocks, reference(block, "SUBSTACK"), depth + 1);
                    if (inside != null) return inside;
                }
            } else if (opcode.equals("data_setvariableto")) {
                Sb3Project.Variable variable = variable(thread.target,
                    field(block, "VARIABLE", 1), field(block, "VARIABLE", 0));
                if (variable != null) variable.value = nested(thread, block, "VALUE", depth);
            }
            cursor = block.getString("next", null);
        }
        return "";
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

    private void setForEachVariable(ThreadState thread, Frame frame) {
        Sb3Project.Variable variable = variable(frame.blockTarget, frame.forEachId, frame.forEachVariable);
        if (variable != null) variable.value = (double) frame.forEachIndex;
    }

    /** 对齐 Gandi motion.glide：终点在首次执行时缓存（stackFrame），按步时钟插值并每轮让出。 */
    private boolean glideTo(ThreadState thread, JsonValue block, Sb3Project.Target target,
                            double endX, double endY) {
        Frame frame = thread.stack.peek();
        @SuppressWarnings("unchecked")
        Map<String, Object> state = (Map<String, Object>) frame.scratch(frame.current);
        double secs = num(input(thread, block, "SECS"));
        if (state == null) {
            state = new HashMap<>();
            state.put("startMs", stepStartMs);
            state.put("fromX", (double) target.x);
            state.put("fromY", (double) target.y);
            // Gandi glide 首次执行缓存终点：滑行途中鼠标/目标移动不改变落点。
            state.put("endX", endX);
            state.put("endY", endY);
            double durationMs = Math.max(0, secs) * 1000.0;
            state.put("durationMs", durationMs);
            frame.scratch(frame.current, state);
            if (durationMs == 0.0 || target.isStage) {
                if (!target.isStage) {
                    target.x = (float) endX;
                    target.y = (float) endY;
                }
                frame.scratch(frame.current, null);
                return false;
            }
        }
        double durationMs = (double) state.get("durationMs");
        double cachedEndX = state.containsKey("endX") ? (double) state.get("endX") : endX;
        double cachedEndY = state.containsKey("endY") ? (double) state.get("endY") : endY;
        double elapsed = currentMs - (double) state.get("startMs");
        double frac = durationMs > 0 ? Math.min(1.0, Math.max(0.0, elapsed / durationMs)) : 1.0;
        double fromX = (double) state.get("fromX");
        double fromY = (double) state.get("fromY");
        target.x = (float) (fromX + frac * (cachedEndX - fromX));
        target.y = (float) (fromY + frac * (cachedEndY - fromY));
        if (!target.isStage && target.visible) redrawRequested = true;
        if (frac >= 1.0) {
            frame.scratch(frame.current, null);
            return false;
        }
        // Gandi motion.glide 调用 util.yield()，同一逻辑步多轮继续插值直到时间到。
        frame.next = frame.current;
        thread.yieldSameStep = true;
        return true;
    }

    /** 按名字查找目标（Gandi getSpriteTargetByName：按目标顺序，克隆共享角色名时先命中本体）。 */
    private Sb3Project.Target findNamedTarget(String name) {
        for (Sb3Project.Target target : project.targets) {
            if (!target.isStage && target.name.equals(name)) return target;
        }
        return null;
    }

    /** 对齐 Gandi scratch3_data.show/hide Variable/List：按 id 或名称匹配并限定角色，改监视器可见性。 */
    private void setMonitorVisible(Sb3Project.Target target, String id, String name, boolean visible) {
        for (Sb3Project.Monitor monitor : project.monitors) {
            boolean matches = monitor.id.equals(id)
                || (!name.isEmpty() && monitor.variableName.equals(name));
            if (!matches) continue;
            if (monitor.spriteName != null && !monitor.spriteName.isEmpty()
                && !monitor.spriteName.equals(target.name)) continue;
            monitor.visible = visible;
        }
    }

    /** 对齐 Gandi RenderedTarget.setSize 的 fencing 钳制：下限 5 像素比例、上限 1.5×舞台；无尺寸不钳。 */
    private void setFencedSize(Sb3Project.Target target, double value) {
        if (target.isStage || !Double.isFinite(value)) return;
        Sb3Project.Costume costume = target.costumes.isEmpty() ? null
            : target.costumes.get(Math.floorMod(target.currentCostume, target.costumes.size()));
        double width = costume == null ? 0 : costume.skinWidth;
        double height = costume == null ? 0 : costume.skinHeight;
        double result;
        if (width <= 0 && height <= 0) {
            // Gandi noCostume 分支：没有造型尺寸可比，钳制不做。
            result = value;
        } else {
            double w = width > 0 ? width : height;
            double h = height > 0 ? height : width;
            double minScale = Math.min(1, Math.max(5.0 / w, 5.0 / h));
            double maxScale = Math.min(
                1.5 * project.stageWidth / w,
                1.5 * project.stageHeight / h);
            if (maxScale < minScale) maxScale = minScale;
            result = Math.max(minScale, Math.min(maxScale, value / 100.0)) * 100.0;
        }
        if (target.size != result) {
            target.size = (float) result;
            if (target.visible && !target.isStage) redrawRequested = true;
        }
    }

    /** 对齐 Gandi RenderedTarget.setStretch：非有限值忽略；值变化时推进重绘。 */
    private void setStretch(Sb3Project.Target target, double x, double y, double dx, double dy) {
        if (target.isStage || !Double.isFinite(x) || !Double.isFinite(y)
            || !Double.isFinite(dx) || !Double.isFinite(dy)) return;
        double nextX = x + dx;
        double nextY = y + dy;
        if (target.stretchX == nextX && target.stretchY == nextY) return;
        target.stretchX = nextX;
        target.stretchY = nextY;
        if (target.visible) redrawRequested = true;
    }

    /** 对齐 Gandi formatBubble：空文本清除气泡，think 用思考样式。 */
    void setBubble(Sb3Project.Target target, String text, boolean think) {
        if (target.sayText == null && text == null && target.sayThink == think) return;
        target.sayText = text;
        target.sayThink = think;
        redrawRequested = true;
    }

    /** 对齐 Gandi Cast.toRgbColorList：输入转 ARGB（alpha 恒 0xFF）。 */
    private static int colorArgb(Object input) {
        double value = num(input);
        if (Double.isNaN(value)) value = 0;
        long raw = (long) value;
        return 0xFF000000 | ((int) (raw >>> 16) & 0xFF) << 16 | ((int) (raw >>> 8) & 0xFF) << 8 | (int) (raw & 0xFF);
    }

    /** 对齐 Gandi isTouchingColor：角色像素遮挡区域内的舞台像素匹配目标色（无快照源时 false）。 */
    private boolean touchingColor(Sb3Project.Target target, int color) {
        return geometry.touchingColor(target, color);
    }

    /** 对齐 Gandi colorIsTouchingColor：角色像素色匹配 color 且同位置舞台色匹配遮罩色。 */
    private boolean colorIsTouching(Sb3Project.Target target, int color, int mask) {
        return geometry.colorIsTouchingColor(target, color, mask);
    }

    private Sb3Project.Target stage() {
        for (Sb3Project.Target target : project.targets) {
            if (target.isStage) return target;
        }
        return null;
    }

    /** 对齐 Gandi scratch3_looks._setBackdrop：按编号/名称/关键字切换舞台背景并触发背景切换帽。 */
    private void setBackdrop(Sb3Project.Target stage, Object requested) {
        if (stage.costumes.isEmpty()) return;
        String name = String.valueOf(requested);
        int index = -1;
        switch (name) {
            case "next backdrop" -> index = stage.currentCostume + 1;
            case "previous backdrop" -> index = stage.currentCostume - 1;
            case "random backdrop" -> {
                if (stage.costumes.size() > 1) {
                    int exclude = Math.floorMod(stage.currentCostume, stage.costumes.size());
                    int pick = random.nextInt(stage.costumes.size() - 1);
                    index = pick >= exclude ? pick + 1 : pick;
                }
            }
            default -> {
                for (int i = 0; i < stage.costumes.size(); i++) {
                    if (stage.costumes.get(i).name.equals(name)) {
                        index = i;
                        break;
                    }
                }
                if (index < 0) {
                    try {
                        index = (int) Math.floor(Double.parseDouble(name.trim())) - 1;
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if (index < 0) return;
        stage.currentCostume = Math.floorMod(index, stage.costumes.size());
        if (!stage.costumes.isEmpty()) {
            startHats("event_whenbackdropswitchesto", stage.costumes.get(stage.currentCostume).name);
        }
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
            if (type == 13) {
                String id = value.size > 2 ? value.getString(2) : "";
                Sb3Project.ScratchList list = thread.target.lists.get(id);
                if (list == null) {
                    for (Sb3Project.Target candidate : project.targets) {
                        if (candidate.isStage) {
                            list = candidate.lists.get(id);
                            if (list != null) break;
                        }
                    }
                }
                if (list == null) {
                    unsupportedOpcodes.add("data_listcontents");
                    return "";
                }
                return listContents(list);
            }
            if (type < 4 || type > 11) {
                unsupportedOpcodes.add("input_primitive_" + type);
                return "";
            }
            // scratch-vm 对数值类原语（4~8）做 Number() 转换，字符串原语（10）等保留文本。
            if (type <= 8) {
                return num(value.getString(1));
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
            case "math_number", "math_integer", "math_whole_number", "math_positive_number", "math_angle" ->
                num(field(block, "NUM", 0));
            case "text" -> field(block, "TEXT", 0);
            case "argument_reporter_string_number", "argument_reporter_boolean" ->
                thread.stack.peek().parameters.getOrDefault(field(block, "VALUE", 0), 0);
            case "sensing_keyoptions" -> field(block, "KEY_OPTION", 0);
            case "control_create_clone_of_menu" -> field(block, "CLONE_OPTION", 0);
            case "motion_pointtowards_menu" -> field(block, "TOWARDS", 0);
            case "sound_sounds_menu" -> field(block, "SOUND_MENU", 0);
            case "sound_volume" -> thread.target.volume;
            case "sound_duration" -> {
                Sb3Project.Sound sound = thread.target.sound(String.valueOf(input(thread, block, "SOUND_MENU")));
                yield sound == null ? 0 : sound.durationMs() / 1000.0;
            }
            case "sound_isplaying" ->
                soundPlayer.isPlaying(thread.target, String.valueOf(input(thread, block, "SOUND_MENU")));
            case "sensing_answer" -> answer;
            case "sensing_current" -> {
                // 对齐 Gandi current：本地时间，DAYOFWEEK 走 ISO（周日为 7）。
                String menu = field(block, "CURRENTMENU", 0).toLowerCase(Locale.ROOT);
                java.time.ZonedDateTime now = java.time.ZonedDateTime.now();
                yield switch (menu) {
                    case "year" -> (double) now.getYear();
                    case "month" -> (double) now.getMonthValue();
                    case "date" -> (double) now.getDayOfMonth();
                    // Gandi getDay() || 7：周日为 7，周一到周六为 1..6（与 ISO DayOfWeek 一致）。
                    case "dayofweek" -> (double) now.getDayOfWeek().getValue();
                    case "hour" -> (double) now.getHour();
                    case "minute" -> (double) now.getMinute();
                    case "second" -> (double) now.getSecond();
                    default -> 0.0;
                };
            }
            case "sensing_dayssince2000" -> {
                java.time.Duration since = java.time.Duration.between(
                    java.time.LocalDate.of(2000, 1, 1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant(),
                    java.time.Instant.now());
                yield since.toMillis() / 86400000.0;
            }
            case "sensing_username" -> "";
            case "sensing_loudness" -> -1.0;
            case "sensing_mousebutton" -> mouseDown;
            case "sensing_touchingcolor" -> touchingColor(thread.target, colorArgb(input(thread, block, "COLOR")));
            case "sensing_coloristouching" ->
                colorIsTouching(thread.target, colorArgb(input(thread, block, "COLOR")),
                    colorArgb(input(thread, block, "COLOR2")));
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
            case "data_lengthoflist" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                yield list == null ? 0 : list.value.size();
            }
            case "data_itemoflist" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                if (list == null) yield "";
                int index = toListIndex(input(thread, block, "INDEX"), list.value.size(), false);
                yield index == LIST_INVALID ? "" : list.value.get(index - 1);
            }
            case "data_itemnumoflist" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                if (list == null) yield 0;
                Object item = input(thread, block, "ITEM");
                for (int i = 0; i < list.value.size(); i++) {
                    if (compare(list.value.get(i), item) == 0) yield i + 1;
                }
                yield 0;
            }
            case "data_listcontainsitem" -> {
                Sb3Project.ScratchList list = scratchList(thread, block);
                if (list == null) yield false;
                Object item = input(thread, block, "ITEM");
                for (Object element : list.value) {
                    if (compare(element, item) == 0) yield true;
                }
                yield false;
            }
            case "data_listcontents" -> listContents(scratchList(thread, block));
            case "motion_xposition" -> thread.target.x;
            case "motion_yposition" -> thread.target.y;
            case "motion_direction" -> thread.target.direction;
            case "sensing_timer" -> (currentMs - timerStartMs) / 1000.0;
            case "looks_size" -> thread.target.size;
            case "looks_stretch" ->
                "y".equalsIgnoreCase(field(block, "AXIS", 0)) ? thread.target.stretchY : thread.target.stretchX;
            case "looks_visible" -> thread.target.visible;
            case "looks_costumenumbername" -> {
                String kind = field(block, "NUMBER_NAME", 0);
                if ("name".equals(kind)) {
                    yield thread.target.costumes.isEmpty() ? ""
                        : thread.target.costumes.get(Math.floorMod(thread.target.currentCostume,
                            thread.target.costumes.size())).name;
                }
                yield thread.target.currentCostume + 1;
            }
            case "looks_backdropnumbername" -> {
                Sb3Project.Target stage = stage();
                if (stage == null) yield "";
                String kind = field(block, "NUMBER_NAME", 0);
                if ("name".equals(kind)) {
                    yield stage.costumes.isEmpty() ? ""
                        : stage.costumes.get(Math.floorMod(stage.currentCostume, stage.costumes.size())).name;
                }
                yield stage.currentCostume + 1;
            }
            case "gandiUI_get" -> gandiUi.get(text(nested(thread, block, "ID", depth)), field(block, "KEY", 0));
            case "gandiUI_event" -> gandiUi.ref();
            case "gandiUI_menu_uiCostumes" -> field(block, "uiCostumes", 0);
            case "looks_backdrops" -> field(block, "BACKDROP", 0);
            case "gandiCamera_menu_rigProps" -> field(block, "rigProps", 0);
            case "gandiCamera_menu_views" -> field(block, "views", 0);
            case "gandiCamera_menu_actors" -> field(block, "actors", 0);
            case "gandiCamera_reading" -> "tilt".equals(field(block, "PROP", 0)) ? engineTilt : 0;
            case "gandiCamera_ground" -> 0;
            case "operator_add" -> num(nested(thread, block, "NUM1", depth)) + num(nested(thread, block, "NUM2", depth));
            case "operator_subtract" -> num(nested(thread, block, "NUM1", depth)) - num(nested(thread, block, "NUM2", depth));
            case "operator_multiply" -> num(nested(thread, block, "NUM1", depth)) * num(nested(thread, block, "NUM2", depth));
            case "operator_divide" -> num(nested(thread, block, "NUM1", depth)) / num(nested(thread, block, "NUM2", depth));
            case "operator_join" ->
                text(nested(thread, block, "STRING1", depth)) + text(nested(thread, block, "STRING2", depth));
            case "operator_letter_of" -> {
                String text = text(nested(thread, block, "STRING", depth));
                int letter = (int) Math.floor(num(nested(thread, block, "LETTER", depth)));
                yield letter >= 1 && letter <= text.length() ? text.substring(letter - 1, letter) : "";
            }
            case "operator_length" -> text(nested(thread, block, "STRING", depth)).length();
            case "operator_contains" -> text(nested(thread, block, "STRING1", depth)).toLowerCase(Locale.ROOT)
                .contains(text(nested(thread, block, "STRING2", depth)).toLowerCase(Locale.ROOT));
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
            case "procedures_call_with_return" -> callProcedureReturn(thread, block, depth);
            case "operator_ternary" -> {
                JsonValue mutation = block.get("mutation");
                int count = 1;
                if (mutation != null) {
                    try {
                        count = Math.max(1, Integer.parseInt(mutation.getString("items", "1")));
                    } catch (NumberFormatException ignored) {
                    }
                }
                Object result = nested(thread, block, "ELSE", depth);
                for (int index = 1; index <= count; index++) {
                    String condName = index == 1 ? "CONDITION" : "CONDITION" + index;
                    String thenName = index == 1 ? "THEN" : "THEN" + index;
                    JsonValue inputs = block.get("inputs");
                    if (bool(nested(thread, block, condName, depth))) {
                        JsonValue thenDesc = inputs == null ? null : inputs.get(thenName);
                        result = thenDesc == null ? 0 : nested(thread, block, thenName, depth);
                        break;
                    }
                }
                yield result == null ? 0 : result;
            }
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

    /** 对齐 Gandi getListContents：全单字符无分隔连接，否则空格连接。 */
    static String listContents(Sb3Project.ScratchList list) {
        if (list == null) return "";
        boolean allSingleLetters = true;
        for (Object item : list.value) {
            if (!(item instanceof String text) || text.length() != 1) {
                allSingleLetters = false;
                break;
            }
        }
        StringBuilder builder = new StringBuilder();
        for (Object item : list.value) {
            if (builder.length() > 0) builder.append(allSingleLetters ? "" : " ");
            builder.append(item);
        }
        return builder.toString();
    }

    /** 列表查找顺序与 variable() 一致：目标自有 → 舞台全局 → 目标内按名称。 */
    private Sb3Project.ScratchList scratchList(ThreadState thread, JsonValue block) {
        String id = field(block, "LIST", 1);
        String name = field(block, "LIST", 0);
        Sb3Project.Target target = thread.target;
        Sb3Project.ScratchList list = target.lists.get(id);
        if (list != null) return list;
        for (Sb3Project.Target stage : project.targets) {
            if (stage.isStage) {
                list = stage.lists.get(id);
                if (list != null) return list;
            }
        }
        if (id.isEmpty()) {
            for (Sb3Project.ScratchList candidate : target.lists.values()) {
                if (candidate.name.equals(name)) return candidate;
            }
            for (Sb3Project.Target stage : project.targets) {
                if (stage.isStage) {
                    for (Sb3Project.ScratchList candidate : stage.lists.values()) {
                        if (candidate.name.equals(name)) return candidate;
                    }
                }
            }
        }
        unsupportedOpcodes.add("data_list_missing");
        return null;
    }

    /** 对齐 Gandi Cast.toListIndex：支持 all/last/random/any 关键字与 1 起始下标。 */
    private int toListIndex(Object index, int length, boolean acceptAll) {
        if (!(index instanceof Number)) {
            String text = String.valueOf(index);
            if (text.equals("all")) return acceptAll ? LIST_ALL : LIST_INVALID;
            if (text.equals("last")) return length > 0 ? length : LIST_INVALID;
            if (text.equals("random") || text.equals("any")) {
                return length > 0 ? 1 + random.nextInt(length) : LIST_INVALID;
            }
        }
        int value = (int) Math.floor(num(index));
        if (value < 1 || value > length) return LIST_INVALID;
        return value;
    }

    private Sb3Project.Variable variable(Sb3Project.Target target, String id, String name) {        Sb3Project.Variable variable = target.variables.get(id);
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

    /** 对齐 Gandi Cast.toString：JS 风格数字转文本（123.0 → "123"），布尔转 true/false。 */
    static String text(Object value) {
        if (value instanceof Double number) {
            if (number == Math.rint(number) && !Double.isInfinite(number) && Math.abs(number) < 1e15) {
                return String.valueOf(number.longValue());
            }
            return String.valueOf(number);
        }
        if (value instanceof Boolean flag) return flag ? "true" : "false";
        return String.valueOf(value);
    }

    static boolean bool(Object value) {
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
            String leftText = text(left).trim();
            String rightText = text(right).trim();
            if (!leftText.isEmpty() && !rightText.isEmpty()) {
                return Double.compare(Double.parseDouble(leftText), Double.parseDouble(rightText));
            }
        } catch (NumberFormatException ignored) {
        }
        return String.CASE_INSENSITIVE_ORDER.compare(text(left), text(right));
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

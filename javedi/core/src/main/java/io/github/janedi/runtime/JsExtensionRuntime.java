package io.github.janedi.runtime;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.graalvm.polyglot.proxy.ProxyExecutable;
import org.graalvm.polyglot.proxy.ProxyObject;

import java.io.Closeable;
import java.nio.file.Files;
import java.nio.file.Path;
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
    private final Map<String, List<Value>> listeners = new HashMap<>();
    private final Map<String, Object> translations = new HashMap<>();
    private final Value bindings;
    private final RuntimeBridge runtimeBridge = new RuntimeBridge();
    /** runtime.targets 的纯 JS 快照缓存（供 Gandi 引擎扩展用 WeakMap 绑定）。 */
    private final Map<Sb3Project.Target, Value> jsTargets = new java.util.IdentityHashMap<>();

    private record JsBlock(Value instance, Value method, boolean reporter) { }

    public JsExtensionRuntime(Vm vm, Map<String, String> sources) {
        this.vm = vm;
        context = Context.newBuilder("js").allowAllAccess(true).build();
        bindings = context.getBindings("js");
        bindings.putMember("Scratch", new ScratchBridge());
        bindings.putMember("runtime", runtimeBridge);
        bindings.putMember("consoleLog", (ProxyExecutable) arguments -> {
            System.err.println("[JS console] " + (arguments.length > 0 ? arguments[0] : ""));
            return null;
        });
        installGlobals();
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            try {
                context.eval("js", entry.getValue());
            } catch (RuntimeException error) {
                System.err.println("JS 扩展 " + entry.getKey() + " 加载失败: " + error.getMessage());
            }
            // Gandi 格式（globalThis.tempExt = {Extension: class, info: ...}）：实例化并注册。
            Value tempExt = bindings.getMember("tempExt");
            if (tempExt != null && tempExt.hasMembers() && tempExt.hasMember("Extension")) {
                try {
                    // Gandi tempExt.Extension 构造签名 constructor(runtime)：传入 runtime 桥。
                    Value instance = tempExt.getMember("Extension").newInstance(bindings.getMember("runtime"));
                    extensionsRegister(instance);
                } catch (RuntimeException error) {
                    System.err.println("JS 扩展 " + entry.getKey() + " tempExt 注册失败: " + error.getMessage());
                }
                context.eval("js", "delete globalThis.tempExt");
            }
            // ESM 扩展的 export default class（esbuild --global-name=__javediDefaultExport 打包形态）：
            // new Class(runtime) 后注册，与 tempExt 流程一致。
            Value defaultExport = bindings.getMember("__javediDefaultExport");
            if (defaultExport != null && defaultExport.hasMembers()
                && defaultExport.hasMember("__esModule") && defaultExport.hasMember("default")) {
                // esbuild 的 __toCommonJS 包装：真正的导出在 .default。
                defaultExport = defaultExport.getMember("default");
            }
            if (defaultExport != null) {
                try {
                    // export default 可能是类（new Class(runtime)）也可能是已实例化对象。
                    Value instance = defaultExport.canInstantiate() ? defaultExport.newInstance(runtimeBridge) : defaultExport;
                    if (instance != null && instance.hasMembers() && instance.hasMember("getInfo")) {
                        extensionsRegister(instance);
                    }
                } catch (RuntimeException error) {
                    System.err.println("JS 扩展 " + entry.getKey() + " default export 注册失败: " + error.getMessage());
                }
                context.eval("js", "delete globalThis.__javediDefaultExport");
            }
        }
    }

    /** 递归加载目录（含子目录）里的全部 .js 扩展，按文件名排序保证确定性。 */
    public static Map<String, String> sourcesFromDirectory(Path directory) throws java.io.IOException {
        if (!java.nio.file.Files.isDirectory(directory)) {
            throw new java.io.IOException("扩展目录不存在: " + directory);
        }
        Map<String, String> sources = new LinkedHashMap<>();
        try (var walk = java.nio.file.Files.walk(directory)) {
            walk.filter(Files::isRegularFile)
                .filter(path -> path.getFileName().toString().toLowerCase(java.util.Locale.ROOT).endsWith(".js"))
                .sorted(java.util.Comparator.comparing(path -> directory.relativize(path).toString()))
                .forEach(path -> {
                    try {
                        sources.put(directory.relativize(path).toString(),
                            Files.readString(path, java.nio.charset.StandardCharsets.UTF_8));
                    } catch (java.io.IOException error) {
                        System.err.println("JS 扩展读取失败 " + path + ": " + error.getMessage());
                    }
                });
        }
        return sources;
    }

    /** 浏览器/宿主全局的最小实现：fetch、XMLHttpRequest、定时器、消息提示。 */
    private void installGlobals() {
        // fetch：同步 HTTP，包一层原生 Promise（Gandi/tw 扩展普遍 await fetch）。
        bindings.putMember("fetch", (ProxyExecutable) arguments -> {
            String url = arguments.length > 0 ? arguments[0].asString() : "";
            Value promise = context.eval("js", "new Promise((res, rej) => { globalThis.__fetchResolve = res; globalThis.__fetchReject = rej; })");
            try {
                Value response = asJsValue(new FetchResponse(url));
                Value resolve = context.getBindings("js").getMember("__fetchResolve");
                if (resolve != null) resolve.execute(response);
            } catch (RuntimeException error) {
                Value reject = context.getBindings("js").getMember("__fetchReject");
                if (reject != null) reject.execute(error.getMessage());
            }
            return promise;
        });
        // 定时器：回调排队到 VM 主循环（帧级精度，避免多线程操作 Context）。
        bindings.putMember("setTimeout", (ProxyExecutable) arguments -> {
            long delay = arguments.length > 1 && arguments[1].isNumber() ? (long) (arguments[1].asDouble()) : 0;
            Value callback = arguments.length > 0 ? arguments[0] : null;
            int id = nextTimerId++;
            jsTimers.add(new JsTimer(id, callback, System.currentTimeMillis() + Math.max(0, delay), 0));
            return id;
        });
        bindings.putMember("setInterval", (ProxyExecutable) arguments -> {
            long delay = arguments.length > 1 && arguments[1].isNumber() ? (long) (arguments[1].asDouble()) : 0;
            Value callback = arguments.length > 0 ? arguments[0] : null;
            int id = nextTimerId++;
            jsTimers.add(new JsTimer(id, callback, System.currentTimeMillis() + Math.max(0, delay), Math.max(1, delay)));
            return id;
        });
        bindings.putMember("clearTimeout", (ProxyExecutable) arguments -> {
            if (arguments.length > 0 && arguments[0].isNumber()) clearTimer(arguments[0].asInt());
            return null;
        });
        bindings.putMember("clearInterval", (ProxyExecutable) arguments -> {
            if (arguments.length > 0 && arguments[0].isNumber()) clearTimer(arguments[0].asInt());
            return null;
        });
        bindings.putMember("alert", (ProxyExecutable) arguments -> {
            System.err.println("[扩展提示] " + (arguments.length > 0 ? arguments[0].asString() : ""));
            return null;
        });

        // 浏览器全局别名：Gandi/tw 扩展的标准 wrapper 是 (function (Scratch) {...})(window.Scratch || ...)。
        context.eval("js", """
            // Gandi 引擎扩展会在 runtime 上用 Object.defineProperty 挂 Symbol 键；
            // Java ProxyObject 不支持，故用 JS Proxy 包一层（属性读写转发 __javediRuntimeBackend）。
            const __backend = globalThis.runtime;
            if (__backend) {
              globalThis.__javediRuntimeBackend = __backend;
              globalThis.runtime = new Proxy({}, {
                get: (t, k) => (k in t ? t[k] : (typeof k === 'symbol' ? undefined : __backend[k])),
                set: (t, k, v) => {
                  t[k] = v;
                  if (typeof k !== 'symbol') __backend[k] = v;
                  return true;
                },
                has: (t, k) => (k in t) || (typeof k !== 'symbol' && k in __backend),
                deleteProperty: (t, k) => {
                  delete t[k];
                  if (typeof k !== 'symbol') delete __backend[k];
                  return true;
                },
              });
            }
            globalThis.__javediMakeTarget = (snapshot, backend) => new Proxy(snapshot, {
                get: (t, k) => {
                  if (k in t) return t[k];
                  if (typeof k === 'symbol') return undefined;
                  try {
                    const v = backend[k];
                    return typeof v === 'function' ? v.bind(backend) : v;
                  } catch { return undefined; }
                },
                has: (t, k) => (k in t) || (typeof k !== 'symbol' && k in backend),
            });
            globalThis.window = globalThis;
            globalThis.self = globalThis;
            globalThis.addEventListener = () => {};
            if (typeof globalThis.URL === 'undefined') {
                globalThis.URL = class URL {
                    constructor(input, base) {
                        const raw = String(input ?? '');
                        try {
                            const parsed = new globalThis.URL.__Base(raw, base);
                            this.href = parsed.href; this.protocol = parsed.protocol;
                            this.host = parsed.host; this.hostname = parsed.hostname;
                            this.port = parsed.port; this.pathname = parsed.pathname;
                            this.search = parsed.search; this.hash = parsed.hash;
                            this.origin = parsed.origin; this.searchParams = parsed.searchParams;
                        } catch (e) {
                            this.href = raw; this.protocol = ''; this.host = '';
                            this.hostname = ''; this.port = ''; this.pathname = raw;
                            this.search = ''; this.hash = ''; this.origin = '';
                            this.searchParams = new globalThis.URLSearchParams('');
                        }
                    }
                    toString() { return this.href; }
                    static revokeObjectURL() {}
                    static createObjectURL() { return 'blob:javedi'; }
                };
                globalThis.URL.__Base = globalThis.URL;
                globalThis.URLSearchParams = class URLSearchParams {
                    constructor(init) { this.__m = new Map(); if (init) String(init).replace(/^[?]/, '').split('&').forEach(kv => { const i = kv.indexOf('='); if (i > 0) this.__m.set(kv.slice(0, i), decodeURIComponent(kv.slice(i + 1))); }); }
                    get(k) { return this.__m.has(k) ? this.__m.get(k) : null; }
                    set(k, v) { this.__m.set(k, String(v)); }
                    has(k) { return this.__m.has(k); }
                    append(k, v) { this.__m.set(k, String(v)); }
                    delete(k) { this.__m.delete(k); }
                    forEach(fn) { this.__m.forEach((v, k) => fn(v, k)); }
                    toString() { return Array.from(this.__m).map(([k, v]) => k + '=' + encodeURIComponent(v)).join('&'); }
                };
            }
            globalThis.atob = s => Buffer.from(String(s), 'base64').toString('binary');
            globalThis.btoa = s => Buffer.from(String(s), 'binary').toString('base64');
            globalThis.removeEventListener = () => {};
            globalThis.dispatchEvent = () => true;
            globalThis.top = globalThis;
            globalThis.navigator = {userAgent: 'javedi', platform: 'java', maxTouchPoints: 0};
            globalThis.location = {href: '', protocol: 'file:', host: ''};
            const __makeStyle = () => ({
                setProperty: () => {}, removeProperty: () => {}, getPropertyValue: () => '',
                getPropertyPriority: () => '',
            });
            const __make2d = () => {
                const ctx = {
                    canvas: {width: 480, height: 360},
                    fillStyle: '#000', strokeStyle: '#000', lineWidth: 1, font: '10px sans-serif',
                    globalAlpha: 1, globalCompositeOperation: 'source-over', imageSmoothingEnabled: true,
                    save: () => {}, restore: () => {}, scale: () => {}, rotate: () => {},
                    translate: () => {}, transform: () => {}, setTransform: () => {}, resetTransform: () => {},
                    clearRect: () => {}, fillRect: () => {}, strokeRect: () => {},
                    fillText: () => {}, strokeText: () => {}, drawImage: () => {},
                    beginPath: () => {}, closePath: () => {}, moveTo: () => {}, lineTo: () => {},
                    arc: () => {}, rect: () => {}, fill: () => {}, stroke: () => {}, clip: () => {},
                    createLinearGradient: () => ({addColorStop: () => {}}),
                    measureText: text => ({width: String(text ?? '').length * 7}),
                    getLineDash: () => [], setLineDash: () => {},
                    putImageData: () => {},
                    getImageData: (x, y, w, h) => ({width: w, height: h, data: new Uint8ClampedArray(Math.max(0, w) * Math.max(0, h) * 4)}),
                    createImageData: (w, h) => ({width: w, height: h, data: new Uint8ClampedArray(Math.max(0, w) * Math.max(0, h) * 4)}),
                };
                return ctx;
            };
            const __stubElement = () => ({
                style: __makeStyle(), children: [], classList: {add: () => {}, remove: () => {}},
                setAttribute: () => {}, appendChild: () => {}, addEventListener: () => {},
                removeEventListener: () => {}, remove: () => {},
                getContext: kind => {
                    if (kind === '2d') return __make2d();
                    if (typeof kind === 'string' && kind.indexOf('webgl') >= 0) {
                        return new Proxy({canvas: {width: 480, height: 360}},
                            {get: (t, k) => t[k] !== undefined ? t[k] : (() => null)});
                    }
                    return null;
                },
                textContent: '', innerHTML: '', width: 0, height: 0,
                getBoundingClientRect: () => ({x: 0, y: 0, width: 480, height: 360, top: 0, left: 0, right: 480, bottom: 360}),
            });
            globalThis.document = {
                createElement: tag => __stubElement(),
                createTextNode: text => ({textContent: String(text)}),
                getElementById: () => null,
                querySelector: () => null,
                querySelectorAll: () => [],
                addEventListener: () => {},
                removeEventListener: () => {},
                body: __stubElement(),
                head: __stubElement(),
                documentElement: __stubElement(),
            };
            const __storage = new Map();
            globalThis.localStorage = {
                getItem: key => __storage.has(String(key)) ? __storage.get(String(key)) : null,
                setItem: (key, value) => __storage.set(String(key), String(value)),
                removeItem: key => __storage.delete(String(key)),
                clear: () => __storage.clear(),
                key: index => Array.from(__storage.keys())[index] ?? null,
                get length() { return __storage.size; },
            };
            globalThis.sessionStorage = globalThis.localStorage;
            globalThis.requestAnimationFrame = callback => { callback && callback(Date.now()); return 0; };
            globalThis.cancelAnimationFrame = () => {};
            globalThis.matchMedia = () => ({matches: false, addListener: () => {}, removeListener: () => {}});
            globalThis.history = {pushState: () => {}, replaceState: () => {}};
            globalThis.getComputedStyle = () => ({getPropertyValue: () => ''});
            globalThis.console = new Proxy({}, {get: (t, k) => (t[k] !== undefined ? t[k] : (...a) => { consoleLog(k, a); })});
            // Gandi 编辑器全局 Blockly：动态块（use-expandable-blocks）会 extends Blockly.FieldImage。
            const __field = class { constructor() {} getValue() { return ''; } setValue() {} };
            globalThis.Blockly = globalThis.Blockly || {
                FieldImage: __field, FieldTextInput: __field, FieldDropdown: __field,
                FieldColour: __field, FieldNumber: __field, FieldLabel: __field,
                FieldCheckbox: __field, FieldVariable: __field, FieldAngle: __field,
                FieldNote: __field, FieldMatrix: __field, FieldBitmap: __field,
                Blockly: {}, Blocks: {}, WidgetDiv: {hide: () => {}},
                ScratchMsgs: {locales: {en: {}, zh: {}, 'zh-cn': {}}},
            };
            globalThis.ScratchBlocks = globalThis.ScratchBlocks || globalThis.Blockly;
            // runtime.renderer 桩：扩展在加载期读 renderer.canvas / renderer.exports.twgl.m4。
            const __unit4 = () => new Float32Array([1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1]);
            const __twglM4 = new Proxy({}, {get: (t, k) => t[k] !== undefined ? t[k] : (...a) => __unit4()});
            const __glStub = new Proxy({}, {
                get: (t, k) => {
                    if (k === 'getParameter') return () => 4096;
                    if (k === 'getExtension') return () => null;
                    if (k === 'getShaderPrecisionFormat') return () => ({precision: 23, rangeMin: 127, rangeMax: 127});
                    if (k === 'getSupportedExtensions') return () => [];
                    if (k in t) return t[k];
                    return typeof k === 'symbol' ? undefined : () => null;
                },
            });
            const __rendererBase = {
                canvas: __stubElement(),
                exports: {twgl: new Proxy({m4: __twglM4}, {
                    get: (t, k) => {
                        if (k in t) return t[k];
                        if (typeof k === 'symbol') return undefined;
                        if (k === 'createProgramInfo') return () => ({program: {}, uniformSetters: {}, attribSetters: {}, attribLocations: {}, uniformLocations: {}});
                        if (k === 'createBufferInfoFromArrays') return () => ({attribs: {}, numElements: 0});
                        if (k === 'createTexture') return () => ({});
                        if (k === 'createBuffer') return () => ({});
                        if (k === 'setUniforms' || k === 'setBuffersAndAttributes' || k === 'drawBufferInfo' || k === 'resizeCanvas') return () => {};
                        return () => ({});
                    },
                })},
                _allDrawables: [],
                _allSkins: [],
                _gl: __glStub,
                gl: __glStub,
                dirty: false,
            };
            globalThis.__javediRenderer = new Proxy(__rendererBase, {
                get: (t, k) => k in t ? t[k] : (typeof k === 'symbol' ? undefined : (...a) => null),
            });
        """);
    }

    private record JsTimer(int id, Value callback, long dueMs, long intervalMs) { }
    private final List<JsTimer> jsTimers = new ArrayList<>();

    /** VM 每步调用：执行到期的 JS 定时器回调。 */
    public void fireTimers() {
        if (jsTimers.isEmpty()) return;
        long now = System.currentTimeMillis();
        List<JsTimer> due = null;
        for (JsTimer timer : jsTimers) {
            if (timer.dueMs() <= now) {
                if (due == null) due = new ArrayList<>();
                due.add(timer);
            }
        }
        if (due == null) return;
        for (JsTimer timer : due) {
            try {
                if (timer.callback() != null && timer.callback().canExecute()) {
                    timer.callback().execute();
                }
            } catch (RuntimeException error) {
                System.err.println("JS 定时器回调失败: " + error.getMessage());
            } finally {
                if (timer.intervalMs() <= 0) {
                    clearTimer(timer.id());
                } else {
                    jsTimers.remove(timer);
                    jsTimers.add(new JsTimer(timer.id(), timer.callback(), now + timer.intervalMs(), timer.intervalMs()));
                }
            }
        }
    }

    private int nextTimerId = 1;

    private void clearTimer(int id) {
        jsTimers.removeIf(timer -> timer.id() == id);
    }

    private void logArgs(String level, Value[] arguments) {
        StringBuilder builder = new StringBuilder("[JS ").append(level).append("] ");
        for (Value argument : arguments) {
            if (builder.length() > 0) builder.append(' ');
            try {
                builder.append(argument == null ? "undefined" : argument.as(Object.class));
            } catch (RuntimeException error) {
                builder.append(argument);
            }
        }
        System.err.println(builder);
    }

    /** 同步 HTTP fetch 的 Response 视图（json/text/ok/status）。 */
    public final class FetchResponse implements ProxyObject {
        private final String url;
        private byte[] body;
        private int status = 0;
        private String error;

        FetchResponse(String url) {
            this.url = url;
            try {
                var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                    .timeout(java.time.Duration.ofSeconds(20)).GET().build();
                var response = java.net.http.HttpClient.newHttpClient()
                    .send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                status = response.statusCode();
                body = response.body();
            } catch (Exception requestError) {
                status = 0;
                body = new byte[0];
                this.error = requestError.getMessage();
            }
        }

        public boolean ok() { return status >= 200 && status < 300; }
        public int status() { return status; }
        public String errorText() { return error == null ? "" : error; }

        public String text() {
            return body == null ? "" : new String(body, java.nio.charset.StandardCharsets.UTF_8);
        }

        public Value json() {
            try {
                return context.eval("js", "(" + text() + ")");
            } catch (RuntimeException error) {
                throw new RuntimeException("JSON 解析失败: " + error.getMessage());
            }
        }

        @Override
        public Object getMember(String key) {
            return switch (key) {
                case "ok" -> ok();
                case "status" -> status;
                case "url" -> url;
                case "text" -> (ProxyExecutable) arguments -> text();
                case "json" -> (ProxyExecutable) arguments -> json();
                default -> null;
            };
        }

        public Object invokeMember(String name, Object... arguments) {
            Object member = getMember(name);
            if (member instanceof ProxyExecutable executable) {
                Value[] values = new Value[arguments.length];
                for (int i = 0; i < arguments.length; i++) values[i] = Value.asValue(arguments[i]);
                return executable.execute(values);
            }
            return member;
        }

        @Override
        public Object getMemberKeys() { return new String[] {"ok", "status", "url", "text", "json"}; }

        @Override
        public boolean hasMember(String key) {
            return switch (key) { case "ok", "status", "url", "text", "json" -> true; default -> false; };
        }

        @Override
        public void putMember(String key, Value value) { }

        @Override
        public boolean removeMember(String key) { return false; }
    }

    private Value asJsValue(Object host) {
        return context.asValue(host);
    }

    @Override
    public void register(BlockRegistry registry) {
        for (Map.Entry<String, JsBlock> entry : jsBlocks.entrySet()) {
            // Java 内置实现优先：已存在的 opcode（如已移植的 str-mani/比较积木）不重复注册。
            if (registry.contains(entry.getKey())) continue;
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

    /**
     * 全局 runtime 桥：覆盖 Gandi/tw 扩展的高频 runtime API（约 25 个易桥方法）；
     * 深层系统（renderer/sequencer/ccwAPI）返回受限 stub，扩展自行降级。
     */
    public final class RuntimeBridge implements ProxyObject {
        private final Map<String, Object> written = new HashMap<>();
        private final Map<String, WritableMethod> defaults = new HashMap<>();

        @Override
        public Object getMember(String key) {
            Object custom = written.get(key);
            if (custom != null) return custom;
            Object direct = switch (key) {
                case "runtime" -> bindings.getMember("runtime");
                case "vm" -> bindings.getMember("runtime");
                case "renderer" -> bindings.getMember("__javediRenderer");
                case "Blockly" -> bindings.getMember("Blockly");
                case "scratchBlocks" -> bindings.getMember("Blockly");
                case "_events" -> eventsStub();
                case "stageWidth" -> vm.project.stageWidth;
                case "stageHeight" -> vm.project.stageHeight;
                case "targets" -> targetArray();
                case "getTargetForStage" -> (ProxyExecutable) arguments -> {
                    for (Sb3Project.Target candidate : vm.project.targets) {
                        if (candidate.isStage) return new TargetProxy(candidate);
                    }
                    return null;
                };
                case "_stageTarget" -> (ProxyExecutable) arguments -> {
                    for (Sb3Project.Target candidate : vm.project.targets) {
                        if (candidate.isStage) return new TargetProxy(candidate);
                    }
                    return null;
                };
                case "getEditingTarget", "_editingTarget" -> (ProxyExecutable) arguments -> {
                    for (Sb3Project.Target candidate : vm.project.targets) {
                        if (!candidate.isStage) return new TargetProxy(candidate);
                    }
                    return null;
                };
                case "getSpriteTargetByName" -> (ProxyExecutable) arguments -> {
                    String name = arguments.length > 0 ? arguments[0].asString() : "";
                    for (Sb3Project.Target candidate : vm.project.targets) {
                        if (candidate.name.equals(name)) return new TargetProxy(candidate);
                    }
                    return null;
                };
                case "getTargetById" -> (ProxyExecutable) arguments -> {
                    String id = arguments.length > 0 ? arguments[0].asString() : "";
                    for (Sb3Project.Target candidate : vm.project.targets) {
                        if (candidate.id.equals(id)) return new TargetProxy(candidate);
                    }
                    return null;
                };
                case "requestRedraw" -> (ProxyExecutable) arguments -> {
                    vm.redrawRequested = true;
                    return null;
                };
                case "isPlayerOnly" -> (ProxyExecutable) arguments -> true;
                case "greenFlag" -> (ProxyExecutable) arguments -> {
                    vm.greenFlag();
                    return null;
                };
                case "stopAll" -> (ProxyExecutable) arguments -> {
                    vm.stopAllThreads();
                    return null;
                };
                case "startHats" -> (ProxyExecutable) arguments -> startHats(arguments);
                case "startHatsWithParams" -> (ProxyExecutable) arguments -> startHats(arguments);
                case "getFormatMessage" -> (ProxyExecutable) arguments -> {
                    if (arguments.length == 0 || arguments[0] == null) return "";
                    Value first = arguments[0];
                    if (first.hasMembers()) {
                        // Gandi/tw 翻译表对象：{zh-cn: {...}, en: {...}} 或 {id, default} / {ID, default} 单条。
                        if ((first.hasMember("ID") || first.hasMember("newid")) && !first.hasMember("id")) {
                            String id = first.hasMember("ID") ? first.getMember("ID").asString()
                                : first.getMember("newid").asString();
                            Object mapped = translations.get(id);
                            if (mapped != null) return mapped;
                            return first.hasMember("default") ? first.getMember("default").asString() : id;
                        }
                        if (first.hasMember("id")) {
                            String id = first.getMember("id").asString();
                            Object mapped = translations.get(id);
                            if (mapped != null) return mapped;
                            return first.hasMember("default") ? first.getMember("default").asString() : id;
                        }
                        for (String locale : first.getMemberKeys()) {
                            Value table = first.getMember(locale);
                            if (table != null && table.hasMembers()) {
                                for (String messageKey : table.getMemberKeys()) {
                                    translations.put(messageKey, table.getMember(messageKey).asString());
                                }
                            }
                        }
                        // 翻译表本身作为 formatMessage 函数返回：__get(key) 查表。
                        for (String locale : first.getMemberKeys()) {
                            Value table = first.getMember(locale);
                            if (table != null && table.hasMembers() && !table.getMemberKeys().isEmpty()) {
                                return (ProxyExecutable) args -> {
                                    if (args.length == 0) return "";
                                    String messageKey = args[0].hasMembers()
                                        ? ((args[0].hasMember("ID") || args[0].hasMember("newid"))
                                           ? (args[0].hasMember("ID") ? args[0].getMember("ID").asString() : args[0].getMember("newid").asString())
                                           : args[0].hasMember("id") ? args[0].getMember("id").asString()
                                           : args[0].asString())
                                        : args[0].asString();
                                    if (table.hasMember(messageKey)) return table.getMember(messageKey).asString();
                                    if (args[0].hasMembers() && args[0].hasMember("default")) {
                                        return args[0].getMember("default").asString();
                                    }
                                    return messageKey;
                                };
                            }
                        }
                        return (ProxyExecutable) args -> args.length > 0 ? args[0] : "";
                    }
                    String messageKey = first.asString();
                    return translations.getOrDefault(messageKey, messageKey);
                };
                case "addListener", "removeListener" -> (ProxyExecutable) arguments -> null;
                case "on" -> (ProxyExecutable) arguments -> {
                    if (arguments.length > 1) {
                        String event = arguments[0].asString();
                        listeners.computeIfAbsent(event, ignored -> new ArrayList<>()).add(arguments[1]);
                    }
                    return null;
                };
                case "off" -> (ProxyExecutable) arguments -> {
                    if (arguments.length > 1) {
                        String event = arguments[0].asString();
                        List<Value> bucket = listeners.get(event);
                        if (bucket != null) bucket.remove(arguments[1]);
                    }
                    return null;
                };
                case "emit", "emitProjectChanged" -> (ProxyExecutable) arguments -> null;
                case "logSystem" -> (ProxyExecutable) arguments -> {
                    System.err.println("[JS runtime] " + (arguments.length > 0 ? arguments[0] : ""));
                    return null;
                };
                case "ioDevices" -> (ProxyExecutable) arguments -> ioDevicesProxy();
                case "extensionStorage" -> ProxyObject.fromMap(Map.of());
                case "exports" -> ProxyObject.fromMap(Map.of());
                case "getGandiAssetContent" -> (ProxyExecutable) arguments -> {
                    String md5 = arguments.length > 0 ? arguments[0].asString() : "";
                    byte[] asset = vm.project.asset(md5);
                    return asset == null ? null
                        : new String(asset, java.nio.charset.StandardCharsets.UTF_8);
                };
                case "getGandiAssetsFileList" -> (ProxyExecutable) arguments -> context.eval("js", "[]");
                case "getMonitorState", "requestUpdateMonitor", "requestTargetsUpdate",
                     "requestRemoveMonitor", "resetAllCaches", "visualReport",
                     "requestRemoveMonitor1" -> (ProxyExecutable) arguments -> null;
                // 兜底：未知成员给可调用、可写属性的桩（扩展常劫持 runtime 的任意方法）；
                // 按 key 缓存保证同一成员多次读取拿到同一对象（DollyPro dollyProOrigFun 等）。
                default -> defaults.computeIfAbsent(key, k -> new WritableMethod(arguments -> null));
            };
            return wrapMethod(direct);
        }

        private Object wrapMethod(Object member) {
            if (member instanceof ProxyExecutable executable && !(member instanceof WritableMethod)) {
                return new WritableMethod(executable);
            }
            return member;
        }

        /** 扩展从 _events 劫持 vm/ScratchBlocks：条目是带 props 的可调用函数桩。 */
        private Value eventsStub() {
            // hijack(fn) 会调用 fn() 并从返回值取 .props：fn 必须返回带 props 的对象。
            Value events = context.eval("js",
                "(() => { const mk = p => { const f = () => ({props: f.props}); f.props = p; return f; }; "
                + "return {QUESTION: [mk({})], EXTENSION_ADDED: [mk({})]}; })()");
            Value questionProps = events.getMember("QUESTION").getArrayElement(0).getMember("props");
            questionProps.putMember("vm", this);
            Value addedProps = events.getMember("EXTENSION_ADDED").getArrayElement(0).getMember("props");
            addedProps.putMember("ScratchBlocks", bindings.getMember("Blockly"));
            return events;
        }

        private Value startHats(Value[] arguments) {
            String opcode = arguments.length > 0 ? arguments[0].asString() : "";
            vm.startHats(opcode, "");
            return context.eval("js", "[]");
        }

        private Object ioDevicesProxy() {
            return ProxyObject.fromMap(Map.of(
                "keyboard", ProxyObject.fromMap(Map.of(
                    "getKeyIsDown", (ProxyExecutable) arguments -> {
                        String key = arguments.length > 0 ? arguments[0].asString().toLowerCase() : "";
                        return key.equals("any") ? !vm.keys.isEmpty() : vm.keys.contains(key);
                    })),
                "mouse", ProxyObject.fromMap(Map.of(
                    "getScratchX", (ProxyExecutable) arguments -> vm.mouseX,
                    "getScratchY", (ProxyExecutable) arguments -> vm.mouseY,
                    "getMousePressed", (ProxyExecutable) arguments -> vm.mouseDown))));
        }

        private Value targetArray() {
            Value array = context.eval("js", "[]");
            for (Sb3Project.Target candidate : vm.project.targets) {
                array.invokeMember("push", jsTarget(candidate));
            }
            return array;
        }


        @Override
        public Object getMemberKeys() {
            return new String[] {"stageWidth", "stageHeight", "targets"};
        }

        @Override
        public boolean hasMember(String key) {
            return true;
        }

        @Override
        public void putMember(String key, Value value) {
            // 扩展会往 runtime 上挂自己的类/状态（如 runtime.QuakeManager = ...）。
            written.put(key, value);
        }

        @Override
        public boolean removeMember(String key) {
            written.remove(key);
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
            if (member != null) {
                try {
                    java.lang.reflect.Method invoke = member.getClass().getMethod("invokeMember", String.class, Object[].class);
                    return invoke.invoke(member, name, arguments);
                } catch (NoSuchMethodException ignored) {
                } catch (ReflectiveOperationException error) {
                    if (error.getCause() instanceof RuntimeException runtimeError) throw runtimeError;
                    throw new RuntimeException(error);
                }
            }
            return member;
        }
    }


    /** 纯 JS 对象快照（WeakMap 可用的键），按 target 稳定缓存。 */
    private Value jsTarget(Sb3Project.Target target) {
        return jsTargets.computeIfAbsent(target, t -> {
            Value obj = context.eval("js", "({})");
            obj.putMember("id", t.id);
            obj.putMember("name", t.name);
            obj.putMember("isStage", t.isStage);
            obj.putMember("currentCostume", t.currentCostume);
            obj.putMember("x", (double) t.x);
            obj.putMember("y", (double) t.y);
            obj.putMember("size", (double) t.size);
            obj.putMember("direction", (double) t.direction);
            obj.putMember("visible", t.visible);
            Value costumes = context.eval("js", "[]");
            for (Sb3Project.Costume costume : t.costumes) {
                Value cv = context.eval("js", "({})");
                cv.putMember("name", costume.name);
                cv.putMember("assetId", costume.md5ext);
                costumes.invokeMember("push", cv);
            }
            Value sprite = context.eval("js", "({})");
            sprite.putMember("costumes", costumes);
            obj.putMember("sprite", sprite);
            Value make = bindings.getMember("__javediMakeTarget");
            return make != null ? make.execute(obj, new TargetProxy(t)) : obj;
        });
    }
    /** 直接注册一个扩展实例（tempExt 流程用）。 */
    private void extensionsRegister(Object instance) {
        new ExtensionsBridge().doRegister(instance);
    }

    /** Scratch 全局对象桥：extensions.register + BlockType/ArgumentType/Cast。 */
    public final class ScratchBridge implements ProxyObject {
        @Override
        public Object getMember(String key) {
            return switch (key) {
                case "extensions" -> new ExtensionsBridge();
                case "BlockType" -> ProxyObject.fromMap(Map.ofEntries(
                    Map.entry("COMMAND", "command"), Map.entry("REPORTER", "reporter"),
                    Map.entry("BOOLEAN", "boolean"), Map.entry("CONDITIONAL", "conditional"),
                    Map.entry("HAT", "hat"), Map.entry("BUTTON", "button"),
                    Map.entry("LABEL", "label"),
                    Map.entry("FieldImage", "field_image"), Map.entry("FieldText", "field_text"),
                    Map.entry("FieldDropdown", "field_dropdown"), Map.entry("FieldColour", "field_colour"),
                    Map.entry("FieldNumber", "field_number")));
                case "ArgumentType" -> ProxyObject.fromMap(Map.ofEntries(
                    Map.entry("ANGLE", "angle"), Map.entry("BOOLEAN", "boolean"),
                    Map.entry("COLOR", "color"), Map.entry("NUMBER", "number"),
                    Map.entry("STRING", "string"), Map.entry("MATRIX", "matrix"),
                    Map.entry("NOTEDIVIDER", "note-divider"), Map.entry("NOTE", "note"),
                    Map.entry("QUESTION", "question"), Map.entry("PIXEL", "pixel"),
                    Map.entry("BROADCAST", "broadcast"), Map.entry("LIST", "list"),
                    Map.entry("VARIABLE", "variable"), Map.entry("IMAGE", "image"),
                    Map.entry("COSTUME", "costume"), Map.entry("SOUND", "sound"),
                    Map.entry("SPRITE", "sprite"), Map.entry("STAGE", "stage"),
                    Map.entry("NUMBER_POSITIVE", "number-positive"), Map.entry("NUMBER_NONNEGATIVE", "number-nonnegative"),
                    Map.entry("INTEGER", "integer"), Map.entry("WHOLE", "whole")));
                case "Cast" -> new CastBridge();
                // Gandi 格式（tempExt.Extension）的构造函数普遍调用 Scratch.getFormatMessage。
                case "getFormatMessage" -> (ProxyExecutable) arguments -> {
                    if (arguments.length == 0 || arguments[0] == null) return "";
                    Value first = arguments[0];
                    if (first.hasMembers()) {
                        // Gandi/tw 翻译表对象：{zh-cn: {...}, en: {...}} 或 {id, default} / {ID, default} 单条。
                        if ((first.hasMember("ID") || first.hasMember("newid")) && !first.hasMember("id")) {
                            String id = first.hasMember("ID") ? first.getMember("ID").asString()
                                : first.getMember("newid").asString();
                            Object mapped = translations.get(id);
                            if (mapped != null) return mapped;
                            return first.hasMember("default") ? first.getMember("default").asString() : id;
                        }
                        if (first.hasMember("id")) {
                            String id = first.getMember("id").asString();
                            Object mapped = translations.get(id);
                            if (mapped != null) return mapped;
                            return first.hasMember("default") ? first.getMember("default").asString() : id;
                        }
                        for (String locale : first.getMemberKeys()) {
                            Value table = first.getMember(locale);
                            if (table != null && table.hasMembers()) {
                                for (String messageKey : table.getMemberKeys()) {
                                    translations.put(messageKey, table.getMember(messageKey).asString());
                                }
                            }
                        }
                        // 翻译表本身作为 formatMessage 函数返回：__get(key) 查表。
                        for (String locale : first.getMemberKeys()) {
                            Value table = first.getMember(locale);
                            if (table != null && table.hasMembers() && !table.getMemberKeys().isEmpty()) {
                                return (ProxyExecutable) args -> {
                                    if (args.length == 0) return "";
                                    String messageKey = args[0].hasMembers()
                                        ? ((args[0].hasMember("ID") || args[0].hasMember("newid"))
                                           ? (args[0].hasMember("ID") ? args[0].getMember("ID").asString() : args[0].getMember("newid").asString())
                                           : args[0].hasMember("id") ? args[0].getMember("id").asString()
                                           : args[0].asString())
                                        : args[0].asString();
                                    if (table.hasMember(messageKey)) return table.getMember(messageKey).asString();
                                    if (args[0].hasMembers() && args[0].hasMember("default")) {
                                        return args[0].getMember("default").asString();
                                    }
                                    return messageKey;
                                };
                            }
                        }
                        return (ProxyExecutable) args -> args.length > 0 ? args[0] : "";
                    }
                    String messageKey = first.asString();
                    return translations.getOrDefault(messageKey, messageKey);
                };
                case "TargetType" -> ProxyObject.fromMap(Map.of(
                    "SPRITE", "sprite", "STAGE", "stage"));
                case "translate" -> new TranslateBridge();
                case "translator" -> (ProxyExecutable) arguments -> {
                    if (arguments.length > 0 && arguments[0].hasMembers()) {
                        for (String locale : arguments[0].getMemberKeys()) {
                            Value table = arguments[0].getMember(locale);
                            if (table != null && table.hasMembers()) {
                                for (String messageKey : table.getMemberKeys()) {
                                    translations.put(messageKey, table.getMember(messageKey).asString());
                                }
                            }
                        }
                    }
                    return null;
                };
                case "vm" -> runtimeBridge;
                case "runtime" -> runtimeBridge;
                case "Blockly" -> bindings.getMember("Blockly");
                default -> null;
            };
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"extensions", "BlockType", "ArgumentType", "TargetType", "Cast", "translate", "translator", "vm", "runtime", "getFormatMessage", "Blockly"};
        }

        @Override
        public boolean hasMember(String key) {
            return switch (key) {
                case "extensions", "BlockType", "ArgumentType", "TargetType", "Cast", "translate", "translator", "vm", "runtime", "getFormatMessage", "Blockly" -> true;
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

        /** GraalJS 对宿主对象的方法调用（如 Scratch.translate("...")）走这里转发成员。 */
        public Object invokeMember(String name, Object... arguments) {
            Object member = getMember(name);
            if (member instanceof ProxyExecutable executable) {
                Value[] values = new Value[arguments.length];
                for (int i = 0; i < arguments.length; i++) values[i] = Value.asValue(arguments[i]);
                return executable.execute(values);
            }
            if (member != null) {
                try {
                    java.lang.reflect.Method invoke = member.getClass().getMethod("invokeMember", String.class, Object[].class);
                    return invoke.invoke(member, name, arguments);
                } catch (NoSuchMethodException ignored) {
                } catch (ReflectiveOperationException error) {
                    if (error.getCause() instanceof RuntimeException runtimeError) throw runtimeError;
                    throw new RuntimeException(error);
                }
            }
            return member;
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

        void doRegister(Object instance) {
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
            }
        }
    }

    /**
     * Scratch.translate：直接调用即翻译（tw 语义支持 message 对象）；
     * setup(locales) 装载扩展自带的翻译表（Gandi 扩展普遍用它做多语言）。
     */
    public final class TranslateBridge implements ProxyObject, ProxyExecutable {
        @Override
        public Object execute(Value... arguments) {
            return translate(arguments);
        }

        private Object translate(Value[] arguments) {
            if (arguments.length == 0) return "";
            Value first = arguments[0];
            // tw 语义三种形态：字符串、{message}、{id/ID, default}（也可只有 {id}）。
            if (first.hasMembers() && (first.hasMember("ID") || first.hasMember("newid")) && !first.hasMember("id")) {
                String id = first.hasMember("ID") ? first.getMember("ID").asString()
                    : first.getMember("newid").asString();
                Object mapped = translations.get(id);
                if (mapped != null) return mapped;
                return first.hasMember("default") ? first.getMember("default").asString() : id;
            }
            if (first.hasMembers() && first.hasMember("id")) {
                String id = first.getMember("id").asString();
                Object mapped = translations.get(id);
                if (mapped != null) return mapped;
                if (first.hasMember("default")) return first.getMember("default").asString();
                return id;
            }
            if (first.hasMembers() && first.hasMember("message")) {
                String message = first.getMember("message").asString();
                Object mapped = translations.get(message);
                return mapped != null ? mapped : message;
            }
            String message = first.asString();
            Object mapped = translations.get(message);
            return mapped != null ? mapped : message;
        }

        @Override
        public Object getMember(String key) {
            if ("setup".equals(key)) {
                return (ProxyExecutable) arguments -> {
                    if (arguments.length > 0 && arguments[0].hasMembers()) {
                        for (String locale : arguments[0].getMemberKeys()) {
                            Value table = arguments[0].getMember(locale);
                            if (table != null && table.hasMembers()) {
                                for (String messageKey : table.getMemberKeys()) {
                                    translations.put(messageKey, table.getMember(messageKey).asString());
                                }
                            }
                        }
                    }
                    return null;
                };
            }
            return null;
        }

        @Override
        public Object getMemberKeys() {
            return new String[] {"setup"};
        }

        @Override
        public boolean hasMember(String key) {
            return key.equals("setup");
        }

        @Override
        public void putMember(String key, Value value) {
        }

        @Override
        public boolean removeMember(String key) {
            return false;
        }

        public Object invokeMember(String name, Object... arguments) {
            if ("translate".equals(name)) {
                Value[] values = new Value[arguments.length];
                for (int i = 0; i < arguments.length; i++) values[i] = Value.asValue(arguments[i]);
                return translate(values);
            }
            Object member = getMember(name);
            if (member instanceof ProxyExecutable executable) {
                Value[] values = new Value[arguments.length];
                for (int i = 0; i < arguments.length; i++) values[i] = Value.asValue(arguments[i]);
                return executable.execute(values);
            }
            return member;
        }
    }

    /** 可写属性的方法包装：扩展劫持 runtime 方法时会往函数上挂属性（origFun.id = ...）。 */
    public static final class WritableMethod implements ProxyExecutable, ProxyObject {
        private final ProxyExecutable impl;
        private final Map<String, Object> props = new HashMap<>();

        public WritableMethod(ProxyExecutable impl) {
            this.impl = impl;
        }

        @Override
        public Object execute(Value... arguments) {
            return impl.execute(arguments);
        }

        @Override
        public Object getMember(String key) {
            return props.get(key);
        }

        @Override
        public Object getMemberKeys() {
            return props.keySet().toArray(new String[0]);
        }

        @Override
        public boolean hasMember(String key) {
            return props.containsKey(key);
        }

        @Override
        public void putMember(String key, Value value) {
            props.put(key, value);
        }

        @Override
        public boolean removeMember(String key) {
            return props.remove(key) != null;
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
                case "target" -> jsTarget(context.target());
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

package io.github.janedi.runtime;

import com.badlogic.gdx.utils.JsonReader;
import com.badlogic.gdx.utils.JsonValue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Sb3Project {
    private static final int MAX_ENTRY = 32 * 1024 * 1024;
    private static final int MAX_TOTAL = 128 * 1024 * 1024;
    private static final int MAX_ENTRIES = 10000;
    private static final String CONFIG_MAGIC = " // _twconfig_";
    private static final Pattern SVG_TAG = Pattern.compile("<svg\\b([^>]*)>", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern VIEW_BOX = Pattern.compile("\\bviewBox\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern SVG_WIDTH = Pattern.compile("\\bwidth\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
    private static final Pattern SVG_HEIGHT = Pattern.compile("\\bheight\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);

    public final List<Target> targets = new ArrayList<>();
    public final List<Monitor> monitors = new ArrayList<>();
    /** 作品携带的 JS 扩展源码（extensionURLs）：id → 已解码的 JS 文本。 */
    public final Map<String, String> extensionSources = new LinkedHashMap<>();
    public int stageWidth = 480;
    public int stageHeight = 360;
    /** 作品帧率（VM 每秒步数）；0 表示跟随屏幕刷新，默认 30。 */
    public int framerate = 30;
    public boolean turbo = false;
    public boolean interpolation = false;
    private final Map<String, byte[]> assets = new LinkedHashMap<>();

    public static Sb3Project load(Path path) throws IOException {
        try (InputStream input = Files.newInputStream(path)) {
            return load(input);
        }
    }

    public static Sb3Project load(byte[] data) throws IOException {
        return load(new ByteArrayInputStream(data));
    }

    public static Sb3Project load(InputStream input) throws IOException {
        Sb3Project project = new Sb3Project();
        int total = 0;
        int count = 0;
        byte[] buffer = new byte[8192];
        try (ZipInputStream zip = new ZipInputStream(input)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++count > MAX_ENTRIES) {
                    throw new IOException("Too many ZIP entries");
                }
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                int bytesRead;
                while ((bytesRead = zip.read(buffer)) != -1) {
                    total += bytesRead;
                    if (output.size() + bytesRead > MAX_ENTRY || total > MAX_TOTAL) {
                        throw new IOException("SB3 uncompressed size limit exceeded");
                    }
                    output.write(buffer, 0, bytesRead);
                }
                if (entry.isDirectory()) {
                    continue;
                }
                if (project.assets.putIfAbsent(entry.getName(), output.toByteArray()) != null) {
                    throw new IOException("Duplicate ZIP entry: " + entry.getName());
                }
            }
        }
        byte[] json = project.assets.remove("project.json");
        if (json == null) {
            throw new IOException("Missing project.json");
        }
        try {
            JsonValue root = new JsonReader().parse(new String(json, StandardCharsets.UTF_8));
            JsonValue targets = root.get("targets");
            if (targets == null || !targets.isArray()) {
                throw new IOException("Missing targets array");
            }
            int[] dimensions = stageSize(root);
            project.stageWidth = dimensions[0];
            project.stageHeight = dimensions[1];
            JsonValue options = projectOptions(root);
            project.framerate = frameRate(options);
            if (options != null) {
                project.turbo = options.getBoolean("turbo", false);
                project.interpolation = options.getBoolean("interpolation", false);
            }
            for (JsonValue target : targets) {
                project.targets.add(new Target(target));
            }
            JsonValue extensionUrls = root.get("extensionURLs");
            if (extensionUrls != null && extensionUrls.isObject()) {
                for (JsonValue url : extensionUrls) {
                    String source = decodeExtensionSource(url.asString());
                    if (source.isBlank()) source = builtinEngineSource(url.asString());
                    else if (source.startsWith("/engine/") || source.startsWith("https://tauri.localhost/engine/")) {
                        // 引擎路径不是 JS 源码：改用内置的同名引擎扩展源码。
                        String builtin = builtinEngineSource(source);
                        if (!builtin.isBlank()) source = builtin;
                        else source = "";
                    }
                    if (!source.isBlank()) {
                        project.extensionSources.put(url.name, source);
                    }
                }
            }
            project.resolveCostumes();
            JsonValue monitorValues = root.get("monitors");
            if (monitorValues != null && monitorValues.isArray()) {
                for (JsonValue monitor : monitorValues) {
                    if (monitor.isObject()) {
                        project.monitors.add(new Monitor(monitor, project.stageWidth, project.stageHeight));
                    }
                }
            }
            project.resolveMonitors();
        } catch (RuntimeException exception) {
            throw new IOException("Invalid project.json", exception);
        }
        return project;
    }

    private static int[] stageSize(JsonValue root) {
        int width = dimension(root.get("width"), 480);
        int height = dimension(root.get("height"), 360);
        JsonValue options = projectOptions(root);
        if (options != null) {
            width = dimension(options.get("width"), width);
            height = dimension(options.get("height"), height);
        }
        return new int[]{width, height};
    }

    private static int frameRate(JsonValue options) {
        if (options == null) return 30;
        JsonValue value = options.get("framerate");
        if (value == null || value.isNull()) return 30;
        try {
            double number = value.isNumber() ? value.asDouble() : Double.parseDouble(value.asString().trim());
            if (!Double.isFinite(number)) return 30;
            if (number > 250) number = 250;
            if (number < 0) number = 1;
            return (int) Math.round(number);
        } catch (RuntimeException invalid) {
            return 30;
        }
    }

    /** 解码 data URL（base64 或百分号编码）或裸 JS 文本。 */
    /**
     * Gandi 内置引擎扩展路径（如 /engine/gandi-lighting.js）映射到随 jar 打包的官方引擎源码。
     * 不是路径时返回空串。
     */
    public static String builtinEngineSource(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        if (!value.contains("/engine/")) return "";
        for (String name : new String[] {"gandi-lighting.js", "gandi-particles.js", "gandi-physics.js"}) {
            if (!value.contains(name)) continue;
            try (InputStream stream = Sb3Project.class.getResourceAsStream("/gandi/engine/" + name)) {
                if (stream == null) return "";
                String real = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                return engineStub(name, real);
            } catch (java.io.IOException error) {
                return "";
            }
        }
        return "";
    }

    /**
     * Gandi 引擎扩展（光照/物理/粒子）依赖 Gandi WebGL 渲染管线，javedi 尚无对应实现。
     * 从真实源码提取 extensionId 与全部块 opcode，生成等价的 no-op 桩扩展：
     * 保留块注册（不报 unsupported、积木可执行），避免把引擎路径当 JS 源码解析报错。
     */
    private static String engineStub(String name, String realSource) {
        java.util.regex.Matcher idMatcher = java.util.regex.Pattern
            .compile("EXTENSION_ID\\s*=\\s*\"([^\"]+)\"").matcher(realSource);
        String id = idMatcher.find() ? idMatcher.group(1)
            : name.replace(".js", "").replace("gandi-", "gandi");
        java.util.Set<String> reporters = new java.util.LinkedHashSet<>();
        java.util.Set<String> booleans = new java.util.LinkedHashSet<>();
        java.util.Set<String> commands = new java.util.LinkedHashSet<>();
        java.util.regex.Matcher blockMatcher = java.util.regex.Pattern
            .compile("\\b(cmd|wait|rep|boo)\\(\\s*\"([^\"]+)\"").matcher(realSource);
        while (blockMatcher.find()) {
            String kind = blockMatcher.group(1);
            String opcode = blockMatcher.group(2);
            if (kind.equals("rep")) reporters.add(opcode);
            else if (kind.equals("boo")) booleans.add(opcode);
            else commands.add(opcode);
        }
        java.util.regex.Matcher literal = java.util.regex.Pattern
            .compile("opcode:\s*\"([^\"]+)\"").matcher(realSource);
        while (literal.find()) commands.add(literal.group(1));
        if (commands.isEmpty() && reporters.isEmpty() && booleans.isEmpty()) return "";
        StringBuilder js = new StringBuilder();
        js.append("(() => { const ID = ").append(jsonString(id)).append("; ");
        js.append("const blocks = []; ");
        js.append("for (const op of ").append(jsonArray(commands)).append(") blocks.push({opcode: op, blockType: 'command', text: op, arguments: {}}); ");
        js.append("for (const op of ").append(jsonArray(reporters)).append(") blocks.push({opcode: op, blockType: 'reporter', text: op, arguments: {}, disableMonitor: true}); ");
        js.append("for (const op of ").append(jsonArray(booleans)).append(") blocks.push({opcode: op, blockType: 'Boolean', text: op, arguments: {}, disableMonitor: true}); ");
        js.append("class Stub { getInfo() { return {id: ID, name: ID, blocks}; } } ");
        js.append("Scratch.extensions.register(new Stub()); })();");
        return js.toString();
    }

    private static String jsonString(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String jsonArray(java.util.Collection<String> values) {
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (String value : values) {
            if (!first) sb.append(',');
            sb.append(jsonString(value));
            first = false;
        }
        return sb.append(']').toString();
    }

    private static String decodeExtensionSource(String raw) {
        if (raw == null) return "";
        String value = raw.trim();
        if (value.startsWith("data:")) {
            int comma = value.indexOf(',');
            if (comma < 0) return "";
            String metadata = value.substring(5, comma);
            String payload = value.substring(comma + 1);
            if (metadata.contains(";base64")) {
                try {
                    return new String(java.util.Base64.getDecoder().decode(payload), java.nio.charset.StandardCharsets.UTF_8);
                } catch (IllegalArgumentException error) {
                    return "";
                }
            }
            try {
                return java.net.URLDecoder.decode(payload, java.nio.charset.StandardCharsets.UTF_8);
            } catch (IllegalArgumentException error) {
                return payload;
            }
        }
        return value;
    }

    private static JsonValue projectOptions(JsonValue root) {        JsonValue targets = root.get("targets");
        if (targets != null) {
            for (JsonValue target : targets) {
                if (target.isObject() && target.getBoolean("isStage", false)) {
                    JsonValue options = configFromComments(target.get("comments"));
                    if (options != null) return options;
                }
            }
        }
        return configFromComments(root.get("comments"));
    }

    private static JsonValue configFromComments(JsonValue comments) {
        if (comments == null) return null;
        for (JsonValue comment : comments) {
            if (comment == null || !comment.isObject()) continue;
            String text = comment.getString("text", "");
            if (!text.contains(CONFIG_MAGIC)) continue;
            for (String rawLine : text.split("\n")) {
                String line = rawLine.endsWith("\r") ? rawLine.substring(0, rawLine.length() - 1) : rawLine;
                if (!line.endsWith(CONFIG_MAGIC)) continue;
                String json = line.substring(0, line.length() - CONFIG_MAGIC.length());
                try {
                    JsonValue parsed = new JsonReader().parse(json);
                    if (parsed != null && parsed.isObject()) return parsed;
                } catch (RuntimeException ignored) {
                    // 无效配置注释按不存在处理。
                }
            }
        }
        return null;
    }

    private static int dimension(JsonValue value, int fallback) {
        if (value == null || value.isNull()) return fallback;
        try {
            double number = value.isNumber() ? value.asDouble() : Double.parseDouble(value.asString().trim());
            if (!Double.isFinite(number) || number <= 0) return fallback;
            return (int) Math.max(1, Math.min(16384, Math.round(number)));
        } catch (RuntimeException invalid) {
            return fallback;
        }
    }

    private void resolveCostumes() {
        for (Target target : targets) {
            for (Costume costume : target.costumes) {
                if ("svg".equalsIgnoreCase(costume.dataFormat)) {
                    costume.resolveSvg(assets.get(costume.md5ext));
                } else if ("png".equalsIgnoreCase(costume.dataFormat)) {
                    costume.resolvePng(assets.get(costume.md5ext));
                }
            }
        }
    }

    private void resolveMonitors() {
        for (Monitor monitor : monitors) {
            if (monitor.variableName.isEmpty()) continue;
            Target preferred = null;
            if (monitor.spriteName != null) {
                for (Target target : targets) {
                    if (!target.isStage && target.name.equals(monitor.spriteName)) {
                        preferred = target;
                        break;
                    }
                }
            } else {
                for (Target target : targets) {
                    if (target.isStage) {
                        preferred = target;
                        break;
                    }
                }
            }
            monitor.variable = findVariable(preferred, monitor.variableName);
            if (monitor.variable == null) {
                for (Target target : targets) {
                    monitor.variable = findVariable(target, monitor.variableName);
                    if (monitor.variable != null) break;
                }
            }
            if ("data_listcontents".equals(monitor.opcode) || "list".equals(monitor.mode)) {
                monitor.list = findList(preferred, monitor.variableName);
                if (monitor.list == null) {
                    for (Target target : targets) {
                        monitor.list = findList(target, monitor.variableName);
                        if (monitor.list != null) break;
                    }
                }
            }
        }
    }

    private static ScratchList findList(Target target, String key) {
        if (target == null) return null;
        ScratchList byId = target.lists.get(key);
        if (byId != null) return byId;
        for (ScratchList list : target.lists.values()) {
            if (list.name.equals(key)) return list;
        }
        return null;
    }

    private static Variable findVariable(Target target, String key) {
        if (target == null) return null;
        Variable byId = target.variables.get(key);
        if (byId != null) return byId;
        for (Variable variable : target.variables.values()) {
            if (variable.name.equals(key)) return variable;
        }
        return null;
    }

    public byte[] asset(String name) {
        return assets.get(name);
    }

    public static final class Monitor {
        public final String id;
        public final String mode;
        public final String opcode;
        public final String variableName;
        public final String spriteName;
        /** 初始值来自项目文件；运行时 show/hide 变量、列表积木可切换。 */
        public boolean visible;
        public final double x;
        public final double y;
        public final double sliderMin;
        public final double sliderMax;
        public final boolean isDiscrete;
        public Variable variable;
        /** 列表监视器（opcode=data_listcontents / mode=list）绑定的列表；非列表监视器为 null。 */
        public ScratchList list;

        Monitor(JsonValue monitor, int stageWidth, int stageHeight) {
            id = monitor.getString("id", "");
            mode = monitor.getString("mode", "default");
            opcode = monitor.getString("opcode", "data_variable");
            JsonValue params = monitor.get("params");
            variableName = params == null ? ""
                : params.getString("VARIABLE", params.getString("LIST", ""));
            JsonValue sprite = monitor.get("spriteName");
            spriteName = sprite == null || sprite.isNull() ? null : sprite.asString();
            visible = monitor.getBoolean("visible", false);
            double storedX = monitor.getDouble("x", 0) + (stageWidth - 480) / 2.0;
            double storedY = monitor.getDouble("y", 0) + (stageHeight - 360) / 2.0;
            x = Math.max(0, Math.min(stageWidth, storedX));
            y = Math.max(0, Math.min(stageHeight, storedY));
            double min = monitor.getDouble("sliderMin", 0);
            double max = monitor.getDouble("sliderMax", 100);
            sliderMin = Double.isFinite(min) ? min : 0;
            sliderMax = Double.isFinite(max) ? max : 100;
            isDiscrete = monitor.getBoolean("isDiscrete", true);
        }
    }

    /** 声音资产元数据：播放时长 = 采样数 / 采样率。 */
    public static final class Sound {
        public final String name;
        public final String id;
        public final String md5ext;
        public final String dataFormat;
        public final int rate;
        public final long sampleCount;

        Sound(JsonValue sound) {
            name = sound.getString("name", "");
            id = sound.getString("id", "");
            dataFormat = sound.getString("dataFormat", "");
            md5ext = sound.getString("md5ext", sound.getString("assetId", "") + "." + dataFormat);
            rate = sound.getInt("rate", 0);
            sampleCount = sound.getLong("sampleCount", 0);
        }

        /** 对齐 Gandi 声音时长：sampleCount / rate（秒），缺元数据时返回 -1。 */
        public long durationMs() {
            if (rate <= 0 || sampleCount <= 0) return -1;
            return Math.round(sampleCount / (double) rate * 1000.0);
        }
    }

    public static final class Costume {
        public final String id;
        public final String name;
        public final String folder;
        public final String md5ext;
        public final String dataFormat;
        public final float rotationCenterX;
        public final float rotationCenterY;
        public final float bitmapResolution;
        /** gandiUI 扩展的 UI 节点树（JSON）；无 UI 的造型为 null。 */
        public final com.badlogic.gdx.utils.JsonValue gandiUi;
        private boolean hasViewBox;
        private float viewBoxX;
        private float viewBoxY;
        private float viewBoxWidth;
        private float viewBoxHeight;

        Costume(JsonValue costume) {
            id = costume.getString("id", "");
            name = costume.getString("name", "");
            folder = normalizeFolder(costume.getString("folder", ""));
            dataFormat = costume.getString("dataFormat", "");
            md5ext = costume.getString("md5ext", costume.getString("assetId", "") + "." + dataFormat);
            rotationCenterX = costume.getFloat("rotationCenterX", 0);
            rotationCenterY = costume.getFloat("rotationCenterY", 0);
            bitmapResolution = costume.getFloat("bitmapResolution", 1);
            com.badlogic.gdx.utils.JsonValue ui = costume.get("gandiUI");
            gandiUi = ui != null && ui.isObject() ? ui : null;
        }

        /**
         * Scratch/Gandi 的 SVG 旋转中心使用 SVG 用户坐标（viewBox 坐标系），
         * 而纹理、碰撞和画笔都按栅格图像素坐标工作；这里把中心换算到实际栅格尺寸。
         */
        void resolveSvg(byte[] asset) {
            if (asset == null || asset.length == 0) return;
            String text = new String(asset, StandardCharsets.UTF_8);
            Matcher tag = SVG_TAG.matcher(text);
            if (!tag.find()) return;
            String attributes = tag.group(1);
            float[] box = numbers(attribute(VIEW_BOX, attributes));
            if (box != null && box.length == 4 && box[2] > 0 && box[3] > 0) {
                viewBoxX = box[0];
                viewBoxY = box[1];
                viewBoxWidth = box[2];
                viewBoxHeight = box[3];
                hasViewBox = true;
            } else {
                float[] width = numbers(attribute(SVG_WIDTH, attributes));
                float[] height = numbers(attribute(SVG_HEIGHT, attributes));
                if (width != null && width.length > 0 && height != null && height.length > 0
                    && width[0] > 0 && height[0] > 0) {
                    viewBoxX = 0;
                    viewBoxY = 0;
                    viewBoxWidth = width[0];
                    viewBoxHeight = height[0];
                    hasViewBox = true;
                }
            }
            if (hasViewBox) {
                // Gandi skin size：SVG 用逻辑尺寸（viewBox/宽高），供 setSize fencing 钳制。
                skinWidth = viewBoxWidth;
                skinHeight = viewBoxHeight;
            }
        }

        /** 是否解析到了可用的 SVG viewBox / 内禀尺寸。 */
        public boolean hasViewBox() {
            return hasViewBox && viewBoxWidth > 0 && viewBoxHeight > 0;
        }

        /** SVG 逻辑宽度（viewBox 单位）；位图或缺失时返回 0。 */
        public float viewBoxWidth() {
            return hasViewBox() ? viewBoxWidth : 0f;
        }

        /** SVG 逻辑高度（viewBox 单位）；位图或缺失时返回 0。 */
        public float viewBoxHeight() {
            return hasViewBox() ? viewBoxHeight : 0f;
        }

        /** 旋转中心在 SVG viewBox 坐标系中的 x 值。 */
        public float logicalCenterX() {
            return hasViewBox() ? rotationCenterX - viewBoxX : rotationCenterX;
        }

        /** 旋转中心在 SVG viewBox 坐标系中的 y 值。 */
        public float logicalCenterY() {
            return hasViewBox() ? rotationCenterY - viewBoxY : rotationCenterY;
        }

        /** 造型原始尺寸（Gandi skin size）：SVG 用 viewBox 逻辑尺寸，PNG 用位图像素；未知为 0。 */
        public float skinWidth;
        public float skinHeight;

        /** PNG IHDR 解析：字节 16..19 宽、20..23 高（大端）。 */
        void resolvePng(byte[] bytes) {
            if (bytes == null || bytes.length < 24) return;
            if ((bytes[12] & 0xFF) != 'I' || (bytes[13] & 0xFF) != 'H'
                || (bytes[14] & 0xFF) != 'D' || (bytes[15] & 0xFF) != 'R') return;
            int width = ((bytes[16] & 0xFF) << 24) | ((bytes[17] & 0xFF) << 16)
                | ((bytes[18] & 0xFF) << 8) | (bytes[19] & 0xFF);
            int height = ((bytes[20] & 0xFF) << 24) | ((bytes[21] & 0xFF) << 16)
                | ((bytes[22] & 0xFF) << 8) | (bytes[23] & 0xFF);
            if (width > 0 && height > 0 && width <= 16384 && height <= 16384) {
                skinWidth = width;
                skinHeight = height;
            }
        }

        /** 旋转中心在栅格图像（宽 rasterWidth 像素）中的像素 x 坐标。 */
        public float pixelCenterX(float rasterWidth) {
            if (hasViewBox && viewBoxWidth > 0 && Float.isFinite(rasterWidth) && rasterWidth > 0) {
                return (rotationCenterX - viewBoxX) * (rasterWidth / viewBoxWidth);
            }
            return rotationCenterX;
        }

        /** 旋转中心在栅格图像（高 rasterHeight 像素）中的像素 y 坐标。 */
        public float pixelCenterY(float rasterHeight) {
            if (hasViewBox && viewBoxHeight > 0 && Float.isFinite(rasterHeight) && rasterHeight > 0) {
                return (rotationCenterY - viewBoxY) * (rasterHeight / viewBoxHeight);
            }
            return rotationCenterY;
        }

        private static String attribute(Pattern pattern, String attributes) {
            Matcher matcher = pattern.matcher(attributes);
            return matcher.find() ? matcher.group(1) : null;
        }

        private static float[] numbers(String value) {
            if (value == null) return null;
            String[] parts = value.trim().split("[\\s,]+");
            float[] result = new float[parts.length];
            int count = 0;
            for (String part : parts) {
                String cleaned = part.trim().replace("px", "").trim();
                if (cleaned.isEmpty()) continue;
                try {
                    float number = Float.parseFloat(cleaned);
                    if (!Float.isFinite(number)) return null;
                    result[count++] = number;
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
            if (count == 0) return null;
            return java.util.Arrays.copyOf(result, count);
        }

        /** Gandi 引擎存档里按造型全名索引，文件夹各层用 // 连接（例如 造型//立体）。 */
        public String pathName() {
            if (folder.isEmpty()) return name;
            int legacy = name.lastIndexOf("//");
            String display = legacy >= 0 ? name.substring(legacy + 2) : name;
            return folder.replace("/", "//") + "//" + display;
        }

        private static String normalizeFolder(String folder) {
            if (folder == null || folder.isEmpty()) return "";
            StringBuilder out = new StringBuilder();
            for (String part : folder.split("/")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) continue;
                if (out.length() > 0) out.append('/');
                out.append(trimmed);
            }
            return out.toString();
        }
    }

    public static final class Variable {
        public final String name;
        public Object value;
        final Object initial;

        Variable(String name, Object value) {
            this.name = name;
            this.value = value;
            initial = value;
        }

        /** 对齐 Gandi duplicateVariable：列表浅拷贝元素，标量直接共享不可变值。 */
        Variable copy() {
            Object copied = value instanceof List<?> list ? new ArrayList<>(list) : value;
            return new Variable(name, copied);
        }
    }

    /** Scratch/Gandi 列表：元素一律按字符串存储，对齐 scratch3_data 的 Cast.toString。 */
    public static final class ScratchList {
        public final String name;
        public final ArrayList<Object> value;
        private final ArrayList<Object> initial;
        /** 内容版本号：监视器层据此判断是否需要重绘（对齐 scratch-vm 的 variable version）。 */
        public long revision;

        ScratchList(String name, ArrayList<Object> value) {
            this.name = name;
            this.value = value;
            initial = new ArrayList<>(value);
        }

        void reset() {
            value.clear();
            value.addAll(initial);
            revision++;
        }

        ScratchList copy() {
            return new ScratchList(name, new ArrayList<>(value));
        }
    }

    public static final class Target {
        public final String name;
        public final String id;
        public final boolean isStage;
        /** 对齐 Gandi isOriginal：绿旗时删除克隆、删除克隆积木只对克隆生效。 */
        public boolean isOriginal = true;
        public float x;
        public float y;
        public float direction;
        public float size;
        public boolean visible;
        public String rotationStyle;
        public boolean draggable;
        public double volume;
        public double color;
        public double fisheye;
        public double whirl;
        public double pixelate;
        public double mosaic;
        public double brightness;
        public double ghost;
        public int currentCostume;
        public int layerOrder;
        /** 运行时拉伸百分比（looks_setstretch 系列），渲染 scale = size × stretch / 100；绿旗重置为 100。 */
        public double stretchX = 100;
        public double stretchY = 100;
        /** 运行时说话/思考气泡；null 表示无气泡（looks_say* 设置，绿旗清空）。 */
        public String sayText;
        public boolean sayThink;
        /** tw-interpolate 步初快照：渲染层按（快照 → 当前值）× 帧内进度插值；仅运行时使用。 */
        public double prevX;
        public double prevY;
        public double prevDirection;
        public double prevSize;
        public double prevScaleX;
        public double prevScaleY;
        public int prevCostume;
        public double prevColor;
        public double prevBrightness;
        public double prevGhost;
        public double prevFisheye;
        public double prevWhirl;
        public double prevPixelate;
        public double prevMosaic;
        /** Gandi 引擎存档（extensionStorage['gandi3.engine']），碰撞体等数据；没有则为 null。 */
        public final JsonValue engineStore;
        /** Gandi 瓦片地图（gandi.tilemap）；不是地图角色则为 null。 */
        public final Tilemap tilemap;
        public final List<Costume> costumes = new ArrayList<>();
        public final List<Sound> sounds = new ArrayList<>();
        public final Map<String, Variable> variables = new LinkedHashMap<>();
        public final Map<String, ScratchList> lists = new LinkedHashMap<>();
        public final Map<String, JsonValue> blocks = new LinkedHashMap<>();
        private final float initialX;
        private final float initialY;
        private final float initialDirection;
        private final float initialSize;
        private final boolean initialVisible;
        private final String initialRotationStyle;
        private final boolean initialDraggable;
        private final double initialVolume;
        private final int initialCostume;
        private final int initialLayerOrder;

        Target(JsonValue target) {
            name = target.getString("name", "");
            id = target.getString("id", "");
            isStage = target.getBoolean("isStage", false);
            layerOrder = target.getInt("layerOrder", 0);
            initialLayerOrder = layerOrder;
            JsonValue storage = target.get("extensionStorage");
            JsonValue engine = storage != null && storage.isObject() ? storage.get("gandi3.engine") : null;
            engineStore = engine != null && engine.isObject() ? engine : null;
            JsonValue gandi = target.get("gandi");
            JsonValue tilemapValues = gandi != null && gandi.isObject() ? gandi.get("tilemap") : null;
            tilemap = tilemapValues != null && tilemapValues.isObject() ? Tilemap.parse(tilemapValues) : null;
            initialX = target.getFloat("x", 0);
            initialY = target.getFloat("y", 0);
            initialDirection = target.getFloat("direction", 90);
            initialSize = target.getFloat("size", 100);
            initialVisible = target.getBoolean("visible", true);
            initialRotationStyle = target.getString("rotationStyle", "all around");
            initialDraggable = target.getBoolean("draggable", false);
            initialVolume = target.getDouble("volume", 100);
            initialCostume = target.getInt("currentCostume", 0);
            JsonValue costumeValues = target.get("costumes");
            if (costumeValues != null) {
                for (JsonValue costume : costumeValues) {
                    costumes.add(new Costume(costume));
                }
            }
            JsonValue soundValues = target.get("sounds");
            if (soundValues != null) {
                for (JsonValue sound : soundValues) {
                    sounds.add(new Sound(sound));
                }
            }
            JsonValue variableValues = target.get("variables");
            if (variableValues != null) {
                for (JsonValue variable : variableValues) {
                    if (variable.size >= 2) {
                        variables.put(variable.name, new Variable(variable.getString(0), scalar(variable.get(1))));
                    }
                }
            }
            JsonValue listValues = target.get("lists");
            if (listValues != null) {
                for (JsonValue list : listValues) {
                    if (list.size >= 2 && list.get(1).isArray()) {
                        ArrayList<Object> items = new ArrayList<>();
                        for (JsonValue item : list.get(1)) {
                            items.add(scalar(item));
                        }
                        lists.put(list.name, new ScratchList(list.getString(0), items));
                    }
                }
            }
            JsonValue blockValues = target.get("blocks");
            if (blockValues != null) {
                for (JsonValue block : blockValues) {
                    if (block.isObject()) {
                        blocks.put(block.name, block);
                    }
                }
            }
            reset();
        }

        /**
         * 对齐 Gandi RenderedTarget.makeClone：造型、脚本、瓦片地图模型与本体共享，
         * 可变状态逐项复制，局部变量每个克隆独立副本（列表浅拷贝元素）。
         */
        Target(Target original) {
            name = original.name;
            id = original.id;
            isStage = original.isStage;
            engineStore = original.engineStore;
            tilemap = original.tilemap;
            costumes.addAll(original.costumes);
            blocks.putAll(original.blocks);
            sounds.addAll(original.sounds);
            initialX = original.x;
            initialY = original.y;
            initialDirection = original.direction;
            initialSize = original.size;
            initialVisible = original.visible;
            initialRotationStyle = original.rotationStyle;
            initialDraggable = original.draggable;
            initialVolume = original.volume;
            initialCostume = original.currentCostume;
            initialLayerOrder = original.layerOrder;
            reset();
            // 插值快照初始化为当前位置：避免克隆出现瞬间从 (0,0) 错误插值一帧。
            prevX = x;
            prevY = y;
            prevDirection = direction;
            prevSize = size;
            prevScaleX = size * stretchX / 10000.0;
            prevScaleY = size * stretchY / 10000.0;
            prevCostume = currentCostume;
            for (Map.Entry<String, Variable> entry : original.variables.entrySet()) {
                variables.put(entry.getKey(), entry.getValue().copy());
            }
            for (Map.Entry<String, ScratchList> entry : original.lists.entrySet()) {
                lists.put(entry.getKey(), entry.getValue().copy());
            }
            isOriginal = false;
        }

        /** 按名称查找声音（Gandi _getSoundIndex 的名称路径）。 */
        public Sound sound(String name) {
            for (Sound sound : sounds) {
                if (sound.name.equals(name)) return sound;
            }
            return null;
        }

        void reset() {
            x = initialX;
            y = initialY;
            direction = initialDirection;
            size = initialSize;
            visible = initialVisible;
            rotationStyle = initialRotationStyle;
            draggable = initialDraggable;
            volume = initialVolume;
            this.color = 0;
            this.fisheye = 0;
            this.whirl = 0;
            this.pixelate = 0;
            this.mosaic = 0;
            this.brightness = 0;
            this.ghost = 0;
            currentCostume = initialCostume;
            layerOrder = initialLayerOrder;
            stretchX = 100;
            stretchY = 100;
            sayText = null;
            sayThink = false;
            for (Variable variable : variables.values()) {
                variable.value = variable.initial;
            }
            for (ScratchList list : lists.values()) {
                list.reset();
            }
        }
    }

        /** Gandi 瓦片地图模型：只保留运行与渲染需要的当前地图、图块集槽和瓦片层。 */
        public static final class Tilemap {
            public final int cols;
            public final int rows;
            public final int tileWidth;
            public final int tileHeight;
            public final String orientation;
            public final double rowPitch;
            public final double[] origin;
            public final Tileset[] slots;
            public final List<TileLayer> layers;
            /** 自定义标签名单（Gandi TilemapStore.tags）：[{id, name}]，位 = 名单次序 + 2。 */
            public final List<String[]> tags;
            /** 标签 id → 位号的缓存。 */
            private Map<String, Integer> tagBits;

        static Tilemap parse(JsonValue root) {
            JsonValue map = currentMap(root);
            if (map == null) return null;
            int cols = map.getInt("cols", 0);
            int rows = map.getInt("rows", 0);
            int tileWidth = map.getInt("tileWidth", 0);
            int tileHeight = map.getInt("tileHeight", 0);
            if (cols <= 0 || rows <= 0 || tileWidth <= 0 || tileHeight <= 0) return null;
            if ((long) cols * rows > 4_000_000L) return null;

            Map<String, Tileset> byId = new LinkedHashMap<>();
            JsonValue tilesetValues = root.get("tilesets");
            if (tilesetValues != null && tilesetValues.isArray()) {
                for (JsonValue value : tilesetValues) {
                    if (!value.isObject()) continue;
                    Tileset tileset = new Tileset(value);
                    if (!tileset.id.isEmpty()) byId.put(tileset.id, tileset);
                }
            }
            List<String[]> tags = new ArrayList<>();
            JsonValue tagValues = root.get("tags");
            if (tagValues != null && tagValues.isArray()) {
                for (JsonValue value : tagValues) {
                    if (!value.isObject()) continue;
                    tags.add(new String[]{value.getString("id", ""), value.getString("name", "")});
                    if (tags.size() >= 30) break;
                }
            }
            JsonValue slotValues = map.get("tilesets");
            if (slotValues != null && slotValues.isArray()) {
                Tileset[] slots = new Tileset[Math.min(64, slotValues.size)];
                for (int i = 0; i < slots.length; i++) {
                    JsonValue id = slotValues.get(i);
                    if (id != null && !id.isNull()) slots[i] = byId.get(id.asString());
                }
                List<TileLayer> layers = new ArrayList<>();
                JsonValue layerValues = map.get("layers");
                if (layerValues != null && layerValues.isArray()) {
                    for (JsonValue value : layerValues) {
                        if (!value.isObject()) continue;
                        String kind = value.getString("kind", "tiles");
                        if (!"tiles".equals(kind)) continue;
                        layers.add(new TileLayer(value));
                    }
                }
                String orientation = map.getString("orientation", "ortho");
                double pitch = switch (orientation) {
                    case "stagger" -> tileHeight / 2.0;
                    case "hex" -> tileHeight * 0.75;
                    default -> tileHeight;
                };
                double[] origin = null;
                JsonValue originValue = map.get("origin");
                if (originValue != null && originValue.isArray() && originValue.size >= 2) {
                    double x = originValue.getDouble(0);
                    double y = originValue.getDouble(1);
                    if (Double.isFinite(x) && Double.isFinite(y)) origin = new double[]{x, y};
                }
                return new Tilemap(cols, rows, tileWidth, tileHeight, orientation, pitch, origin, slots, layers, tags);
            }
            return null;
        }

        private Tilemap(int cols, int rows, int tileWidth, int tileHeight, String orientation,
                        double rowPitch, double[] origin, Tileset[] slots, List<TileLayer> layers,
                        List<String[]> tags) {
            this.cols = cols;
            this.rows = rows;
            this.tileWidth = tileWidth;
            this.tileHeight = tileHeight;
            this.orientation = orientation;
            this.rowPitch = rowPitch;
            this.origin = origin;
            this.slots = slots;
            this.layers = layers;
            this.tags = tags;
        }

        /** 标签名（内置 _solid_/_platform_ 或自定义名）→ 掩码位（Gandi TilemapStore.tagBit）。 */
        public synchronized int tagBit(String key) {
            if ("_solid_".equals(key)) return 0;
            if ("_platform_".equals(key)) return 1;
            if (tagBits == null) {
                tagBits = new java.util.HashMap<>();
                for (int i = 0; i < tags.size(); i++) {
                    tagBits.put(tags.get(i)[0], i + 2);
                    tagBits.put(tags.get(i)[1], i + 2);
                }
            }
            Integer bit = tagBits.get(key);
            return bit == null ? -1 : bit;
        }

        /** 一格的标签掩码：collide 层并集（Gandi TilemapManager.tagsAtCell）。 */
        public int tagsAtCell(int col, int row) {
            int flags = 0;
            for (TileLayer layer : layers) {
                if (!layer.collide) continue;
                int cell = layer.get(col, row);
                if (cell == 0) continue;
                Tileset tileset = slots[(cell >>> 16) & 0x3F];
                if (tileset != null) flags |= tileset.tagsOf(cell & 0xFFFF, tagBits());
            }
            return flags;
        }

        private synchronized Map<String, Integer> tagBits() {
            if (tagBits == null) {
                tagBits = new java.util.HashMap<>();
                for (int i = 0; i < tags.size(); i++) {
                    tagBits.put(tags.get(i)[0], i + 2);
                    tagBits.put(tags.get(i)[1], i + 2);
                }
            }
            return tagBits;
        }

        /** 按名字找瓦片层（Gandi _layer）。 */
        public TileLayer layer(String name) {
            for (TileLayer layer : layers) {
                if (layer.name.equals(name)) return layer;
            }
            return null;
        }

        private static JsonValue currentMap(JsonValue root) {
            JsonValue maps = root.get("maps");
            if (maps == null || !maps.isArray() || maps.size == 0) return null;
            int current = root.getInt("current", 0);
            if (current < 0 || current >= maps.size) current = 0;
            JsonValue map = maps.get(current);
            return map != null && map.isObject() ? map : null;
        }

        /** 地图局部左上角为原点的默认原点：地图正中。 */
        public double originX() {
            return origin != null ? origin[0] : cols * tileWidth / 2.0;
        }

        public double originY() {
            return origin != null ? origin[1] : rows * tileHeight / 2.0;
        }
    }

    public static final class Tileset {
        public final String id;
        public final String costumeId;
        public final String costumeName;
        public final int tileWidth;
        public final int tileHeight;
        public final float margin;
        public final float spacing;
        /** 逐块信息（Gandi Tileset.tiles）：瓦片号 → {name, collide, tags}。 */
        public final Map<Integer, TileMeta> tiles = new LinkedHashMap<>();

        Tileset(JsonValue value) {
            id = value.getString("id", "");
            costumeId = value.getString("costumeId", "");
            costumeName = value.getString("costumeName", "");
            tileWidth = Math.max(1, value.getInt("tileWidth", 16));
            tileHeight = Math.max(1, value.getInt("tileHeight", 16));
            margin = finiteNonNegative(value.getFloat("margin", 0));
            spacing = finiteNonNegative(value.getFloat("spacing", 0));
            JsonValue tileValues = value.get("tiles");
            if (tileValues != null && tileValues.isObject()) {
                for (JsonValue tile : tileValues) {
                    if (!tile.isObject() || !tile.name.matches("\\d+")) continue;
                    int index = Integer.parseInt(tile.name);
                    if (index <= 0 || index > 0xFFFF) continue;
                    List<String> tags = new ArrayList<>();
                    JsonValue tagValues = tile.get("tags");
                    if (tagValues != null && tagValues.isArray()) {
                        for (JsonValue tag : tagValues) {
                            if (!tag.isNull()) tags.add(tag.asString());
                        }
                    }
                    tiles.put(index, new TileMeta(tile.getString("name", ""),
                        tile.getString("collide", ""), tags));
                }
            }
        }

        /** 瓦片名：有名报名字，没名报瓦片号（Gandi Tileset.nameOf）。 */
        public String nameOf(int index) {
            TileMeta meta = tiles.get(index);
            return meta != null && !meta.name().isEmpty() ? meta.name() : String.valueOf(index);
        }

        /** 瓦片的标签位掩码：位 0 实心、位 1 平台、位 2+ 自定义标签（按名单次序）。 */
        public int tagsOf(int index, Map<String, Integer> tagBits) {
            TileMeta meta = tiles.get(index);
            if (meta == null) return 0;
            int bits = 0;
            if ("solid".equals(meta.collide())) bits |= 1;
            else if ("platform".equals(meta.collide())) bits |= 2;
            for (String id : meta.tags()) {
                Integer bit = tagBits.get(id);
                if (bit != null) bits |= 1 << bit;
            }
            return bits;
        }

        private static float finiteNonNegative(float value) {
            return Float.isFinite(value) && value > 0 ? value : 0;
        }
    }

    /** 瓦片的元信息（Gandi Tileset.tiles 条目）。 */
    public record TileMeta(String name, String collide, List<String> tags) { }

    public static final class TileLayer {
        public final String id;
        public final String name;
        public final boolean visible;
        public final boolean collide;
        public final double opacity;
        public final String data;
        /** data 解码缓存：键 = col << 32 | row，值 = 瓦片 cell（槽 << 16 | 瓦片号）。 */
        private Map<Long, Integer> cells;

        TileLayer(JsonValue value) {
            id = value.getString("id", "");
            name = value.getString("name", "");
            visible = value.getBoolean("visible", true);
            collide = value.getBoolean("collide", false);
            double alpha = value.getDouble("opacity", 1);
            opacity = Double.isFinite(alpha) ? Math.max(0, Math.min(1, alpha)) : 1;
            data = value.getString("data", "");
        }

        /** 格子值（Gandi layer.data().get(col, row)）；空格是 0。解码一次缓存。 */
        public synchronized int get(int col, int row) {
            if (cells == null) {
                cells = new java.util.HashMap<>();
                decodeCells(data, cells);
            }
            Integer value = cells.get(((long) col << 32) | (row & 0xFFFFFFFFL));
            return value == null ? 0 : value;
        }

        /** TilemapLayer data 解码（TM 魔数 + 32×32 chunk 的 RLE），与渲染层同一格式。 */
        private static void decodeCells(String text, Map<Long, Integer> cells) {
            if (text == null || text.isEmpty()) return;
            byte[] bytes;
            try {
                bytes = java.util.Base64.getDecoder().decode(text);
            } catch (IllegalArgumentException ignored) {
                return;
            }
            if (bytes.length < 7 || bytes[0] != 0x54 || bytes[1] != 0x4D) return;
            int chunkCount = (bytes[3] & 0xFF) | ((bytes[4] & 0xFF) << 8)
                | ((bytes[5] & 0xFF) << 16) | ((bytes[6] & 0xFF) << 24);
            if (chunkCount < 0 || chunkCount > 1_000_000) return;
            final int CHUNK_CELLS = 32 * 32;
            final int CHUNK_MASK = 31;
            int at = 7;
            for (int chunk = 0; chunk < chunkCount && at + 6 <= bytes.length; chunk++) {
                int cx = (short) ((bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8));
                int cy = (short) ((bytes[at + 2] & 0xFF) | ((bytes[at + 3] & 0xFF) << 8));
                int runs = (bytes[at + 4] & 0xFF) | ((bytes[at + 5] & 0xFF) << 8);
                at += 6;
                int cell = 0;
                for (int run = 0; run < runs && cell < CHUNK_CELLS && at + 6 <= bytes.length; run++) {
                    int length = Math.min((bytes[at] & 0xFF) | ((bytes[at + 1] & 0xFF) << 8), CHUNK_CELLS - cell);
                    int value = (bytes[at + 2] & 0xFF) | ((bytes[at + 3] & 0xFF) << 8)
                        | ((bytes[at + 4] & 0xFF) << 16) | ((bytes[at + 5] & 0xFF) << 24);
                    at += 6;
                    if (value != 0) {
                        for (int i = 0; i < length; i++) {
                            int index = cell + i;
                            int col = cx * 32 + (index & CHUNK_MASK);
                            int row = cy * 32 + (index >>> 5);
                            cells.put(((long) col << 32) | (row & 0xFFFFFFFFL), value);
                        }
                    }
                    cell += length;
                }
            }
        }
    }

    static Object scalar(JsonValue value) {
        if (value == null || value.isNull()) {
            return "";
        }
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isNumber()) {
            return value.asDouble();
        }
        return value.asString();
    }
}

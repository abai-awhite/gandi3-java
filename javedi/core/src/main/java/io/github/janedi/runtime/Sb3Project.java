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

public final class Sb3Project {
    private static final int MAX_ENTRY = 32 * 1024 * 1024;
    private static final int MAX_TOTAL = 128 * 1024 * 1024;
    private static final int MAX_ENTRIES = 10000;

    public final List<Target> targets = new ArrayList<>();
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
            for (JsonValue target : targets) {
                project.targets.add(new Target(target));
            }
        } catch (RuntimeException exception) {
            throw new IOException("Invalid project.json", exception);
        }
        return project;
    }

    public byte[] asset(String name) {
        return assets.get(name);
    }

    public static final class Costume {
        public final String name;
        public final String md5ext;
        public final String dataFormat;
        public final float rotationCenterX;
        public final float rotationCenterY;
        public final float bitmapResolution;

        Costume(JsonValue costume) {
            name = costume.getString("name", "");
            dataFormat = costume.getString("dataFormat", "");
            md5ext = costume.getString("md5ext", costume.getString("assetId", "") + "." + dataFormat);
            rotationCenterX = costume.getFloat("rotationCenterX", 0);
            rotationCenterY = costume.getFloat("rotationCenterY", 0);
            bitmapResolution = costume.getFloat("bitmapResolution", 1);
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
    }

    public static final class Target {
        public final String name;
        public final boolean isStage;
        public float x;
        public float y;
        public float direction;
        public float size;
        public boolean visible;
        public String rotationStyle;
        public int currentCostume;
        public final int layerOrder;
        public final List<Costume> costumes = new ArrayList<>();
        public final Map<String, Variable> variables = new LinkedHashMap<>();
        public final Map<String, JsonValue> blocks = new LinkedHashMap<>();
        private final float initialX;
        private final float initialY;
        private final float initialDirection;
        private final float initialSize;
        private final boolean initialVisible;
        private final String initialRotationStyle;
        private final int initialCostume;

        Target(JsonValue target) {
            name = target.getString("name", "");
            isStage = target.getBoolean("isStage", false);
            layerOrder = target.getInt("layerOrder", 0);
            initialX = target.getFloat("x", 0);
            initialY = target.getFloat("y", 0);
            initialDirection = target.getFloat("direction", 90);
            initialSize = target.getFloat("size", 100);
            initialVisible = target.getBoolean("visible", true);
            initialRotationStyle = target.getString("rotationStyle", "all around");
            initialCostume = target.getInt("currentCostume", 0);
            JsonValue costumeValues = target.get("costumes");
            if (costumeValues != null) {
                for (JsonValue costume : costumeValues) {
                    costumes.add(new Costume(costume));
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

        void reset() {
            x = initialX;
            y = initialY;
            direction = initialDirection;
            size = initialSize;
            visible = initialVisible;
            rotationStyle = initialRotationStyle;
            currentCostume = initialCostume;
            for (Variable variable : variables.values()) {
                variable.value = variable.initial;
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

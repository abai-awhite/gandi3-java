package io.github.janedi.runtime;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/** Scratch 核心积木的状态、运动、属性与数学兼容实现。 */
public final class CoreBlocksExtension {
    private static final double LN10 = 2.302585092994046;
    private final Vm vm;

    public CoreBlocksExtension(BlockRegistry registry, Vm vm) {
        this.vm = vm;
        registry.reporter("operator_mathop", CoreBlocksExtension::mathop);
        registry.reporter("sensing_of", CoreBlocksExtension::attributeOf);
        registry.reporter("sensing_of_object_menu", context -> context.text("OBJECT"));
        registry.reporter("sensing_mousex", context -> vm.mouseX());
        registry.reporter("sensing_mousey", context -> vm.mouseY());
        registry.reporter("sensing_mousedown", context -> vm.mouseDown());
        registry.reporter("sensing_touchingobjectmenu", context -> context.text("TOUCHINGOBJECTMENU"));
        registry.reporter("sensing_distancetomenu", context -> context.text("DISTANCETOMENU"));
        registry.reporter("motion_goto_menu", context -> context.text("TO"));
        registry.reporter("sensing_touchingobject", this::touchingObject);
        registry.reporter("sensing_distanceto", this::distanceTo);
        registry.command("motion_goto", this::goTo);
        registry.command("motion_setrotationstyle", CoreBlocksExtension::setRotationStyle);
        registry.command("sensing_setdragmode", CoreBlocksExtension::setDragMode);
        registry.command("looks_gotofrontback", CoreBlocksExtension::goToFrontBack);
        registry.command("looks_goforwardbackwardlayers", CoreBlocksExtension::goForwardBackwardLayers);
        registry.command("looks_gotolayer", CoreBlocksExtension::goToLayer);
        registry.command("looks_seteffectto", this::setEffect);
        registry.command("looks_changeeffectby", this::changeEffect);
        registry.command("looks_cleargraphiceffects", this::clearEffects);
        registry.reporter("looks_effect", CoreBlocksExtension::effectValue);
    }

    private static Object mathop(BlockRegistry.Context context) {
        String operator = context.text("OPERATOR").toLowerCase(Locale.ROOT);
        double number = JavaScriptValue.number(context.argument("NUM"));
        if (Double.isNaN(number)) number = 0;
        return switch (operator) {
            case "abs" -> Math.abs(number);
            case "floor" -> Math.floor(number);
            case "ceiling" -> Math.ceil(number);
            case "sqrt" -> Math.sqrt(number);
            case "sin" -> round10(Math.sin(Math.toRadians(number)));
            case "cos" -> round10(Math.cos(Math.toRadians(number)));
            case "tan" -> tangent(number);
            case "asin" -> Math.toDegrees(Math.asin(number));
            case "acos" -> Math.toDegrees(Math.acos(number));
            case "atan" -> Math.toDegrees(Math.atan(number));
            case "ln" -> Math.log(number);
            case "log" -> Math.log(number) / LN10;
            case "e ^" -> Math.exp(number);
            case "10 ^" -> Math.pow(10, number);
            default -> 0;
        };
    }

    private static double tangent(double angle) {
        double wrapped = angle % 360;
        if (wrapped == -270 || wrapped == 90) return Double.POSITIVE_INFINITY;
        if (wrapped == -90 || wrapped == 270) return Double.NEGATIVE_INFINITY;
        return round10(Math.tan(Math.toRadians(wrapped)));
    }

    private static double round10(double value) {
        return JavaScriptValue.round(value * 1e10) / 1e10;
    }

    private Object touchingObject(BlockRegistry.Context context) {
        return vm.touching(context.target(), context.text("TOUCHINGOBJECTMENU"));
    }

    private void goTo(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        if (target.isStage) return;
        String destination = context.text("TO");
        double x;
        double y;
        if ("_mouse_".equals(destination)) {
            x = vm.mouseX();
            y = vm.mouseY();
        } else if ("_random_".equals(destination)) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            Sb3Project project = context.project();
            x = Math.round(project.stageWidth * (random.nextDouble() - 0.5));
            y = Math.round(project.stageHeight * (random.nextDouble() - 0.5));
        } else {
            Sb3Project.Target other = findSprite(context.project(), destination);
            if (other == null) return;
            x = other.x;
            y = other.y;
        }
        if (Double.isFinite(x) && Double.isFinite(y)) {
            target.x = (float) x;
            target.y = (float) y;
        }
    }

    private Object distanceTo(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        if (target.isStage) return 10000.0;
        String destination = context.text("DISTANCETOMENU");
        double x;
        double y;
        if ("_mouse_".equals(destination)) {
            x = vm.mouseX();
            y = vm.mouseY();
        } else {
            Sb3Project.Target other = findSprite(context.project(), destination);
            if (other == null) return 10000.0;
            x = other.x;
            y = other.y;
        }
        return Math.sqrt((target.x - x) * (target.x - x) + (target.y - y) * (target.y - y));
    }

    private void setEffect(BlockRegistry.Context context) {
        setEffectValue(context.target(), context.text("EFFECT").toLowerCase(Locale.ROOT),
            context.number("VALUE"));
        vm.requestRedraw();
    }

    private void changeEffect(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        String effect = context.text("EFFECT").toLowerCase(Locale.ROOT);
        if (!hasEffect(target, effect)) return;
        setEffectValue(target, effect, effectOf(target, effect) + context.number("CHANGE"));
        vm.requestRedraw();
    }

    private void clearEffects(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        target.color = 0;
        target.fisheye = 0;
        target.whirl = 0;
        target.pixelate = 0;
        target.mosaic = 0;
        target.brightness = 0;
        target.ghost = 0;
        vm.requestRedraw();
    }

    /** 对齐 Gandi goToFront/goToBack：调整角色层序，舞台渲染按 layerOrder 重排。 */
    private static void goToFrontBack(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        if (target.isStage) return;
        List<Sb3Project.Target> sprites = new ArrayList<>();
        for (Sb3Project.Target candidate : context.project().targets) {
            if (!candidate.isStage) sprites.add(candidate);
        }
        sprites.sort(Comparator.comparingInt(candidate -> candidate.layerOrder));
        sprites.remove(target);
        if ("front".equals(context.text("FRONT_BACK"))) {
            sprites.add(target);
        } else {
            sprites.add(0, target);
        }
        for (int i = 0; i < sprites.size(); i++) {
            sprites.get(i).layerOrder = i + 1;
        }
    }

    /** 对齐 Gandi goForwardBackwardLayers：前后移动指定层数，clamp 到 1..角色数。 */
    private static void goForwardBackwardLayers(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        if (target.isStage) return;
        double delta = context.number("NUM");
        goToLayerIndex(context.project(), target,
            "forward".equals(context.text("FORWARD_BACKWARD")) ? target.layerOrder + delta : target.layerOrder - delta);
    }

    /** 对齐 Gandi goToLayer：front/back/编号。 */
    private static void goToLayer(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        if (target.isStage) return;
        String request = context.text("LAYER_NAME");
        switch (request) {
            case "front" -> goToLayerIndex(context.project(), target, Double.POSITIVE_INFINITY);
            case "back" -> goToLayerIndex(context.project(), target, Double.NEGATIVE_INFINITY);
            default -> goToLayerIndex(context.project(), target, JavaScriptValue.number(request));
        }
    }

    private static void goToLayerIndex(Sb3Project project, Sb3Project.Target target, double layerIndex) {
        List<Sb3Project.Target> sprites = new ArrayList<>();
        for (Sb3Project.Target candidate : project.targets) {
            if (!candidate.isStage) sprites.add(candidate);
        }
        sprites.sort(Comparator.comparingInt(candidate -> candidate.layerOrder));
        sprites.remove(target);
        int index;
        if (layerIndex == Double.POSITIVE_INFINITY) {
            index = sprites.size();
        } else if (layerIndex == Double.NEGATIVE_INFINITY) {
            index = 0;
        } else {
            index = (int) Math.round(layerIndex) - 1;
        }
        index = Math.max(0, Math.min(index, sprites.size()));
        sprites.add(index, target);
        for (int i = 0; i < sprites.size(); i++) {
            sprites.get(i).layerOrder = i + 1;
        }
    }

    private static Object effectValue(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        String effect = context.text("EFFECT").toLowerCase(Locale.ROOT);
        return hasEffect(target, effect) ? effectOf(target, effect) : 0;
    }

    private static boolean hasEffect(Sb3Project.Target target, String effect) {
        return switch (effect) {
            case "color", "fisheye", "whirl", "pixelate", "mosaic", "brightness", "ghost" -> true;
            default -> false;
        };
    }

    private static double effectOf(Sb3Project.Target target, String effect) {
        return switch (effect) {
            case "color" -> target.color;
            case "fisheye" -> target.fisheye;
            case "whirl" -> target.whirl;
            case "pixelate" -> target.pixelate;
            case "mosaic" -> target.mosaic;
            case "brightness" -> target.brightness;
            case "ghost" -> target.ghost;
            default -> 0;
        };
    }

    private static void setEffectValue(Sb3Project.Target target, String effect, double value) {
        if (Double.isNaN(value)) value = 0;
        switch (effect) {
            case "color" -> target.color = value;
            case "fisheye" -> target.fisheye = value;
            case "whirl" -> target.whirl = value;
            case "pixelate" -> target.pixelate = value;
            case "mosaic" -> target.mosaic = value;
            case "brightness" -> target.brightness = clamp(value, -100, 100);
            case "ghost" -> target.ghost = clamp(value, 0, 100);
            default -> { }
        }
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static Object attributeOf(BlockRegistry.Context context) {
        Sb3Project.Target target = findTarget(context.project(), context.text("OBJECT"));
        if (target == null) return 0;

        String property = context.text("PROPERTY");
        if (target.isStage) {
            return switch (property) {
                case "background #", "backdrop #" -> target.currentCostume + 1;
                case "backdrop name" -> costumeName(target);
                case "volume" -> target.volume;
                default -> variableValue(context.project(), target, property);
            };
        }
        return switch (property) {
            case "x position" -> target.x;
            case "y position" -> target.y;
            case "direction" -> target.direction;
            case "costume #" -> target.currentCostume + 1;
            case "costume name" -> costumeName(target);
            case "size" -> target.size;
            case "volume" -> target.volume;
            default -> variableValue(context.project(), target, property);
        };
    }

    private static Sb3Project.Target findTarget(Sb3Project project, String name) {
        if ("_stage_".equals(name)) {
            for (Sb3Project.Target target : project.targets) {
                if (target.isStage) return target;
            }
            return null;
        }
        return findSprite(project, name);
    }

    private static Sb3Project.Target findSprite(Sb3Project project, String name) {
        for (Sb3Project.Target target : project.targets) {
            if (!target.isStage && target.name.equals(name)) return target;
        }
        return null;
    }

    private static Object variableValue(Sb3Project project, Sb3Project.Target target, String name) {
        for (Sb3Project.Variable variable : target.variables.values()) {
            if (variable.name.equals(name)) return variable.value;
        }
        for (Sb3Project.Target candidate : project.targets) {
            if (!candidate.isStage) continue;
            for (Sb3Project.Variable variable : candidate.variables.values()) {
                if (variable.name.equals(name)) return variable.value;
            }
        }
        return 0;
    }

    private static Object costumeName(Sb3Project.Target target) {
        if (target.costumes.isEmpty()) return 0;
        int index = Math.floorMod(target.currentCostume, target.costumes.size());
        return target.costumes.get(index).name;
    }

    private static void setRotationStyle(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        if (target.isStage) return;
        String style = context.text("STYLE");
        if (style.equals("left-right") || style.equals("don't rotate") || style.equals("all around")) {
            target.rotationStyle = style;
        }
    }

    private static void setDragMode(BlockRegistry.Context context) {
        Sb3Project.Target target = context.target();
        if (!target.isStage) target.draggable = context.text("DRAG_MODE").equals("draggable");
    }
}

package io.github.janedi.render;

import com.badlogic.gdx.ApplicationAdapter;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.InputAdapter;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.PixmapIO;
import io.github.janedi.runtime.Sb3Project;
import io.github.janedi.runtime.Vm;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

public final class ScratchApplication extends ApplicationAdapter {
    public static final float FIXED_DELTA = 1f / 60f;

    private final Sb3Project project;
    private final Vm vm;
    private final int frameLimit;
    private final Path screenshot;
    private final Map<Integer, String> pressedKeys = new HashMap<>();
    private StageRenderer renderer;
    private int frames;

    /** frameLimit 为 0 时持续运行。 */
    public ScratchApplication(Sb3Project project, Vm vm, int frameLimit, Path screenshot) {
        this.project = project;
        this.vm = vm;
        this.frameLimit = frameLimit;
        this.screenshot = screenshot;
    }

    @Override
    public void create() {
        renderer = new StageRenderer(project, vm.pen());
        System.err.println("OpenGL " + Gdx.gl.glGetString(GL20.GL_VENDOR) + " / "
            + Gdx.gl.glGetString(GL20.GL_RENDERER) + " / " + Gdx.gl.glGetString(GL20.GL_VERSION));
        Gdx.input.setInputProcessor(new InputAdapter() {
            @Override
            public boolean keyDown(int keycode) {
                String key = scratchKey(keycode);
                if (key == null) return false;
                if (!pressedKeys.containsValue(key)) vm.keyDown(key);
                pressedKeys.put(keycode, key);
                return true;
            }

            @Override
            public boolean keyUp(int keycode) {
                String key = pressedKeys.remove(keycode);
                if (key == null) return false;
                if (!pressedKeys.containsValue(key)) vm.keyUp(key);
                return true;
            }
        });
        vm.greenFlag();
    }

    @Override
    public void resize(int width, int height) {
        renderer.resize(width, height);
    }

    @Override
    public void render() {
        vm.step(frameLimit > 0 ? FIXED_DELTA : Gdx.graphics.getDeltaTime());
        renderer.render();
        frames++;
        if (screenshot != null && frames == (frameLimit > 0 ? frameLimit : 1)) {
            Pixmap image = renderer.screenshot();
            try {
                PixmapIO.writePNG(new FileHandle(screenshot.toFile()), image, -1, true);
            } finally {
                image.dispose();
            }
        }
        if (frameLimit > 0 && frames >= frameLimit) Gdx.app.exit();
    }

    @Override
    public void pause() {
        pressedKeys.values().forEach(vm::keyUp);
        pressedKeys.clear();
    }

    @Override
    public void dispose() {
        if (renderer != null) {
            renderer.dispose();
            renderer = null;
        }
    }

    private static String scratchKey(int keycode) {
        if (keycode >= Input.Keys.A && keycode <= Input.Keys.Z) {
            return String.valueOf((char) ('a' + keycode - Input.Keys.A));
        }
        if (keycode >= Input.Keys.NUM_0 && keycode <= Input.Keys.NUM_9) {
            return String.valueOf((char) ('0' + keycode - Input.Keys.NUM_0));
        }
        if (keycode >= Input.Keys.NUMPAD_0 && keycode <= Input.Keys.NUMPAD_9) {
            return String.valueOf((char) ('0' + keycode - Input.Keys.NUMPAD_0));
        }
        return switch (keycode) {
            case Input.Keys.SPACE -> "space";
            case Input.Keys.UP -> "up arrow";
            case Input.Keys.DOWN -> "down arrow";
            case Input.Keys.LEFT -> "left arrow";
            case Input.Keys.RIGHT -> "right arrow";
            case Input.Keys.ENTER, Input.Keys.NUMPAD_ENTER -> "enter";
            default -> null;
        };
    }
}

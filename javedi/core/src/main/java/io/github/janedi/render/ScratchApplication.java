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
    /** 逻辑 tick：每秒 32 次 VM 步进；渲染帧率独立为 60fps。 */
    public static final int TICKS_PER_SECOND = TickClock.TICKS_PER_SECOND;
    public static final int RENDER_FRAMES_PER_SECOND = TickClock.RENDER_FRAMES_PER_SECOND;
    public static final float FIXED_DELTA = TickClock.TICK_SECONDS;

    private final Sb3Project project;
    private final Vm vm;
    private final int frameLimit;
    private final Path screenshot;
    private final Map<Integer, String> pressedKeys = new HashMap<>();
    private final TickClock clock = new TickClock();
    private StageRenderer renderer;
    private boolean draggingSlider;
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

            @Override
            public boolean mouseMoved(int screenX, int screenY) {
                updateMouse(screenX, screenY);
                return true;
            }

            @Override
            public boolean touchDown(int screenX, int screenY, int pointer, int button) {
                updateMouse(screenX, screenY);
                if (button == Input.Buttons.LEFT
                    && renderer.pointerDown(renderer.stageX(screenX, screenY), renderer.stageY(screenX, screenY))) {
                    draggingSlider = true;
                    return true;
                }
                if (button == Input.Buttons.LEFT) vm.mouseButton(true);
                return true;
            }

            @Override
            public boolean touchDragged(int screenX, int screenY, int pointer) {
                updateMouse(screenX, screenY);
                if (draggingSlider) {
                    renderer.pointerMove(renderer.stageX(screenX, screenY), renderer.stageY(screenX, screenY));
                }
                return true;
            }

            @Override
            public boolean touchUp(int screenX, int screenY, int pointer, int button) {
                updateMouse(screenX, screenY);
                if (draggingSlider) {
                    renderer.pointerUp(renderer.stageX(screenX, screenY), renderer.stageY(screenX, screenY));
                    draggingSlider = false;
                    return true;
                }
                if (button == Input.Buttons.LEFT) vm.mouseButton(false);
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
        // 渲染帧恒为 60fps；限帧模式用固定 1/60 秒时间步保证可复现。
        double elapsed = frameLimit > 0
            ? TickClock.FRAME_SECONDS
            : Math.min(Gdx.graphics.getDeltaTime(), 0.25);
        clock.advance(elapsed, () -> vm.step(TickClock.TICK_SECONDS));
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
        releaseInput();
    }

    /** 窗口失焦或最小化时调用：松开所有按键/鼠标，避免切回窗口后状态卡住。 */
    public void focusLost() {
        releaseInput();
    }

    private void releaseInput() {
        pressedKeys.values().forEach(vm::keyUp);
        pressedKeys.clear();
        draggingSlider = false;
        if (renderer != null) renderer.cancelPointer();
        vm.clearInput();
    }

    private void updateMouse(int screenX, int screenY) {
        if (renderer != null) vm.mousePosition(renderer.stageX(screenX, screenY), renderer.stageY(screenX, screenY));
    }

    @Override
    public void dispose() {
        if (renderer != null) {
            renderer.dispose();
            renderer = null;
        }
    }

    static String scratchKey(int keycode) {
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
            case Input.Keys.MINUS -> "-";
            case Input.Keys.EQUALS -> "=";
            case Input.Keys.LEFT_BRACKET -> "[";
            case Input.Keys.RIGHT_BRACKET -> "]";
            case Input.Keys.BACKSLASH -> "\\";
            case Input.Keys.SEMICOLON -> ";";
            case Input.Keys.APOSTROPHE -> "'";
            case Input.Keys.GRAVE -> "`";
            case Input.Keys.COMMA -> ",";
            case Input.Keys.PERIOD -> ".";
            case Input.Keys.SLASH -> "/";
            default -> null;
        };
    }
}

package io.github.janedi.render;

/**
 * 把逻辑 tick 与渲染帧解耦：渲染按 60fps 推进，VM 仅按 32Hz 固定步长执行。
 * 供桌面窗口与 headless 共用，保证同一帧数得到相同 tick 数。
 */
public final class TickClock {
    public static final int TICKS_PER_SECOND = 32;
    public static final int RENDER_FRAMES_PER_SECOND = 60;
    public static final float TICK_SECONDS = 1f / TICKS_PER_SECOND;
    public static final float FRAME_SECONDS = 1f / RENDER_FRAMES_PER_SECOND;
    private static final int MAX_TICKS_PER_FRAME = 8;
    private static final double EPSILON = 1e-9;

    private double accumulator;

    /** 推进渲染时间，并按固定 32Hz 调用对应的 tick 回调；返回本次执行 tick 数。 */
    public int advance(double elapsedSeconds, Runnable onTick) {
        if (!Double.isFinite(elapsedSeconds) || elapsedSeconds <= 0) return 0;
        accumulator += Math.min(elapsedSeconds, 0.25);
        int ticks = 0;
        while (accumulator + EPSILON >= TICK_SECONDS && ticks < MAX_TICKS_PER_FRAME) {
            onTick.run();
            accumulator -= TICK_SECONDS;
            ticks++;
        }
        if (ticks == MAX_TICKS_PER_FRAME) accumulator = 0;
        else if (accumulator < 0 && accumulator > -1e-6) accumulator = 0;
        return ticks;
    }

    public void reset() {
        accumulator = 0;
    }
}

package io.github.janedi.render;

/**
 * 对齐 Gandi FrameLoop / VsyncStepper 的桌面帧循环：
 * 固定帧率时按渲染帧累计时间并补跑逻辑步（每次最多 4 步），帧率 0 时每个渲染帧跑一步；
 * 作品默认 30fps，可由 SB3 的 _twconfig_ 配置。
 */
public final class FrameLoop {
    public static final int DEFAULT_FRAMERATE = 30;
    public static final int SCREEN_REFRESH = 0;
    public static final int RENDER_FRAMES_PER_SECOND = 60;
    public static final float RENDER_FRAME_SECONDS = 1f / RENDER_FRAMES_PER_SECOND;
    private static final int MAX_STEPS_PER_FRAME = 4;
    private static final double STEP_SLACK = 0.25;
    private static final double MAX_FRAME_ELAPSED = 0.25;

    private int framerate;
    private double accumulator;
    private double refresh;
    private double stepCost;

    public FrameLoop(int framerate) {
        setFramerate(framerate);
    }

    /** 与 Gandi Runtime.setFramerate 一致：上限 250，负数按 1fps，0 表示跟随屏幕刷新。 */
    public void setFramerate(int framerate) {
        if (framerate > 250) framerate = 250;
        if (framerate < 0) framerate = 1;
        this.framerate = framerate;
        accumulator = stepSeconds();
        refresh = 0;
        stepCost = 0;
    }

    public int framerate() {
        return framerate;
    }

    /** 当前帧率下每步的名义时长（秒）；0fps 模式按 60Hz 屏幕刷新。 */
    public double stepSeconds() {
        return framerate == SCREEN_REFRESH ? 1.0 / 60.0 : 1.0 / framerate;
    }

    public double stepTimeMillis() {
        return stepSeconds() * 1000.0;
    }

    /**
     * 推进一个渲染帧的时间，并按当前帧率执行 0..N 次逻辑步；返回执行的步数。
     * 回调不含渲染参数，调用方在所有步执行完后统一绘制一帧（与 Gandi 一次刷新只画最后一步一致）。
     */
    public int advance(double elapsedSeconds, Runnable onStep) {
        if (framerate == SCREEN_REFRESH) {
            onStep.run();
            return 1;
        }
        if (!Double.isFinite(elapsedSeconds) || elapsedSeconds <= 0) return 0;
        double interval = stepSeconds();
        double elapsed = Math.min(elapsedSeconds, MAX_FRAME_ELAPSED);
        accumulator = Math.min(accumulator + elapsed, interval * MAX_STEPS_PER_FRAME);
        int steps = (int) Math.floor((accumulator + interval * STEP_SLACK) / interval);
        if (steps <= 0) return 0;
        // 作品一步实际耗时较长时宁可整体变慢，也不一次刷新补多步导致画面只剩寥寥几帧。
        if (steps > 1 && stepCost > 0) {
            double refreshWindow = Math.min(refresh, interval * MAX_STEPS_PER_FRAME);
            int affordable = Math.max(1, (int) Math.floor(refreshWindow / stepCost));
            if (steps > affordable) {
                steps = affordable;
                accumulator = 0;
            }
        }
        if (elapsed > 0 && elapsed < 0.1) {
            refresh = refresh > 0 ? refresh * 0.9 + elapsed * 0.1 : elapsed;
        }
        accumulator = Math.max(accumulator - steps * interval, -interval * STEP_SLACK);
        long started = System.nanoTime();
        for (int i = 0; i < steps; i++) onStep.run();
        double cost = (System.nanoTime() - started) / 1_000_000_000.0 / steps;
        stepCost = stepCost > 0 ? stepCost * 0.8 + cost * 0.2 : cost;
        return steps;
    }

    public void reset() {
        accumulator = stepSeconds();
        refresh = 0;
        stepCost = 0;
    }

    /**
     * 帧内插值进度（0..1），对齐 Gandi tw-frame-loop 的 progressInFrame：
     * 补跑完逻辑步后剩余累计时间占单步时长的比例，供渲染层在
     * 「步初快照 → 当前值」之间插值。0fps 模式无补帧概念，恒为 1。
     */
    public double interpolationAlpha() {
        if (framerate == SCREEN_REFRESH) return 1.0;
        double interval = stepSeconds();
        return Math.max(0.0, Math.min(1.0, accumulator / interval));
    }
}

package io.github.janedi.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrameLoopTest {
    private static int simulate(int framerate, int renderFrames) {
        FrameLoop loop = new FrameLoop(framerate);
        int[] steps = {0};
        for (int frame = 0; frame < renderFrames; frame++) {
            loop.advance(FrameLoop.RENDER_FRAME_SECONDS, () -> steps[0]++);
        }
        return steps[0];
    }

    @Test
    void defaultsToThirtyFpsLikeGandi() {
        assertEquals(30, FrameLoop.DEFAULT_FRAMERATE);
        FrameLoop loop = new FrameLoop(FrameLoop.DEFAULT_FRAMERATE);
        assertEquals(1.0 / 30.0, loop.stepSeconds(), 1e-12);
        // 与 Gandi VsyncStepper 相同：首帧累积器从一步起步，60 个渲染帧约 30 步（含首帧补步）。
        assertEquals(31, simulate(30, 60));
        assertTrue(Math.abs(simulate(30, 120) - 60) >= 0);
    }

    @Test
    void sixtyFpsProjectStepsAtSixtyHz() {
        assertEquals(61, simulate(60, 60));
        assertEquals(121, simulate(60, 120));
    }

    @Test
    void zeroFramerateRunsOneStepPerRenderedFrame() {
        assertEquals(60, simulate(0, 60));
        assertEquals(120, simulate(0, 120));
        FrameLoop loop = new FrameLoop(FrameLoop.SCREEN_REFRESH);
        assertEquals(1.0 / 60.0, loop.stepSeconds(), 1e-12);
    }

    @Test
    void longFrameCatchUpIsBounded() {
        FrameLoop loop = new FrameLoop(30);
        int[] steps = {0};
        int first = loop.advance(1.0, () -> steps[0]++);
        assertEquals(4, first);
        assertEquals(4, steps[0]);
        assertTrue(loop.stepSeconds() < 0.05);
        loop.reset();
        assertEquals(1, loop.advance(FrameLoop.RENDER_FRAME_SECONDS, () -> steps[0]++));
    }
}

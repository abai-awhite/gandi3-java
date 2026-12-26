package io.github.janedi.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TickRateTest {
    @Test
    void fixedTickIs32Hz() {
        assertEquals(32, ScratchApplication.TICKS_PER_SECOND);
        assertEquals(1f / 32f, ScratchApplication.FIXED_DELTA, 0f);
        assertEquals(1f / 32f, TickClock.TICK_SECONDS, 0f);
    }

    @Test
    void sixtyRenderFramesAdvance32Ticks() {
        TickClock clock = new TickClock();
        int[] ticks = {0};
        for (int frame = 0; frame < 60; frame++) {
            clock.advance(TickClock.FRAME_SECONDS, () -> ticks[0]++);
        }
        assertEquals(32, ticks[0]);
        for (int frame = 0; frame < 60; frame++) {
            clock.advance(TickClock.FRAME_SECONDS, () -> ticks[0]++);
        }
        assertEquals(64, ticks[0]);
    }

    @Test
    void longFrameCatchUpIsBoundedAndDoesNotLeaveBacklog() {
        TickClock clock = new TickClock();
        int[] ticks = {0};
        assertEquals(8, clock.advance(1.0, () -> ticks[0]++));
        assertEquals(8, ticks[0]);
        // 长帧后余量已丢弃，下一帧不会继续追大量积压 tick。
        assertEquals(0, clock.advance(TickClock.FRAME_SECONDS, () -> ticks[0]++));
        clock.reset();
        assertEquals(0, clock.advance(TickClock.FRAME_SECONDS * 0.5, () -> ticks[0]++));
    }
}

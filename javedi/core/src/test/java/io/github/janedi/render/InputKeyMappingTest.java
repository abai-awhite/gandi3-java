package io.github.janedi.render;

import com.badlogic.gdx.Input;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 桌面按键到 Scratch 按键名的通用映射。 */
class InputKeyMappingTest {
    @Test
    void mapsLettersDigitsArrowsAndSymbolsToScratchKeyNames() {
        assertEquals("w", ScratchApplication.scratchKey(Input.Keys.W));
        assertEquals("a", ScratchApplication.scratchKey(Input.Keys.A));
        assertEquals("7", ScratchApplication.scratchKey(Input.Keys.NUM_7));
        assertEquals("3", ScratchApplication.scratchKey(Input.Keys.NUMPAD_3));
        assertEquals("space", ScratchApplication.scratchKey(Input.Keys.SPACE));
        assertEquals("up arrow", ScratchApplication.scratchKey(Input.Keys.UP));
        assertEquals("left arrow", ScratchApplication.scratchKey(Input.Keys.LEFT));
        assertEquals("enter", ScratchApplication.scratchKey(Input.Keys.ENTER));
        assertEquals("enter", ScratchApplication.scratchKey(Input.Keys.NUMPAD_ENTER));
        assertEquals("-", ScratchApplication.scratchKey(Input.Keys.MINUS));
        assertEquals("=", ScratchApplication.scratchKey(Input.Keys.EQUALS));
        assertEquals("/", ScratchApplication.scratchKey(Input.Keys.SLASH));
        assertEquals(".", ScratchApplication.scratchKey(Input.Keys.PERIOD));
        assertNull(ScratchApplication.scratchKey(Input.Keys.SHIFT_LEFT));
    }
}

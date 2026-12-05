package com.example.screen;

import com.example.client.CefMouseBridge;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.input.CharacterEvent;
import org.junit.Test;

import static org.junit.Assert.*;

public class StageInputTest {
    @Test
    public void convertsNativeButtonsToTheExistingScreenProtocol() {
        assertEquals(0, CefMouseBridge.logicalButton(InputConstants.MOUSE_BUTTON_LEFT));
        assertEquals(1, CefMouseBridge.logicalButton(InputConstants.MOUSE_BUTTON_RIGHT));
        assertEquals(2, CefMouseBridge.logicalButton(InputConstants.MOUSE_BUTTON_MIDDLE));
        assertEquals(-1, CefMouseBridge.logicalButton(4));
    }

    @Test
    public void forwardsCommittedTextIncludingSupplementaryCharactersAndSpaceExactlyOnce() {
        String expected = "测 §𠮷🎵";
        StringBuilder typed = new StringBuilder();
        StageTextInput.Sink sink = (unit, modifiers) -> {
            assertEquals(0x40, modifiers);
            typed.append(unit);
        };
        expected.codePoints().forEach(cp ->
                assertTrue(StageTextInput.forward(new CharacterEvent(cp), 0x40, sink)));
        assertFalse(StageTextInput.forward(new CharacterEvent('\b'), 0x40, sink));
        assertEquals(expected, typed.toString());
    }
}

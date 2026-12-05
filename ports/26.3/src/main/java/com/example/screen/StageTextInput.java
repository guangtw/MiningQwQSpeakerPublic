package com.example.screen;

import net.minecraft.client.input.CharacterEvent;

/** Minecraft delivers committed Unicode code points. Rinku's CHAR event takes a UTF-16 unit. */
final class StageTextInput {
    private StageTextInput() {}

    interface Sink {
        void type(char unit, int modifiers);
    }

    static boolean forward(CharacterEvent event, int modifiers, Sink sink) {
        int codePoint = event.codepoint();
        if (!Character.isValidCodePoint(codePoint) || Character.isISOControl(codePoint)) {
            return false;
        }
        String text = event.codepointAsString();
        for (int i = 0; i < text.length(); i++) {
            sink.type(text.charAt(i), modifiers);
        }
        return true;
    }
}

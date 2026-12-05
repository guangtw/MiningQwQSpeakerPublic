package com.example.screen;

import net.minecraft.client.input.CharacterEvent;
import java.util.function.Consumer;

/** Minecraft delivers committed Unicode code points. Rinku's CHAR event takes a UTF-16 unit. */
final class StageTextInput {
    private StageTextInput() {}

    interface Sink {
        void type(char unit, int modifiers);
    }

    static boolean forward(CharacterEvent event, int modifiers, Sink sink, Consumer<String> commit) {
        int codePoint = event.codepoint();
        if (!Character.isValidCodePoint(codePoint) || Character.isISOControl(codePoint)) {
            return false;
        }
        if (Character.isSupplementaryCodePoint(codePoint)) {
            // A CHAR event per surrogate would expose a broken intermediate value to DOM input listeners.
            commit.accept(event.codepointAsString());
        } else {
            sink.type((char) codePoint, modifiers);
        }
        return true;
    }
}

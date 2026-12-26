package com.example.screen;

import java.util.ArrayList;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;

/** Keep in-progress form edits when a GUI scale change rebuilds the screen's widgets. */
final class ScreenDrafts {
    private record Draft(String value, int cursor, boolean focused) {}

    private ScreenDrafts() {}

    static void resize(Screen screen, Runnable rebuild) {
        var drafts = new ArrayList<Draft>();
        for (var child : screen.children()) {
            if (child instanceof EditBox box) {
                drafts.add(new Draft(box.getValue(), box.getCursorPosition(), box.isFocused()));
            }
        }
        rebuild.run();
        // All five search fields have empty labels. Their construction order is stable across resize.
        int index = 0;
        for (var child : screen.children()) {
            if (!(child instanceof EditBox box)) continue;
            if (index >= drafts.size()) break;
            var draft = drafts.get(index++);
            if (!box.getValue().equals(draft.value())) box.setValue(draft.value());
            box.moveCursorTo(draft.cursor(), false);
            if (draft.focused() && box.active && box.visible) screen.setFocused(box);
        }
    }
}

package com.example.screen;

import java.util.LinkedHashMap;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Keep in-progress form edits when a GUI scale change rebuilds the screen's widgets. */
final class ScreenDrafts {
    private record Draft(String value, int cursor, boolean focused) {}

    private ScreenDrafts() {}

    static void resize(Screen screen, Runnable rebuild) {
        var drafts = new LinkedHashMap<Component, Draft>();
        for (var child : screen.children()) {
            if (child instanceof EditBox box) {
                drafts.put(box.getMessage(), new Draft(box.getValue(), box.getCursorPosition(), box.isFocused()));
            }
        }
        rebuild.run();
        for (var child : screen.children()) {
            if (!(child instanceof EditBox box)) continue;
            var draft = drafts.get(box.getMessage());
            if (draft == null) continue;
            if (!box.getValue().equals(draft.value())) box.setValue(draft.value());
            box.moveCursorTo(draft.cursor(), false);
            if (draft.focused() && box.active && box.visible) screen.setFocused(box);
        }
    }
}

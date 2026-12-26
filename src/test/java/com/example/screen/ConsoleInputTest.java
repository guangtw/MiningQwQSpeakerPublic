package com.example.screen;

import org.junit.Test;
import static org.junit.Assert.*;

public class ConsoleInputTest {
    @Test public void slashConsumesOnlyTheShortcutCharacter() {
        ConsoleInput input=new ConsoleInput();
        input.shortcut(true);
        assertTrue(input.consume('/'));
        assertFalse(input.consume('/'));
        input.shortcut(true);
        assertFalse(input.consume('a'));
        assertFalse(input.consume('/'));
    }

    @Test public void explorerAndShareFormats() {
        assertEquals("D:\\Music\\my song.flac",ConsoleInput.unquote(" \"D:\\Music\\my song.flac\" "));
        assertEquals("https://example.com/test",ConsoleInput.web("example.com/test"));
        assertEquals("https://example.com/id?track=1",ConsoleInput.web("看看 https://example.com/id?track=1。"));
        assertEquals("",ConsoleInput.web("http://127.0.0.1/test"));
        assertEquals("",ConsoleInput.web("file:///secret"));
    }
}

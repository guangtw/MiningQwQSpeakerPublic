package com.example.screen;

import java.util.List;
import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;

public class ScreenBackgroundTest {
    @Test
    public void gameOwnsTheBackgroundPassForEveryModScreen() throws Exception {
        for (String screen : List.of("MusicConsoleScreen", "SpeakerScreen", "RemoteConsolePickerScreen",
                "WebDesktopScreen", "StagePreviewScreen", "NeteaseQrLoginScreen", "NeteaseSourceSettingsScreen")) {
            try (var stream = getClass().getResourceAsStream(screen + ".class")) {
                assertNotNull(screen, stream);
                new ClassReader(stream).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                            String[] exceptions) {
                        if (!name.equals("extractRenderState")) return null;
                        return new MethodVisitor(Opcodes.ASM9) {
                            @Override
                            public void visitMethodInsn(int opcode, String owner, String method, String descriptor,
                                    boolean isInterface) {
                                if (method.equals("extractBackground") || method.equals("extractBlurredBackground")) {
                                    fail(screen + " invokes the background pass twice through " + method);
                                }
                            }
                        };
                    }
                }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            }
        }
    }
}

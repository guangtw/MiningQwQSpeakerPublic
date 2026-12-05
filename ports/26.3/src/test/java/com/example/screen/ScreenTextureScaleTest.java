package com.example.screen;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import static org.junit.Assert.*;

public class ScreenTextureScaleTest {
    @Test
    public void thumbnailsAndQrCodesSampleTheFullSourceImage() throws Exception {
        assertScaledImage("MusicConsoleScreen", "drawAlbumArt");
        assertScaledImage("NeteaseQrLoginScreen", "extractRenderState");
    }

    private void assertScaledImage(String screen, String method) throws Exception {
        boolean[] found = {false};
        try (var stream = getClass().getResourceAsStream(screen + ".class")) {
            assertNotNull(screen, stream);
            new ClassReader(stream).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                    if (!name.equals(method)) return null;
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean isInterface) {
                            if (owner.endsWith("/GuiGraphicsExtractor") && name.equals("blit")) {
                                // The short atlas overload samples one source texel per destination pixel.
                                assertEquals(screen + " must specify both source and destination sizes",
                                        12, Type.getArgumentTypes(desc).length);
                                found[0] = true;
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }
        assertTrue("Missing image draw in " + screen + "." + method, found[0]);
    }
}

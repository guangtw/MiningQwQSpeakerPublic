package com.example.block;

import org.junit.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

public class MusicConsoleBlockEntityLifecycleTest {

    @Test
    public void setWorldDoesNotMutatePersistentState() throws IOException {
        AtomicBoolean mutatesPersistentState = new AtomicBoolean(false);
        try (InputStream classBytes = MusicConsoleBlockEntity.class
                .getResourceAsStream("MusicConsoleBlockEntity.class")) {
            assertNotNull("compiled MusicConsoleBlockEntity class is missing", classBytes);
            new ClassReader(classBytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(
                        int access,
                        String name,
                        String descriptor,
                        String signature,
                        String[] exceptions) {
                    if (!"setWorld".equals(name)) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitMethodInsn(
                                int opcode,
                                String owner,
                                String invokedName,
                                String invokedDescriptor,
                                boolean isInterface) {
                            if ("ensurePlacementOrderInitialized".equals(invokedName)
                                    || "ensureConsoleNameInitialized".equals(invokedName)
                                    || "ensureSongLibraryRestored".equals(invokedName)) {
                                mutatesPersistentState.set(true);
                            }
                        }
                    };
                }
            }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        }

        assertFalse("setWorld must not mark dirty while its chunk is still loading",
                mutatesPersistentState.get());
    }
}

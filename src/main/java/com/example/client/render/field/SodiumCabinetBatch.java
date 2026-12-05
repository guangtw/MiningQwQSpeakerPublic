package com.example.client.render.field;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import org.lwjgl.system.MemoryStack;

/** Submit through the pack's own consumer so that Iris retains pass and shadow ordering. */
final class SodiumCabinetBatch {
    private record Api(MethodHandle tryOf, MethodHandle push) {}
    private static final Api API = load();

    private static Api load() {
        if (!FabricLoader.getInstance().isModLoaded("sodium")) return null;
        try {
            Class<?> writer = Class.forName("net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter");
            var lookup = MethodHandles.publicLookup();
            var tryOf = lookup.findStatic(writer, "tryOf", MethodType.methodType(writer, VertexConsumer.class));
            var push = lookup.findVirtual(writer, "push", MethodType.methodType(void.class,
                    MemoryStack.class, long.class, int.class, VertexFormat.class));
            return new Api(tryOf.asType(tryOf.type().changeReturnType(Object.class)),
                    push.asType(push.type().changeParameterType(0, Object.class)));
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    static Object writer(VertexConsumer consumer) {
        if (API == null) return null;
        try {
            return (Object) API.tryOf.invokeExact(consumer);
        } catch (Throwable e) {
            throw new IllegalStateException("Could not query Sodium vertex writer", e);
        }
    }

    static void push(Object writer, MemoryStack stack, long address, int vertices) {
        try {
            API.push.invokeExact(writer, stack, address, vertices, VertexFormats.POSITION_COLOR);
        } catch (Throwable e) {
            throw new IllegalStateException("Could not submit cabinet vertices", e);
        }
    }
}

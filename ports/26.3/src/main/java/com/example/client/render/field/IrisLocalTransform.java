package com.example.client.render.field;

import com.mojang.renderpearl.backend.opengl.GlBuffer;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.opengl.GL43C.*;

/** Expand an oriented FIELD template to camera-relative Iris vertices before the native draw. */
final class IrisLocalTransform implements AutoCloseable {
    private final int program, count, model, block, relight, negative, positive, sun;

    IrisLocalTransform(String source) {
        int shader = glCreateShader(GL_COMPUTE_SHADER);
        program = glCreateProgram();
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE)
                throw new IllegalArgumentException(glGetShaderInfoLog(shader));
            glAttachShader(program, shader);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE)
                throw new IllegalArgumentException(glGetProgramInfoLog(program));
        } catch (RuntimeException ex) {
            glDeleteProgram(program);
            throw ex;
        } finally {
            glDeleteShader(shader);
        }
        count = glGetUniformLocation(program, "count");
        block = glGetUniformLocation(program, "localBlock");
        model = glGetUniformLocation(program, "model");
        relight = glGetUniformLocation(program, "relight");
        negative = glGetUniformLocation(program, "negativeAndBrightness");
        positive = glGetUniformLocation(program, "positiveAndSun");
        sun = glGetUniformLocation(program, "sunDirection");
    }

    final class Batch implements AutoCloseable {
        final int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        final int generic = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
        final int[] names = new int[3];
        final long[] starts = new long[3], sizes = new long[3];

        Batch() {
            for (int i = 0; i < names.length; i++) {
                names[i] = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i);
                starts[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i);
                sizes[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i);
            }
            glUseProgram(program);
        }

        void translate(GlBuffer source, GlBuffer output, GlBuffer metadata, int vertices, Matrix4f pose,
                       int blockX, int blockY, int blockZ, float[] diffuse, float brightness, float direct) {
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, source.handle());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, output.handle());
            glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, metadata == null ? 0 : metadata.handle());
            glUniform1ui(count, vertices);
            try (var stack = MemoryStack.stackPush()) {
                glUniformMatrix4fv(model, false, pose.get(stack.mallocFloat(16)));
            }
            glUniform3i(block, blockX, blockY, blockZ);
            glUniform1i(relight, metadata == null ? 0 : 1);
            if (metadata != null) {
                glUniform4f(negative, diffuse[2], diffuse[4], diffuse[0], brightness);
                glUniform4f(positive, diffuse[3], diffuse[5], diffuse[1], direct);
                glUniform3f(sun, diffuse[6], diffuse[7], diffuse[8]);
            }
            glDispatchCompute((vertices + 63) / 64, 1, 1);
        }

        public void close() {
            glMemoryBarrier(GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT | GL_SHADER_STORAGE_BARRIER_BIT);
            for (int i = 0; i < names.length; i++) {
                if (names[i] != 0 && sizes[i] > 0) {
                    glBindBufferRange(GL_SHADER_STORAGE_BUFFER, i, names[i], starts[i], sizes[i]);
                } else glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, names[i]);
            }
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, generic);
            glUseProgram(previousProgram);
        }
    }

    public void close() { glDeleteProgram(program); }
}

package com.example.client.render.field;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.MinecraftClient;
import net.fabricmc.loader.api.FabricLoader;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;
import net.minecraft.client.gl.Defines;
import net.minecraft.client.gl.ShaderProgramKey;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.util.Identifier;
import org.joml.Matrix4f;

/** One-pixel box filter on the projected side faces of actual square-section wire. */
final class WireCoverage {
    // A shader pack controls its own depth reprojection. Supply true wire faces
    // in that pass so its shadow and temporal filters see the same depth as the baffle.
    static final BooleanSupplier SHADER_PACK = activePack();

    private static BooleanSupplier activePack() {
        if (!FabricLoader.getInstance().isModLoaded("iris")) return () -> false;
        try {
            Class<?> type = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object api = type.getMethod("getInstance").invoke(null);
            Method active = type.getMethod("isShaderPackInUse");
            return () -> {
                try { return (boolean)active.invoke(api); }
                catch (ReflectiveOperationException e) { return true; }
            };
        } catch (ReflectiveOperationException | LinkageError e) {
            return () -> true;
        }
    }

    private static final class Layer extends RenderLayer {
        private static final ShaderProgram PROGRAM = new ShaderProgram(new ShaderProgramKey(
                Identifier.of("miningqwq","core/wire_coverage"), VertexFormats.POSITION_COLOR, Defines.EMPTY));
        Layer() {
            super("mq_field_wire", VertexFormats.POSITION_COLOR, VertexFormat.DrawMode.QUADS, 65536,
                    false, false, () -> {
                        PROGRAM.startDrawing(); LEQUAL_DEPTH_TEST.startDrawing();
                        TRANSLUCENT_TRANSPARENCY.startDrawing(); COLOR_MASK.startDrawing();
                    }, () -> {
                        COLOR_MASK.endDrawing(); TRANSLUCENT_TRANSPARENCY.endDrawing();
                        LEQUAL_DEPTH_TEST.endDrawing(); PROGRAM.endDrawing();
                    });
        }
    }
    static final RenderLayer LAYER = new Layer();
    private final Matrix4f clip;
    private final float halfWidth, halfHeight;
    private final float[] p = new float[12];
    // The four coverage breakpoints at each end of a projected wire face.
    private final float[] a = new float[16], b = new float[16];

    WireCoverage(Matrix4f pose) {
        clip = new Matrix4f(RenderSystem.getProjectionMatrix()).mul(RenderSystem.getModelViewMatrix()).mul(pose);
        var target = MinecraftClient.getInstance().getFramebuffer();
        halfWidth = target.textureWidth * .5f; halfHeight = target.textureHeight * .5f;
    }

    boolean inFront(float[] v, float clearance) {
        for (int i=0; i<v.length; i+=3) {
            float x=v[i], y=v[i+1], z=v[i+2];
            float w=clip.m03()*x+clip.m13()*y+clip.m23()*z+clip.m33();
            float depth=clip.m02()*x+clip.m12()*y+clip.m22()*z+clip.m32();
            if (w+depth <= clearance) return false;
        }
        return true;
    }

    void draw(float[] vertices, boolean roll, int rgb, VertexConsumer out) {
        // Order the existing quad so edges AB and DC both cross the wire.
        for (int i=0; i<4; i++) {
            int j=3*((i+(roll ? 1 : 0))%4);
            float x=vertices[j], y=vertices[j+1], z=vertices[j+2];
            float w=clip.m03()*x+clip.m13()*y+clip.m23()*z+clip.m33();
            p[3*i]   = halfWidth*(clip.m00()*x+clip.m10()*y+clip.m20()*z+clip.m30())/w;
            p[3*i+1] = halfHeight*(clip.m01()*x+clip.m11()*y+clip.m21()*z+clip.m31())/w;
            p[3*i+2] = (clip.m02()*x+clip.m12()*y+clip.m22()*z+clip.m32())/w;
        }
        float dx=p[6]+p[9]-p[0]-p[3], dy=p[7]+p[10]-p[1]-p[4];
        float len=(float)Math.hypot(dx,dy);
        if (len < .0001f) return;
        float nx=dy/len, ny=-dx/len;
        if (!end(0,3,nx,ny,a) || !end(9,6,nx,ny,b)) return;
        for (int i=0; i<3; i++) {
            vertex(out,a,4*i,rgb); vertex(out,a,4*i+4,rgb);
            vertex(out,b,4*i+4,rgb); vertex(out,b,4*i,rgb);
        }
    }

    private boolean end(int lo,int hi,float nx,float ny,float[] dst) {
        float width=(p[hi]-p[lo])*nx+(p[hi+1]-p[lo+1])*ny;
        if (width <= .001f) return false; // back-facing or below 1/1000 pixel
        float peak=Math.min(1f,width);
        for (int i=0; i<4; i++) {
            float offset=switch(i) {
                case 0 -> -.5f; case 1 -> peak-.5f;
                case 2 -> width-peak+.5f; default -> width+.5f;
            };
            float t=Math.clamp(offset/width,0f,1f);
            int j=i*4;
            dst[j]=(p[lo]+(p[hi]-p[lo])*t+nx*(offset-width*t))/halfWidth;
            dst[j+1]=(p[lo+1]+(p[hi+1]-p[lo+1])*t+ny*(offset-width*t))/halfHeight;
            dst[j+2]=p[lo+2]+(p[hi+2]-p[lo+2])*t;
            dst[j+3]=(i==0 || i==3) ? 0f : peak;
        }
        return true;
    }

    private static void vertex(VertexConsumer out,float[] v,int i,int rgb) {
        int argb=(Math.round(255*v[i+3])<<24)|rgb;
        out.vertex(v[i],v[i+1],v[i+2]).color(argb);
    }
}

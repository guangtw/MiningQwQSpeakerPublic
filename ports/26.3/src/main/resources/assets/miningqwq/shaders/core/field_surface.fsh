#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:fog.glsl>

layout(location = 0) in vec4 vertexColor;
layout(location = 0) out vec4 fragColor;

void main() {
    float distance = 1.0 / gl_FragCoord.w;
    fragColor = apply_fog(vertexColor, distance, distance, FogEnvironmentalStart, FogEnvironmentalEnd,
            FogRenderDistanceStart, FogRenderDistanceEnd, FogColor);
}

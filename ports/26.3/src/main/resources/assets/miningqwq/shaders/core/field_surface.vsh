#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

layout(std140) uniform FieldLighting {
    vec4 NegativeFacesAndBrightness;
    vec4 PositiveFacesAndSun;
    vec4 SunDirection;
};

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec3 Normal;
layout(location = 0) out vec4 vertexColor;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    vec3 faces = mix(NegativeFacesAndBrightness.xyz, PositiveFacesAndSun.xyz, step(vec3(0.0), Normal));
    float diffuse = dot(Normal * Normal, faces);
    // Axis-aligned legacy faces use only the sky's cardinal shade. Framed faces also see direct sun.
    float sun = PositiveFacesAndSun.w * Color.a;
    float incidence = max(0.0, dot(Normal, SunDirection.xyz));
    float light = min(1.28, diffuse * (1.0 - 0.27 * sun) + 0.68 * sun * incidence);
    vec3 rgb = min(vec3(255.0), floor(Color.rgb * 255.0 * light * NegativeFacesAndBrightness.w + 0.5));
    vertexColor = vec4(rgb / 255.0, 1.0) * ColorModulator;
}

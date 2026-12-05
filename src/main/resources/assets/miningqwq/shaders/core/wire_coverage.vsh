#version 150
in vec3 Position;
in vec4 Color;
out vec4 wire;
void main() {
    gl_Position = vec4(Position, 1.0);
    wire = Color;
}

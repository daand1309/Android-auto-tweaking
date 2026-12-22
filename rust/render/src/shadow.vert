#version 300 es
// What stands up, laid flat along the sunlight: its shadow. Houses with their own walls and roof; trees as a round spot.
precision highp float;
layout(location = 0) in vec3 a_at;     // a tree: only where it stands
uniform mat4 u_view;
uniform vec2 u_cast;                   // metres along the ground for each metre up
uniform float u_tree;
out vec2 v_at;
const float CROWN_M = 3.5, CROWN_R_M = 2.2;

void main() {
    vec2 at = a_at.xy + a_at.z * u_cast;
    v_at = vec2(0.0);
    if (u_tree > 0.5) {
        int k = gl_VertexID & 3;
        v_at = vec2(k & 1, (k >> 1) & 1) * 2.0 - 1.0;
        float l = max(length(u_cast), 0.01);
        vec2 along = u_cast / l;
        // A ball's shadow is longer the lower the sun is.
        at = a_at.xy + CROWN_M * u_cast + CROWN_R_M * (along * v_at.x * sqrt(1.0 + l * l) + vec2(-along.y, along.x) * v_at.y);
    }
    gl_Position = u_view * vec4(at, 0.0, 1.0);
    gl_Position.z = 0.0;   // its depth is set for all of them: where two shadows meet only the first is drawn
}

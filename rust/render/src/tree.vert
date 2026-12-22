#version 300 es
// A trunk and a round crown, always facing the camera: eight corners a tree.
precision highp float;
layout(location = 0) in vec2 a_at;
uniform mat4 u_view;
uniform float u_aspect;   // the view's height / width
out vec2 v_at;            // in the crown: -1..1; on the trunk: far to the side
out float v_w;
const float CROWN_M = 3.5, CROWN_R_M = 2.2, TRUNK_W_M = 0.3;

void main() {
    int k = gl_VertexID & 7;
    vec2 side = vec2(k & 1, (k >> 1) & 1) * 2.0 - 1.0;
    vec4 foot = u_view * vec4(a_at, 0.0, 1.0);
    vec4 top = u_view * vec4(a_at, CROWN_M, 1.0);
    vec2 f = foot.xy / foot.w;
    vec2 c = top.xy / top.w;
    float r = (c.y - f.y) * CROWN_R_M / CROWN_M;
    bool crown = k > 3;
    v_at = crown ? side * 1.1 : vec2(8.0, side.y);
    vec2 p = crown ? c + side * 1.1 * r * vec2(u_aspect, 1.0)
        : vec2(side.y < 0.0 ? f.x : c.x, side.y < 0.0 ? f.y : c.y) + vec2(side.x * r / CROWN_R_M * TRUNK_W_M / 2.0 * u_aspect, 0.0);
    v_w = foot.w;
    gl_Position = vec4(p, foot.z / foot.w, 1.0);
}

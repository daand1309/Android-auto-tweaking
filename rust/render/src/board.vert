#version 300 es
uniform vec4 u_box;   // of the view, 0..1 from its top left: middle, half the size
uniform float u_depth;
out vec2 v_at;
void main() {
    vec2 side = vec2(gl_VertexID & 1, gl_VertexID >> 1);
    v_at = side;
    vec2 p = u_box.xy + (side * 2.0 - 1.0) * u_box.zw;
    gl_Position = vec4(p.x * 2.0 - 1.0, 1.0 - p.y * 2.0, u_depth, 1.0);
}

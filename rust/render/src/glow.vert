#version 300 es
uniform vec4 u_box;   // of the view, 0..1 from its top left: middle, half the size
out vec2 v_at;
void main() {
    v_at = vec2(gl_VertexID & 1, gl_VertexID >> 1) * 2.0 - 1.0;
    vec2 p = u_box.xy + v_at * u_box.zw;
    gl_Position = vec4(p.x * 2.0 - 1.0, 1.0 - p.y * 2.0, 0.0, 1.0);
}

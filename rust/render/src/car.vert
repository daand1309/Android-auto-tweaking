#version 300 es
uniform vec4 u_place;  // of the view, 0..1 from its top left
out vec2 v_at;
void main() {
    v_at = vec2(gl_VertexID & 1, gl_VertexID >> 1);
    vec2 p = u_place.xy + v_at * u_place.zw;
    gl_Position = vec4(p.x * 2.0 - 1.0, 1.0 - p.y * 2.0, 0.0, 1.0);
}

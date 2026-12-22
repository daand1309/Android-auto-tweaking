#version 300 es
// The ground round the car that its lamps reach, as one rectangle.
precision highp float;
uniform mat4 u_view;
uniform vec4 u_box;    // m round the car: from, to
out vec2 v_at;
void main() {
    v_at = mix(u_box.xy, u_box.zw, vec2(gl_VertexID & 1, gl_VertexID >> 1));
    gl_Position = u_view * vec4(v_at, 0.0, 1.0);
    gl_Position.z = 0.0;
}

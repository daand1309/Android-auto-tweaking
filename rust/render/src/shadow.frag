#version 300 es
precision highp float;
in vec2 v_at;
uniform float u_dark;
out vec4 colour;
void main() {
    if (dot(v_at, v_at) > 1.0) discard;
    float far = clamp((1.0 / gl_FragCoord.w - 4.5) / 10.0, 0.0, 1.0);
    colour = vec4(0.0, 0.0, 0.0, u_dark * (1.0 - far));
}

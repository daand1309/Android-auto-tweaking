#version 300 es
precision mediump float;
in vec2 v_at;
uniform sampler2D u_drawing;
uniform vec4 u_plain;   // a colour instead of the drawing, when it has one
uniform vec2 u_level;   // how solid, how lit
out vec4 colour;
void main() {
    vec4 c = u_plain.a > 0.0 ? u_plain : texture(u_drawing, v_at);
    colour = vec4(c.rgb * u_level.y, c.a) * u_level.x;
}

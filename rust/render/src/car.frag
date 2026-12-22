#version 300 es
precision mediump float;
in vec2 v_at;
uniform sampler2D u_car;
out vec4 colour;
void main() { colour = texture(u_car, v_at); }

#version 300 es
precision mediump float;
in vec2 v_at;
uniform sampler2D u_car;
uniform float u_solid;
out vec4 colour;
void main() { colour = texture(u_car, v_at) * u_solid; }

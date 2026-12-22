#version 300 es
precision highp float;
in vec4 v_colour;
uniform vec4 u_palette[32];
uniform float u_shows;
out vec4 colour;

void main() {
    // The haze: from about 45 m to 165 m.
    float far = clamp((1.0 / gl_FragCoord.w - 4.5) / 10.0, 0.0, 1.0);
    colour = vec4(mix(v_colour.rgb * v_colour.a, u_palette[2].rgb, far), 1.0) * u_shows;
}

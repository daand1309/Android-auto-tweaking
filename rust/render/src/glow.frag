#version 300 es
// A lamp (added to what is there), or the soft colour under the car (over it).
precision highp float;
in vec2 v_at;
uniform vec4 u_core;   // and how bright
uniform vec4 u_halo;   // and 1 for the colour under the car
out vec4 colour;
void main() {
    float d = length(v_at);
    if (u_halo.w > 0.5) {
        float a = u_core.w * (d < 0.55 ? mix(0.53, 0.2, d / 0.55) : 0.2 * max(1.0 - (d - 0.55) / 0.45, 0.0));
        colour = vec4(u_core.rgb * a, a);
        return;
    }
    vec3 c = d < 0.18 ? mix(u_core.rgb, u_halo.rgb * 0.55, d / 0.18)
        : u_halo.rgb * (d < 0.5 ? mix(0.55, 0.18, (d - 0.18) / 0.32) : 0.18 * max(1.0 - (d - 0.5) / 0.5, 0.0));
    colour = vec4(c * u_core.w, 0.0);
}

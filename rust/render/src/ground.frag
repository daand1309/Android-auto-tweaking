#version 300 es
precision highp float;
in vec2 v_from;
in float v_along;
flat in vec3 v_size;
flat in vec4 v_colour;
flat in float v_reach;
flat in float v_wet;
uniform vec4 u_sky;     // at the horizon
uniform vec2 u_horizon;   // px from below, the car's picture's height
out vec4 colour;

void main() {
    float d = length(v_from);
    float px = max(fwidth(d), 1e-4);
    // How much of this pixel the stroke covers; one thinner than a pixel gets fainter, not broken.
    float cover = clamp((v_size.x - d) / px + 0.5, 0.0, 1.0) * min(1.0, 2.0 * v_size.x / px);
    if (v_size.z > 0.0) {
        float ap = max(fwidth(v_along), 1e-4);
        float at = mod(v_along, v_size.z);
        float dash = clamp(min(at, v_size.y - at) / ap + 0.5, 0.0, 1.0);
        // Dashes closer together than a few pixels: their average, a faint even line.
        cover *= mix(dash, v_size.y / v_size.z, smoothstep(0.25, 0.6, ap / v_size.z));
    }
    // Into the haze towards the distance where its kind is no longer sent (DriveCar.belowHorizon: 1.141 / (1 + 0.0814 m)).
    float below = (u_horizon.x - gl_FragCoord.y) / u_horizon.y;
    float near = below * (1.0 + 0.0814 * v_reach) / 1.141;
    float far = pow(1.0 - clamp(near - 1.0, 0.0, 1.0), 1.6);
    // Wet it is darker, and mirrors the sky the more the flatter you look along it.
    vec3 c = mix(v_colour.rgb * (1.0 - 0.35 * v_wet), u_sky.rgb, v_wet * 0.6 * exp(-3.0 * max(below, 0.0)));
    colour = vec4(c, 1.0) * (v_colour.a * cover * (1.0 - far));
}

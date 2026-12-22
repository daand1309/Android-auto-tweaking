#version 300 es
precision highp float;
in vec2 v_from;
in vec2 v_at;
in float v_along;
flat in vec3 v_size;
flat in vec4 v_colour;
uniform vec2 u_car;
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
    // Into the dark, 60 to 190 m away.
    float far = 1.0 - smoothstep(60.0, 190.0, distance(v_at, u_car));
    colour = vec4(v_colour.rgb, 1.0) * (v_colour.a * cover * far);
}

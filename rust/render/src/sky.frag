#version 300 es
// The sky with the sun, and the open ground under it going over into the haze.
precision highp float;
uniform vec4 u_palette[32];
uniform vec2 u_horizon;   // px from below, the car's picture's height
uniform float u_top;      // the view's height
uniform vec4 u_sun;       // px, its glow's size, how bright
out vec4 colour;

vec3 three(float t, float at, vec3 a, vec3 b, vec3 c) { return t < at ? mix(a, b, t / at) : mix(b, c, min((t - at) / (1.0 - at), 1.0)); }

void main() {
    vec2 p = gl_FragCoord.xy;
    vec3 low = u_palette[2].rgb;
    vec3 c;
    if (p.y > u_horizon.x) {
        c = three((u_top - p.y) / max(u_top - u_horizon.x, 1.0), 0.6, u_palette[0].rgb, u_palette[1].rgb, low);
        float d = distance(p, u_sun.xy) / max(u_sun.z, 1.0);
        float glow = d < 0.16 ? mix(1.0, 0.4, d / 0.16) : 0.4 * max(1.0 - (d - 0.16) / 0.84, 0.0);
        c = mix(c, mix(low, vec3(1.0), 0.6), glow * u_sun.w);
    } else {
        vec3 ground = u_palette[3].rgb;
        c = three((u_horizon.x - p.y) / (0.2 * u_horizon.y), 0.35, low, mix(low, ground, 0.6), ground);
    }
    // A touch of noise: without it the night sky shows its steps.
    float n = fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
    colour = vec4(c + (n - 0.5) / 255.0, 1.0);
}

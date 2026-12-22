#version 300 es
// Lamplight on the ground. It multiplies what is there: white paint lights up, asphalt stays dark. Drawn three times, each
// adding the same share, because one time can no more than double.
precision highp float;
in vec2 v_at;
uniform vec4 u_road;   // dipped, main beam, front fog, reversing
out vec4 colour;

// From a lamp: how far aside (radians, right of straight ahead negative) and how far off (m).
float cone(float aside, float wide) { return exp(-aside * aside / (wide * wide)); }
float fades(float m, float reach) { float t = clamp(1.0 - m / reach, 0.0, 1.0); return t * t * (3.0 - 2.0 * t); }

void main() {
    vec3 light = vec3(0.0);
    for (float side = -1.0; side < 2.0; side += 2.0) {
        vec2 p = vec2(v_at.x - side * 0.63, -2.12 - v_at.y);
        if (p.y > 0.0) {
            float m = length(p), aside = atan(p.x, p.y), start = smoothstep(0.0, 3.0, p.y);
            // Dipped: cut off short of who comes the other way, further along our own side.
            float reach = mix(62.0, 34.0, smoothstep(-0.07, 0.01, aside));
            light += u_road.x * 2.0 * start * cone(aside + 0.04, 0.34) * fades(m, reach) * vec3(1.0, 0.86, 0.66);
            light += u_road.y * 2.0 * start * cone(aside, 0.2) * fades(m, 130.0) * vec3(0.93, 0.96, 1.0);
        }
        vec2 back = vec2(p.x, v_at.y - 2.12);
        if (back.y > 0.0) light += u_road.w * 1.6 * smoothstep(0.0, 1.0, back.y) * cone(atan(back.x, back.y), 0.6) * fades(length(back), 8.0);
    }
    vec2 fog = vec2(v_at.x, -2.12 - v_at.y);
    if (fog.y > 0.0) light += u_road.z * 2.0 * smoothstep(0.0, 2.0, fog.y) * cone(atan(fog.x, fog.y), 0.8) * fades(length(fog), 16.0) * vec3(1.0, 0.91, 0.72);
    // A touch of noise, as in the sky: on dark ground the light's edge shows its steps.
    float n = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    vec3 l = pow(1.0 + min(light, 7.0), vec3(1.0 / 3.0)) - 1.0;
    colour = vec4(l + (n - 0.5) * 0.04 * step(0.004, l), 0.0);
}

#version 300 es
precision highp float;
precision highp int;
in vec4 v_colour;
in vec2 v_at;
flat in vec2 v_house;
uniform vec4 u_palette[32];
uniform float u_shows;
uniform float u_dark;   // 0 by day, 1 at night: windows with a lamp on
out vec4 colour;

const float FLOOR_M = 2.9;

float chance(uvec3 k) {
    uint h = k.x * 73856093u ^ k.y * 19349663u ^ k.z * 83492791u;
    h = (h ^ (h >> 13)) * 1274126177u;
    return float((h ^ (h >> 16)) & 1023u) / 1023.0;
}

void main() {
    vec3 c = v_colour.rgb * v_colour.a;
    // The haze: from about 45 m to 165 m.
    float far = clamp((1.0 / gl_FragCoord.w - 4.5) / 10.0, 0.0, 1.0);
    vec2 p = v_at / vec2(1.0, FLOOR_M);
    vec2 px = max(fwidth(p), vec2(1e-4));
    float glow = 0.0;
    if (v_house.x > 0.0) {
        vec2 cell = floor(p), in_cell = p - cell;
        vec2 edge = clamp((vec2(0.27, 0.24) - abs(in_cell - vec2(0.5, 0.55))) / px + 0.5, 0.0, 1.0);
        float glass = edge.x * edge.y * step((cell.y + 0.9) * FLOOR_M, v_house.x);
        uvec3 which = uvec3(uint(cell.x), uint(cell.y), uint(v_house.y));
        float on = step(chance(which), 0.34 * u_dark);
        // Smaller than a few pixels they would sparkle: their average then.
        float small = smoothstep(0.3, 0.7, max(px.x, px.y));
        c *= 1.0 - mix(glass, 0.25, small) * mix(0.16, 0.30, u_dark);
        glow = mix(glass * on, 0.06 * u_dark, small);
        c = mix(c, mix(vec3(1.0, 0.74, 0.42), vec3(1.0, 0.88, 0.68), chance(which.yzx + 7u)), glow * 0.85);
    }
    // A lamp shows through more haze than a wall does.
    colour = vec4(mix(c, u_palette[2].rgb, far * (1.0 - 0.5 * glow)), 1.0) * u_shows;
}

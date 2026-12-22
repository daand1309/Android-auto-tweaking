#version 300 es
// A stroke's corner, reaching a little past its edge so the fragment shader can soften it.
precision highp float;
layout(location = 0) in vec4 a_line;   // on the middle line (xy), across (zw)
layout(location = 1) in vec2 a_out;    // at a round end: outwards
layout(location = 2) in vec2 a_size;   // side (-1, 1; an area: 0), half the width
layout(location = 3) in vec4 a_paint;  // along, dash, period, colour
uniform mat4 u_view;
uniform float u_pixel;
uniform float u_driven;
uniform vec4 u_palette[32];
uniform float u_reach[32];
uniform vec2 u_wet;     // how wet, and from which colour on it is paved
out vec2 v_from;      // metres from the middle line: across, past the end
out float v_along;
flat out vec3 v_size; // half the width, dash, period
flat out vec4 v_colour;
flat out float v_reach;
flat out float v_wet;

void main() {
    vec4 mid = u_view * vec4(a_line.xy, 0.0, 1.0);
    // Along the view the ground is foreshortened: a pixel covers several times more of it than across.
    float reach = min(max(mid.w, 0.05) * u_pixel * 6.0, 4.0);
    float side = a_size.x * (a_size.y + reach);
    float past = a_out == vec2(0.0) ? 0.0 : a_size.y + reach;
    vec2 at = a_line.xy + a_line.zw * side + a_out * past;
    gl_Position = u_view * vec4(at, 0.0, 1.0);
    gl_Position.z = 0.0;   // not cut off near the camera, as what stands up is
    v_from = vec2(side, past);
    bool moves = a_paint.w >= 64.0;
    int k = int(a_paint.w - (moves ? 64.0 : 0.0) + 0.5) & 31;
    v_along = a_paint.x + (moves ? u_driven : 0.0);
    v_size = vec3(a_size.y, a_paint.yz);
    v_colour = u_palette[k];
    v_reach = u_reach[k];
    v_wet = float(k) >= u_wet.y ? u_wet.x : 0.0;
}

#version 300 es
precision highp float;
layout(location = 0) in vec3 a_at;
layout(location = 1) in vec3 a_face;   // which way the wall faces (0, 0: the roof), up it 0..1
uniform mat4 u_view;
uniform vec2 u_light;                  // where the light comes from
uniform vec4 u_palette[32];
out vec4 v_colour;                     // and how lit

void main() {
    gl_Position = u_view * vec4(a_at, 1.0);
    bool roof = a_face.xy == vec2(0.0);
    v_colour = roof ? vec4(u_palette[5].rgb, 1.0)
        : vec4(u_palette[4].rgb, (0.80 + 0.22 * dot(a_face.xy, u_light)) * mix(0.86, 1.0, a_face.z));
}

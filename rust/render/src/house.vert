#version 300 es
precision highp float;
layout(location = 0) in vec3 a_at;
layout(location = 1) in vec2 a_face;   // which way the wall faces (0, 0: the roof)
layout(location = 2) in vec3 a_wall;   // how many windows along it, the house's height, which wall of which house
uniform mat4 u_view;
uniform vec2 u_light;                  // where the light comes from
uniform vec4 u_palette[32];
out vec4 v_colour;                     // and how lit
out vec2 v_at;                         // on the wall: windows along, metres up
flat out vec2 v_house;                 // the house's height (the roof: 0), which wall

void main() {
    gl_Position = u_view * vec4(a_at, 1.0);
    bool roof = a_face == vec2(0.0);
    v_colour = roof ? vec4(u_palette[5].rgb, 1.0)
        : vec4(u_palette[4].rgb, (0.80 + 0.22 * dot(a_face, u_light)) * mix(0.86, 1.0, a_at.z / a_wall.y));
    v_at = vec2(a_wall.x, a_at.z);
    v_house = vec2(roof ? 0.0 : a_wall.y, a_wall.z);
}

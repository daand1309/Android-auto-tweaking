#version 300 es
precision highp float;
in vec2 v_at;
in float v_w;
uniform vec4 u_palette[32];
out vec4 colour;

void main() {
    bool trunk = v_at.x > 4.0;
    float d = length(v_at);
    float cover = trunk ? 1.0 : clamp((1.0 - d) / max(fwidth(d), 1e-4) + 0.5, 0.0, 1.0);
    float lit = trunk ? 0.9 + 0.1 * v_at.y : min(1.0 + 0.28 * v_at.y, 1.2);
    // Up out of the haze as they come near, and gone again on their way past the camera.
    float shows = clamp(min((7.2 - v_w) / 1.2, (v_w - 0.6) / 0.3), 0.0, 1.0);
    float far = clamp((v_w - 3.0) / 8.5, 0.0, 1.0);
    colour = vec4(mix((trunk ? u_palette[6] : u_palette[7]).rgb * lit, u_palette[2].rgb, far), 1.0) * (cover * shows);
}

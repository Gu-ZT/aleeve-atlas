#version 330
#extension GL_ARB_separate_shader_objects : require

// 世界地图工具按钮圆角矩形背景（解析 SDF）：vertexColor 控制填充底色与不透明度。
layout(std140) uniform DynamicTransforms {
    mat4 ModelViewMat;
    mat4 TextureMat;
    vec4 ColorModulator;
    vec3 ModelOffset;
};
uniform sampler2D Sampler0;
layout(location = 0) in vec2 texCoord0;
layout(location = 1) in vec4 vertexColor;
layout(location = 0) out vec4 fragColor;

float sdRoundedBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

void main() {
    float texAlpha = texture(Sampler0, texCoord0).a;
    vec2 p = (texCoord0 - vec2(0.5)) * 2.0;
    float d = sdRoundedBox(p, vec2(0.92, 0.92), 0.24);
    float aa = max(fwidth(d), 0.004);
    float fill = 1.0 - smoothstep(-aa, aa, d);
    // 1px 等宽浅色内描边
    float border = (1.0 - smoothstep(-aa, aa, abs(d + 0.04) - 0.04)) * fill;

    float alpha = fill * vertexColor.a * texAlpha;
    if (alpha <= 0.001) {
        discard;
    }
    vec3 borderRgb = mix(vertexColor.rgb, vec3(0.88, 0.91, 0.96), 0.45);
    vec3 rgb = mix(vertexColor.rgb, borderRgb, border * 0.75);
    fragColor = vec4(rgb, alpha) * ColorModulator;
}

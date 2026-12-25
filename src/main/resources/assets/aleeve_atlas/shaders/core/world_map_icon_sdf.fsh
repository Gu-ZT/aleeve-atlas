#version 330
#extension GL_ARB_separate_shader_objects : require

// 世界地图工具按钮图标：从双通道 SDF 图集采样（R=外轮廓距离场，G=深色描边距离场），
// 通过 fwidth 计算屏幕空间抗锯齿宽度，在任意 GUI 缩放下保持清晰边缘。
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

void main() {
    vec2 sdf = texture(Sampler0, texCoord0).rg - vec2(0.5);
    float sdShape = sdf.r;
    float sdStroke = sdf.g;

    float aaShape = max(fwidth(sdShape) * 0.75, 0.004);
    float aaStroke = max(fwidth(sdStroke) * 0.75, 0.004);

    float shapeAlpha = smoothstep(-aaShape, aaShape, sdShape);
    float strokeMask = smoothstep(-aaStroke, aaStroke, sdStroke);

    // 轻微右下投影（限制在当前图块 U 范围内，防止跨图块采样串色）。
    float tileIndex = floor(texCoord0.x * 6.0);
    float tileMinU = tileIndex / 6.0;
    float tileMaxU = (tileIndex + 1.0) / 6.0;
    vec2 shadowUv = vec2(
        clamp(texCoord0.x - 0.025 / 6.0, tileMinU, tileMaxU),
        clamp(texCoord0.y - 0.025, 0.0, 1.0)
    );
    float sdShadow = texture(Sampler0, shadowUv).r - 0.5;
    float shadowAlpha = smoothstep(-aaShape * 2.0, aaShape * 2.0, sdShadow) * 0.35;

    float outAlpha = max(shapeAlpha, shadowAlpha * (1.0 - shapeAlpha));
    if (outAlpha <= 0.001) {
        discard;
    }

    vec3 fillColor = vertexColor.rgb;
    vec3 strokeColor = vec3(0.08, 0.09, 0.11);
    vec3 iconColor = mix(fillColor, strokeColor, strokeMask);
    vec3 finalRgb = mix(vec3(0.0), iconColor, shapeAlpha / outAlpha);
    fragColor = vec4(finalRgb, outAlpha * vertexColor.a) * ColorModulator;
}

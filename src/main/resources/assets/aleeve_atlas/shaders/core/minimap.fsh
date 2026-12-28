#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <aleeve_atlas:iso_light.glsl>

uniform sampler2D Sampler0;
uniform sampler2D Sampler1;

layout(location = 0) in vec2 terrainUv;
layout(location = 1) in vec2 point;
layout(location = 2) flat in vec4 borderColor;
layout(location = 3) flat in ivec3 shapeStyle;
layout(location = 4) flat in vec4 metrics; // 外半径、边框宽度、地形亮度、切层不透明度
layout(location = 5) flat in vec4 ambient;
layout(location = 6) flat in vec4 direct;
layout(location = 7) flat in vec4 shadow;

layout(location = 0) out vec4 fragColor;

const int VANILLA = 1;
const int FADE = 2;

vec4 premultiply(vec4 color) {
    return vec4(color.rgb * color.a, color.a);
}

// 按实际纹理分辨率内缩半个纹素，避免线性过滤采到横条之外的像素。
vec4 sampleStrip(float along, float depth) {
    vec2 start = vec2(27.0, 128.0) / 256.0;
    vec2 size = vec2(194.0, 12.0) / 256.0;
    vec2 pad = 0.5 / vec2(textureSize(Sampler1, 0));
    vec2 uv = start + clamp(vec2(along, depth) * size, pad, size - pad);
    return premultiply(textureLod(Sampler1, uv, 0.0));
}

// 将进度窗口底边 (27,128) + (194,12) 从内到外映射到每条边或每段 90° 圆弧。
vec4 vanillaFrame(bool circular, float depth, float halfPixel) {
    float along;
    if (circular) {
        along = point.x == 0.0 ? 0.5 : fract(atan(point.y, point.x) * (2.0 / 3.14159265) + 0.5);
    } else {
        float side = abs(point.x) > abs(point.y) ? point.y / point.x : -point.x / point.y;
        along = side * 0.5 + 0.5;
    }
    // 沿法线在两个半像素的中心采样，减轻窄边框中明暗条纹的走样。
    return 0.5 * (sampleStrip(along, depth - 0.5 * halfPixel) + sampleStrip(along, depth + 0.5 * halfPixel));
}

void main() {
    bool circular = shapeStyle.x != 0;
    float radius = circular ? length(point) : max(abs(point.x), abs(point.y));
    float inset = metrics.x - radius;
    float width = metrics.y;
    float aa = max(fwidth(inset) * 0.5, 0.0001);
    float coverage = smoothstep(-aa, aa, inset);
    if (coverage <= 0.0) {
        discard;
    }

    vec4 terrain = shapeStyle.z < 0 ? flatTerrain(Sampler0, terrainUv, ambient, direct)
                                    : isoTerrain(Sampler0, terrainUv, ambient, direct, shadow);
    // 未凿开的岩层用暗色衬底隔开，狭窄通道不会淹没在游戏画面中。
    if (shapeStyle.z >= 0 && direct.w > 1.0 && terrain.a == 0.0) {
        terrain = vec4(ambient.rgb * (0.125 + 0.065 * inset / metrics.x), 0.96);
    }
    terrain.rgb *= metrics.z;
    vec4 color = premultiply(terrain);
    if (width > 0.0 && inset < width + aa) {
        if (shapeStyle.y == FADE) {
            color *= smoothstep(0.0, width, inset);
        } else {
            vec4 frame = premultiply(borderColor);
            if (shapeStyle.y == VANILLA) {
                frame = vanillaFrame(circular, 1.0 - inset / width, aa / width);
                // 原版窗口内侧是半透明投影，落在地形上。
                frame += color * (1.0 - frame.a);
            }
            color = mix(frame, color, smoothstep(width - aa, width + aa, inset));
        }
    }
    fragColor = color * (coverage * metrics.w) * premultiply(ColorModulator);
}

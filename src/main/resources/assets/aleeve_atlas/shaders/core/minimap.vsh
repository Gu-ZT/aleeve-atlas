#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>
#include <aleeve_atlas:iso_sky.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1; // 带符号的面板边长，保留奇数尺寸的半像素
layout(location = 4) in ivec2 UV2; // 形状和边框风格、光源参数（2D 取反）
layout(location = 5) in vec2 UV3;  // 边框宽度、地形亮度

layout(location = 0) out vec2 terrainUv;
layout(location = 1) out vec2 point;
layout(location = 2) flat out vec4 borderColor;
layout(location = 3) flat out ivec3 shapeStyle;
layout(location = 4) flat out vec4 metrics;
layout(location = 5) flat out vec4 ambient;
layout(location = 6) flat out vec4 direct;
layout(location = 7) flat out vec4 shadow;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    terrainUv = UV0;
    point = vec2(UV1) * 0.5;
    borderColor = Color;
    shapeStyle = ivec3(UV2.x & 1, (UV2.x >> 1) & 3, UV2.y);
    isoSky(UV2.y < 0 ? ~UV2.y : UV2.y, ambient, direct, shadow);
    metrics = vec4(abs(point.x) - 0.5, UV3, 1.0 - float(UV2.x >> 3) / 255.0);
}

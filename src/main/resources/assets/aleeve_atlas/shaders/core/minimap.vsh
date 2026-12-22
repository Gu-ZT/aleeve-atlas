#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <minecraft:projection.glsl>

layout(location = 0) in vec3 Position;
layout(location = 1) in vec4 Color;
layout(location = 2) in vec2 UV0;
layout(location = 3) in ivec2 UV1; // 带符号的面板边长，保留奇数尺寸的半像素
layout(location = 4) in ivec2 UV2; // 圆形开关、边框风格
layout(location = 5) in vec2 UV3;  // 边框宽度、地形亮度

layout(location = 0) out vec2 terrainUv;
layout(location = 1) out vec2 point;
layout(location = 2) flat out vec4 borderColor;
layout(location = 3) flat out ivec2 shapeStyle;
layout(location = 4) flat out vec3 metrics;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    terrainUv = UV0;
    point = vec2(UV1) * 0.5;
    borderColor = Color;
    shapeStyle = UV2;
    metrics = vec3(abs(point.x) - 0.5, UV3);
}

#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#moj_import <aleeve_atlas:iso_sky.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1; // 带符号的面板边长，保留奇数尺寸的半像素
in ivec2 UV2; // x: 低 3 位为形状与边框风格、3..10 位为地形亮度；y: 2.5D 光源参数（2D 为 -1）
in vec3 Normal; // x * 31.75 为边框宽度（1/4 像素精度）

out vec2 terrainUv;
out vec2 point;
flat out vec4 borderColor;
flat out ivec3 shapeStyle;
flat out vec3 metrics;
flat out vec4 ambient;
flat out vec4 direct;
flat out vec4 shadow;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    terrainUv = UV0;
    point = vec2(UV1) * 0.5;
    borderColor = Color;
    int flags = UV2.x & 7;
    float brightness = float((UV2.x >> 3) & 255) / 255.0;
    shapeStyle = ivec3(flags & 1, flags >> 1, UV2.y);
    isoSky(max(UV2.y, 0), ambient, direct, shadow);
    metrics = vec3(abs(point.x) - 0.5, max(Normal.x * 31.75, 0.0), brightness);
}

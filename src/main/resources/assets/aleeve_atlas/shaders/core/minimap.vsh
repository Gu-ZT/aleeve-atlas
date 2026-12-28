#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#moj_import <aleeve_atlas:iso_sky.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1; // 带符号的面板边长，保留奇数尺寸的半像素
in ivec2 UV2; // x: 0..2 位为形状与风格、3..8 位为地形亮度、9..14 位为切层淡出；y: 光源参数（2D 取反）
in vec3 Normal; // x * 31.75 为边框宽度（1/4 像素精度）

out vec2 terrainUv;
out vec2 point;
flat out vec4 borderColor;
flat out ivec3 shapeStyle;
flat out vec4 metrics;
flat out vec4 ambient;
flat out vec4 direct;
flat out vec4 shadow;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    terrainUv = UV0;
    point = vec2(UV1) * 0.5;
    borderColor = Color;
    int flags = UV2.x & 7;
    float brightness = float((UV2.x >> 3) & 63) / 63.0;
    float opacity = 1.0 - float((UV2.x >> 9) & 63) / 63.0;
    shapeStyle = ivec3(flags & 1, flags >> 1, UV2.y);
    isoSky(UV2.y < 0 ? ~UV2.y : UV2.y, ambient, direct, shadow);
    metrics = vec4(abs(point.x) - 0.5, max(Normal.x * 31.75, 0.0), brightness, opacity);
}

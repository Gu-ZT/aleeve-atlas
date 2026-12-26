#version 330

#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>
#moj_import <aleeve_atlas:iso_sky.glsl>

in vec3 Position;
in vec2 UV0;
in vec4 Color;

out vec2 texCoord0;
flat out vec4 ambient;
flat out vec4 direct;
flat out vec4 shadow;
flat out vec2 layer;

void main() {
    layer = Color.ra;
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    texCoord0 = UV0;
    ivec2 bytes = ivec2(Color.gb * 255.0 + 0.5);
    isoSky((bytes.x << 8) | bytes.y, ambient, direct, shadow);
}

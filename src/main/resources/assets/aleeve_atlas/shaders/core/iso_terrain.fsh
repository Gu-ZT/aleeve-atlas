#version 330
#extension GL_ARB_separate_shader_objects : require

#include <minecraft:dynamictransforms.glsl>
#include <aleeve_atlas:iso_light.glsl>

uniform sampler2D Sampler0;
layout(location = 0) in vec2 texCoord0;
layout(location = 1) flat in vec4 ambient;
layout(location = 2) flat in vec4 direct;
layout(location = 3) flat in vec4 shadow;
layout(location = 4) flat in vec2 layer;
layout(location = 0) out vec4 fragColor;

// Integrate the projected footprint vertically. Four ray hits are stored per unit.
// Decoding precedes filtering, so edge flags, sun samples and emitter IDs are never averaged.
vec4 detailColor(float pixels) {
    if (pixels >= 4.0) return isoTerrain(Sampler0, texCoord0, ambient, direct, shadow);
    float rows = float(textureSize(Sampler0, 0).x * 4);
    float center = texCoord0.y * rows;
    float span = min(4.0, 4.0 / max(pixels, 1.0));
    float lo = center - span * 0.5;
    float hi = center + span * 0.5;
    vec4 sum = vec4(0.0);
    for (float row = floor(lo); row < hi; row += 1.0) {
        float weight = min(hi, row + 1.0) - max(lo, row);
        vec2 uv = vec2(texCoord0.x, (row + 0.5) / rows);
        sum += isoTerrainSample(Sampler0, uv, ambient, direct, shadow, span * 0.25) * weight;
    }
    sum /= span;
    vec4 sharp = isoTerrain(Sampler0, texCoord0, ambient, direct, shadow);
    sum = mix(sum, sharp, smoothstep(2.25, 4.0, pixels));
    if (sum.a > 0.0) sum.rgb /= sum.a;
    return sum;
}

// Resolve the two adjacent levels independently. All stored channels are continuous,
// coverage weighted values, never raw block identifiers or packed lighting flags.
vec4 pageTexel(ivec2 pixel, int side) {
    vec4 base = texelFetch(Sampler0, pixel, 0);
    if (base.a == 0.0) return vec4(0.0);
    vec4 a = texelFetch(Sampler0, pixel + ivec2(0,side), 0) / base.a;
    vec4 b = texelFetch(Sampler0, pixel + ivec2(0,side*2), 0) / base.a;
    float arc = clamp(shadow.w * 0.6, 0.0, 6.0);
    int i = min(int(arc), 5);
    float left = i < 4 ? a[i] : b[i-4];
    float right = i < 3 ? a[i+1] : b[i-3];
    float sun = mix(left, right, arc-float(i));
    vec3 albedo = base.rgb / base.a;
    float luma = dot(albedo,vec3(0.2126,0.7152,0.0722));
    float power = b.w * (0.16 + 0.84*b.w);
    albedo = mix(albedo,vec3(luma),ambient.w*(1.0-power));
    vec3 color = albedo * (ambient.rgb + direct.rgb * sun);
    color = mix(color, max(color, albedo * vec3(1.11,0.97,0.78)), power);
    float halo = power * (0.09 + 0.18 * (direct.w > 1.0 ? 1.0 : ambient.w / 0.55)) + 0.075 * power * power;
    float core = power * (0.10 + 0.24 * smoothstep(0.72, 1.0, power));
    color += max(vec3(0.0), 1.0 - color) * (vec3(1.0,0.79,0.52)*halo + vec3(1.0,0.89,0.75)*core);
    return vec4(color * base.a, base.a);
}

vec4 pageLevel(int level, int side, float footprint) {
    int n = side >> level;
    ivec2 origin = level == 0 ? ivec2(0) : ivec2(side,side-2*n);
    vec2 p = clamp(texCoord0*float(n)-0.5,vec2(0.0),vec2(float(n-1)));
    ivec2 pixel = origin + ivec2(p);
    ivec2 next = min(pixel+ivec2(1),origin+ivec2(n-1));
    // The subpixel footprint shrinks continuously towards the native block edges.
    vec2 f = clamp((fract(p)-0.5) / min(1.0,footprint) + 0.5,0.0,1.0);
    return mix(mix(pageTexel(pixel,side),pageTexel(ivec2(next.x,pixel.y),side),f.x),
               mix(pageTexel(ivec2(pixel.x,next.y),side),pageTexel(next,side),f.x),f.y);
}

void main() {
    float code = floor(layer.x*255.0+0.5);
    if (code <= 128.0) {
        fragColor = detailColor(code / 32.0);
    } else {
        int side = textureSize(Sampler0,0).y/3;
        int baseLevel = int(log2(256.0 / float(side)) + 0.5);
        float lod = (code-129.0) / 25.0 - 1.0;
        float relative = clamp(lod-float(baseLevel),0.0,float(4-baseLevel));
        int level = int(floor(relative));
        float f = fract(relative);
        fragColor = pageLevel(level,side,exp2(lod-float(baseLevel+level)));
        if (f > 0.00001) {
            vec4 parent = pageLevel(level+1,side,0.5*exp2(f));
            fragColor = mix(fragColor,parent,f*f*(3.0-2.0*f));
        }
        if (fragColor.a > 0.0) fragColor.rgb /= fragColor.a;
    }
    fragColor *= ColorModulator;
    fragColor.a *= layer.y;
}

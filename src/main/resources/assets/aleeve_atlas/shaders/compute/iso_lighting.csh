#version 460 core

// See IsoLightScene and IsoCinematicLighting. Each invocation owns one pixel in each plane.
layout(local_size_x = 8, local_size_y = 8) in;
layout(std430, binding = 0) readonly buffer Scene { int words[]; };
layout(binding = 1, rgba8) uniform image2D Tile;
const vec2 SUN[11] = vec2[](
    vec2(0.9659258263, 0.2588190451),
    vec2(0.8660254038, 0.5000000000),
    vec2(0.7071067812, 0.7071067812),
    vec2(0.5000000000, 0.8660254038),
    vec2(0.2588190451, 0.9659258263),
    vec2(0.0000000000, 1.0000000000),
    vec2(-0.2588190451, 0.9659258263),
    vec2(-0.5000000000, 0.8660254038),
    vec2(-0.7071067812, 0.7071067812),
    vec2(-0.8660254038, 0.5000000000),
    vec2(-0.9659258263, 0.2588190451));
const vec3 SKY[12] = vec3[](
    vec3(0.2711735443, 0.0989860707, 0.9574271078),
    vec3(-0.2711735443, -0.0989860707, 0.9574271078),
    vec3(-0.4621441721, 0.1908474893, 0.8660254038),
    vec3(0.4621441721, -0.1908474893, 0.8660254038),
    vec3(0.2735037619, -0.5846899682, 0.7637626158),
    vec3(-0.2735037619, 0.5846899682, 0.7637626158),
    vec3(0.2286910768, 0.7287206081, 0.6454972244),
    vec3(-0.2286910768, -0.7287206081, 0.6454972244),
    vec3(-0.7493599773, -0.4341193666, 0.5000000000),
    vec3(0.7493599773, 0.4341193666, 0.5000000000),
    vec3(0.9350650311, -0.2057183857, 0.2886751346),
    vec3(-0.9350650311, 0.2057183857, 0.2886751346));

struct Hit {
    int material;
    bool top;
    float depth;
    float cover;
};

vec3 albedo(Hit hit) {
    int i = hit.material + (hit.top ? 1 : 4);
    return vec3(intBitsToFloat(words[i]), intBitsToFloat(words[i + 1]), intBitsToFloat(words[i + 2]));
}

// Same local-space DDA as the CPU fallback. The sign of the height marks foliage.
float traceRay(ivec2 cell, float y, float sz, vec3 dir, float reach, bool sun, out Hit hit) {
    hit.material = 0;
    ivec3 p = ivec3(cell.x, int(floor(y)), cell.y);
    ivec3 stepDir = ivec3(sign(dir));
    vec3 inv = 1.0 / max(abs(dir), vec3(1e-25));
    if (sz >= 1.0) { p.z++; sz -= 1.0; }
    vec3 local = vec3(0.5, fract(y), sz);
    vec3 nextPlane = mix(local, 1.0 - local, greaterThan(dir, vec3(0.0))) * inv;
    float t = 0.0;
    float leaves = 0.0;
    bool fromAbove = false;
    for (int i = 0; i < 80 && t < reach; i++) {
        float end = min(reach, min(nextPlane.x, min(nextPlane.y, nextPlane.z)));
        if (p.x < 0 || p.x >= 144 || p.z < 0 || p.z >= words[0]) break;
        int col = words[49153 + p.z * 144 + p.x];
        if (col != 0 && p.y >= words[col + 1] && p.y <= words[col + 2]) {
            int m = words[col + 3 + p.y - words[col + 1]];
            if (m != 0) {
                float h = intBitsToFloat(words[m]);
                float plane = (float(p.y) + abs(h) - y) / dir.y;
                float enter = dir.y > 0.0 ? t : max(t, plane);
                float leave = dir.y > 0.0 ? min(end, plane) : end;
                if (leave > enter + 0.0001) {
                    if (!sun || h >= 0.0) {
                        hit = Hit(m, fromAbove || enter > t, enter,
                            max(0.0, intBitsToFloat(words[col]) - float(p.y) - 1.0));
                        return 0.0;
                    }
                    leaves += leave - enter;
                    if (leaves > 3.2) return 0.0;
                }
            }
        }
        t = end;
        if (t >= reach) break;
        int axis = nextPlane.x == end ? 0 : nextPlane.y == end ? 1 : 2;
        fromAbove = axis == 1 && stepDir.y < 0;
        p[axis] += stepDir[axis];
        nextPlane[axis] += inv[axis];
    }
    return exp(-1.04 * leaves);
}

void main() {
    ivec2 pixel = ivec2(gl_GlobalInvocationID.xy);
    int base = 1 + 3 * (pixel.y * 64 + pixel.x);
    int flags = words[base];
    if (flags == 0) return;
    bool cave = flags < 0;
    ivec2 cell = ivec2(pixel.x + 40, (flags & 0x7fffffff) >> 4);
    int kind = flags & 3;
    bool top = (flags & 4) != 0;
    float y = intBitsToFloat(words[base + 1]) + (top ? 0.003 : 0.0);
    float sz = top ? 0.5 : 1.003;
    Hit hit;
    uint arc0 = 0u;
    uint arc1 = 0u;
    for (int i = 0; i < (cave ? 0 : 11); i++) {
        vec3 d = vec3(SUN[i], 0.0);
        float a = traceRay(cell, y, sz, d, 40.0, true, hit);
        float b = traceRay(cell, y, sz, vec3(d.xy, -0.13), 40.0, true, hit);
        float c = traceRay(cell, y, sz, vec3(d.xy, 0.13), 40.0, true, hit);
        uint sampleValue = uint(floor(0.5 + 7.0 * a + 4.0 * (b + c)));
        if (i < 4) arc0 |= sampleValue << (4 * i);
        else arc1 |= sampleValue << (4 * (i - 4));
    }
    precise vec3 bounce = vec3(0.0);
    int bent = 8;
    int visibility = 63;
    if (kind == 3) {
        float localZ = intBitsToFloat(words[base + 2]);
        bent = 0;
        visibility = 0;
        for (int i = -1; i <= 1; i++) {
            vec3 d = vec3(float(i)*0.12, 0.76604444, -0.64278761 + float(i)*0.075);
            traceRay(cell, y, localZ, d, 8.0, false, hit);
            if (hit.material == 0) bent += 5;
            else bounce += albedo(hit);
        }
        bounce /= 3.0;
    } else if ((flags & 8) == 0) {
        float sky = 0.0;
        float openX = 0.0;
        for (int i = 0; i < 12; i++) {
            vec3 d = top ? SKY[i].xzy : SKY[i];
            traceRay(cell, y, sz, d, 8.0, false, hit);
            if (hit.material == 0) {
                if (d.y > 0.0) {
                    sky += 0.75 + 0.375 * d.y;
                    openX += d.x;
                }
            } else {
                float source = (hit.top ? 1.0 : 0.52) / (1.0 + 0.9 * hit.cover);
                bounce += albedo(hit) * (source / (1.0 + 0.035 * hit.depth * hit.depth));
            }
        }
        bounce /= 6.0;
        bent = clamp(8 + int(floor(0.5 + 2.0 * openX)), 0, 15);
        visibility = min(63, int(floor(0.5 + 63.0 * sky / 12.0)));
    }
    ivec2 lightPixel = pixel + ivec2(0, 256);
    vec4 light = imageLoad(Tile, lightPixel);
    imageStore(Tile, lightPixel, vec4(unpackUnorm4x8(arc0).rg, light.ba));
    imageStore(Tile, pixel + ivec2(0, 512), unpackUnorm4x8(arc1 | (uint(bent) << 28)));
    vec3 rgb = floor(clamp(bounce, 0.0, 1.0) * 255.0 + 0.5);
    imageStore(Tile, pixel + ivec2(0, 768), vec4(rgb, float((kind << 6) | visibility)) / 255.0);
}

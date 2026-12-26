#version 460 core
// One 16x16 group builds five levels without intermediate global reads. Each texel
// stores premultiplied albedo, coverage, seven directional light samples and emission.
layout(local_size_x=16, local_size_y=16) in;
layout(binding=0, rgba8) readonly uniform image2D Source;
layout(binding=1, rgba8) writeonly uniform image2D Pyramid;
shared vec4 colors[256];
shared vec4 east[256];
shared vec4 west[256];

float visibility(ivec2 first, ivec4 rest, int i) {
    int b = i < 4 ? first[i/2] : rest[(i-4)/2];
    return float((b >> ((i & 1)*4)) & 15) / 15.0;
}

void gather(ivec2 pos, inout vec4 rgb, inout vec4 a, inout vec4 b) {
    vec4 base = imageLoad(Source, pos);
    int edge = int(base.a * 255.0 + 0.5);
    if (edge == 0) return;
    vec4 light = imageLoad(Source, pos + ivec2(0,256));
    ivec4 codes = ivec4(light * 255.0 + 0.5);
    bool special = edge != 255 && (edge & 128) != 0;
    float ao = special ? 0.0 : float((codes.a >> 4) + (codes.a & 15)) / 90.0;
    float face = codes.b >= 128 ? 1.0 : 0.44;
    float power = float(codes.b & 15) / 15.0;
    if (special && (codes.a >> 4) == (codes.a & 15)) power = max(power, light.a);
    vec4 extra = vec4(0.0);
    if (imageSize(Source).y == 1024) extra = imageLoad(Source, pos + ivec2(0,768));
    int data = int(extra.a*255.0+0.5);
    int kind = data >> 6;
    float ink = 0.0;
    if (edge != 255) {
        float fraction = (edge & 4) != 0 ? 1.0 : 0.25 * float(bitCount(edge & 3));
        ink = fraction * float((edge & 127) >> 3) / 31.0 * (kind == 0 ? 1.0 : 0.68);
    }
    vec3 color = base.rgb * (1.0 - ink);
    float sun[7];
    if (kind != 0) {
        ivec4 arc = ivec4(imageLoad(Source, pos + ivec2(0,512)) * 255.0 + 0.5);
        for (int j=0; j<7; ++j) sun[j] = visibility(codes.rg, arc, (j*5+1)/3);
        if (kind == 3) {
            float sky = float(arc.a >> 4) / 15.0;
            color = mix(color, sqrt(extra.rgb * (1.0-sky)) + sky * vec3(0.52,0.68,0.84), 0.12);
        } else {
            float openSky = float(data & 63) / 63.0;
            color *= sqrt(0.33 + 0.67*openSky + extra.rgb * 0.96) * (1.0 - 0.68*ao);
        }
    } else {
        color *= 1.0 - ao;
        for (int j=0; j<7; ++j) {
            float slope = j==3 ? 1.0 : 1.0 / (1.0 + tan(radians(25.0*float(abs(j-3)))));
            float h = j<3 ? light.r : light.g;
            sun[j] = h>=1.0 ? 0.0 : smoothstep(h-0.03,h+0.03,slope);
        }
    }
    rgb += vec4(color,1.0);
    a += vec4(sun[0],sun[1],sun[2],sun[3])*face;
    b += vec4(sun[4]*face,sun[5]*face,sun[6]*face,power);
}

void main() {
    ivec2 xy = ivec2(gl_GlobalInvocationID.xy);
    ivec2 local = ivec2(gl_LocalInvocationID.xy);
    int idx = local.x + local.y*16;
    vec4 rgb=vec4(0.0), a=vec4(0.0), b=vec4(0.0);
    for (int i=0; i<4; ++i) gather(ivec2(xy.x, xy.y*4+i),rgb,a,b);
    colors[idx] = rgb*0.25;
    east[idx] = a*0.25;
    west[idx] = b*0.25;
    for (int level=0; level<=4; ++level) {
        barrier();
        int span = 1 << level;
        if ((local.x & (span-1)) != 0 || (local.y & (span-1)) != 0) continue;
        if (level > 0) {
            int x = idx+span/2, y = idx+span*8, z = y+span/2;
            colors[idx] = (colors[idx] + colors[x] + colors[y] + colors[z])*0.25;
            east[idx] = (east[idx] + east[x] + east[y] + east[z])*0.25;
            west[idx] = (west[idx] + west[x] + west[y] + west[z])*0.25;
        }
        ivec2 p = xy / span;
        if (level > 0) p += ivec2(64,64-128/span);
        imageStore(Pyramid,p,colors[idx]);
        imageStore(Pyramid,p+ivec2(0,64),east[idx]);
        imageStore(Pyramid,p+ivec2(0,128),west[idx]);
    }
}

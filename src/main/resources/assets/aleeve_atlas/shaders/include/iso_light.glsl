#moj_import <aleeve_atlas:iso_cinematic.glsl>

// 第一层为颜色和描边，第二层 RG 为东西遮挡仰角或日照曲线，B 为顶面(1)、色相(3)、真实方块光(4)。
// 第二层 A 默认保存左右两端的环境光遮蔽。第一层 A 除 255 外的最高位标记特殊光照，
// 此时第二层 A 的两个半字节相同表示自发光等级，不同表示染色玻璃的日照角区间。
const vec3 atlasLightColors[8] = vec3[8](
    vec3(1.00, 0.79, 0.52), vec3(1.00, 0.40, 0.27),
    vec3(1.00, 0.91, 0.39), vec3(0.55, 1.00, 0.52),
    vec3(0.45, 0.94, 1.00), vec3(0.42, 0.62, 1.00),
    vec3(0.86, 0.52, 1.00), vec3(0.86, 0.97, 1.00)
);

// 2D 和 2.5D 概览共用天光和方块光。夜间仅对未被灯光照亮的区域降饱和度。
vec3 mapSurface(vec3 albedo, float sun, float level, vec4 ambient, vec4 direct) {
    float luma = dot(albedo, vec3(0.2126, 0.7152, 0.0722));
    float power = level * (0.16 + 0.84 * level);
    albedo = mix(albedo, vec3(luma), ambient.w * (1.0 - power));
    vec3 color = albedo * (ambient.rgb + direct.rgb * sun);
    color = mix(color, max(color, albedo * vec3(1.11, 0.97, 0.78)), power);
    float night = direct.w > 1.0 ? 1.0 : ambient.w / 0.55;
    float halo = power * (0.09 + 0.18 * night) + 0.075 * power * power;
    float core = power * (0.10 + 0.24 * smoothstep(0.72, 1.0, power));
    return color + max(vec3(0.0), 1.0 - color) * (atlasLightColors[0] * halo + vec3(1.0, 0.89, 0.75) * core);
}

vec4 flatTerrain(sampler2D atlas, vec2 uv, vec4 ambient, vec4 direct) {
    vec4 base = textureLod(atlas, uv, 0.0);
    // ChunkColorizer 将 0..15 级光压入 A 的 255..135 区间，较小值仍是背景透明度。
    if (base.a <= 128.0 / 255.0) return base;
    float level = (1.0 - base.a) * (255.0 / 120.0);
    return vec4(mapSurface(base.rgb, 1.0, level, ambient, direct), 1.0);
}

// 各层必须使用同一个整数坐标，避免混合相邻方块的遮挡值或越过层间分界。
vec4 isoTerrainSample(sampler2D atlas, vec2 uv, vec4 ambient, vec4 direct, vec4 shadow, float footprint) {
    // 两张图都是纵向四倍采样；只在电影级上传额外两层。预览瓦片的第四层全零。
    ivec2 extent = textureSize(atlas, 0);
    ivec2 size = ivec2(extent.x, extent.x * 4);
    vec2 pos = uv * vec2(size);
    ivec2 pixel = clamp(ivec2(pos), ivec2(0), size - 1);
    vec4 base = texelFetch(atlas, pixel, 0);
    int edge = int(base.a * 255.0 + 0.5);
    if (edge == 0) {
        return vec4(0.0);
    }
    bool special = edge != 255 && (edge & 128) != 0;
    vec4 extra = vec4(0.0);
    if (extent.y == 4 * size.y) extra = texelFetch(atlas, pixel + ivec2(0, size.y * 3), 0);
    int data = int(extra.a * 255.0 + 0.5);
    int material = data >> 6;
    float x = fract(pos.x);
    if (edge != 255) {
        float coverage = 1.0;
        if ((edge & 4) == 0) {
            float span = max(footprint, 0.0001);
            float left = (edge & 1) != 0 ? clamp((0.25 - x) / span + 0.5, 0.0, 1.0) : 0.0;
            float right = (edge & 2) != 0 ? clamp((x - 0.75) / span + 0.5, 0.0, 1.0) : 0.0;
            coverage = left + right;
        }
        base.rgb *= 1.0 - coverage * float((edge & 127) >> 3) / 31.0 * (material == 0 ? 1.0 : 0.68);
    }

    vec4 light = texelFetch(atlas, pixel + ivec2(0, size.y), 0);
    float elevation = abs(direct.w);
    float horizon = direct.w < 0.0 ? light.g : light.r;
    // 半影向投影内部扩展得更多，避免长影末端形成深色横条。头顶完全被挡时仍然无直射光。
    float lit = smoothstep(horizon - shadow.x, min(1.0, horizon + shadow.y), elevation);
    float visible = horizon == 1.0 ? 0.0 : mix(1.0, lit, shadow.z);
    int face = int(light.b * 255.0 + 0.5);
    int code = int(light.a * 255.0 + 0.5);
    int start = code >> 4;
    int end = code & 15;
    float ao = special ? 0.0 : mix(float(start), float(end), x) / 45.0;
    float facing = face >= 128 ? 1.0 : 0.44;
    float bent = 8.0;
    if (material != 0) {
        ivec4 arc = ivec4(texelFetch(atlas, pixel + ivec2(0, size.y * 2), 0) * 255.0 + 0.5);
        visible = isoSunVisibility(light.rg, arc, shadow.w);
        bent = float(arc.a >> 4);
    }
    vec3 illumination = ambient.rgb * (1.0 - ao) + direct.rgb * (visible * facing);
    bool cave = direct.w > 1.0;
    if (cave && (material == 1 || material == 2)) {
        float open = float(data & 63) / 63.0;
        // 保留低亮度下的地形轮廓，墙边的半球遮蔽和反弹色仍来自烘焙射线。
        illumination = sqrt(ambient.rgb * ambient.rgb * (0.55 + 0.45 * open) + extra.rgb * 0.28);
        illumination *= 1.0 - 0.8 * ao;
    } else if (material == 1 || material == 2) {
        illumination = isoDiffuse(ambient, direct, visible, facing, ao, material, data, bent, extra.rgb);
    }
    float emission = special ? light.a : 0.0;
    if (special && start != end) {
        emission = 0.0;
        float lo = float(min(start, end)) / 15.0;
        float hi = float(max(start, end)) / 15.0;
        if (hi == 1.0 || (start < end) == (direct.w >= 0.0)) {
            float band = smoothstep(lo - 0.055, lo + 0.025, elevation);
            if (hi < 1.0) band *= 1.0 - smoothstep(hi - 0.025, hi + 0.055, elevation);
            vec3 glass = atlasLightColors[(face >> 4) & 7];
            illumination *= mix(vec3(1.0), glass, band * visible * direct.r);
        }
    }
    float luma = dot(base.rgb, vec3(0.2126, 0.7152, 0.0722));
    float level = max(float(face & 15) / 15.0, emission);
    float power = level * (0.16 + 0.84 * level);
    vec3 albedo = mix(base.rgb, vec3(luma), ambient.w * (1.0 - power));
    if (!cave && (material == 1 || material == 2)) {
        albedo = mix(albedo, vec3(luma), 0.16 * (1.0 - visible * facing) * (1.0 - power));
    }
    vec3 color = albedo * illumination;
    if (material == 3) {
        if (cave) {
            // 没有岩壁命中时保留水体底色，不能反射不存在的蓝天。
            color = mix(color, sqrt(extra.rgb) * ambient.rgb, 0.30 * (1.0 - bent / 15.0));
        } else {
            color = isoWater(color, extra.rgb, bent / 15.0, ambient, direct, visible);
        }
    }
    if (level > 0.0) {
        // 在颜色追踪的末端平滑过渡到中性余光，避免冷色灯外围出现橙色轮廓。
        vec3 tint = mix(vec3(0.87, 0.84, 0.77), atlasLightColors[(face >> 4) & 7],
                        smoothstep(0.33, 0.61, level));
        float night = cave ? 1.0 : ambient.w / 0.55;
        if (cave) {
            // 熔岩湖的发光面保留橙色，冷光源的余晖不染成火把色。
            if (((face >> 4) & 7) == 0) tint *= vec3(1.0, 0.84, 0.66);
            power = mix(power, level, 0.30);
        }
        // 暖光取代部分冷天光。高亮区用滤色柔和地趋近白点，避免满级光叠加过曝。
        vec3 reflected = albedo * (0.42 + 0.69 * tint);
        color = mix(color, max(color, reflected), power * (0.70 + 0.30 * night));
        // 利用已传播的亮度场形成光晕；仅光源中心额外提亮，无模糊采样、跨瓦片接缝或逐帧重烘焙。
        float halo = power * (0.09 + 0.18 * night) + power * power * 0.075;
        float core = emission * emission * (0.10 + 0.24 * smoothstep(0.72, 1.0, emission));
        color += max(vec3(0.0), 1.0 - color) * (tint * halo + mix(tint, vec3(1.0), 0.48) * core);
    }
    return vec4(color, 1.0);
}

vec4 isoTerrain(sampler2D atlas, vec2 uv, vec4 ambient, vec4 direct, vec4 shadow) {
    return isoTerrainSample(atlas, uv, ambient, direct, shadow, 0.0);
}

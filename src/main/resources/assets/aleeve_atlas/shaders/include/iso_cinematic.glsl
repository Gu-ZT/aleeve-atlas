// 对应 IsoCinematicLighting。每半字节是光弧上一个方向的日面可见比例。
float isoSunSample(ivec2 first, ivec4 rest, int i) {
    int b = i < 4 ? first[i / 2] : rest[(i - 4) / 2];
    return float((b >> ((i & 1) * 4)) & 15) / 15.0;
}

float isoSunVisibility(vec2 rg, ivec4 rest, float arc) {
    ivec2 first = ivec2(rg * 255.0 + 0.5);
    // 日面的南北方向已在体素中采样。沿日轨用二次 B 样条积分，避免经过采样角度时阴影突然变硬。
    int mid = int(arc + 0.5);
    float d = arc - float(mid);
    vec2 w = vec2(0.5 - d, 0.5 + d);
    w *= 0.5 * w;
    float a = isoSunSample(first, rest, max(0, mid - 1));
    float b = isoSunSample(first, rest, mid);
    float c = isoSunSample(first, rest, min(mid + 1, 10));
    return b + w.x * (a - b) + w.y * (c - b);
}

// 环境光只受可见半球和接触遮蔽影响。按天空开放方向调整色温，反弹光在夜间随日光一起减弱。
vec3 isoDiffuse(vec4 ambient, vec4 direct, float visible, float facing, float ao,
                int material, int data, float bent, vec3 bounce) {
    float day = 1.0 - ambient.w / 0.55;
    float sky = float(data & 63) / 63.0;
    float east = (direct.w < 0.0 ? -1.0 : 1.0) * (1.0 - abs(direct.w));
    float alignment = (bent - 8.0) * 0.125 * east;
    vec3 hemi = ambient.rgb * mix(vec3(1.0), vec3(0.93, 0.99, 1.065), day);
    hemi += direct.rgb * (0.15 * alignment);
    vec3 indirect = bounce * (0.15 + 0.44 * day) * (0.88 + 0.24 * direct.rgb);
    vec3 fill = sqrt(hemi * hemi * (0.33 + 0.67 * sky) + indirect);
    fill *= 1.0 - 0.68 * ao;
    vec3 key = direct.rgb * facing;
    if (material == 2) {
        // 叶片散射只发生在可见光照到的树冠。侧面和迎光边缘更明显，不产生夜光。
        key += vec3(0.12, 0.24, 0.045) * (1.0 - 0.55 * facing) * day
             * smoothstep(0.0, 0.3, abs(direct.w)) * (1.0 + 0.35 * alignment);
    }
    return sqrt(mix(fill * fill, (fill + key) * (fill + key), visible));
}

vec3 isoWater(vec3 color, vec3 reflected, float openSky, vec4 ambient, vec4 direct, float visible) {
    // 固定俯角下静水面的反射权重恒定，高光只随光源方向和遮挡变化。
    vec3 view = vec3(0.0, 0.76604444, 0.64278761);
    vec3 sun = normalize(vec3((direct.w < 0.0 ? -1.0 : 1.0) * (1.0 - abs(direct.w)), abs(direct.w), 0.0));
    vec3 sky = ambient.rgb * vec3(1.12, 1.25, 1.26);
    vec3 mirror = sqrt(reflected * (1.0 - openSky)) * (ambient.rgb + direct.rgb * visible);
    color = mix(color, mirror + openSky * sky, 0.17);
    float glint = pow(normalize(view + sun).y, 40.0);
    return color + max(vec3(0.0), 1.0 - color) * glint * visible * (direct.rgb + direct.rrr * 0.55);
}

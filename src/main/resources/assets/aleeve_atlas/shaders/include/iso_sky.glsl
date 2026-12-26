// 每个四边形上的太阳角度和色温一致，只在顶点阶段计算。
// ambient.w 为夜间去饱和系数，direct.w 的符号区分东西。
void isoSky(int sky, out vec4 ambient, out vec4 direct, out vec4 shadow) {
    float elevation = float(sky & 255) / 255.0;
    float day = float((sky >> 8) & 63) / 63.0;
    float warm = 1.0 - smoothstep(0.12, 0.55, elevation);
    vec3 sun = mix(vec3(0.51, 0.39, 0.22), vec3(0.63, 0.25, 0.035), warm);
    vec3 moon = vec3(0.12, 0.14, 0.19);
    ambient = vec4(mix(vec3(0.37, 0.46, 0.65), vec3(0.54, 0.63, 0.77), day), 0.55 * (1.0 - day));
    direct = vec4(mix(moon, sun, day) * smoothstep(0.0, 0.27, elevation),
                  (sky & 16384) == 0 ? elevation : -elevation);

    // 低角度时先出现宽而浅的半影。太阳升高后，远端先淡出，近端逐渐加深。
    // 仰角和遮挡角都按 tan(a)/(1+tan(a)) 编码，约 5° 到 43° 之间过渡。
    float strength = smoothstep(0.08, 0.48, elevation);
    // 电影级沿东西光弧的连续下标。日月在地平线附近共用最低一档，亮度仍随仰角衰减。
    float arc = degrees(atan(elevation, 1.0 - elevation)) / 15.0;
    shadow = vec4(mix(vec2(0.24, 0.065), vec2(0.018), strength), strength,
                  clamp(direct.w < 0.0 ? 11.0 - arc : arc - 1.0, 0.0, 10.0));
}

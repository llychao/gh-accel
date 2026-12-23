# gh-accel

一个轻量的 Android **GitHub DNS 加速**工具：通过本地 VPN 只接管 DNS 查询，对 GitHub 相关域名做 DoH 解析、IP 测速和自动择优，不改系统代理，也不接管其他网站的流量。

> 思路参考 [GitHub520](https://github.com/521xueweihan/GitHub520) 和 [FastGithub](https://github.com/dotnetcore/FastGithub)。

## 下载 

[去下载](https://github.com/llychao/gh-accel/releases)  `☞安装包大小不到100k`

## 功能

- 只拦截 DNS：本地 VPN 仅添加 `10.111.0.2/32` 路由和 DNS 服务器，其他 IP 流量直连。
- 多源解析：DoH（阿里 DNS / DNSPod / 360 DNS）+ GitHub520 hosts 订阅（含镜像）+ 手动 `IP 域名` 映射。
- 动态择优：对候选 IP 做 TCP + TLS（SNI / 证书校验）测速，按延迟排序返回最快 IP。
- 自动刷新：DNS TTL 30 秒，IP 池缓存 5 分钟；可在界面点击「刷新 IP 池」强制重测。
- 上游容错：非 GitHub 域名原样转发到上游 DNS（`223.5.5.5` / `119.29.29.29`）。
- IPv4 优先：对 GitHub 域名的 `AAAA` / `HTTPS` / `SVCB` 查询返回空，避免 IPv6 超时。
- 轻量无依赖：纯 Java + Android SDK，没有 Gradle，也没有第三方库。
- 本地配置：节点、映射、DoH、订阅均保存在本机，无遥测。

## 使用方法

1. 构建并安装 `build/GitHubAccel-v<versionName>.apk`（包名 `com.dsh.ghaccel`，Android 7.0+）。
2. 打开应用，点击「启动加速」，允许 VPN 授权（建议同时允许通知权限）。
3. 状态显示「运行中」后即可访问 GitHub。
4. 访问变慢或 IP 失效时，点击「刷新 IP 池」，重新解析、测速并自动切换。
5. 点击「设置」可修改订阅源、额外加速域名后缀、手动映射和 DoH 服务器。

## 构建

需要：

- JDK（`javac`、`java`、`keytool`，当前用 JDK 21 验证）
- Android SDK：platform `android-33` 和 build-tools 里的 `d8`
- 命令行工具：`aapt`、`zipalign`、`apksigner`

```bash
cd gh-accel
./build.sh
```

脚本默认使用 `/root/android-sdk`，可通过 `ANDROID_SDK` 环境变量覆盖；脚本期望 SDK 目录结构为：

- `$ANDROID_SDK/p33/android-13/android.jar`
- `$ANDROID_SDK/bt/android-14/lib/d8.jar`

产物：`build/GitHubAccel-v<versionName>.apk`。首次构建且仓库中没有 `ghaccel.keystore` 时，脚本会自动生成签名密钥。


## 项目结构

```
gh-accel/
├── AndroidManifest.xml
├── build.sh
├── res/
└── src/com/dsh/ghaccel/
    ├── MainActivity.java      # 主界面
    ├── SettingsActivity.java  # 设置界面
    ├── VpnDnsService.java     # 本地 VPN + DNS 转发
    ├── IpPool.java            # IP 池、订阅、TCP/TLS 测速
    ├── DohClient.java         # DoH 解析
    ├── Prefs.java             # 本地配置
    ├── NetUtils.java          # IP / DNS 报文工具
    └── LogBus.java            # 应用内日志
```

## 注意事项

- 系统「私人 DNS / 安全 DNS（DoT）」请设为“自动”或“关闭”；浏览器自带的“安全 DNS / DoH”也要关闭，否则 DNS 不会经过本应用。
- 部分应用会缓存旧 DNS，切换后需等待几秒或重开应用。
- 只解决“DNS 慢 / 被污染 / 节点慢”的问题。如果域名被 SNI 直接阻断（例如部分网络下 `raw.githubusercontent.com` 的 `185.199.x.x`），仅靠 DNS 无法绕过，需要代理或镜像；`github.com`、`api.github.com` 通常可用。
- 仅使用 IPv4；不代理 HTTP 流量本身，流量仍直连 GitHub IP。
- 本应用不会解锁被网络层直接封锁的域名，只做可用的 IP 优选。

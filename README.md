# BTV Studio

> B 站离线缓存工具箱：`.m4s` 无损转封装成 MP4，或直出 M4A / MP3；支持合集拼接成长视频、弹幕/字幕/NFO 同步导出、root 全盘扫描。

Android 11+ (minSdk 30) · Kotlin · `MediaExtractor` + `MediaMuxer` · LAME 3.100 (NDK)

---

## 这是什么

手机里存了一堆 B 站离线缓存，`Android/data/.../download/<avid>/c_<cid>/<清晰度>/` 下面躺着一个个 `video.m4s` 和 `audio.m4s`，系统相册不认、其他播放器也放不了。

本项目把它们按真实缓存结构解析出来，**不解码、不重编码**，直接把音视频样本搬进一个 MP4 容器——速度基本等于磁盘 IO 上限，画质零损失。想要纯音频就只导出音频轨；要 MP3 就走 LAME 重编码。

## 功能

| 能力 | 说明 |
| --- | --- |
| B 站缓存导出 | 解析「投稿/合集 → 分P → 清晰度」三层结构，导出 MP4 / M4A / MP3 |
| 合集拼长视频 | 勾选分P后开关一开，整个合集成一个文件（无损拼接） |
| 文件拼接 | 手动选 mp4 / m4a / mp3，多个文件按顺序拼一个 |
| M4A 转 MP3 | 单文件重编码，码率可调 |
| 字幕 | B 站字幕 json → SRT；已有 srt/ass 直接复制 |
| 弹幕 | `danmaku.xml` → ASS，滚动/顶部/底部分轨，保留颜色 |
| NFO | Kodi / Emby / Jellyfin 可识别的剧集信息 + 合集目录 txt |
| 预改名 | 导出前弹清单，每条输出都能先改名 |
| 历史记录 | 近 3 天的转换/拼接记录，点条目直接打开结果 |
| root 扫描 | 批量 `su` 读 `Android/data`，也可手动选文件 |

## 版本线

这个仓库收录了从「通用 M4S 合并器」到「B 站专用工具 BTV Studio」的完整演进。产物清单、体积与 SHA-256 见 [RELEASES.md](RELEASES.md)。

| 版本 | 代号 | 关键变化 |
| --- | --- | --- |
| M4S 合并助手 v1.0.0 | 初版 | 自动配对 m4s、MP4 转封装、可选 MP3 |
| M4S 合并助手 v1.1.0 | 长视频优化版 | 空间预检、流式 su 拷贝、进度/速度/ETA、前台服务 |
| M4S 合并助手 v1.2.0 | MP3 流水线版 | 解码线程 + 编码线程 + 有界队列，MP3 提速 1.3–1.8× |
| M4S 合并助手 v2.0.0 | B 站缓存版 | 解析真实缓存结构、合集分组、弹幕/字幕/NFO |
| M4S 合并助手 v2.0.1 | 修复版 | 补注册 `BiliActivity`（之前点了必闪退） |
| **BTV Studio v1.0.0** | 独立应用 | 新包名、合集拼长视频、文件拼接、预改名、历史记录、M4A→MP3 |
| **BTV Studio v1.0.1** | 修复版 | JNI 符号跟随包名改名（修 MP3 `nativeInit` 找不到） |

## B 站缓存结构（已在真机核对）

```
/storage/emulated/0/Android/data/tv.danmaku.bilibilihd/download/
└── 115013670932078/          # 第一层：一个投稿（合集也在这层，可能没有 entry.json）
    ├── c_31633965364/        # 第二层：一个分P（cid）
    │   ├── entry.json        # title / page_data.page / part / UP主 / 时长 / 清晰度
    │   ├── danmaku.xml       # 弹幕在这一层，不在清晰度层
    │   └── 16/               # 第三层：清晰度（16 = 360P）
    │       ├── video.m4s
    │       ├── audio.m4s
    │       └── index.json    # codecid / 宽高 / 帧率 / 大小
    └── c_31634097552/ ...
```

两条硬规则：

1. **顺序取 `entry.json` 的 `page_data.page`**，不能按文件夹名排（`c_31634360785` 与 `c_31634295890` 字典序是反的）；
2. 一个 c_ 目录可能有多档清晰度，默认取总体积最大的一档。

细节见 [docs/BILI-CACHE-STRUCTURE.md](docs/BILI-CACHE-STRUCTURE.md)。

## 实现要点

- **转封装**：`MediaExtractor` → `MediaMuxer`，纯样本搬运，不碰解码器。
- **拼接**：MP4/M4A 逐轨读样本、时间戳整体平移写进同一 muxer；开工前校验所有输入的编码/分辨率/采样率，不一致直接报错，不产出坏片。MP3 是帧序列，字节级拼接，顺带剔掉后续文件的 ID3 与 Xing 头帧。
- **B 站音画分离**：`video.m4s` / `audio.m4s` 各只有一条轨，拼接器支持「视频列表 + 音频列表」两套平行输入。
- **MP3 编码**：NDK 编译 LAME 3.100 成 `libm4slame.so`，JNI 暴露 init/encode/flush/close；解码线程 + 编码线程 + 有界队列流水线，编码线程独占 LAME 实例。
- **root 读取**：应用进程读不到 `Android/data`，统一走 `su cat` 流式拷贝到应用缓存，带进度、可取消。
- **长视频**：开工前空间预检、单轨完成即删临时文件、进度 400ms 节流 + MB/s 与 ETA、前台服务 + `PARTIAL_WAKE_LOCK`。

## 构建

```bash
export JAVA_HOME=~/jdk17              # Temurin 17
export ANDROID_HOME=~/android-sdk      # platform-34 / build-tools 34.0.0 / NDK 26.1.10909125
~/gradle/gradle-8.7/bin/gradle assembleDebug --no-daemon --console=plain
```

AGP 8.5.2 · Kotlin 1.9.24 · compileSdk 34 · minSdk 30 · debug 签名（自用分发，未上架）。

> LAME 3.100 源码不在本仓库内（第三方依赖），需自行下载放入 `app/src/main/cpp/lame/`，并注意 aarch64 下要 `#undef HAVE_XMMINTRIN_H`，否则 `init_xrpow_core_sse` 链接失败。

## 代码地图

```
app/src/main/java/com/enderstudio/btvstudio/
├── core/     M4sProbe / Pairer / Scanner / Remuxer / ConcatMuxer / AudioTranscoder
│             / Mp3Encoder / RootShell / HistoryStore / TaskRunner / FormatUtil
├── bili/     BiliCache（结构解析）/ DanmakuToAss / SubtitleTool / BiliOutputWriter
├── service/  TaskStore / ConvertService（前台服务）
└── ui/       MainActivity / BrowserActivity / TasksActivity / BiliActivity
              / ConcatActivity / HistoryActivity
app/src/main/cpp/  CMakeLists.txt + lame_jni.c
```

## 已知限制

- 导出画质 = 缓存画质。`16` 就是 360P HEVC，想要高清只能回 App 重缓存。
- 拼接要求输入参数一致；跨清晰度、跨 UP 主混拼会被拒绝（硬拼出来是花屏）。
- HEVC 的 MP4 在部分老播放器放不了，是解码器问题不是封装问题。
- SAF 选的文件会先复制进应用缓存（无损拼接要随机读），完成后自动清理。
- 弹幕 ASS 量大时文件较大（9600 条约 1MB 级），播放器需支持 ASS 定位。

## License

仅供个人备份自有缓存使用，请遵守 B 站用户协议与相关法律，不要用于传播或二次分发他人作品。

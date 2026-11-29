# 版本与产物清单

构建产物均在同一台 Linux 构建机完成（JDK 17 + AGP 8.5.2 + NDK 26.1），全部为 debug 签名（自用分发，未上架）。

> APK 二进制没有直接提交进仓库（单文件 15MB，GitHub 内容 API 不宜承载）；把它们作为 Release 资产发布的脚本见 [`scripts/publish-releases.sh`](scripts/publish-releases.sh)。下表的大小与 SHA-256 可用于校验你手上的任何一份副本。

## BTV Studio（当前主线）

| 版本 | 文件 | 大小 | SHA-256 |
| --- | --- | --- | --- |
| v1.0.1 | `BTV Studio-v1.0.1.apk` | 14.37 MB | `3529d64db43f1cbdcb2d6583c34c95242487fea3d3bdff96ea045f27d43913e5` |
| v1.0.1 | `BTV Studio-源码-v1.0.1.zip` | 1.87 MB | `1a8c012392894213c0507a879e2f953a65d5ea6d117a79e6da4e20f0e14a5599` |
| v1.0.0 | `BTV Studio-v1.0.0.apk` | 14.53 MB | `6f9a21bf467c255f7809500e8d6b45ff734f09e751fe874f62bf635f5c1b1a7b` |
| v1.0.0 | `BTV Studio-源码-v1.0.0.zip` | 1.87 MB | `e6477dcc9a7e828ec5db40c5693626fc4c397ae34414fc5ca00399a747b699fd` |

- **v1.0.1（当前）**：修 `libm4slame.so` 的 JNI 符号——包名由 `m4smerge` 改为 `btvstudio` 后 C 侧符号没跟着改，MP3 任务报 `No implementation found for nativeInit`。
- **v1.0.0（首发）**：从 M4S 合并助手拆分出来的独立应用，新增合集拼长视频、文件拼接（mp4/m4a/mp3）、M4A→MP3、预改名、3 天历史记录。

## M4S 合并助手（前身）

| 版本 | 文件 | 大小 | SHA-256 |
| --- | --- | --- | --- |
| v2.0.1 | `M4S合并助手-v2.0.1-B站缓存版修复.apk` | 14.28 MB | `2b5870f5242895bbd0a370191c5a2f0d70793b97b1f491bb1535ed614c8d779b` |
| v2.0.1 | `M4S合并助手-源码-v2.0.1.zip` | 1.85 MB | `93e3da21570813011dab09d7a455b6381ec49682da7ceb84cf8fc32f2c41988f` |
| v2.0.0 | `M4S合并助手-v2.0.0-B站缓存版.apk` | 14.28 MB | `5a65fe030b277d7632692f79446081d99d0693eab348ce37d3e90c5ec5400925` |
| v2.0.0 | `M4S合并助手-源码-v2.0.0.zip` | 1.85 MB | `4934352430af1a358dff02fab36ed16fe70b71bae1a15775445a99f1aa33b6c2` |
| v1.2.0 | `M4S合并助手-v1.2.0-MP3流水线版.apk` | 14.17 MB | `5c5270704f4bfa9e64b9d6bb3e81eaef37267368c84819019b16e046b3fe666c` |
| v1.2.0 | `M4S合并助手-源码-v1.2.0.zip` | 1.83 MB | `2569db224d80728c64f4e069a94841e5b54246052306b7dff92521496faaed96` |
| v1.1.0 | `M4S合并助手-v1.1.0-长视频优化版.apk` | 14.27 MB | `9aed1adb442df9e33f363309250728b0b97a698496b28994ce31f1671cf835cf` |
| v1.1.0 | `M4S合并助手-源码-v1.1.0.zip` | 1.83 MB | `75c6670a17d5746b7c8caa81db1406cb6518c5a0029836e8e8559f7b7e338be0` |

## 各版关键改动

### v2.0.1 —— 补注册 Activity
`BiliActivity` 写完了却没在 `AndroidManifest.xml` 里声明，点「B 站缓存导出」必现 `ActivityNotFoundException` 闪退。补上后发布前用 `aapt2 dump xmltree` 校验。

### v2.0.0 —— B 站专用模式
按真实缓存结构解析三层目录；顺序用 `page_data.page`；同 avid 下多个 `c_` 目录合并成一个合集；同步输出 SRT / ASS / NFO / 合集目录.txt。

### v1.2.0 —— MP3 流水线
原来解一帧编一帧串行跑，改成「解码线程 + 编码线程 + 有界队列（`ArrayBlockingQueue(8)` + 8×8192 帧缓冲池背压）」，编码线程独占 LAME。收益约 1.3–1.8×；单一 MP4 转封装没有收益（muxer 本身单线程）。

### v1.1.0 —— 长视频优化
140 分钟的缓存文件暴露三个真问题：root 拷贝要双份空间、`find` 逐文件 stat 慢、进度刷新拖 UI。对应：开工前空间预检、批量 su 扫描（每 40 文件一次）、`su cat` 流式拷贝且可取消、进度 400ms 节流 + MB/s + ETA、单轨完成即删临时文件、前台服务 + `PARTIAL_WAKE_LOCK`。

### v1.0.0 —— 初版
`MediaExtractor + MediaMuxer` 无损转封装；MP3 用 NDK 编 LAME 3.100（ffmpeg-kit 已从 Maven Central 下架，不可用）。

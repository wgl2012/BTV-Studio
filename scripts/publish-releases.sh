#!/usr/bin/env bash
# 把本地构建产物发布成 GitHub Release（APK 大文件不适合走内容 API，用 Release 资产最合适）
#
# 用法：
#   1. gh auth login                 # 需要 repo + write:packages 权限
#   2. ./scripts/publish-releases.sh  ~/Downloads/btv-artifacts
#
# 目录结构（文件名必须完全一致，脚本按名字匹配）：
#   BTV Studio-v1.0.1.apk
#   BTV Studio-源码-v1.0.1.zip
#   M4S合并助手-v2.0.1-B站缓存版修复.apk
#   ...
set -euo pipefail

DIR="${1:-}"
REPO="${REPO:-wgl2012/BTV-Studio}"

if [[ -z "$DIR" || ! -d "$DIR" ]]; then
  echo "用法：$0 <产物目录>" >&2
  exit 1
fi

publish() {
  local tag="$1" title="$2" notes="$3"; shift 3
  echo "==> $tag"
  gh release create "$tag" --repo "$REPO" --title "$title" --notes "$notes" "$@"
}

for f in "$DIR"/*.apk "$DIR"/*.zip; do
  [[ -e "$f" ]] || continue
done

# BTV Studio v1.0.1
publish "btv-studio-v1.0.1" "BTV Studio v1.0.1" \
  "修 JNI 符号：包名改为 btvstudio 后 libm4slame.so 找不到 nativeInit，MP3 任务必失败。" \
  "$DIR/BTV Studio-v1.0.1.apk" "$DIR/BTV Studio-源码-v1.0.1.zip"

# BTV Studio v1.0.0
publish "btv-studio-v1.0.0" "BTV Studio v1.0.0" \
  "从 M4S 合并助手拆分的独立应用：合集拼长视频、文件拼接、预改名、3 天历史记录、M4A→MP3。" \
  "$DIR/BTV Studio-v1.0.0.apk" "$DIR/BTV Studio-源码-v1.0.0.zip"

# M4S 合并助手 v2.0.1
publish "m4s-merger-v2.0.1" "M4S 合并助手 v2.0.1" \
  "补注册 BiliActivity（此前点「B 站缓存导出」必闪退）。" \
  "$DIR/M4S合并助手-v2.0.1-B站缓存版修复.apk" "$DIR/M4S合并助手-源码-v2.0.1.zip"

# M4S 合并助手 v2.0.0
publish "m4s-merger-v2.0.0" "M4S 合并助手 v2.0.0" \
  "新增 B 站缓存专用模式：真实三层结构解析、合集分组、弹幕 ASS / 字幕 SRT / NFO。" \
  "$DIR/M4S合并助手-v2.0.0-B站缓存版.apk" "$DIR/M4S合并助手-源码-v2.0.0.zip"

# M4S 合并助手 v1.2.0
publish "m4s-merger-v1.2.0" "M4S 合并助手 v1.2.0" \
  "MP3 改为解码线程 + 编码线程 + 有界队列流水线，提速 1.3–1.8×。" \
  "$DIR/M4S合并助手-v1.2.0-MP3流水线版.apk" "$DIR/M4S合并助手-源码-v1.2.0.zip"

# M4S 合并助手 v1.1.0
publish "m4s-merger-v1.1.0" "M4S 合并助手 v1.1.0" \
  "长视频优化：空间预检、批量 su 扫描、流式拷贝、进度/速度/ETA、前台服务。" \
  "$DIR/M4S合并助手-v1.1.0-长视频优化版.apk" "$DIR/M4S合并助手-源码-v1.1.0.zip"

echo "全部发布完成：https://github.com/$REPO/releases"

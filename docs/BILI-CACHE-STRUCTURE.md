# B 站离线缓存结构（真机核对）

以下结构来自 `tv.danmaku.bilibilihd`（B 站 HD 版）；普通版 `tv.danmaku.bili` 同构，只是根目录名不同。

## 目录树

```
/storage/emulated/0/Android/data/tv.danmaku.bilibilihd/download/
└── 115013670932078/            # L1：一个投稿（avid），合集也是这一层，且可能没有 entry.json
    └── c_31633965364/          # L2：一个分 P（cid）
        ├── entry.json          # 标题 / page / part / UP主 / 时长 / 清晰度
        ├── danmaku.xml         # 弹幕（在这一层，不在清晰度层）
        └── 16/                 # L3：清晰度目录（16 = 360P）
            ├── video.m4s
            ├── audio.m4s
            └── index.json      # DASH 元数据
```

实例（同一合集 5 个分 P）：`c_31633965364`、`c_31634097552`、`c_31634230211`、`c_31634360785`、`c_31634295890`。

## entry.json 关键字段

```json
{
  "title": "【42小时完结】一口气看完！…大合集…",
  "total_time_milli": 33150566,
  "video_quality": 16,
  "quality_pithy_description": "360P",
  "avid": 115013670932078,
  "bvid": "BV1vYtQzfERA",
  "owner_name": "虾推漫画丨",
  "danmaku_count": 9600,
  "seasion_id": 0,
  "page_data": { "cid": 31633965364, "page": 1, "part": "【1-100】" }
}
```

- `page_data.page` 是**唯一可信的分 P 顺序**。
- `title` 是稿件标题（整个合集共用），`part` 才是单 P 标题。
- `seasion_id = 0` 表示不是番剧/课程，没有 `ugc_season` 字段。

## index.json 关键字段

```json
{
  "video": [{ "codecid": 12, "width": 640, "height": 360, "frame_rate": "30.000", "size": 579755246, "bandwidth": 139889 }],
  "audio": [{ "id": 30216, "size": 274155871, "bandwidth": 66140 }]
}
```

- `codecid`：7 = H.264，12 = HEVC，13 = AV1。
- 上面这组就是 640×360 / HEVC / 64k 音质，对应 entry 里的 `16`。

## 排序坑（必须避开）

`c_31634360785` 与 `c_31634295890` 的字典序与真实顺序相反——按文件名排会把 P4 和 P5 弄反。一律：

```kotlin
eps.sortedWith(compareBy({ it.page }, { it.cid.toLongOrNull() ?: 0L }))
```

## 一个 c_ 目录下多档清晰度

`c_xxx/` 下可能有 `16/`、`32/`、`80/` 等多个子目录（对应缓存时选的那档）。处理方式：按目录总体积最大的一档取，等价于用户真实缓存的那档。

## 读取限制

`Android/data/` 下其他应用目录在 Android 11+ 对普通应用不可见（就算拿到 `MANAGE_EXTERNAL_STORAGE` 也不行）。所以全部读取走 root：

1. 批量 `su` 枚举文件（每 40 文件一批，避免 fork 爆炸）；
2. `su cat` 流式拷贝到应用缓存，带进度、可取消；
3. 识别 m4s 轨道时只读头部（`M4sProbe` 解析 box，6MB 上限），与文件时长无关。

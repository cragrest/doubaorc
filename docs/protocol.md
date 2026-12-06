# 协议

手机与云端之间只有一条公共 ntfy 通道。下行 topic 是通道里给的那个 topic，上行是同一个 topic 加一个 `r`。两边都只做出站连接，谁都不监听端口。

## 信封

每条消息是一个 JSON 信封，业务数据放 `data`：

```json
{
  "v": 2,
  "kind": "task",
  "id": "t1a2b3c4d5e",
  "seq": 0,
  "data": "<base64(业务 JSON)>",
  "sig": "<HMAC-SHA256 前 32 位 hex>"
}
```

签名算的是 `kind:id:seq:data` 这串拼接文本，不是 JSON 原文。JSON 在各语言里的字段顺序和空格不保证一致，直接签原文会让 python 端和 Kotlin 端对不上；签 `data` 的 base64 逐字节可比。

`v:1` 只签 `data`，接收端仍然兼容，方便老客户端过渡。

签名只防伪造，不加密。公共 topic 上的内容是明文可读的，别往里塞密码。

## 消息类型

| kind | 方向 | 用途 |
|---|---|---|
| `task` | 云 → 机 | 下发任务 |
| `ack` | 机 → 云 | 签收或拒收，带 `accepted` 与 `reason` |
| `batch` | 机 → 云 | 批量回传步骤结果 |
| `task_done` | 机 → 云 | 任务结束，带 `ok` 与 `failed_step` |
| `ping` / `pong` | 双向 | 连通性检查，回执里带 `device_id` 与 `a11y` |
| `takeover` | 机 → 云 | 停在敏感一步，把屏幕交给人，带 `reason` / `step_index` |
| `resume` | 双向 | 人做完了，从 `cursor` 续上；云发的是授权，机发的是已完成 |

## 任务字段

```json
{
  "task_id": "t1a2b3c4d5e",
  "goal": "打开设置搜蓝牙",
  "steps": [{ "action": "ui_dump", "args": {} }],
  "created_ms": 1766000000000,
  "ttl": 300,
  "device_id": "android-e95d8276",
  "allow_sensitive": false
}
```

`device_id` 不匹配直接拒收；`created_ms + ttl` 早于当前时间的任务也拒收。同一个 `task_id` 重发不会执行两遍。

一分钟最多接受 12 个任务，超出的回拒收。

## 动作表

| action | 参数 | 说明 |
|---|---|---|
| `tap` | `{x, y, space?}` | 点坐标。`space: "px"`（默认）是屏幕像素，`norm` 是 0–1000 相对值 |
| `tap_node` | `{index}` | 点上一次 `ui_dump` 里第 `index` 个节点的中心，不经过坐标换算 |
| `swipe` | `{x1, y1, x2, y2, ms?}` | 滑动 |
| `key` | `{code}` | 仅 `KEYCODE_BACK`、`HOME`、`APP_SWITCH`、`NOTIFICATION` |
| `input_text` | `{text}` | 输入文字，setText 优先，失败退剪贴板粘贴 |
| `tap_text` | `{text, index?}` | 按可见文字点 |
| `tap_id` | `{resource_id}` | 按控件 id 点，字段名是 `resource_id` |
| `ui_dump` | `{filter?, limit?}` | 读界面控件树。`filter:"clickable"` 只回可点节点，`limit` 截断数量 |
| `wait_until` | `{text?, id?, timeout_ms?}` | 等界面到位，兼作最终状态断言 |
| `wait` | `{ms}` | 盲等，能不用就不用 |
| `open_app` | `{package}` | 按包名启动 |
| `open_url` | `{url}` | 打开链接 |
| `screenshot` | `{quality?, scale?}` | 截图，base64 走分片。`quality` 30–95，`scale` 0.2–1 |
| `noop` | `{}` | 空操作，用于保持任务时序 |
| `diag` | `{}` | 诊断：连接状态、重连次数、最后错误、无障碍是否在位 |

参数在 `A11yExecutor` 里逐项校验，缺字段直接判该步失败并说明缺哪个，不会带着半个参数去执行。

定位优先级是 `tap_id` 大于 `tap_text` 大于 `tap_node` 大于坐标。用坐标时取 `ui_dump` 返回的 `center`；如果是按截图比例估的，必须写 `space: "norm"`，否则会被当成像素坐标而点飞（超出屏幕时执行器会直接报错并回传真实分辨率）。

`tap_node` 依赖最近一次 `ui_dump`：没读过屏就调用会失败，读过之后界面已经变了也会点到旧位置，所以它适合"刚看完就点"，不要隔几步再用。

## 步骤返回

```json
{
  "index": 2,
  "step_id": "s2",
  "ok": true,
  "duration_ms": 291,
  "detail": {
    "nodes": [
      {"i": 0, "class": "SearchView", "text": "", "desc": "搜索",
       "id": "search_view", "clickable": false,
       "bounds": [0, 329, 720, 441], "center": [360, 385]}
    ],
    "count": 36,
    "shown": 13,
    "truncated": true
  }
}
```

`count` 是真实总数，`shown` 是这次真的传回来的数量。节点按字符预算裁切，保证整条不超通道单条上限。失败时额外带 `snapshot`，内含当前屏幕前 8 个控件，用来让云端重新决策。

## 分片

ntfy 单条正文上限 4096 字节。信封本身也要占位置，所以正文预算压到 3800，留给签名和字段。

超出的回执按 `part` / `total` 切片发送，接收端按顺序拼回。缺任何一片就等于没收到：`ntfy_client.py` 会把不完整的回执报成失败，而不是拿半截数据去猜。

## 加密

v3 起 `data` 是密文：AES-256-CTR（IV = 8 字节随机数 + 8 字节计数器），`sig` 仍然是对整段 `data` 的 HMAC-SHA256 前 32 位十六进制。

- 密钥 = `SHA-256(通道 key)`，两端各算一遍，不额外交换任何东西。
- 通道服务方只看到 base64 密文，看不到动作、截图或文字。
- v1/v2 的明文消息仍然能解（兼容旧客户端），但本端只发 v3。
- 为什么不用 GCM：命令行那一端要求零第三方依赖，而 Python 标准库没有 AES。CTR 只需要分组加密本身，两端共用同一套字节格式；完整性由外层 HMAC 覆盖，不存在"只加密不验签"的空档。

## 多端点

协议不变，换的是运营方。同一组 `topic` 与 `key` 在任意 ntfy 实例上都成立，所以断线或额度用尽时只要换 base url：

| 用途 | 地址 |
|---|---|
| 默认 | `ntfy.sh` |
| 备用 | `ntfy.envs.net`、`ntfy.tedomum.fr`、`notify.utilibre.org`、`ntfy.mzte.de` |

"换一条"会在这几台之间轮转，生成的通道行依旧是 `host/topic#key`。用户手动粘贴的地址不受这个列表限制：自建实例、内网穿透的公网域名、带端口的都认，只要提供同一套 ntfy 接口。

手机端「设置 → 连接与通道 → 自动换线路」默认开着：订阅时连不上就换下一台，回执发不出去也换下一台；关掉后只走用户填的那一台。命令行默认同样按顺序试，`--no-route` 可以关掉。

端点之间不做消息合并，同一 `task_id` 在两端重复出现时手机只执行一次。

失败的端点会被记下来（429、5xx、连不上），十分钟内排到队尾；ntfy 新版会在发布响应里带 `RateLimit` 头，剩余为 0 时也直接换线，不等下一条 429。

## 安全闸

手机端默认只接受"绑定时那条通道"发来的任务：topic 与绑定时记录的不一致，直接回一条 `ok:false`，不执行。

绑定发生在第一次连上时（也可以在设置 → 安全里手动重绑）。设置里可以关掉这条限制，关掉后任何拿到通道行的人都能发指令。

## 画质

`{"action":"screenshot"}` 不带参数时使用设置里的画质（默认 85 / 100%）。设置 → 连接与通道 → 高级里有四档清晰度与三档尺寸；截图格式优先 WebP（Android 11+），同画质比 JPEG 小三成左右。

## 场景

`scene` 子命令把跑通的操作存成文件（`~/.doubao-rc/scenes/<名字>.json`），下次直接重放：

```bash
python3 sandbox/ntfy_client.py "<channel>" scene save --name 打开蓝牙 \
    --goal "打开蓝牙" --steps '<步骤数组>' --success "蓝牙开关为开" --notes "设置首页慢"
python3 sandbox/ntfy_client.py "<channel>" scene list
python3 sandbox/ntfy_client.py "<channel>" scene run --name 打开蓝牙
```

存的是可执行步骤，不是描述；失败过的坎写进 `notes`，下次先避开。

## 客户端命令

仓库里的 `sandbox/ntfy_client.py` 只用 Python 标准库，不走 pip：

```bash
python3 sandbox/ntfy_client.py "<channel>" doctor                  # 体检
python3 sandbox/ntfy_client.py "<channel>" send "目标" '<steps>'    # 只发，打印 task_id
python3 sandbox/ntfy_client.py "<channel>" run  "目标" '<steps>'    # 发并等到结果
python3 sandbox/ntfy_client.py "<channel>" listen --timeout 90     # 只收结果
python3 sandbox/ntfy_client.py "<channel>" qr --out channel-qr.png # 把通道画成二维码
```

`run` 会先等 `ack`，等不到按 `--retries` 重发；拿到签收后再等 `task_done`。`--device` 用来限制只让某台手机执行。

## 接管与敏感输入

细节见 [takeover.md](takeover.md)，这里只定线格式。

`takeover` 带上「停在哪一步」与「为什么停」，云端据此决定要不要等：

```json
{ "task_id": "t1a2b3c4d5e", "step_index": 3, "reason": "payment_password",
  "pkg": "com.eg.android.AlipayGphone", "waited_ms": 0 }
```

`reason` 取值：`password`、`payment`、`otp`、`amount`、`cloud_flag`。

接管期间手机端 `takenOver=true`，一律拒收新任务并回报 `busy`；恢复用：

```json
{ "task_id": "t1a2b3c4d5e", "cursor": 4, "choice": "filled" }
```

`choice` 取值 `filled`（人填了）、`skipped`（跳过这一步）、`aborted_timeout`（超时放弃）。

敏感值不进通道。需要托管时用命名变量：

```json
{ "action": "input_text", "args": { "text": "{{secret:支付密码}}" } }
```

执行器在写入前替换，值只存在本机加密存储里；所有回传内容里该字段一律 `***`。

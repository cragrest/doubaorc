# 豆包远控 · Doubao RC

> [!IMPORTANT]
> **这不是豆包（Doubao）官方产品。** 本项目与字节跳动、豆包团队没有任何关系，未获其授权、背书或认可。“豆包”“豆包办公”等名称仅用于说明本工具**服务对象**——它是一台等着被豆包办公任务模式调用的执行器，不是一个独立 AI 助手。
>
> 本项目不含任何逆向、抓包、私有接口调用。它只做一件事：**把你在自己设备上主动发起的指令，用自己的通道，落到自己手机的界面上。**

<p align="center">
  <img src="https://aka.doubaocdn.com/s/8JkUP2dNUi" width="120" alt="Doubao RC icon">
</p>

<p align="center">
  <img src="https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white" alt="Platform">
  <img src="https://img.shields.io/badge/language-Kotlin-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin">
  <img src="https://img.shields.io/badge/minSdk-26-blue" alt="minSdk">
  <img src="https://img.shields.io/badge/version-0.1.0-4C6FFF" alt="Version">
  <img src="https://img.shields.io/badge/license-MIT-green" alt="License">
  <img src="https://img.shields.io/badge/PRs-welcome-brightgreen" alt="PRs welcome">
</p>

<p align="center">
  让豆包办公的任务模式，直接点、滑、输入你的手机。<br>
  不用电脑、不用 ADB、不用开端口，两端只做出站连接。
</p>

---

## 目录

- [它是什么](#它是什么)
- [它不是什么](#它不是什么)
- [工作原理](#工作原理)
- [功能](#功能)
- [快速开始](#快速开始)
- [协议](#协议)
- [动作表](#动作表)
- [安全模型](#安全模型)
- [常见问题](#常见问题)
- [已知限制](#已知限制)
- [Roadmap](#roadmap)
- [从源码构建](#从源码构建)
- [仓库结构](#仓库结构)
- [贡献](#贡献)
- [License](#license)

---

## 它是什么

一台**手机侧的执行器**。

你在豆包办公的任务模式里说“帮我打开设置里的蓝牙”，云端 AI 读屏、判断、规划，然后把动作发下来；
这个 App 收到动作，用无障碍服务真的去点、去滑、去输入。

分工是硬边界：

| 谁 | 负责 |
|---|---|
| 云端的 AI | 看、想、决定下一步做什么 |
| 这个 App | 只负责动手，不做任何判断 |
| 你 | 决定开不开、什么时候停 |

## 它不是什么

- **不是独立 AI 助手**。它没有模型，不会自己想事情。拔掉通道，它就是一个安静的开关。
- **不是远程控制别人手机的工具**。任务必须带 `device_id`，只认本机；通道数据在你手里。
- **不提供 shell**。无障碍通道拿不到 shell 权限，这条路走 ADB 或 Shizuku，不在本项目范围。
- **不上架应用商店**。这是给自己手机用的工具，需要手动开启无障碍，商店审核也过不了。

## 工作原理

```mermaid
flowchart LR
    subgraph cloud["云端沙盒"]
        A["AI 决策<br/>读屏 → 规划 → 下一步"]
        C["ntfy_client.py"]
        A --> C
    end

    subgraph relay["公共通道 ntfy.sh"]
        T["topic 下行任务"]
        R["topic+r 上行回执"]
    end

    subgraph phone["你的手机"]
        S["豆包远控 前台服务"]
        X["无障碍执行器"]
        S --> X
        X -->|"点 / 滑 / 输入 / 读屏"| UI["当前应用界面"]
    end

    C -->|task| T --> S
    S -->|ack / batch / task_done| R --> C
```

关键设计取舍：

- **两端出站**。手机在 NAT 后面没有入站地址，云端沙盒也没有公网端口。让双方都当客户端，在公共 pub-sub 通道上碰头，绕开这个死结，也不用一台电脑做中转。
- **整包下发 + 幂等**。一条任务带全部步骤和 `task_id`，重发同一 `task_id` 不会执行两遍。
- **可观测优先**。每步都回结果，失败时附当前屏幕快照。宁可多花一条消息，也不让对面盲猜。

## 功能

| 能力 | 说明 |
|---|---|
| 🖐 点击 / 滑动 / 输入 | 坐标、文字、控件 id 三种定位方式 |
| 👀 读屏 | 返回控件树：文字、描述、id、是否可点、边界、中心点 |
| ⏳ 等界面到位 | `wait_until` 轮询直到目标出现，同时充当“这步成没成”的断言 |
| 📱 切 App / 开链接 | 按包名启动、按 URL 打开 |
| 🔒 敏感 App 守门 | 银行、支付、密码管理器默认拒绝触碰，需显式放行 |
| ✅ 签收与回执 | 区分“没送到 / 拒收 / 执行了但结果丢了”三种失败 |
| ⏱ 过期拒收 | 任务带 TTL，翻旧消息重放不生效 |
| 🎯 设备绑定 | 任务带 `device_id`，只认本机 |
| 📊 进度可见 | 第 3/5 步 · 正在点击，界面与通知同步 |

## 快速开始

### 1. 装 APK

从 [Releases](../../releases) 下载最新 `doubao-remote-x.y.z.apk`，直接安装。若 Releases 里还没有附件，也可以按文末[从源码构建](#从源码构建)自行打包。

> [!NOTE]
> 每换一次包名都是新的应用，无法覆盖升级。升级前请在旧版本里先关掉服务，装完重新开一次无障碍权限。

首次打开会要求你选执行模式，选「免 Root」就能用。

### 2. 开无障碍

系统设置 → 无障碍 → 已安装的服务 → **豆包远控** → 开启。
国产 ROM 还需要顺手做三件事，否则它会被系统悄悄关掉：

- 关闭电池优化（设置里「电池优化」那行点「去设置」）
- 允许后台运行 / 自启动
- 最近任务里把它锁住

### 3. 生成通道

App 里 设置 → 连接通道 → **生成新通道**，会得到一行：

```
ntfy.sh/rc3f8a2b1c9d4e5f#<key>
```

点它复制，把这行交给云端的 AI。

### 4. 在豆包里下指令

在豆包办公的任务模式里，把通道数据交给它，然后正常说话：

> “帮我打开设置，搜一下蓝牙。”

它会自己读屏、决定点哪里，手机上你能看到每一步在干什么。

> [!TIP]
> 建议用 `run` 而不是 `send`。`run` 会等签收、收结果，能把“没送到”“被拒收”“执行失败”分开告诉你是哪一段断了。

## 协议

所有消息是一个 JSON 信封，业务数据放 `data`（base64）：

```json
{
  "v": 2,
  "kind": "task",
  "id": "t1a2b3c4d5e",
  "seq": 0,
  "data": "<base64(business json)>",
  "sig": "<HMAC-SHA256 前 32 位 hex>"
}
```

- 签名覆盖 `kind:id:seq:data`，**不签 JSON 文本本身**——跨语言序列化差异（空格、字段顺序）会让签名对不上
- `v:1` 只签 `data`，接收端兼容，便于老客户端过渡
- **签名只防伪造，不加密**。公共 topic 上内容是明文可读的，别往里塞密码

### 消息类型

| kind | 方向 | 用途 |
|---|---|---|
| `task` | 云 → 机 | 下发任务 |
| `ack` | 机 → 云 | 签收或拒收（`accepted` / `reason`） |
| `batch` | 机 → 云 | 批量回传步骤结果 |
| `task_done` | 机 → 云 | 任务结束（`ok` / `failed_step`） |
| `ping` / `pong` | 双向 | 连通性检查 |

### 任务字段

```json
{
  "task_id": "t...",
  "goal": "打开设置搜蓝牙",
  "steps": [ ... ],
  "created_ms": 1766000000000,
  "ttl": 300,
  "device_id": "android-e95d8276",
  "allow_sensitive": false
}
```

## 动作表

| action | 参数 | 说明 |
|---|---|---|
| `tap` | `{x, y}` | 点坐标。用节点返回的 `center` 最稳 |
| `tap_text` | `{text, index?}` | 按可见文字点 |
| `tap_id` | `{resource_id}` | 按控件 id 点。**字段名是 `resource_id`** |
| `swipe` | `{x1,y1,x2,y2,ms?}` | 滑动 |
| `input_text` | `{text}` | 输入文字，setText 优先，失败退剪贴板粘贴 |
| `key` | `{code}` | 仅 BACK / HOME / APP_SWITCH / NOTIFICATION |
| `ui_dump` | `{}` | 读当前界面控件树 |
| `wait_until` | `{text?, id?, timeout_ms?}` | 等界面到位，兼作最终状态断言 |
| `wait` | `{ms}` | 盲等，能不用就不用 |
| `open_app` | `{package}` | 按包名启动 |
| `open_url` | `{url}` | 打开链接 |
| `screenshot` | `{}` | 截图（受通道体积限制，见[已知限制](#已知限制)） |
| `diag` | `{}` | 诊断：连接、重连次数、最后错误、无障碍在位 |

**返回结构**：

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

`count` 是真实总数，`shown` 是这次真的传回来的数量。单个结果的节点按字符预算裁切，保证整条不超通道单条上限。失败时额外带 `snapshot`（当前屏幕前 8 个控件）。

## 安全模型

公网明文通道，安全靠四层：

1. **HMAC 签名**（v2 覆盖 kind/id/seq）：猜到 topic 也发不进有效指令；回执不能被搬到别的任务上冒充
2. **TTL**：过期任务拒收，防重放
3. **device_id 绑定**：只执行发给本机的任务
4. **敏感 App 守门**：银行、支付、密码管理器在前台时，触碰类动作默认拒绝，需 `allow_sensitive: true`

> [!WARNING]
> 仍然存在的风险，必须知道：
> - **topic + key 同时泄露 = 控制权泄露**。`key` 是唯一凭据，别贴到公开地方
> - **内容不加密**。读屏会把界面文字回传，公共通道上这些是明文
> - ntfy.sh 是单台 droplet、尽力而为，没有 SLA

## 常见问题

<details>
<summary><b>一直没回执，是手机没收到吗？</b></summary>

先跑一次 `poll` 复查，不要只信长连接的首次读。长连接在重连窗口里可能“空手而归”，但历史消息还在服务端。客户端 `doctor` 子命令会一次性检查：通道可达 / 手机在线 / 无障碍在位。

</details>

<details>
<summary><b>提示“设备不匹配”</b></summary>

任务里的 `device_id` 和手机显示的设备 ID 不一致。要么改成一致，要么把任务里的 `device_id` 去掉（不推荐，等于放弃这道门）。

</details>

<details>
<summary><b>提示“无障碍服务未开启”</b></summary>

不是没开过，而是被系统关了。常见触发器：电池优化、应用级省电规则、最近任务被清、系统更新后权限自动重置。回设置里重新开一次，并把 App 加进省电白名单。

</details>

<details>
<summary><b>读到的控件不全，我要的按钮不在里面</b></summary>

节点按字符预算裁切，优先保留界面顺序靠前的控件。对策：先用 `tap_text` 或滚动把目标滚进可视区，再 `ui_dump`。

</details>

<details>
<summary><b>为什么提示“前台是敏感 App，默认不执行”</b></summary>

这是故意的。银行、支付、密码管理器里的一次误点可能真的扣钱或泄露凭据。确认要动，就在任务里加 `"allow_sensitive": true`。

</details>

<details>
<summary><b>能不能不用无障碍，用 root 直接注入？</b></summary>

可以，但那要另做一套：绕开无障碍意味着自己处理焦点、输入法、控件树，工作量大得多。当前版本优先把无障碍这条路做扎实。

</details>

## 已知限制

- **截图未分片**：一张 JPEG 的 base64 远超通道单条上限，目前会被降级丢弃。要落地得做分片 + 校验 + 重组
- **单结果节点上限**：一屏 36 个节点通常传回 13 个，按字符预算裁切
- **公共通道配额**：无账号 ntfy 约 250 条/天。一条任务约 3–5 条消息，够 50–70 次“读屏 + 点击”循环
- **不支持 shell**
- **单实例**：一个通道对应一台手机

## Roadmap

- [ ] 截图分片传输与重组
- [ ] Root / Shizuku 副屏执行（AI 在主屏之外的显示里操作，用户不受打扰）
- [ ] 悬浮进度条（当前进度在通知里，悬浮条还在设计）
- [ ] 任务录制与回放
- [ ] 多设备路由（一个通道下挂多台手机，按 device_id 分发）

## 从源码构建

需要 JDK 17、Android SDK 35、Gradle 8.9。

```bash
git clone https://github.com/cragrest/doubaorc.git
cd doubaorc

# 签名信息放 local.properties（已被 .gitignore 忽略）
cat >> local.properties <<'EOF'
RELEASE_STORE_FILE=release.keystore
RELEASE_STORE_PASSWORD=***
RELEASE_KEY_ALIAS=doubaorc
RELEASE_KEY_PASSWORD=***
EOF

./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

没有签名证书也能编 debug 版直接装：

```bash
./gradlew assembleDebug
```

## 仓库结构

```
doubaorc/
├── app/src/main/
│   ├── java/com/windrest/doubaorc/
│   │   ├── MainActivity.kt      # 引导 / 主页 / 设置 三屏
│   │   ├── BridgeService.kt     # 前台服务、通道收发、任务调度
│   │   ├── A11yService.kt       # 无障碍服务入口
│   │   ├── A11yExecutor.kt      # 动作实现与参数校验
│   │   ├── NtfyCodec.kt         # 信封编解码与签名
│   │   ├── Config.kt            # 配置存储
│   │   └── BootReceiver.kt      # 开机自启
│   ├── res/                     # 图标与文案
│   └── AndroidManifest.xml
├── LICENSE
└── README.md
```

## 贡献

Issue 和 PR 都欢迎。提交前请确认：

- 不引入对第三方服务的依赖（这条是硬约束，本项目存在的意义就是“不用电脑、不用云服务商”）
- 新增动作要有参数校验和失败快照
- 涉及隐私的改动要在 PR 描述里说明风险

## License

[MIT](LICENSE) © 2026 cragrest

---

<p align="center">
  <sub>本项目仅供个人在自己的设备上使用。请遵守你所在地的法律法规与所使用平台的服务条款。</sub>
</p>

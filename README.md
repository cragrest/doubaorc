# 豆包远控 · Doubao RC

<p align="center">
  <img src=".github/assets/icon.png" width="128" alt="Doubao RC">
</p>

<p align="center">
  让 AI 点、滑、输入你的手机。<br>
  不用电脑，不用 ADB，两端只做出站连接。
</p>

<p align="center">
  <img src="https://img.shields.io/badge/platform-Android%208.0%2B-3DDC84?logo=android&logoColor=white" alt="Platform">
  <img src="https://img.shields.io/badge/version-0.2.1-4C6FFF" alt="Version">
  <img src="https://img.shields.io/badge/license-MIT-green" alt="License">
</p>

> [!NOTE]
> 不是豆包官方产品，和字节跳动无关。名字里的「豆包」说明服务对象：一台等着被云端任务调用的执行器，自己没有模型。

## 它做什么

云端的 AI 读屏、判断、规划，把动作发下来；手机上的这个 App 收到动作，用无障碍服务真的点下去。分工是硬边界：AI 看和想，App 动手，你决定什么时候停。

拔掉通道，它就是个安静的开关。它不控制别人的设备（任务必须带本机 `device_id`），不给任务开 shell 口子（root 和 Shizuku 只服务于你说的那几个界面开关），也不上架商店。

## 装到手机

先从 [Releases](../../releases) 拿 `doubao-remote-0.2.1.apk` 装上。系统问「未知来源」时允许一次。

接着开无障碍：设置 → 无障碍 → 已安装的服务 → 豆包远控。引导页第一屏会直接把你送到那个开关页，开完它自己前进。国产 ROM 还得顺手关掉电池优化、给自启动，不然会被系统悄悄掐掉。

最后回主页，点那张「还没接上」的卡。它生成一条通道，同时把安装提示词复制好。也可以反过来：让 AI 生成一张通道二维码，点主页右上角的扫一扫直接扫进来。

```
ntfy.sh/rc3f8a2b1c9d4e5f#<key>
```

把这行发给豆包，它会 clone 仓库、跑 `sandbox/ntfy_client.py` 的 `doctor`，回你一句「通道可达、手机在线、无障碍在位」。之后就可以直接说「帮我打开设置搜蓝牙」。

`#` 后面那段是唯一凭据，视同密码。想换就点「换一条」，旧的当场失效。

整个过程（含自检和故障对照）写在 [安装教程.md](安装教程.md)。

## 能做什么

- 点击、滑动、输入。定位可以给坐标、可见文字、控件 id，或者直接给上一次读屏的节点序号 `tap_node`，不会因为坐标换算错位。
- 读屏。控件树每条带 text、desc、id、clickable、bounds、center，按字符预算裁切。
- `wait_until` 等界面到位，兼作「这步成没成」的断言。
- 按包名切 App，按 URL 开链接。
- 银行、支付、密码管理器在前台时，触碰类动作默认拒绝，任务要显式带 `allow_sensitive` 才放行。
- 签收、分片回执、TTL 过期拒收，能分清「没送到」「被拒收」「执行了但结果丢了」。
- 点击前把落点画在屏幕上：滑行、拖尾、按下涟漪、动作标签。
- 主页「最近一次」可展开回看每一步，本机留最近 20 条。
- 经 Shizuku 或 root 打开系统模拟副屏，AI 在副屏干活，主屏照常用。
- 五台公共实例并联：哪台不通或额度用完自动换下一台，也能关掉只走自己填的（自建、内网穿透都行）。
- 通道上是密文：AES-256 加 HMAC 签名，密钥就是通道 key，服务方只看到一串 base64。
- 默认只接受绑定过的那条通道，别的会话把通道行拿去了也发不进指令。
- 截图清晰度与尺寸可调，格式优先 WebP，一张图能省三成字节。

动作表、消息类型、返回结构在 [docs/protocol.md](docs/protocol.md) · [docs/desktop.md](docs/desktop.md)。

## 安全

公网明文通道，四道锁：HMAC 签名（v2 覆盖 kind/id/seq）、TTL、`device_id` 绑定、敏感 App 守门。

> [!WARNING]
> topic 和 key 一起泄露等于控制权泄露。内容不加密，读屏会把界面文字回传，别让它停在密码页上。ntfy.sh 是单台 droplet，没有 SLA。

## 常见问题

**一直没回执。** 先 `listen --since 10m` 复查，别只信长连接的首次读；重连窗口里它可能空手而归，而历史消息还在服务端。`doctor` 会一次性检查通道、手机、无障碍三项。

**「无障碍服务未开启」。** 多半不是没开，是被省电策略关掉了。重新开一次，把 App 加进白名单。

**读到的控件不全。** 节点按字符预算裁切，靠前的优先。先滚动或 `tap_text` 把目标挪进可视区，再 `ui_dump`。

**为什么敏感 App 拒收。** 故意的。银行和密码管理器里一次误点可能真扣钱，确认要动就在任务里加 `"allow_sensitive": true`。

## 限制

一屏 36 个节点通常只传回 13 个。无账号的 ntfy 一天约 250 条，够 50 到 70 次读屏加点击。一分钟超 12 个任务直接拒收。一个通道对一台手机。

## 文档

[安装教程.md](安装教程.md) · [一键部署提示词.md](一键部署提示词.md) · [docs/protocol.md](docs/protocol.md) · [docs/desktop.md](docs/desktop.md) · [docs/speed.md](docs/speed.md) · [docs/virtual-display.md](docs/virtual-display.md) · [BUILD.md](BUILD.md) · [CONTRIBUTING.md](CONTRIBUTING.md)

## License

[MIT](LICENSE) © 2026 cragrest

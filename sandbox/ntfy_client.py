#!/usr/bin/env python3
"""
沙盒侧客户端：通过公共 ntfy 通道向手机下发任务、读取执行结果。

只用标准库，不装任何东西。一份"通道数据"就够：

    ntfy.sh/bg7f3a9c2e1b5d8046f1a73c92#d41d8cd98f00b204e9800998ecf8427e
    └─ 服务器 ─┘└────── topic ──────┘└────────── 校验密钥 ──────────┘

用法：

    # 下发一个任务（打印 task_id）
    python3 ntfy_client.py "<channel>" send "回桌面并读界面" \
        '[{"action":"key","args":{"code":"KEYCODE_HOME"}},{"action":"ui_dump","args":{}}]'

    # 收结果，等到 task_done 或超时
    python3 ntfy_client.py "<channel>" listen --timeout 90

协议（与 App 侧 NtfyCodec 一致）：
    信封 = {"v":1,"kind":...,"id":...,"seq":...,"data":"<base64>","sig":"<hmac 前32位>"}
    sig = HMAC-SHA256(key, data) 的小写十六进制前 32 位
    data = base64(真正的业务 JSON)
    下行 topic = <topic>，上行 topic = <topic>r
"""

import argparse
import base64
import os
import hashlib
import hmac
import json
import sys
import time
import urllib.error
import urllib.request
import uuid

import aesctr


def parse_channel(channel: str):
    """ntfy.sh/<topic>#<key> → (server, topic, key)"""
    key = ""
    if "#" in channel:
        head, key = channel.split("#", 1)
        key = key.strip()
    else:
        head = channel
    head = head.strip()
    # 保留用户写明的 scheme：本机假服务端只有 http，写死 https 会直接握手失败
    scheme = "https"
    for s in ("http://", "https://"):
        if head.startswith(s):
            scheme = s[:-3]
            head = head[len(s):]
    head = head.strip("/")
    if not head:
        raise SystemExit("通道数据为空")
    # 本机/局域网调试走 http：那上面没有证书，默认 https 只会握手失败
    if scheme == "https" and (head.startswith("127.") or head.startswith("localhost")):
        scheme = "http"
    if "/" in head:
        host, topic = head.split("/", 1)
    else:
        host, topic = head, ""
    if not topic:
        raise SystemExit("通道数据缺 topic，应形如 ntfy.sh/<topic>#<key>")
    return scheme + "://" + host, topic, key


def sign(key: str, data: str) -> str:
    return hmac.new(key.encode(), data.encode(), hashlib.sha256).hexdigest()[:32]


def envelope(kind: str, tid: str, seq: int, payload: dict, key: str) -> str:
    plain = json.dumps(payload, ensure_ascii=False, separators=(",", ":")).encode()
    if key:
        # v3：CTR 加密，前 8 字节随机数当 IV 前缀，后 8 字节留给计数器
        nonce = os.urandom(8)
        ct = aesctr.ctr(aesctr.secret(key), nonce + bytes(8), plain)
        b64 = base64.b64encode(nonce + ct).decode()
        ver = 3
    else:
        b64 = base64.b64encode(plain).decode()
        ver = 2
    # v2 起把 kind/id/seq 一起签进去，回执不能被搬到别的任务上冒充
    return json.dumps(
        {"v": ver, "kind": kind, "id": tid, "seq": seq, "data": b64,
         "sig": sign(key, f"{kind}:{tid}:{seq}:{b64}")},
        ensure_ascii=False, separators=(",", ":"),
    )


def open_envelope(raw: str, key: str):
    try:
        env = json.loads(raw)
    except Exception:
        return None
    ver = env.get("v")
    if ver not in (1, 2, 3):
        return None
    data = env.get("data") or ""
    if not data:
        return None
    if key:
        part = f"{env.get('kind')}:{env.get('id')}:{env.get('seq')}:{data}" if ver >= 2 else data
        if not hmac.compare_digest(sign(key, part), (env.get("sig") or "")):
            return None
    try:
        raw = base64.b64decode(data)
        if ver == 3 and key:
            if len(raw) < 9:
                return None
            raw = aesctr.ctr(aesctr.secret(key), raw[:8] + bytes(8), raw[8:])
        payload = json.loads(raw.decode())
    except Exception:
        return None
    return env.get("kind"), env.get("id"), payload


class Chunks:
    """把一条超长回执按 part 拼回来。

    截图 base64 一天一张就顶破 ntfy 的 4096 字节，早期版本直接丢 detail，
    结果 AI 永远看不到图。手机端现在按 2600 字符切片发，这边负责拼——
    缺任何一片就当没收到，绝不拿半张图去猜。
    """

    def __init__(self):
        self.store = {}

    def feed(self, tid: str, p: dict):
        try:
            total = int(p.get("total", 0))
            part = int(p.get("part", 0))
        except Exception:
            return None
        if total <= 0 or part < 0:
            return None
        self.store.setdefault(tid, {})[part] = p.get("data", "")
        buf = self.store[tid]
        if len(buf) < total:
            return None
        full = "".join(buf.get(i, "") for i in range(total))
        self.store.pop(tid, None)
        try:
            obj = json.loads(full)
        except Exception:
            return None
        return obj if isinstance(obj, dict) else None


# 同一套协议，换个运营方。默认端点发不出去就顺着往下试
FALLBACK_SERVERS = [
    "https://ntfy.envs.net",
    "https://ntfy.tedomum.fr",
    "https://notify.utilibre.org",
    "https://ntfy.mzte.de",
]


def candidates(server: str) -> list:
    out = [server.rstrip("/")]
    for s in FALLBACK_SERVERS:
        if s.rstrip("/") not in out:
            out.append(s.rstrip("/"))
    return out


def publish_any(servers: list, topic: str, body: str):
    """按顺序试，返回 (成功与否, 实际用的服务器)。"""
    for s in servers:
        if publish(s, topic, body):
            return True, s
    return False, servers[0]


def publish(server: str, topic: str, body: str) -> bool:
    url = f"{server}/{topic}"
    req = urllib.request.Request(
        url, data=body.encode(), method="POST",
        headers={"Content-Type": "text/plain; charset=utf-8"},
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return 200 <= r.status < 300
    except urllib.error.HTTPError as e:
        print(f"发布失败 HTTP {e.code}: {e.read()[:120]!r}", file=sys.stderr)
        return False
    except Exception as e:
        print(f"发布失败: {e}", file=sys.stderr)
        return False


def cmd_send(args) -> int:
    server, topic, key = parse_channel(args.channel)
    try:
        steps = json.loads(args.steps)
    except Exception as e:
        raise SystemExit(f"steps 不是合法 JSON：{e}")
    if not isinstance(steps, list) or not steps:
        raise SystemExit("steps 需要是至少含一步的数组")

    tid = "t" + uuid.uuid4().hex[:10]
    payload = {"task_id": tid, "goal": args.goal, "steps": steps, "cursor": 0,
               "created_ms": int(time.time() * 1000), "ttl": args.ttl}
    if args.device:
        payload["device_id"] = args.device
    body = envelope("task", tid, 0, payload, key)

    if len(body.encode()) > 3900:
        print(f"警告：信封 {len(body.encode())} 字节，接近 ntfy 4096 上限，有被转成附件的风险", file=sys.stderr)

    servers = candidates(server) if not args.no_route else [server]
    ok, used = publish_any(servers, topic, body)
    if not ok:
        return 1
    if used != server.rstrip("/"):
        print(f"已换线路：{used}", file=sys.stderr)
    print(tid)
    return 0


def poll(server: str, topic: str, key: str, since: str) -> list:
    """短轮询一次，返回 [(kind, payload), ...]。

    比长连接可靠：长连接在重连窗口里可能漏消息，而且第一次读经常"空手而归"，
    但历史消息一直躺在服务端。所以判定"有没有回执"一律用 poll 复查。
    """
    out = []
    url = f"{server}/{topic}/json?poll=1&since={since}"
    try:
        with urllib.request.urlopen(url, timeout=20) as resp:
            for line in resp:
                line = line.decode(errors="ignore").strip()
                if not line:
                    continue
                try:
                    ev = json.loads(line)
                except Exception:
                    continue
                if ev.get("event") != "message":
                    continue
                opened = open_envelope(ev.get("message") or "", key)
                if opened:
                    out.append((opened[0], opened[2]))
    except Exception as e:
        print(f"轮询失败: {e}", file=sys.stderr)
    return out


def cmd_run(args) -> int:
    """发任务 → 等 ack → 收结果，一条命令走完，失败能分清是哪一段出的问题。"""
    server, topic, key = parse_channel(args.channel)
    reply_topic = topic + "r"
    try:
        steps = json.loads(args.steps)
    except Exception as e:
        raise SystemExit(f"steps 不是合法 JSON：{e}")
    if not isinstance(steps, list) or not steps:
        raise SystemExit("steps 需要是至少含一步的数组")

    tid = "t" + uuid.uuid4().hex[:10]
    payload = {"task_id": tid, "goal": args.goal, "steps": steps, "cursor": 0,
               "created_ms": int(time.time() * 1000), "ttl": args.ttl}
    if args.device:
        payload["device_id"] = args.device
    body = envelope("task", tid, 0, payload, key)

    servers = candidates(server) if not args.no_route else [server]
    ack = None
    for attempt in range(1, args.retries + 1):
        ok, used = publish_any(servers, topic, body)
        if not ok:
            print(f"[{attempt}/{args.retries}] 发布失败（ntfy 可能瞬时 503），重试", file=sys.stderr)
            time.sleep(2)
            continue
        # 回执只会出现在真正收到任务的那一台
        server = used
        deadline = time.time() + args.ack_timeout
        while time.time() < deadline:
            for kind, p in poll(used, reply_topic, key, "10m"):
                if p.get("task_id") == tid and kind == "ack":
                    ack = p
                    break
            if ack:
                break
            time.sleep(1.5)
        if ack:
            break
        print(f"[{attempt}/{args.retries}] {args.ack_timeout}s 内没有 ack，重发同一 task_id", file=sys.stderr)

    print(f"task={tid}")
    if not ack:
        print("!! 手机没有确认收到任务。检查 App 是否在线、通道数据是否对得上", file=sys.stderr)
        return 3
    if not ack.get("accepted"):
        print(f"!! 手机拒收：{ack.get('reason')}", file=sys.stderr)
        return 4
    print(f"已签收 ({ack.get('steps')} 步)")

    # 收结果阶段：按 task_id 过滤，避免把旧任务重放的结果算进来
    done = None
    last = 0
    chunks = Chunks()

    def absorb(obj) -> None:
        nonlocal done, last
        if not isinstance(obj, dict):
            return
        t = obj.get("type")
        if t == "batch":
            for r in obj.get("results") or []:
                if r.get("index", -1) >= last:
                    last = r.get("index", 0) + 1
                    print(json.dumps(r, ensure_ascii=False), flush=True)
        elif t == "task_done":
            done = obj

    deadline = time.time() + args.timeout
    while time.time() < deadline:
        for kind, p in poll(server, reply_topic, key, "10m"):
            if p.get("task_id") != tid:
                continue
            if kind == "batch":
                absorb(p)
            elif kind == "chunk":
                absorb(chunks.feed(tid, p))
            elif kind == "task_done":
                done = p
        if done:
            break
        time.sleep(1.5)

    if not done:
        print("!! 任务被签收了但没有收到结束回执（可能执行中、或回执丢失）", file=sys.stderr)
        return 5
    print(f"结束 ok={done.get('ok')} failed_step={done.get('failed_step')}")
    return 0 if done.get("ok") else 6


def cmd_qr(args) -> int:
    """把通道行画成二维码。

    内容只有一行 `host/topic#key`，手机端扫到即写入。图直接落盘，
    由调用方决定怎么发给用户（聊天窗口里贴图片比贴一长串字符省事）。
    """
    import qr as qrlib

    raw = args.channel.strip()
    if "#" not in raw or "/" not in raw:
        print("通道格式不对，应为 host/topic#key", file=sys.stderr)
        return 2
    # 去掉反引号、空格这类复制时粘上的杂质，避免扫出来对不上
    raw = raw.replace("`", "").replace(" ", "")
    out = args.out
    qrlib.png(raw, out, scale=args.scale)
    print(out)
    return 0


SCENE_DIR = os.path.join(os.path.expanduser("~"), ".doubao-rc", "scenes")


def _scene_path(name: str) -> str:
    safe = "".join(c for c in name if c.isalnum() or c in "-_")[:48]
    if not safe:
        raise SystemExit("场景名要有点内容")
    return os.path.join(SCENE_DIR, safe + ".json")


def cmd_scene(args) -> int:
    """把一次成功的操作存成场景，下次直接复用。

    存的是可执行步骤本身，不是自然语言描述：同一台手机上重放，结果可预期。
    失败记录一并留下，下次先避开已知的坑。
    """
    os.makedirs(SCENE_DIR, exist_ok=True)

    if args.scene_cmd == "list":
        files = sorted(f for f in os.listdir(SCENE_DIR) if f.endswith(".json"))
        if not files:
            print("还没有场景")
            return 0
        for f in files:
            with open(os.path.join(SCENE_DIR, f), encoding="utf-8") as fh:
                d = json.load(fh)
            print(f"{f[:-5]}\t{d.get('goal', '')}\t{len(d.get('steps', []))} 步")
        return 0

    if args.scene_cmd == "save":
        try:
            steps = json.loads(args.steps)
        except Exception as e:
            raise SystemExit(f"steps 不是合法 JSON：{e}")
        if not isinstance(steps, list) or not steps:
            raise SystemExit("steps 需要是至少含一步的数组")
        data = {
            "name": args.name,
            "goal": args.goal,
            "steps": steps,
            "app": args.app,
            "success": args.success,
            "notes": args.notes,
            "saved_ms": int(time.time() * 1000),
        }
        path = _scene_path(args.name)
        with open(path, "w", encoding="utf-8") as fh:
            json.dump(data, fh, ensure_ascii=False, indent=2)
        print(path)
        return 0

    # show / run
    path = _scene_path(args.name)
    if not os.path.exists(path):
        print(f"没有这个场景：{args.name}", file=sys.stderr)
        return 2
    with open(path, encoding="utf-8") as fh:
        data = json.load(fh)
    if args.scene_cmd == "show":
        print(json.dumps(data, ensure_ascii=False, indent=2))
        return 0

    # run：走和 run 一样的收发路径，只是步骤从文件里取
    run_args = argparse.Namespace(
        channel=args.channel,
        goal=data.get("goal", ""),
        steps=json.dumps(data.get("steps", []), ensure_ascii=False),
        device=args.device,
        timeout=args.timeout,
        ack_timeout=args.ack_timeout,
        retries=args.retries,
        ttl=args.ttl,
        no_route=args.no_route,
    )
    return cmd_run(run_args)


def cmd_doctor(args) -> int:
    """一条命令体检：通道能不能发、手机在不在线、无障碍开没开、协议版本对不对。"""
    server, topic, key = parse_channel(args.channel)
    reply = topic + "r"
    ok = True

    print("[1/3] 通道可达性…")
    if not publish(server, topic, envelope("ping", "doc", 0, {"type": "ping"}, key)):
        print("  ✗ 发不出去：服务端拒绝或网络不通")
        return 1
    print("  ✓ 发布成功")

    print("[2/3] 等手机回应…")
    tid = "d" + uuid.uuid4().hex[:8]
    payload = {"task_id": tid, "steps": [{"action": "diag", "args": {}}],
               "created_ms": int(time.time() * 1000), "ttl": 120}
    if args.device:
        payload["device_id"] = args.device
    publish(server, topic, envelope("task", tid, 0, payload, key))

    diag = None
    for _ in range(args.timeout):
        for kind, p in poll(server, reply, key, "10m"):
            if p.get("task_id") == tid:
                if kind == "batch":
                    for r in p.get("results") or []:
                        if r.get("detail") and "connected" in (r.get("detail") or {}):
                            diag = r["detail"]
                elif kind == "ack" and not p.get("accepted"):
                    print(f"  ✗ 手机拒收：{p.get('reason')}")
                    return 4
        if diag:
            break
        time.sleep(1)

    if not diag:
        print("  ✗ 手机没有回应。常见原因：App 未在前台服务运行 / 通道数据不对 / 无障碍被系统关闭")
        return 3

    print("  ✓ 手机在线")
    print(f"    模式={diag.get('mode')} 连接={diag.get('connected')} 重连={diag.get('reconnects')} "
          f"无障碍={diag.get('a11y')} SDK={diag.get('sdk')}")
    print(f"    已连接时长={diag.get('uptime_ms')}ms 最后错误={diag.get('last_error') or '无'}")
    if not diag.get("a11y"):
        print("  ✗ 无障碍服务不在位，任务会被拒收")
        ok = False
    print("[3/3] 完成" if ok else "[3/3] 有问题")
    return 0 if ok else 5


def cmd_listen(args) -> int:
    server, topic, key = parse_channel(args.channel)
    url = f"{server}/{topic}r/json?poll=0&since={args.since}"

    deadline = time.time() + args.timeout
    seen = 0
    chunks = Chunks()
    try:
        with urllib.request.urlopen(url, timeout=max(20, args.timeout + 20)) as resp:
            while time.time() < deadline:
                line = resp.readline()
                if not line:
                    break
                line = line.decode(errors="ignore").strip()
                if not line:
                    continue
                try:
                    ev = json.loads(line)
                except Exception:
                    continue
                if ev.get("event") != "message":
                    continue
                opened = open_envelope(ev.get("message") or "", key)
                if opened is None:
                    continue
                kind, tid, payload = opened
                if kind == "chunk":
                    done_obj = chunks.feed(tid, payload)
                    if done_obj:
                        print(json.dumps({"kind": done_obj.get("type"), **done_obj}, ensure_ascii=False), flush=True)
                        if done_obj.get("type") == "task_done":
                            return 0
                    continue
                seen += 1
                print(json.dumps({"kind": kind, **payload}, ensure_ascii=False), flush=True)
                if kind == "task_done":
                    return 0
    except Exception as e:
        print(f"监听中断: {e}", file=sys.stderr)
    if seen == 0:
        print("超时，没有收到任何结果。检查：手机是否在线（App 状态条是否绿色）", file=sys.stderr)
        return 2
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description="通过公共 ntfy 通道给手机下发任务")
    ap.add_argument("channel", help="ntfy.sh/<topic>#<key>")
    ap.add_argument("--device", default="", help="只让指定设备执行（填 App 里显示的设备 ID）")
    sub = ap.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("send", help="下发任务")
    s.add_argument("goal", nargs="?", default="")
    s.add_argument("steps", help="步骤数组的 JSON")
    s.add_argument("--ttl", type=int, default=300, help="任务有效期秒数，过期手机端拒收")
    s.add_argument("--no-route", action="store_true", help="只在给定的服务器上发，不自动换线路")
    s.set_defaults(func=cmd_send)

    r = sub.add_parser("run", help="发任务并等到结果（推荐用这个）")
    r.add_argument("goal", nargs="?", default="")
    r.add_argument("steps", help="步骤数组的 JSON")
    r.add_argument("--timeout", type=int, default=90, help="等结果的秒数")
    r.add_argument("--ack-timeout", type=int, default=12, help="等签收的秒数")
    r.add_argument("--retries", type=int, default=3, help="无 ack 时重发次数上限")
    r.add_argument("--ttl", type=int, default=300)
    r.add_argument("--no-route", action="store_true", help="只在给定的服务器上发，不自动换线路")
    r.set_defaults(func=cmd_run)

    sc = sub.add_parser("scene", help="场景：把一次成功的操作存下来复用")
    sc_sub = sc.add_subparsers(dest="scene_cmd", required=True)
    sc_save = sc_sub.add_parser("save", help="保存场景")
    sc_save.add_argument("--name", required=True)
    sc_save.add_argument("--goal", default="")
    sc_save.add_argument("--steps", required=True, help="步骤数组的 JSON")
    sc_save.add_argument("--app", default="", help="涉及的应用包名")
    sc_save.add_argument("--success", default="", help="怎样算成功，写成可观察的条件")
    sc_save.add_argument("--notes", default="", help="已知的坑")
    sc_sub.add_parser("list", help="列出场景")
    sc_show = sc_sub.add_parser("show", help="看场景内容")
    sc_show.add_argument("--name", required=True)
    sc_run = sc_sub.add_parser("run", help="按场景跑一次")
    sc_run.add_argument("channel")
    sc_run.add_argument("--name", required=True)
    sc_run.add_argument("--device", default="")
    sc_run.add_argument("--timeout", type=int, default=90)
    sc_run.add_argument("--ack-timeout", type=int, default=12)
    sc_run.add_argument("--retries", type=int, default=3)
    sc_run.add_argument("--ttl", type=int, default=300)
    sc_run.add_argument("--no-route", action="store_true")
    sc.set_defaults(func=cmd_scene)

    q = sub.add_parser("qr", help="把通道行画成二维码图片")
    q.add_argument("--out", default="channel-qr.png", help="输出文件，默认 channel-qr.png")
    q.add_argument("--scale", type=int, default=8, help="每个模块的像素数")
    q.set_defaults(func=cmd_qr)

    d = sub.add_parser("doctor", help="体检：通道 / 在线 / 无障碍 / 版本")
    d.add_argument("--timeout", type=int, default=20)
    d.set_defaults(func=cmd_doctor)

    l = sub.add_parser("listen", help="收执行结果")
    l.add_argument("--timeout", type=int, default=90)
    l.add_argument("--since", default="1m", help="从多久之前开始读，默认 1m")
    l.set_defaults(func=cmd_listen)

    args = ap.parse_args()
    return args.func(args)


if __name__ == "__main__":
    sys.exit(main())

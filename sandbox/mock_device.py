#!/usr/bin/env python3
"""模拟一台装着豆包远控的手机。

它只做 App 做的事：订阅下行 topic、验签解密、回 ack、按 steps 执行（假执行）、
把 batch 与 task_done 发到 topic+r。用来验证"发得出去、收得回来"这条链路，
把真机上的不确定性（无障碍没开、通道填错、厂商杀后台）先摘掉。

    python3 mock_device.py --channel 127.0.0.1:8765/rcDEMO#<key> --device android-test
"""
import argparse
import json
import sys
import threading
import time
import urllib.request

import ntfy_client as cli

START = time.time()

try:
    from PIL import Image
except Exception:
    Image = None


def fake_nodes():
    """一份豆包首页的控件树，形状与 A11yExecutor.probe 的输出一致。"""
    return [
        {"i": 0, "class": "FrameLayout", "text": "", "desc": "", "id": "",
         "clickable": False, "bounds": [0, 0, 720, 1604], "center": [360, 802]},
        {"i": 1, "class": "TextView", "text": "豆包", "desc": "", "id": "title",
         "clickable": False, "bounds": [40, 120, 240, 200], "center": [140, 160]},
        {"i": 2, "class": "ImageView", "text": "", "desc": "新对话", "id": "new_chat",
         "clickable": True, "bounds": [620, 110, 700, 200], "center": [660, 155]},
        {"i": 3, "class": "TextView", "text": "工作任务", "desc": "", "id": "tab_work",
         "clickable": True, "bounds": [80, 240, 300, 320], "center": [190, 280]},
        {"i": 4, "class": "EditText", "text": "", "desc": "发消息或输入指令", "id": "input",
         "clickable": True, "bounds": [40, 1380, 560, 1480], "center": [300, 1430]},
        {"i": 5, "class": "ImageView", "text": "", "desc": "发送", "id": "send",
         "clickable": True, "bounds": [600, 1380, 700, 1480], "center": [650, 1430]},
    ]


def run_step(step):
    act = step.get("action")
    args = step.get("args") or {}
    t0 = time.time()
    if act == "ui_dump":
        nodes = fake_nodes()
        limit = int(args.get("limit") or 200)
        f = args.get("filter")
        if f == "clickable":
            nodes = [n for n in nodes if n["clickable"]]
        shown = nodes[:limit]
        return True, {"nodes": shown, "count": len(nodes), "shown": len(shown),
                      "truncated": len(nodes) > len(shown)}, "", t0
    if act == "screenshot":
        b64 = ""
        if Image is not None:
            import base64, io
            buf = io.BytesIO()
            Image.new("RGB", (72, 160), (24, 24, 28)).save(buf, "PNG")
            b64 = base64.b64encode(buf.getvalue()).decode()
        return True, {"base64": b64, "w": 72, "h": 160}, "", t0
    if act == "wait":
        time.sleep(min(int(args.get("ms") or 0) / 1000.0, 2))
        return True, {}, "", t0
    if act == "diag":
        return True, {"mode": "a11y", "connected": True, "reconnects": 0, "a11y": True,
                      "sdk": 34, "uptime_ms": int((time.time() - START) * 1000),
                      "last_error": "", "active_server": "mock", "topic": "mock",
                      "bound": True}, "", t0
    return True, {"simulated": act, "args": args}, "", t0


class Device:
    def __init__(self, channel, device_id):
        self.server, self.topic, self.key = cli.parse_channel(channel)
        self.reply = self.topic + "r"
        self.device_id = device_id
        self.seen = {}
        self.ratelimit = []

    def send(self, kind, tid, payload):
        body = cli.envelope(kind, tid, 0, payload, self.key)
        ok, used = cli.publish_any([self.server], self.reply, body)
        if not ok:
            print(f"  回执发送失败 kind={kind} id={tid}", file=sys.stderr)

    def handle(self, kind, tid, p):
        if kind == "ping":
            print(f"  ping id={tid} → pong")
            self.send("pong", tid, {"device_id": self.device_id, "a11y": True,
                                    "at": int(time.time() * 1000)})
            return
        if kind != "task":
            print(f"  忽略 kind={kind}")
            return
        task_id = p.get("task_id") or tid
        if task_id in self.seen:
            print(f"  task {task_id} 重发，跳过（App 也只执行一次）")
            return
        self.seen[task_id] = time.time()
        now = int(time.time() * 1000)
        created = int(p.get("created_ms") or 0)
        ttl = int(p.get("ttl") or 300)
        if created and created + ttl * 1000 < now:
            self.send("ack", task_id, {"task_id": task_id, "accepted": False,
                                       "reason": "任务已过期"})
            return
        want = p.get("device_id")
        if want and want != self.device_id:
            self.send("ack", task_id, {"task_id": task_id, "accepted": False,
                                       "reason": f"这台是 {self.device_id}，不是 {want}"})
            return
        self.ratelimit = [t for t in self.ratelimit if now - t < 60_000]
        if len(self.ratelimit) >= 12:
            self.send("ack", task_id, {"task_id": task_id, "accepted": False,
                                       "reason": "一分钟内任务太多"})
            return
        self.ratelimit.append(now)

        steps = p.get("steps") or []
        print(f"  task {task_id} 收下，{len(steps)} 步：{p.get('goal')}")
        self.send("ack", task_id, {"task_id": task_id, "accepted": True, "steps": len(steps)})

        results, failed = [], None
        for i, s in enumerate(steps):
            ok, detail, err, t0 = run_step(s)
            results.append({"index": i, "step_id": f"s{i}", "ok": ok and not failed,
                            "duration_ms": int((time.time() - t0) * 1000),
                            "detail": detail})
            if not ok and failed is None:
                failed = i
        self.send("batch", task_id, {"task_id": task_id, "type": "batch", "results": results})
        self.send("task_done", task_id, {"task_id": task_id, "type": "task_done",
                                         "ok": failed is None, "failed_step": failed})
        print(f"  task {task_id} 完成 ok={failed is None}")

    def loop(self):
        url = f"{self.server}/{self.topic}/json"
        print(f"监听 {url}  设备 {self.device_id}", flush=True)
        while True:
            try:
                with urllib.request.urlopen(url, timeout=3600) as resp:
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
                        opened = cli.open_envelope(ev.get("message") or "", self.key)
                        if not opened:
                            print("  收到一条解不开的消息（验签失败或不是本通道的 key）")
                            continue
                        self.handle(*opened)
            except Exception as e:
                print(f"  连接断了：{e}，3s 后重连", file=sys.stderr)
                time.sleep(3)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("channel")
    ap.add_argument("--device", default="android-mock01")
    a = ap.parse_args()
    Device(a.channel, a.device).loop()


if __name__ == "__main__":
    main()

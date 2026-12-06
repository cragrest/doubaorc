#!/usr/bin/env python3
"""本地 ntfy 兼容服务端，只实现双方真正用到的那几条接口。

用来隔离外网：真机连不上、实例 503、额度打满这些外部因素都在这里被排除，
剩下的只可能是协议或 App 自身的问题。

    python3 mock_ntfy.py --port 8765
    POST /<topic>                 body 即消息正文，返回 ntfy 形状的 JSON
    GET  /<topic>/json?poll=1     JSON 行历史
    GET  /<topic>/json            SSE 长连接
"""
import argparse
import json
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

LOCK = threading.Lock()
BOX = {}          # topic -> [message dict]
SUBS = {}         # topic -> [queue list]
SINCE_SEQ = 0


def _seq():
    global SINCE_SEQ
    with LOCK:
        SINCE_SEQ += 1
        return SINCE_SEQ


def push(topic, body):
    msg = {
        "id": uuid.uuid4().hex[:12],
        "time": int(time.time()),
        "event": "message",
        "topic": topic,
        "message": body,
    }
    with LOCK:
        BOX.setdefault(topic, []).append(msg)
        for q in SUBS.get(topic, []):
            q.append(msg)
    return msg


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *a):
        pass

    def _topic(self):
        path = urlparse(self.path).path.strip("/")
        if path.endswith("/json"):
            path = path[: -len("/json")]
        if path.endswith("/sse"):
            path = path[: -len("/sse")]
        return path

    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        body = self.rfile.read(n).decode(errors="replace")
        topic = self._topic()
        msg = push(topic, body)
        out = json.dumps({"id": msg["id"], "time": msg["time"], "event": "message",
                          "topic": topic, "message": body}).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(out)))
        self.end_headers()
        self.wfile.write(out)

    def do_GET(self):
        u = urlparse(self.path)
        if u.path in ("/v1/health", "/health"):
            out = b'{"healthy":true}'
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(out)))
            self.end_headers()
            self.wfile.write(out)
            return
        topic = self._topic()
        q = parse_qs(u.query)
        if q.get("poll", ["0"])[0] == "1":
            since = (q.get("since") or ["all"])[0]
            with LOCK:
                msgs = list(BOX.get(topic, []))
            if since.isdigit():
                msgs = [m for m in msgs if m["time"] >= int(since)]
            elif since.endswith("m") and since[:-1].isdigit():
                cut = time.time() - int(since[:-1]) * 60
                msgs = [m for m in msgs if m["time"] >= cut]
            body = "".join(json.dumps(m, ensure_ascii=False) + "\n" for m in msgs).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/x-ndjson")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
            return

        # 长连接：先把历史补发，再挂着推新的
        self.send_response(200)
        self.send_header("Content-Type", "application/x-ndjson")
        self.send_header("Transfer-Encoding", "chunked")
        self.end_headers()
        q_list = []
        with LOCK:
            SUBS.setdefault(topic, []).append(q_list)
            backlog = list(BOX.get(topic, []))
        try:
            for m in backlog:
                self._chunk(json.dumps(m, ensure_ascii=False) + "\n")
            while True:
                sent = False
                while q_list:
                    self._chunk(json.dumps(q_list.pop(0), ensure_ascii=False) + "\n")
                    sent = True
                if not sent:
                    time.sleep(0.2)
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            with LOCK:
                if q_list in SUBS.get(topic, []):
                    SUBS[topic].remove(q_list)

    def _chunk(self, text):
        data = text.encode()
        self.wfile.write(b"%x\r\n" % len(data) + data + b"\r\n")
        self.wfile.flush()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=8765)
    a = ap.parse_args()
    srv = ThreadingHTTPServer(("127.0.0.1", a.port), H)
    srv.daemon_threads = True
    print(f"mock ntfy on http://127.0.0.1:{a.port}", flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()

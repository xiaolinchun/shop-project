# 角色 D · 阶段3+4 本地联调桩（DeepSeek 兼容接口 + webhook 接收端）
# 用法：python mock-agent-services.py
# 端口：19001 = DeepSeek/OpenAI 兼容 chat/completions；19002 = 回调接收端
# 每次启动会清空同目录下的 callback-received.jsonl，便于脚本从干净状态校验。

import json
import os
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
CALLBACK_LOG = os.path.join(BASE_DIR, "callback-received.jsonl")
CHAT_PORT = 19001
CALLBACK_PORT = 19002

MOCK_ANSWER = "已收到咨询，将依据当前商品资料回答；下单请由购物智能体通过结算接口完成。"


def read_json_body(handler):
    transfer = (handler.headers.get("Transfer-Encoding") or "").lower()
    if "chunked" in transfer:
        chunks = []
        while True:
            line = handler.rfile.readline().strip()
            size = int(line.split(b";")[0], 16)
            if size == 0:
                handler.rfile.readline()
                break
            chunks.append(handler.rfile.read(size))
            handler.rfile.read(2)
        raw = b"".join(chunks).decode("utf-8", errors="replace")
    else:
        length = int(handler.headers.get("Content-Length", "0") or "0")
        raw = handler.rfile.read(length).decode("utf-8", errors="replace") if length else ""
    try:
        return json.loads(raw) if raw else {}
    except Exception:
        return raw


def send_json(handler, status, payload):
    data = json.dumps(payload, ensure_ascii=False).encode("utf-8")
    handler.send_response(status)
    handler.send_header("Content-Type", "application/json")
    handler.send_header("Content-Length", str(len(data)))
    handler.send_header("Connection", "close")
    handler.end_headers()
    handler.wfile.write(data)


class ChatHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_POST(self):
        print("[chat-stub] headers=" + str(dict(self.headers.items())), flush=True)
        read_json_body(self)
        send_json(self, 200, {
            "id": "chatcmpl-d-phase34-mock",
            "object": "chat.completion",
            "model": "deepseek-chat-mock",
            "choices": [{
                "index": 0,
                "message": {"role": "assistant", "content": MOCK_ANSWER},
                "finish_reason": "stop",
            }],
        })

    def log_message(self, fmt, *args):
        print("[chat-stub] " + (fmt % args), flush=True)


class CallbackHandler(BaseHTTPRequestHandler):
    def do_POST(self):
        body = read_json_body(self)
        record = {
            "headers": dict(self.headers.items()),
            "body": body,
        }
        with open(CALLBACK_LOG, "a", encoding="utf-8") as handle:
            handle.write(json.dumps(record, ensure_ascii=False) + "\n")
        send_json(self, 200, {"received": True})

    def log_message(self, fmt, *args):
        print("[callback-stub] " + (fmt % args), flush=True)


def serve(port, handler):
    server = ThreadingHTTPServer(("127.0.0.1", port), handler)
    print("listening on http://127.0.0.1:%d" % port, flush=True)
    server.serve_forever()


def main():
    with open(CALLBACK_LOG, "w", encoding="utf-8"):
        pass
    print("callback log cleared: " + CALLBACK_LOG, flush=True)
    threads = [
        threading.Thread(target=serve, args=(CHAT_PORT, ChatHandler), daemon=True),
        threading.Thread(target=serve, args=(CALLBACK_PORT, CallbackHandler), daemon=True),
    ]
    for thread in threads:
        thread.start()
    print("mock-agent-services ready, Ctrl+C to stop", flush=True)
    try:
        for thread in threads:
            thread.join()
    except KeyboardInterrupt:
        print("stopped", flush=True)
        return 0
    return 0


if __name__ == "__main__":
    sys.exit(main())

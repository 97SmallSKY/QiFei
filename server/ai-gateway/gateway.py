#!/usr/bin/env python3
"""启悱私有 CLI 网关。由本机反向代理负责 HTTPS。"""

import base64
import binascii
import hmac
import json
import os
import re
import shutil
import subprocess
import tempfile
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Optional


DEFAULT_CODEX_MODEL = os.getenv("QIFEI_DEFAULT_CODEX_MODEL", "")
DEFAULT_GEMINI_MODEL = os.getenv("QIFEI_DEFAULT_GEMINI_MODEL", "gemini-2.5-flash")
MODELS = ("gemini-cli", "gemini-2.5-flash", "gemini-2.5-pro", "codex-cli", "gpt-5.3-codex")
SECRET = re.compile(
    r"-----BEGIN [A-Z0-9 ]*PRIVATE KEY(?: BLOCK)?-----|\b(?:sk-|AIza|ya29\.)[\w.-]{16,}",
    re.I | re.ASCII,
)


class BadRequest(ValueError):
    """只包含可以发给客户端的固定错误信息。"""


def resolve_backend(model: str) -> tuple[str, Optional[str]]:
    if not isinstance(model, str) or not re.fullmatch(r"[A-Za-z0-9._:/][A-Za-z0-9._:/-]{0,79}", model):
        raise BadRequest("模型名称无效。")
    if model in ("gemini-cli", "gemini"):
        return "gemini", DEFAULT_GEMINI_MODEL or None
    if model.startswith("gemini-"):
        return "gemini", model
    if model in ("codex-cli", "codex"):
        return "codex", DEFAULT_CODEX_MODEL or None
    if model.startswith(("codex-", "gpt-", "o1", "o3", "o4")):
        return "codex", model
    raise BadRequest("不支持此模型，请选择 gemini-cli、codex-cli 或 /v1/models 中的模型。")


def make_prompt(messages, json_mode, work_dir):
    if not isinstance(messages, list) or not messages:
        raise BadRequest("messages 必须是非空数组。")
    sections = {"system": "System Instructions", "user": "User Request", "assistant": "Assistant Reply"}
    parts = []
    images = []
    for message in messages:
        if not isinstance(message, dict) or message.get("role") not in tuple(sections):
            raise BadRequest("消息角色无效。")
        parts.append("[" + sections[message["role"]] + "]")
        content = message.get("content")
        if isinstance(content, str):
            content = [{"type": "text", "text": content}]
        if not isinstance(content, list) or not content:
            raise BadRequest("消息内容无效。")
        for item in content:
            if not isinstance(item, dict):
                raise BadRequest("消息内容格式无效。")
            if item.get("type") == "text" and isinstance(item.get("text"), str):
                parts.append(item["text"])
                continue
            image = item.get("image_url")
            if item.get("type") != "image_url" or not isinstance(image, dict) or not isinstance(image.get("url"), str):
                raise BadRequest("仅支持文字和内嵌图片。")
            if len(images) >= 3:
                raise BadRequest("每次最多上传 3 张图片。")
            header, _, encoded = image["url"].partition(",")
            match = re.fullmatch(r"data:image/(jpeg|jpg|png|webp);base64", header)
            if not match or not encoded:
                raise BadRequest("仅支持 JPEG、PNG 或 WebP 的 Base64 图片。")
            try:
                raw = base64.b64decode(encoded, validate=True)
            except (binascii.Error, ValueError):
                raise BadRequest("图片 Base64 编码无效。") from None
            if len(raw) > 5 * 1024 * 1024:
                raise BadRequest("单张图片不能超过 5 MiB。")
            ext = "jpg" if match[1] == "jpeg" else match[1]
            path = Path(work_dir) / f"image-{len(images) + 1}.{ext}"
            path.write_bytes(raw)
            images.append(str(path))
            parts.append(f"[图片位于当前目录：{path.name}]")
    if json_mode:
        parts.append("只输出合法 JSON 对象，不要包含额外解释或 Markdown 代码围栏。")
    return "\n".join(parts), images


def gemini_response(output):
    # 跳过启动警告和已经解析过的对象，避免把嵌套统计字段当成回答。
    decoder = json.JSONDecoder()
    answer = output.strip()
    start = output.find("{")
    while start >= 0:
        try:
            obj, end = decoder.raw_decode(output, start)
        except json.JSONDecodeError:
            end = start + 1
        else:
            if isinstance(obj.get("response"), str):
                answer = obj["response"].strip()
        start = output.find("{", end)
    return answer


def complete(server, data):
    if not isinstance(data, dict):
        raise BadRequest("请求体必须是 JSON 对象。")
    model = data.get("model")
    backend, cli_model = resolve_backend(model)
    if server.token in model or SECRET.search(model):
        raise BadRequest("模型名称无效。")
    output_format = data.get("response_format", {"type": "text"})
    if not isinstance(output_format, dict) or output_format.get("type") not in ("json_object", "text"):
        raise BadRequest("response_format 只支持 json_object 和 text。")
    json_mode = output_format["type"] == "json_object"
    with tempfile.TemporaryDirectory(prefix="qifei_gw_") as work_dir:
        prompt, images = make_prompt(data.get("messages"), json_mode, work_dir)
        if backend == "codex":
            out_file = Path(work_dir) / "answer.txt"
            cmd = [server.bins[backend], "exec", "--sandbox", "read-only",
                   "--skip-git-repo-check", "--ephemeral", "--no-read-memories",
                   "-C", work_dir, "-o", str(out_file)]
        else:
            cmd = [server.bins[backend], "--approval-mode", "plan", "-o", "json",
                   "-p", "请按标准输入中的指令与内容直接回复。"]
            if images:
                cmd += ["--include-directories", work_dir]
        if cli_model:
            cmd += ["-m", cli_model]
        if backend == "codex":
            for path in images:
                cmd += ["-i", path]
            cmd.append("-")
        env = {key: os.environ[key] for key in ("PATH", "HOME", "LANG", "LC_ALL", "USER") if key in os.environ}
        result = subprocess.run(cmd, input=prompt.encode("utf-8"), cwd=work_dir, env=env,
                                shell=False, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                                timeout=server.timeout_sec)
        if result.returncode:
            raise ValueError("CLI failed")
        if backend == "codex":
            answer = out_file.read_text(encoding="utf-8").strip() if out_file.exists() else ""
            answer = answer or result.stdout.decode().strip()
        else:
            answer = gemini_response(result.stdout.decode())
    if json_mode:
        fenced = re.fullmatch(r"```(?:json)?\s*(.*?)\s*```", answer, re.I | re.S)
        obj = json.loads(fenced[1] if fenced else answer)
        if not isinstance(obj, dict):
            raise ValueError("JSON object required")
        answer = json.dumps(obj, ensure_ascii=False, separators=(",", ":"), allow_nan=False)
    if not answer or server.token in answer or SECRET.search(answer):
        raise ValueError("Unsafe or empty output")
    return {
        "id": "chatcmpl-" + uuid.uuid4().hex,
        "object": "chat.completion",
        "created": int(time.time()),
        "model": model,
        "choices": [{"index": 0, "message": {"role": "assistant", "content": answer},
                     "finish_reason": "stop"}],
    }


def setting(name, default, minimum=1, maximum=None):
    key = "QIFEI_GATEWAY_" + name
    raw = os.getenv(key, str(default))
    if not raw.isdecimal() or len(raw) > 10:
        raise ValueError(f"{key} 必须是正整数。")
    value = int(raw)
    if value < minimum or (maximum is not None and value > maximum):
        raise ValueError(f"{key} 超出范围。")
    return value


class Gateway(ThreadingHTTPServer):
    def __init__(self, address, bind_and_activate=True):
        token = os.getenv("QIFEI_GATEWAY_TOKEN", "")
        if len(token.strip()) < 16:
            raise ValueError("请设置至少 16 个字符的 QIFEI_GATEWAY_TOKEN。")
        self.token = token
        self.timeout_sec = setting("TIMEOUT_SEC", 80, 10, 300)
        self.max_body = setting("MAX_BODY_BYTES", 10 * 1024 * 1024)
        self.slots = threading.BoundedSemaphore(setting("MAX_CONCURRENCY", 2))
        self.bins = {"codex": os.getenv("QIFEI_CODEX_BIN", "codex"),
                     "gemini": os.getenv("QIFEI_GEMINI_BIN", "gemini")}
        super().__init__(address, GatewayHandler, bind_and_activate)


class GatewayHandler(BaseHTTPRequestHandler):
    def log_message(self, format, *args):
        # 默认日志会记录原始请求行。
        pass

    def reply(self, status, data):
        body = json.dumps(data, ensure_ascii=False).encode()
        if self.server.token.encode() in body:
            status, body = 502, b'{"error":{}}'
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def error(self, status, message):
        self.reply(status, {"error": {"message": message}})

    def send_error(self, code, message=None, explain=None):
        # BaseHTTPRequestHandler 的默认错误页会回显错误请求。
        self.error(code, "无效的 HTTP 请求。")

    def authorized(self):
        fields = self.headers.get_all("Authorization", [])
        expected = ("Bearer " + self.server.token).encode()
        if len(fields) == 1 and hmac.compare_digest(fields[0].encode("latin1"), expected):
            return True
        self.error(401, "令牌无效或缺失。")
        return False

    def do_GET(self):
        if self.path == "/health":
            backends = {name: bool(shutil.which(path)) for name, path in self.server.bins.items()}
            self.reply(200, {"status": "ok", "backends": backends})
        elif self.path == "/v1/models":
            if self.authorized():
                self.reply(200, {"object": "list", "data": [
                    {"id": name, "object": "model", "created": 0, "owned_by": "qifei"}
                    for name in MODELS
                ]})
        else:
            self.error(404, "接口不存在。")

    def do_POST(self):
        if self.path != "/v1/chat/completions":
            return self.error(404, "接口不存在。")
        if not self.authorized():
            return
        lengths = self.headers.get_all("Content-Length", [])
        if (len(lengths) != 1 or "Transfer-Encoding" in self.headers
                or not re.fullmatch(r"[0-9]+", lengths[0])):
            return self.error(400, "需要唯一有效的 Content-Length。")
        size = lengths[0].lstrip("0") or "0"
        if len(size) > len(str(self.server.max_body)) or int(size) > self.server.max_body:
            return self.error(413, "请求体过大。")
        if not self.server.slots.acquire(timeout=1):
            return self.error(429, "网关繁忙，请稍后重试。")
        try:
            self.connection.settimeout(self.server.timeout_sec)
            body = bytearray()
            remaining = int(size)
            while remaining:
                chunk = self.rfile.read(min(remaining, 65536))
                if not chunk:
                    return self.error(400, "请求体不完整。")
                body.extend(chunk)
                remaining -= len(chunk)
            try:
                data = json.loads(body.decode("utf-8"))
            except (ValueError, RecursionError):
                raise BadRequest("请求体必须是 UTF-8 JSON。") from None
            result = complete(self.server, data)
        except BadRequest as error:
            return self.error(400, str(error))
        except subprocess.TimeoutExpired:
            return self.error(504, "CLI 响应超时。")
        except (OSError, ValueError, RecursionError):
            return self.error(502, "CLI 执行失败或回复无效。")
        finally:
            self.server.slots.release()
        self.reply(200, result)


if __name__ == "__main__":
    try:
        host = os.getenv("QIFEI_GATEWAY_HOST", "127.0.0.1")
        port = setting("PORT", 8787, maximum=65535)
        server = Gateway((host, port))
    except ValueError as error:
        raise SystemExit(str(error)) from None
    with server:
        server.serve_forever()

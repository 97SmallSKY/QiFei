import json
import os
import socket
import subprocess
import sys
import threading
import unittest
import warnings
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPConnection
from pathlib import Path
from unittest.mock import patch

import gateway


TOKEN = "only-for-gateway-tests"
CHAT = "/v1/chat/completions"


class RoutingTests(unittest.TestCase):
    def test_missing_token_exits_before_listening(self):
        result = subprocess.run([sys.executable, gateway.__file__], env={}, capture_output=True, timeout=5)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn(b"QIFEI_GATEWAY_TOKEN", result.stderr)

    def test_routes(self):
        with patch.object(gateway, "DEFAULT_CODEX_MODEL", ""), patch.object(
            gateway, "DEFAULT_GEMINI_MODEL", "gemini-2.5-flash"
        ):
            for model in ("gemini-cli", "gemini", "gemini-2.5-flash"):
                self.assertEqual(gateway.resolve_backend(model), ("gemini", "gemini-2.5-flash"))
            for model in ("codex-cli", "codex"):
                self.assertEqual(gateway.resolve_backend(model), ("codex", None))
            for model in ("codex-mini", "gpt-5.3-codex", "o1", "o3-mini", "o4-mini"):
                self.assertEqual(gateway.resolve_backend(model), ("codex", model))
        for model in ("--help", "other", "gpt-x\n", "gemini-;id", "gpt-" + "a" * 77):
            with self.assertRaises(ValueError):
                gateway.resolve_backend(model)


class GatewayTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        env = patch.dict(os.environ, {
            "QIFEI_GATEWAY_TOKEN": TOKEN,
            "QIFEI_GATEWAY_MAX_CONCURRENCY": "1",
            "QIFEI_GATEWAY_TIMEOUT_SEC": "80",
            "QIFEI_GATEWAY_MAX_BODY_BYTES": "10485760",
            "QIFEI_CODEX_BIN": "codex",
            "QIFEI_GEMINI_BIN": "gemini",
        })
        env.start()
        cls.addClassCleanup(env.stop)
        cls.server = gateway.Gateway(("127.0.0.1", 0), bind_and_activate=False)
        cls.addClassCleanup(cls.server.server_close)
        try:
            cls.server.server_bind()
            cls.server.server_activate()
        except PermissionError:
            warnings.warn("沙箱禁止监听回环端口，改用 socketpair 传输 HTTP 请求。")
            cls.loopback = False
        else:
            cls.loopback = True
            threading.Thread(target=cls.server.serve_forever, daemon=True).start()
            cls.addClassCleanup(cls.server.shutdown)

    def request(self, path=CHAT, body=None, token=TOKEN, headers=None):
        client = HTTPConnection(*self.server.server_address, timeout=5)
        if not self.loopback:
            client.sock, peer = socket.socketpair()
            client.sock.settimeout(5)
            self.server.process_request(peer, ("127.0.0.1", 0))
        fields = dict(headers or {})
        if token is not None:
            fields["Authorization"] = "Bearer " + token
        if isinstance(body, dict):
            body = json.dumps(body).encode()
        try:
            client.request("POST" if path == CHAT else "GET", path, body, fields)
            response = client.getresponse()
            raw = response.read()
            self.assertNotIn(TOKEN.encode(), raw)
            return response.status, json.loads(raw)
        finally:
            client.close()

    def test_access(self):
        status, health = self.request("/health", token=None)
        self.assertEqual(status, 200)
        self.assertEqual(health["status"], "ok")
        self.assertEqual(set(health["backends"]), {"codex", "gemini"})
        for path in ("/v1/models", CHAT):
            for token in (None, "wrong"):
                self.assertEqual(self.request(path, token=token)[0], 401)
        status, models = self.request("/v1/models")
        self.assertEqual(status, 200)
        self.assertEqual(models["object"], "list")
        self.assertEqual({item["id"] for item in models["data"]}, {
            "gemini-cli", "gemini-2.5-flash", "gemini-2.5-pro", "codex-cli", "gpt-5.3-codex"
        })

    def test_invalid_config_refuses_startup(self):
        for key, value in (("TOKEN", ""), ("TOKEN", "short"), ("TIMEOUT_SEC", "9"),
                           ("TIMEOUT_SEC", "301"), ("MAX_CONCURRENCY", "0")):
            with patch.dict(os.environ, {"QIFEI_GATEWAY_" + key: value}), self.assertRaises(ValueError):
                gateway.Gateway(("127.0.0.1", 0), bind_and_activate=False)


    def chat(self, model="gemini-2.5-flash", content="求解 $(id)", **options):
        return self.request(body={"model": model, "messages": [
            {"role": "system", "content": "启发思考"},
            {"role": "user", "content": content}
        ], **options})

    @patch("subprocess.run")
    def test_request_validation(self, run):
        for model in ("--help", "unknown", 123):
            status, error = self.chat(model)
            self.assertEqual(status, 400)
            self.assertIn("模型", error["error"]["message"])
        for body in (b"{", b"[]", {"model": "gemini", "messages": []}):
            self.assertEqual(self.request(body=body)[0], 400)
        for length in ("-1", "1.5", "+2"):
            self.assertEqual(self.request(headers={"Content-Length": length})[0], 400)
        self.assertEqual(self.request(headers={"Content-Length": "10485761"})[0], 413)
        run.assert_not_called()

    @patch("subprocess.run")
    def test_gemini_json(self, run):
        output = 'warning {"old":1}\n' + json.dumps({
            "response": '```json\n{ "answer": "你好" }\n```', "stats": {"count": 2}
        })
        run.return_value = subprocess.CompletedProcess([], 0, output.encode())
        status, data = self.chat(response_format={"type": "json_object"})
        self.assertEqual(status, 200)
        self.assertEqual(data["object"], "chat.completion")
        self.assertEqual(data["model"], "gemini-2.5-flash")
        self.assertTrue(data["id"].startswith("chatcmpl-"))
        self.assertIsInstance(data["created"], int)
        self.assertEqual(data["choices"], [{"index": 0, "finish_reason": "stop",
            "message": {"role": "assistant", "content": '{"answer":"你好"}'}}])
        cmd = run.call_args.args[0]
        self.assertEqual(cmd[:5], ["gemini", "--approval-mode", "plan", "-o", "json"])
        self.assertEqual(cmd[cmd.index("-m") + 1], "gemini-2.5-flash")
        self.assertIn("-p", cmd)
        self.assertNotIn("$(id)", " ".join(cmd))
        args = run.call_args.kwargs
        self.assertFalse(args["shell"])
        self.assertEqual(args["timeout"], 80)
        self.assertNotIn("QIFEI_GATEWAY_TOKEN", args["env"])
        prompt = args["input"].decode()
        for part in ("[System Instructions]", "启发思考", "[User Request]", "求解 $(id)", "JSON"):
            self.assertIn(part, prompt)
        self.assertFalse(Path(args["cwd"]).exists())


    @patch("subprocess.run")
    def test_codex_image(self, run):
        def codex(cmd, **kwargs):
            work = Path(kwargs["cwd"])
            self.assertEqual(cmd[:7], ["codex", "exec", "--sandbox", "read-only",
                                      "--skip-git-repo-check", "--ephemeral", "--no-read-memories"])
            self.assertEqual(cmd[cmd.index("-C") + 1], str(work))
            self.assertNotIn("-m", cmd)
            self.assertEqual(cmd[-1], "-")
            self.assertFalse(kwargs["shell"])
            self.assertIn("识图", kwargs["input"].decode())
            image = Path(cmd[cmd.index("-i") + 1])
            self.assertEqual(image.parent, work)
            self.assertEqual(image.suffix, ".jpg")
            self.assertEqual(image.read_bytes(), b"\xff\xd8\xff\xd9")
            last = Path(cmd[cmd.index("-o") + 1])
            self.assertEqual(last.parent, work)
            last.write_text("看到了", encoding="utf-8")
            return subprocess.CompletedProcess(cmd, 0, b"ignore stdout")

        run.side_effect = codex
        with patch.object(gateway, "DEFAULT_CODEX_MODEL", ""):
            status, data = self.chat("codex-cli", [
                {"type": "text", "text": "识图"},
                {"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,/9j/2Q=="}}
            ])
        self.assertEqual(status, 200)
        self.assertEqual(data["choices"][0]["message"]["content"], "看到了")
        self.assertFalse(Path(run.call_args.kwargs["cwd"]).exists())

    @patch("subprocess.run")
    def test_gemini_image_and_limits(self, run):
        run.return_value = subprocess.CompletedProcess([], 0, b"  plain text\n")
        image = {"type": "image_url", "image_url": {"url": "data:image/png;base64,QQ=="}}
        status, data = self.chat(content=[image])
        self.assertEqual(status, 200)
        self.assertEqual(data["choices"][0]["message"]["content"], "plain text")
        cmd = run.call_args.args[0]
        self.assertEqual(cmd[cmd.index("--include-directories") + 1], run.call_args.kwargs["cwd"])
        self.assertIn(".png", run.call_args.kwargs["input"].decode())
        self.assertEqual(self.chat(content=[image] * 4)[0], 400)
        for url in ("https://example.org/photo", "data:image/png;base64,@@",
                    "data:image/webp;base64," + "AAAA" * 1747627):
            image["image_url"]["url"] = url
            self.assertEqual(self.chat(content=[image])[0], 400)
        run.assert_called_once()

    @patch("subprocess.run")
    def test_failure_and_timeout_are_sanitized(self, run):
        run.return_value = subprocess.CompletedProcess([], 1, b"partial", TOKEN.encode())
        self.assertEqual(self.chat()[0], 502)
        self.assertFalse(Path(run.call_args.kwargs["cwd"]).exists())
        run.side_effect = subprocess.TimeoutExpired(["codex"], 80, stderr=TOKEN.encode())
        self.assertEqual(self.chat("codex-cli")[0], 504)
        self.assertFalse(Path(run.call_args.kwargs["cwd"]).exists())

    @patch("subprocess.run")
    def test_secret_echo_and_invalid_json_are_discarded(self, run):
        api_key = "sk-proj-123456789012345678901234"
        for template, secret in (
            ("{}", TOKEN),
            ("{}", "-----BEGIN OPENSSH PRIVATE KEY-----"),
            ("{}", api_key),
            ("你的密钥是{}", api_key),
            ("_{}_", api_key),
            ("{}", "-----BEGIN PGP PRIVATE KEY BLOCK-----"),
        ):
            with self.subTest(template=template, secret=secret):
                output = json.dumps({"response": template.format(secret)}).encode()
                run.return_value = subprocess.CompletedProcess([], 0, output)
                status, data = self.chat()
                self.assertEqual(status, 502)
                self.assertNotIn(secret, str(data))
        run.return_value = subprocess.CompletedProcess([], 0, b"not JSON")
        self.assertEqual(self.chat(response_format={"type": "json_object"})[0], 502)

    @patch("subprocess.run")
    def test_credentials_in_model_never_reach_command_or_response(self, run):
        run.return_value = subprocess.CompletedProcess([], 0, b"ok")
        for secret in (TOKEN, "sk-proj-123456789012345678901234"):
            status, data = self.chat("gpt-" + secret)
            self.assertEqual(status, 400)
            self.assertNotIn(secret, str(data))
        run.assert_not_called()

    @patch("subprocess.run")
    def test_busy_returns_429_then_releases_slot(self, run):
        entered, release = threading.Event(), threading.Event()

        def blocked(*args, **kwargs):
            entered.set()
            release.wait(4)
            return subprocess.CompletedProcess([], 0, b"ok")

        run.side_effect = blocked
        with ThreadPoolExecutor(1) as pool:
            pending = pool.submit(self.chat)
            self.assertTrue(entered.wait(2))
            try:
                self.assertEqual(self.chat()[0], 429)
            finally:
                release.set()
            self.assertEqual(pending.result()[0], 200)
        self.assertEqual(self.chat()[0], 200)

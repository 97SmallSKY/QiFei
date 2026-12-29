# 启悱私有 CLI 网关

启悱把文字和图片发到自己的 HTTPS 域名，服务器用已登录的 Codex 或 Gemini 命令行工具回答。网关只提供非流式对话，不调用 Antigravity，不读取网页 Cookie。模型权限、额度和自动化使用限制取决于官方账号，请先确认账号允许个人自动调用。只把令牌交给自己的设备。

## 1. 安装并登录

以下命令适用于使用 systemd 管理服务的 Linux 服务器。先安装 Python 3.9+、Node.js 和 npm，进入项目的 `server/ai-gateway/` 目录。网关只用 Python 标准库。示例使用专用普通用户 `qifei`，已有同名专用账号时跳过创建命令。

```sh
sudo useradd --create-home --user-group --shell /bin/bash qifei
sudo npm install -g @openai/codex @google/gemini-cli
sudo -iu qifei
command -v codex gemini node
codex login --device-auth
codex login status
gemini
```

按 Codex 提示完成设备授权。在 Gemini 中选择 Google 账号登录，按提示完成 OAuth（浏览器授权），再输入 `/quit` 退出 Gemini。使用同一账号分别验证一次，只在两条命令都能得到回答后继续。

```sh
printf '请只回复 OK' | codex exec --sandbox read-only --skip-git-repo-check --ephemeral --no-read-memories -
printf '请只回复 OK' | gemini --approval-mode plan -o json -p '请直接回复。' -m gemini-2.5-flash
exit
```

只读模式会限制工具写入，临时目录会在请求结束时删除。CLI 仍可读取专用账号有权读取的文件，也会向官方服务发送问题和图片。不要把个人私钥、业务文件或额外工具插件放在专用账号下。

## 2. 生成令牌并启动

在管理员原来的终端执行。首次安装用 32 字节随机数生成 64 位十六进制令牌，保存到只有 root 可读写的环境文件。生成命令遇到已有文件会停止，升级时请保留原文件并跳过生成步骤。

```sh
sudo install -d -m 755 /opt/qifei-ai-gateway
sudo install -m 755 gateway.py /opt/qifei-ai-gateway/gateway.py
sudo python3 - <<'PY'
import os, secrets
os.umask(0o077)
with open("/etc/qifei-ai-gateway.env", "x") as f:
    f.write("QIFEI_GATEWAY_TOKEN=" + secrets.token_hex(32) + "\n")
PY
sudo chmod 600 /etc/qifei-ai-gateway.env
sudo install -m 644 qifei-ai-gateway.service.example /etc/systemd/system/qifei-ai-gateway.service
sudo systemctl daemon-reload
sudo systemctl enable --now qifei-ai-gateway
curl -fsS http://127.0.0.1:8787/health
```

看到 `{"status":"ok","backends":{"codex":true,"gemini":true}}` 表示服务能找到两个程序。健康检查不验证登录和模型权限。若程序路径不同，用 `sudoedit /etc/qifei-ai-gateway.env` 增加配置，每行写一个 `名称=值`，再运行 `sudo systemctl restart qifei-ai-gateway`。服务的 `PATH` 也需包含 Node.js 所在目录。

| 环境变量 | 默认值和用途 |
| --- | --- |
| `QIFEI_GATEWAY_TOKEN` | 必填，至少 16 个字符 |
| `QIFEI_GATEWAY_HOST`、`QIFEI_GATEWAY_PORT` | `127.0.0.1`、`8787`，只允许本机代理连接 |
| `QIFEI_GATEWAY_TIMEOUT_SEC` | 80 秒，允许 10 至 300 秒。启悱整次请求和读取各限 90 秒，连接和写入各限 30 秒 |
| `QIFEI_GATEWAY_MAX_CONCURRENCY` | 2，同时处理的请求数。等待 1 秒仍无空位返回 429 |
| `QIFEI_GATEWAY_MAX_BODY_BYTES` | 10485760，整个请求含 Base64 编码最多 10 MiB。JPEG、PNG、WebP 合计最多 3 张，每张解码后最多 5 MiB |
| `QIFEI_CODEX_BIN`、`QIFEI_GEMINI_BIN` | `codex`、`gemini`，可填可执行文件绝对路径 |
| `QIFEI_DEFAULT_CODEX_MODEL`、`QIFEI_DEFAULT_GEMINI_MODEL` | `codex-cli` 默认沿用本机模型，`gemini-cli` 默认用 `gemini-2.5-flash`。留空时由对应 CLI 选模型 |

## 3. 配置 HTTPS

将 `ai.your-domain.com` 换成自己的域名，域名解析到服务器。只开放代理需要的端口，禁止公网直接连接 8787。任选一种代理，不要记录授权头或请求体。

- **Caddy** 自动申请证书。让 80 和 443 端口可用，把 `Caddyfile.example` 中的站点块加入 `/etc/caddy/Caddyfile`，运行 `sudo caddy validate --config /etc/caddy/Caddyfile && sudo systemctl reload caddy`。
- **Nginx** 需要准备有效证书。在 `nginx.conf.example` 中改好域名、证书和私钥路径，安装到 `/etc/nginx/conf.d/qifei-ai-gateway.conf`，运行 `sudo nginx -t && sudo systemctl reload nginx`。

运行 `curl -i https://ai.your-domain.com/health` 应直接返回 200。运行 `curl -i https://ai.your-domain.com/v1/models` 不带令牌应返回 401。启悱拒绝跟随重定向。

## 4. 在启悱中测试和启用

1. 打开「笔记 → 设置 → AI 引擎设置 → 添加自定义 AI → 选择类型或套用预设」，选择「自建 CLI 网关（Codex / Gemini）」。
2. 先把「接口地址（Base URL）」改成 `https://ai.your-domain.com/v1`。启悱会自动追加 `/chat/completions`，修改地址会清空密钥框。
3. 「模型名称」填 `gemini-2.5-flash` 或 `codex-cli`。也可按账号权限使用 `gemini-cli`、`gemini-2.5-pro` 或 `gpt-5.3-codex`。
4. 在私密终端用 `sudo less /etc/qifei-ai-gateway.env` 查看令牌，只将等号后的值填入「API Key」。点「测试连接」，成功后点「保存」，再点引擎名称，确认显示「使用中」。

遇到 401 请检查令牌，413 请缩小图片，429 请稍后重试。502 表示 CLI 执行失败、回复不符合 JSON 对象要求或触发了密钥拦截，先以 `qifei` 身份重试第 1 步的两条命令。504 表示 CLI 推理超时。若需停用，在启悱选择「恢复默认」，运行 `sudo systemctl disable --now qifei-ai-gateway`，移除新增的代理站点并重新加载代理。

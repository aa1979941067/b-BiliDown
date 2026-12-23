# 云下载服务端（可选）

`cloud_server.py` 部署在 VPS 上，给 App 的「云下载」提供 API：服务器用绑定好的 B 站账号下载视频/音频、ffmpeg 合并，再由 App 取回。

接口（除 ping 外都要带 `X-Cloud-Token` 请求头）：

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/cloud/ping` | 健康检查 |
| GET | `/api/cloud/quota` | 今日额度 / 云端账号 |
| POST | `/api/cloud/cookie` | 绑定/更新 B 站 Cookie（需含 SESSDATA，服务端用 nav 校验） |
| POST | `/api/cloud/jobs` | 创建任务 `{id,url,quality,title}`；quality: best/1080/720/480/360/audio |
| GET | `/api/cloud/jobs/<id>` | 任务进度（phase/progress/state/error） |
| GET | `/api/cloud/file/<id>` | 取回完成的文件 |
| DELETE | `/api/cloud/jobs/<id>` | 取消 / 删除任务与临时文件 |
| GET | `/api/app/version` | App 最新版本信息（读 `app/version.json`） |
| GET | `/api/app/apk` | 下发最新 APK（`app/` 目录里 `version.json` 指定的文件） |

### 应用内更新

`app/version.json` 示例（发新版时改这里即可，无需改代码/重启服务）：

```json
{
  "versionCode": 9,
  "versionName": "1.2.0",
  "apk": "BiliDown-v1.2.0.apk",
  "size": 68500367,
  "sha256": "13d25ff78feb116907c53d12d1a92e1da9da66ea7f5b0e10a88eb6a69c8122f5",
  "notes": "本次更新内容（显示在 App 设置→关于 里）"
}
```

App 启动时静默请求 `/api/app/version`，`versionCode` 大于当前版本才提示；下载 `/api/app/apk` 后校验 `sha256`，再通过 FileProvider 交给系统安装器（用户需确认；Android 8+ 需允许「安装未知应用」）。

## 依赖

- Python 3.10+
- `pip install curl_cffi`
- `apt install ffmpeg`
- nginx（HTTPS 反代到 `127.0.0.1:8092`，路径 `/cloud/`）

## 部署（Ubuntu 22.04 示例）

```bash
apt-get update && apt-get install -y ffmpeg python3-pip nginx
python3 -m pip install curl_cffi

mkdir -p /opt/bili-cloud/files /opt/bili-cloud/jobs
# 把 cloud_server.py 放到 /opt/bili-cloud/
```

首次启动时会在 `/opt/bili-cloud/token.txt` 自动生成随机令牌（也可自行写入一个 48 位十六进制串）。

systemd（`bili-cloud.service`，按需改路径）：

```bash
cp bili-cloud.service /etc/systemd/system/
systemctl daemon-reload && systemctl enable --now bili-cloud
```

nginx 加上（在现有 HTTPS server 块里）：

```nginx
location ^~ /cloud/ {
    proxy_pass http://127.0.0.1:8092/;
    proxy_set_header Host $host;
    proxy_set_header X-Real-IP $remote_addr;
    proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
    proxy_buffering off;
    proxy_request_buffering off;
    proxy_read_timeout 600s;
    client_max_body_size 2m;
}
```

`install_vps.py` 只是一个把上面这段插进 nginx 配置的脚本，按你的环境自行修改或忽略。

## 绑定 B 站账号

需要一份包含 `SESSDATA`（以及 `bili_jct`、`DedeUserID`）的网页版 Cookie，并且账号要有大会员（否则只能拿到普通清晰度）。

两种方式：
1. 在 App 里：设置 → 哔哩哔哩账号 → 登录 B 站 / 手动粘贴 Cookie → 回设置 → 云下载 → 「上传本机登录信息」。
2. 直接 POST 到服务端：

```bash
curl -X POST -H "X-Cloud-Token: <token>" -H "Content-Type: application/json" \
  -d '{"cookie":"SESSDATA=...; bili_jct=...; DedeUserID=..."}' \
  https://your-cloud-host/cloud/api/cloud/cookie
```

服务端会用 B 站 nav 接口校验，成功后保存到 `/opt/bili-cloud/cookie.txt`（chmod 600）。

## 说明与限制

- 本服务用 **curl_cffi（Chrome TLS 指纹）** 直接调 B 站 Web API：机房 IP 上 yt-dlp 常被 412，B 站 CDN 也要求 `Referer` + `Range: bytes=0-`；媒体流经 ffmpeg `-c copy` 合并为 mp4
- 番剧 / 国创：服务端在海外时接口返回 -10403「抱歉您所在地区不可观看」，暂不支持云下载
- 额度按 B 站 mid 记在 `/opt/bili-cloud/usage.json`，每天 50MB，北京时间 0 点重置；匿名（未绑定账号）记在 key `"0"` 下
- 云端文件最多保留 24 小时，App 取回后也会 DELETE 任务；服务端定期清理过期文件与 60 天前的额度记录
- 任务串行执行（单 worker 队列），避免占满小带宽 VPS

## 安全提示

`cloud.token` 会被编进 App 里，并不是真正的秘密，只能挡住随手扫接口的人。请不要把你的真实服务器地址和 token 提交进公开仓库（放进 `local.properties`，已在 `.gitignore` 中）。

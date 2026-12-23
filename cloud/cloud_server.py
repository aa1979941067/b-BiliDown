#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""BiliDown cloud download service (runs on a VPS behind nginx under /cloud/).

Flow: app POSTs /api/cloud/jobs {id, url, quality, title} -> this service uses
Bilibili's web API (via curl_cffi with a Chrome TLS fingerprint) to pick the
requested quality, downloads DASH streams, merges with ffmpeg, stores the mp4
under files/<job_id>/ and lets the app fetch it at /api/cloud/file/<job_id>.

Quota: 50 MB per day per Bilibili account (mid), reset at 00:00 Asia/Shanghai.
"""
import base64
import json
import logging
import os
import queue
import random
import re
import secrets
import shutil
import subprocess
import threading
import time
import urllib.parse
from datetime import datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from zoneinfo import ZoneInfo

from curl_cffi import requests as cffi_requests

BASE = Path("/opt/bili-cloud")
FILES_DIR = BASE / "files"
JOBS_DIR = BASE / "jobs"
TOKEN_FILE = BASE / "token.txt"
COOKIE_FILE = BASE / "cookie.txt"
USAGE_FILE = BASE / "usage.json"
ACCOUNT_FILE = BASE / "account.json"
LOG_FILE = BASE / "cloud.log"
APP_DIR = BASE / "app"            # latest APK for in-app updates
APP_META = APP_DIR / "version.json"  # {"versionCode":9,"versionName":"1.2.0","apk":"...apk","sha256":"...","notes":"..."}

QUOTA_BYTES = 50 * 1024 * 1024
TZ = ZoneInfo("Asia/Shanghai")
JOB_TTL = 48 * 3600
FILE_TTL = 24 * 3600
DEFAULT_REFERER = "https://www.bilibili.com/"

for d in (BASE, FILES_DIR, JOBS_DIR, APP_DIR):
    d.mkdir(parents=True, exist_ok=True)

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s %(levelname)s %(message)s",
    handlers=[logging.StreamHandler(), logging.FileHandler(LOG_FILE, encoding="utf-8")],
)
log = logging.getLogger("bili-cloud")

LOCK = threading.RLock()
CANCELED = set()
JOB_QUEUE = queue.Queue()


# --------------------------------------------------------------------------- utils

def now_ts():
    return int(time.time())


def today_str():
    return datetime.now(TZ).strftime("%Y-%m-%d")


def read_json(path, default=None):
    try:
        with open(path, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return default


def write_json(path, obj):
    tmp = str(path) + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(obj, f, ensure_ascii=False)
    os.replace(tmp, path)


def fmt_mb(n):
    return "%.1f MB" % (float(n) / 1048576.0)


def sanitize_name(s, maxlen=48):
    s = re.sub(r'[\\/:*?"<>|\r\n\t]', " ", str(s or "")).strip()
    s = re.sub(r"\s+", " ", s)
    if len(s) > maxlen:
        s = s[:maxlen].rstrip()
    return s or "video"


class UserError(Exception):
    pass


class Canceled(Exception):
    pass


# --------------------------------------------------------------------------- quota

def load_usage():
    return read_json(USAGE_FILE, {"days": {}}) or {"days": {}}


def usage_key(account):
    return str(account["mid"]) if account else "0"


def used_today(mid_key):
    u = load_usage()
    return int(((u.get("days") or {}).get(today_str()) or {}).get(str(mid_key), 0))


def add_usage(mid_key, n):
    with LOCK:
        u = load_usage()
        days = u.setdefault("days", {})
        d = days.setdefault(today_str(), {})
        d[str(mid_key)] = int(d.get(str(mid_key), 0)) + int(n)
        write_json(USAGE_FILE, u)


# --------------------------------------------------------------------------- cookie/account

def load_cookie_header():
    try:
        return COOKIE_FILE.read_text(encoding="utf-8").strip().replace("\n", "").replace("\r", "")
    except Exception:
        return ""


def normalize_cookie(s):
    pairs = {}
    for part in str(s or "").split(";"):
        part = part.strip()
        if "=" not in part:
            continue
        k, v = part.split("=", 1)
        k, v = k.strip(), v.strip()
        if k:
            pairs[k] = v
    return "; ".join("%s=%s" % (k, v) for k, v in pairs.items())


def new_session():
    s = cffi_requests.Session(impersonate="chrome")
    try:
        s.get("https://www.bilibili.com/", timeout=15)
    except Exception:
        pass
    return s


def merged_cookie(s, user_cookie=None):
    pairs = {}
    try:
        for k, v in s.cookies.get_dict().items():
            pairs[k] = v
    except Exception:
        pass
    for part in str(user_cookie or "").split(";"):
        part = part.strip()
        if "=" in part:
            k, v = part.split("=", 1)
            if k.strip():
                pairs[k.strip()] = v.strip()
    return "; ".join("%s=%s" % (k, v) for k, v in pairs.items())


def api_get(s, url, params=None, cookie=None, referer=DEFAULT_REFERER, timeout=25):
    headers = {}
    if referer:
        headers["Referer"] = referer
    if cookie:
        headers["Cookie"] = cookie
    return s.get(url, params=params, headers=headers, timeout=timeout)


def fetch_nav(cookie):
    s = new_session()
    hdr = merged_cookie(s, cookie)
    r = api_get(s, "https://api.bilibili.com/x/web-interface/nav", cookie=hdr)
    d = r.json()
    if d.get("code") != 0:
        raise RuntimeError(d.get("message") or "nav error")
    data = d.get("data") or {}
    if not data.get("isLogin"):
        return None
    vip_status = int(data.get("vipStatus") or 0)
    vip_label = (data.get("vip_label") or {}).get("text") or ("大会员" if vip_status == 1 else "普通账号")
    return {
        "mid": int(data.get("mid") or 0),
        "uname": data.get("uname") or "",
        "isVip": vip_status == 1,
        "vipLabel": vip_label,
        "checkedAt": now_ts(),
    }


def get_account(force=False):
    """Returns (account_or_None, cookie_invalid_bool)."""
    cookie = load_cookie_header()
    if not cookie:
        return None, False
    cached = read_json(ACCOUNT_FILE, {}) or {}
    if not force and cached.get("mid") and now_ts() - int(cached.get("checkedAt") or 0) < 600:
        return cached, False
    try:
        acc = fetch_nav(cookie)
    except Exception as e:
        log.warning("nav check failed: %s", e)
        if cached.get("mid"):
            return cached, False
        return None, False
    if acc:
        write_json(ACCOUNT_FILE, acc)
        return acc, False
    write_json(ACCOUNT_FILE, {})
    return None, True


# --------------------------------------------------------------------------- bilibili api

def dm_params():
    rnd = random.randint(0, 114)
    wh = [2 * 1920 + 2 * 1080 + 3 * rnd, 4 * 1920 - 1080 + rnd, rnd]
    rnd2 = random.randint(0, 514)
    of = [3 * 10 + 2 * 10 + rnd2, 4 * 10 - 4 * 10 + 2 * rnd2, rnd2]
    return {
        "dm_img_list": "[]",
        "dm_img_str": base64.b64encode("".join(random.choices("abcdefghijklmnopqrstuvwxyz0123456789", k=random.randint(16, 48))).encode())[:-2].decode(),
        "dm_cover_img_str": base64.b64encode("".join(random.choices("abcdefghijklmnopqrstuvwxyz0123456789", k=random.randint(32, 96))).encode())[:-2].decode(),
        "dm_img_inter": json.dumps({"ds": [], "wh": wh, "of": of}, separators=(",", ":")),
    }


def select_streams(dash, quality):
    videos = dash.get("video") or []
    audios = dash.get("audio") or []
    audio = max(audios, key=lambda x: (x.get("bandwidth") or 0)) if audios else None
    if quality == "audio":
        return None, audio
    limits = {"1080": 1920, "720": 1280, "480": 852, "360": 640}
    lim = limits.get(quality)
    cand = list(videos)
    if lim and videos:
        fit = [v for v in videos if max(int(v.get("width") or 0), int(v.get("height") or 0)) <= lim]
        if fit:
            cand = fit
        else:
            lowest = min(int(v.get("id") or 0) for v in videos)
            cand = [v for v in videos if int(v.get("id") or 0) == lowest] or videos
    if not cand:
        return None, audio
    best_id = max(int(v.get("id") or 0) for v in cand)
    top = [v for v in cand if int(v.get("id") or 0) == best_id]

    def codec_rank(v):
        c = str(v.get("codecs") or "")
        if c.startswith("avc1"):
            return 0
        if c.startswith("hvc1") or c.startswith("hev1"):
            return 1
        return 2

    video = min(top, key=lambda v: (codec_rank(v), -(int(v.get("bandwidth") or 0))))
    return video, audio


def resolve_video(s, cookie_hdr, url, quality):
    parsed = urllib.parse.urlparse(url)
    qs = urllib.parse.parse_qs(parsed.query)
    if "bangumi" in parsed.path or "bangumi" in parsed.netloc:
        raise UserError("番剧/国创受 B 站地区限制（服务器在海外），云下载暂不支持；请改用本地下载。")

    m = re.search(r"(BV[0-9A-Za-z]{10})", url)
    view_params = {}
    if m:
        view_params["bvid"] = m.group(1)
    else:
        m2 = re.search(r"/video/av(\d+)", url, re.I)
        if m2:
            view_params["aid"] = m2.group(1)
        else:
            raise UserError("无法识别链接：云下载目前只支持普通视频（BV/av 号）。")

    r = api_get(s, "https://api.bilibili.com/x/web-interface/view", params=view_params, cookie=cookie_hdr)
    j = r.json()
    if j.get("code") != 0:
        raise UserError("读取视频信息失败：%s" % (j.get("message") or j.get("code")))
    data = j.get("data") or {}
    bvid = data.get("bvid") or ""
    aid = data.get("aid")
    title = data.get("title") or "video"
    duration = int(data.get("duration") or 0)
    pages = data.get("pages") or []
    pno = 1
    try:
        pno = max(1, int((qs.get("p") or ["1"])[0]))
    except Exception:
        pno = 1
    cid = data.get("cid")
    if pno > 1 and len(pages) >= pno:
        cid = pages[pno - 1].get("cid") or cid
    referer = "https://www.bilibili.com/video/%s%s" % (bvid, ("?p=%d" % pno) if pno > 1 else "")

    params = {
        "cid": cid,
        "qn": 127,
        "fnval": 4048,
        "fnver": 0,
        "fourk": 1,
        "try_look": 1,
    }
    if bvid:
        params["bvid"] = bvid
    else:
        params["aid"] = aid
    params.update(dm_params())
    r = api_get(s, "https://api.bilibili.com/x/player/playurl", params=params, cookie=cookie_hdr, referer=referer)
    j = r.json()
    if j.get("code") != 0:
        raise UserError("获取播放地址失败：%s" % (j.get("message") or j.get("code")))
    data = j.get("data") or {}
    dash = data.get("dash")
    if not dash:
        raise UserError("B 站未返回可用清晰度（可能被风控限制，请稍后重试）。")
    video, audio = select_streams(dash, quality)
    if quality == "audio":
        if not audio:
            raise UserError("没有可用的音频流。")
    elif not video:
        raise UserError("没有可用的视频流。")
    return {
        "title": title,
        "bvid": bvid or ("av%s" % aid),
        "duration": duration,
        "referer": referer,
        "video": video,
        "audio": audio,
    }


def probe_size(s, url, referer, cookie_hdr):
    try:
        r = s.get(url, headers={"Referer": referer, "Cookie": cookie_hdr, "Range": "bytes=0-0"}, timeout=25)
        cr = r.headers.get("content-range") or ""
        if "/" in cr:
            return int(cr.rsplit("/", 1)[1])
        cl = r.headers.get("content-length")
        if cl and r.status_code in (200, 206):
            return int(cl)
    except Exception as e:
        log.warning("probe_size failed: %s", e)
    return 0


def stream_download(s, urls, referer, cookie_hdr, dest, on_bytes, job_id):
    if isinstance(urls, str):
        urls = [urls]
    urls = [u for u in urls if u]
    if not urls:
        raise UserError("没有可用的媒体地址。")
    last_code = None
    for attempt in range(6):
        url = urls[attempt % len(urls)]
        r = s.get(url, headers={"Referer": referer, "Cookie": cookie_hdr, "Range": "bytes=0-"}, timeout=(15, 120), stream=True)
        try:
            if r.status_code in (200, 206):
                with open(dest, "wb") as f:
                    for chunk in r.iter_content(128 * 1024):
                        if not chunk:
                            continue
                        if job_id in CANCELED:
                            raise Canceled()
                        f.write(chunk)
                        on_bytes(len(chunk))
                return
            last_code = r.status_code
            log.warning("stream HTTP %s (attempt %d) %s", last_code, attempt + 1, url.split("/")[2])
        finally:
            try:
                r.close()
            except Exception:
                pass
        if job_id in CANCELED:
            raise Canceled()
        time.sleep(1.5)
    raise UserError("媒体文件下载失败（HTTP %s），可能是 B 站 CDN 临时限制，请稍后重试。" % last_code)


def merge_streams(vpath, apath, out_path):
    cmd = ["ffmpeg", "-y", "-loglevel", "error", "-i", str(vpath), "-i", str(apath),
           "-c", "copy", "-movflags", "+faststart", str(out_path)]
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=300)
    if r.returncode != 0:
        raise RuntimeError("ffmpeg 合并失败：%s" % (r.stderr or "").strip()[-200:])


def mux_audio(apath, out_path):
    cmd = ["ffmpeg", "-y", "-loglevel", "error", "-i", str(apath), "-c", "copy", str(out_path)]
    r = subprocess.run(cmd, capture_output=True, text=True, timeout=300)
    if r.returncode != 0:
        raise RuntimeError("ffmpeg 封装失败：%s" % (r.stderr or "").strip()[-200:])


# --------------------------------------------------------------------------- jobs

def job_path(job_id):
    return JOBS_DIR / ("%s.json" % job_id)


def read_job(job_id):
    return read_json(job_path(job_id), None)


def update_job(job_id, **kw):
    with LOCK:
        j = read_job(job_id)
        if not j:
            return
        j.update(kw)
        j["updatedAt"] = now_ts()
        write_json(job_path(job_id), j)


def cleanup_job_files(job_id):
    d = FILES_DIR / job_id
    try:
        if d.exists():
            shutil.rmtree(d, ignore_errors=True)
    except Exception:
        pass


def run_job(job_id):
    job = read_job(job_id)
    if not job:
        return
    if job_id in CANCELED:
        cleanup_job_files(job_id)
        return

    def upd(**kw):
        if job_id in CANCELED:
            return
        update_job(job_id, **kw)

    s = None
    jobdir = FILES_DIR / job_id
    try:
        upd(state="running", phase="解析视频", progress=0)
        s = new_session()
        cookie_hdr = merged_cookie(s, load_cookie_header())
        acc, invalid = get_account()
        if invalid:
            raise UserError("云端 B 站登录信息已失效，请在 App「设置 → 云下载」里重新上传登录信息。")
        mid_key = usage_key(acc)
        remaining = QUOTA_BYTES - used_today(mid_key)
        if remaining <= 0:
            raise UserError("今日云下载额度已用完（50MB/天，明天 0 点重置）。")

        quality = job.get("quality") or "best"
        meta = resolve_video(s, cookie_hdr, job.get("url") or "", quality)
        if job_id in CANCELED:
            raise Canceled()
        video = meta.get("video")
        audio = meta.get("audio")
        referer = meta["referer"]
        upd(title=meta.get("title") or job.get("title") or "video", bvid=meta.get("bvid"), phase="准备下载", progress=2)

        size_v = probe_size(s, video["baseUrl"], referer, cookie_hdr) if video else 0
        size_a = probe_size(s, audio["baseUrl"], referer, cookie_hdr) if audio else 0
        dur = int(meta.get("duration") or 0)
        est_v = size_v or (int(video.get("bandwidth") or 0) * dur // 8 if video else 0)
        est_a = size_a or (int(audio.get("bandwidth") or 0) * dur // 8 if audio else 0)
        total_est = est_v + est_a
        if total_est > 0 and total_est > remaining:
            raise UserError("所选清晰度预计约 %s，超过今日剩余额度 %s（每天 50MB）。请选更低清晰度或明天再试。"
                            % (fmt_mb(total_est), fmt_mb(remaining)))

        jobdir.mkdir(parents=True, exist_ok=True)
        done = [0]
        last = [0.0]
        total = [max(total_est, 1)]

        def on_bytes(n):
            done[0] += n
            t = time.time()
            if t - last[0] >= 1.0:
                last[0] = t
                p = min(90, int(done[0] * 90 / total[0]))
                upd(phase="下载中", progress=p)

        upd(phase="下载中", progress=3)
        if video is not None:
            vurls = [video.get("baseUrl")] + list(video.get("backupUrl") or [])
            stream_download(s, vurls, referer, cookie_hdr, jobdir / "v.m4s", on_bytes, job_id)
        if audio is not None:
            aurls = [audio.get("baseUrl")] + list(audio.get("backupUrl") or [])
            stream_download(s, aurls, referer, cookie_hdr, jobdir / "a.m4s", on_bytes, job_id)
        if job_id in CANCELED:
            raise Canceled()

        upd(phase="合并中", progress=93)
        title_clean = sanitize_name(meta.get("title") or "video")
        bvid = meta.get("bvid") or "video"
        if video is not None:
            w = int(video.get("width") or 0)
            h = int(video.get("height") or 0)
            out_name = "%s [%s] [%dx%d].mp4" % (title_clean, bvid, w, h)
            out_path = jobdir / out_name
            merge_streams(jobdir / "v.m4s", jobdir / "a.m4s", out_path)
        else:
            out_name = "%s [%s] [audio].m4a" % (title_clean, bvid)
            out_path = jobdir / out_name
            mux_audio(jobdir / "a.m4s", out_path)
        for tmp in (jobdir / "v.m4s", jobdir / "a.m4s"):
            try:
                if tmp.exists():
                    tmp.unlink()
            except Exception:
                pass

        size = out_path.stat().st_size
        remaining2 = QUOTA_BYTES - used_today(mid_key)
        if size > remaining2:
            try:
                out_path.unlink()
            except Exception:
                pass
            raise UserError("文件 %s 超过今日剩余额度 %s，已取消（每天 50MB）。请选择更低清晰度。"
                            % (fmt_mb(size), fmt_mb(remaining2)))
        add_usage(mid_key, size)
        upd(state="done", phase="已完成", progress=100, filename=out_name, size=size,
            width=int(video.get("width") or 0) if video else 0,
            height=int(video.get("height") or 0) if video else 0,
            audioOnly=video is None)
        log.info("job %s done: %s (%s)", job_id, out_name, fmt_mb(size))
    except Canceled:
        cleanup_job_files(job_id)
        log.info("job %s canceled", job_id)
    except UserError as e:
        upd(state="error", error=str(e), phase="")
        log.info("job %s error: %s", job_id, e)
    except Exception as e:
        log.exception("job %s failed", job_id)
        upd(state="error", error="服务器错误：%s" % str(e)[:150], phase="")
    finally:
        if job_id in CANCELED:
            cleanup_job_files(job_id)
        CANCELED.discard(job_id)
        try:
            if s is not None:
                s.close()
        except Exception:
            pass


def worker_loop():
    while True:
        job_id = JOB_QUEUE.get()
        try:
            run_job(job_id)
        except Exception:
            log.exception("worker crash on %s", job_id)
        finally:
            JOB_QUEUE.task_done()


def cleaner_loop():
    while True:
        time.sleep(900)
        try:
            now = time.time()
            for f in JOBS_DIR.glob("*.json"):
                try:
                    j = read_json(f, {}) or {}
                    st = j.get("state")
                    ts = float(j.get("updatedAt") or j.get("createdAt") or 0)
                    if st in ("done", "error") and now - ts > JOB_TTL:
                        cleanup_job_files(f.stem)
                        f.unlink(missing_ok=True)
                    elif now - ts > 7 * 86400:
                        cleanup_job_files(f.stem)
                        f.unlink(missing_ok=True)
                except Exception:
                    pass
            for d in FILES_DIR.iterdir():
                try:
                    if d.is_dir() and now - d.stat().st_mtime > FILE_TTL:
                        # only if its job isn't active
                        j = read_job(d.name)
                        if not j or j.get("state") in ("done", "error"):
                            shutil.rmtree(d, ignore_errors=True)
                except Exception:
                    pass
            u = load_usage()
            days = u.get("days") or {}
            cutoff = (datetime.now(TZ) - timedelta(days=60)).strftime("%Y-%m-%d")
            for day in list(days.keys()):
                if day < cutoff:
                    days.pop(day, None)
            write_json(USAGE_FILE, {"days": days})
        except Exception:
            log.exception("cleaner error")


# --------------------------------------------------------------------------- http

class Handler(BaseHTTPRequestHandler):
    server_version = "BiliCloud/1.0"
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        log.info("%s - %s", self.address_string(), fmt % args)

    # -- helpers ------------------------------------------------------------
    def token_ok(self, query):
        try:
            expected = TOKEN_FILE.read_text(encoding="utf-8").strip()
        except Exception:
            expected = ""
        given = self.headers.get("X-Cloud-Token") or (query.get("token") or [""])[0]
        return bool(expected) and bool(given) and secrets.compare_digest(expected, given)

    def send_json(self, code, obj):
        body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            self.wfile.write(body)
        except Exception:
            pass

    def read_body_json(self):
        try:
            n = int(self.headers.get("Content-Length") or 0)
        except Exception:
            n = 0
        if n <= 0 or n > 1024 * 1024:
            return {}
        raw = self.rfile.read(n)
        try:
            return json.loads(raw.decode("utf-8"))
        except Exception:
            return {}

    def path_parts(self):
        u = urllib.parse.urlparse(self.path)
        return u.path, urllib.parse.parse_qs(u.query)

    # -- GET ----------------------------------------------------------------
    def do_GET(self):
        path, query = self.path_parts()
        if not self.token_ok(query):
            self.send_json(401, {"ok": False, "error": "unauthorized"})
            return
        try:
            if path == "/api/cloud/ping":
                self.send_json(200, {"ok": True, "service": "bili-cloud", "version": "1.0"})
            elif path == "/api/cloud/quota":
                self.handle_quota()
            elif path.startswith("/api/cloud/jobs/"):
                job_id = path[len("/api/cloud/jobs/"):].strip("/")
                job = read_job(job_id)
                if not job:
                    self.send_json(404, {"ok": False, "error": "任务不存在或已过期"})
                else:
                    self.send_json(200, {"ok": True, "job": job})
            elif path.startswith("/api/cloud/file/"):
                self.handle_file(path[len("/api/cloud/file/"):].strip("/"))
            elif path == "/api/app/version":
                self.handle_app_version()
            elif path == "/api/app/apk":
                self.handle_app_apk()
            else:
                self.send_json(404, {"ok": False, "error": "not found"})
        except Exception as e:
            log.exception("GET %s failed", path)
            self.send_json(500, {"ok": False, "error": "服务器错误：%s" % str(e)[:120]})

    def handle_quota(self):
        acc, invalid = get_account()
        key = usage_key(acc)
        used = used_today(key)
        self.send_json(200, {
            "ok": True,
            "limit": QUOTA_BYTES,
            "used": used,
            "remaining": max(0, QUOTA_BYTES - used),
            "date": today_str(),
            "cookieInvalid": bool(invalid),
            "account": acc,
        })

    def handle_file(self, job_id):
        job = read_job(job_id)
        if not job or job.get("state") != "done":
            self.send_json(404, {"ok": False, "error": "文件不存在或已过期"})
            return
        fn = job.get("filename") or ""
        fp = FILES_DIR / job_id / fn
        if not fn or not fp.is_file():
            self.send_json(404, {"ok": False, "error": "文件不存在或已过期"})
            return
        size = fp.stat().st_size
        ctype = "video/mp4" if fn.lower().endswith(".mp4") else "audio/mp4"
        self.send_response(200)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(size))
        self.send_header("Accept-Ranges", "none")
        self.send_header("Content-Disposition", "attachment; filename*=UTF-8''" + urllib.parse.quote(fn))
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            with open(fp, "rb") as f:
                while True:
                    chunk = f.read(128 * 1024)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
        except (BrokenPipeError, ConnectionResetError):
            log.info("client disconnected during file %s", job_id)

    def handle_app_version(self):
        meta = read_json(APP_META, {}) or {}
        name = str(meta.get("apk") or "")
        fp = APP_DIR / name if name else None
        if not name or fp is None or not fp.is_file():
            self.send_json(404, {"ok": False, "error": "尚未发布新版安装包"})
            return
        self.send_json(200, {
            "ok": True,
            "versionCode": int(meta.get("versionCode") or 0),
            "versionName": str(meta.get("versionName") or ""),
            "size": fp.stat().st_size,
            "sha256": str(meta.get("sha256") or ""),
            "notes": str(meta.get("notes") or ""),
        })

    def handle_app_apk(self):
        meta = read_json(APP_META, {}) or {}
        name = str(meta.get("apk") or "")
        fp = APP_DIR / name if name else None
        if not name or fp is None or not fp.is_file():
            self.send_json(404, {"ok": False, "error": "尚未发布新版安装包"})
            return
        size = fp.stat().st_size
        self.send_response(200)
        self.send_header("Content-Type", "application/vnd.android.package-archive")
        self.send_header("Content-Length", str(size))
        self.send_header("Content-Disposition", 'attachment; filename="BiliDown.apk"')
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        try:
            with open(fp, "rb") as f:
                while True:
                    chunk = f.read(256 * 1024)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
        except (BrokenPipeError, ConnectionResetError):
            log.info("client disconnected during apk download")

    # -- POST ---------------------------------------------------------------
    def do_POST(self):
        path, query = self.path_parts()
        if not self.token_ok(query):
            self.send_json(401, {"ok": False, "error": "unauthorized"})
            return
        try:
            body = self.read_body_json()
            if path == "/api/cloud/jobs":
                self.handle_create_job(body)
            elif path == "/api/cloud/cookie":
                self.handle_cookie(body)
            else:
                self.send_json(404, {"ok": False, "error": "not found"})
        except Exception as e:
            log.exception("POST %s failed", path)
            self.send_json(500, {"ok": False, "error": "服务器错误：%s" % str(e)[:120]})

    def handle_cookie(self, body):
        cookie = normalize_cookie(body.get("cookie") or "")
        if "SESSDATA=" not in cookie or "SESSDATA=;" in cookie or cookie.strip() == "":
            self.send_json(400, {"ok": False, "error": "Cookie 里缺少 SESSDATA"})
            return
        try:
            acc = fetch_nav(cookie)
        except Exception as e:
            self.send_json(400, {"ok": False, "error": "验证失败：%s" % str(e)[:100]})
            return
        if not acc:
            self.send_json(400, {"ok": False, "error": "Cookie 无效或已过期（B 站返回未登录）"})
            return
        COOKIE_FILE.write_text(cookie, encoding="utf-8")
        try:
            os.chmod(COOKIE_FILE, 0o600)
        except Exception:
            pass
        write_json(ACCOUNT_FILE, acc)
        self.send_json(200, {"ok": True, "account": acc})

    def handle_create_job(self, body):
        job_id = str(body.get("id") or "").strip()
        if not re.fullmatch(r"[A-Za-z0-9_-]{8,64}", job_id):
            self.send_json(400, {"ok": False, "error": "任务 ID 不合法"})
            return
        url = str(body.get("url") or "").strip()
        if not url.lower().startswith("http"):
            self.send_json(400, {"ok": False, "error": "链接不合法"})
            return
        if "bilibili.com" not in url and "b23.tv" not in url:
            self.send_json(400, {"ok": False, "error": "只支持 B 站链接"})
            return
        quality = str(body.get("quality") or "best").lower().replace("p", "")
        if quality not in ("best", "1080", "720", "480", "360", "audio"):
            quality = "best"
        with LOCK:
            if read_job(job_id):
                self.send_json(409, {"ok": False, "error": "任务已存在"})
                return
            job = {
                "id": job_id,
                "state": "queued",
                "phase": "排队中",
                "progress": 0,
                "url": url,
                "quality": quality,
                "title": str(body.get("title") or "")[:200],
                "createdAt": now_ts(),
                "updatedAt": now_ts(),
            }
            write_json(job_path(job_id), job)
        JOB_QUEUE.put(job_id)
        self.send_json(200, {"ok": True, "job": job})

    # -- DELETE -------------------------------------------------------------
    def do_DELETE(self):
        path, query = self.path_parts()
        if not self.token_ok(query):
            self.send_json(401, {"ok": False, "error": "unauthorized"})
            return
        try:
            if path.startswith("/api/cloud/jobs/"):
                job_id = path[len("/api/cloud/jobs/"):].strip("/")
                with LOCK:
                    CANCELED.add(job_id)
                    cleanup_job_files(job_id)
                    p = job_path(job_id)
                    try:
                        p.unlink(missing_ok=True)
                    except Exception:
                        pass
                self.send_json(200, {"ok": True})
            else:
                self.send_json(404, {"ok": False, "error": "not found"})
        except Exception as e:
            log.exception("DELETE %s failed", path)
            self.send_json(500, {"ok": False, "error": "服务器错误：%s" % str(e)[:120]})


def main():
    if not TOKEN_FILE.exists() or TOKEN_FILE.stat().st_size < 16:
        TOKEN_FILE.write_text(secrets.token_hex(24), encoding="utf-8")
        os.chmod(TOKEN_FILE, 0o600)
    threading.Thread(target=worker_loop, daemon=True).start()
    threading.Thread(target=cleaner_loop, daemon=True).start()
    srv = ThreadingHTTPServer(("127.0.0.1", 8092), Handler)
    srv.daemon_threads = True
    log.info("bili-cloud listening on 127.0.0.1:8092")
    srv.serve_forever()


if __name__ == "__main__":
    main()

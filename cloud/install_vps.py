#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""One-off VPS setup: add the nginx /cloud/ location for the bili-cloud service.

Edit CONF below to point at your own nginx site config (e.g. /etc/nginx/sites-available/default).
"""
import shutil
import subprocess
import sys

CONF = "/etc/nginx/sites-enabled/default"
BACKUP = "/opt/bili-cloud/jm-license.conf.bak"
BLOCK = """
    location ^~ /cloud/ {
        proxy_pass http://127.0.0.1:8092/;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        proxy_buffering off;
        proxy_request_buffering off;
        proxy_connect_timeout 10s;
        proxy_read_timeout 600s;
        proxy_send_timeout 600s;
        client_max_body_size 2m;
    }

    location / {
"""

t = open(CONF, encoding="utf-8").read()
if "/cloud/" in t and "127.0.0.1:8092" in t:
    print("cloud location already present")
else:
    shutil.copy(CONF, BACKUP)
    if "    location / {" not in t:
        print("unexpected config: no '    location / {'")
        sys.exit(1)
    t = t.replace("    location / {\n", BLOCK.lstrip("\n") + "\n", 1)
    open(CONF, "w", encoding="utf-8").write(t)
    print("patched nginx config")

r = subprocess.run(["nginx", "-t"], capture_output=True, text=True)
print("nginx -t rc", r.returncode, (r.stderr or "").strip()[-300:])
if r.returncode == 0:
    r = subprocess.run(["systemctl", "reload", "nginx"], capture_output=True, text=True)
    print("reload rc", r.returncode, (r.stderr or "").strip()[-200:])

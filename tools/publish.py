"""Verify an InvestDesk release. Only --publish enables Storage writes."""
import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "cn.investdesk.mobile"
CERT = "a8f554f2dc20e9b18a3e172df4e1a22798422a6022b1b7f31a54a9b3f69df753"
BUCKET = "investdesk-updates"
META = "latest.json"
MAX_APK = 128 * 1024 * 1024


def require(ok, message):
    if not ok:
        raise ValueError(message)


def version(text):
    require(isinstance(text, str) and re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", text), "版本格式错误")
    return tuple(map(int, text.split(".")))


def local():
    url = (ROOT / ".local/update-storage.txt").read_text("utf-8-sig").strip()
    require(re.fullmatch(r"https://[a-zA-Z0-9.-]+(?::[0-9]{1,5})?/storage/v1/object/public/" + BUCKET, url),
            "请检查公开桶地址")
    gradle = (ROOT / "app/build.gradle").read_text("utf-8")
    name, = re.findall(r"(?m)^\s*versionName\s+'([0-9.]+)'\s*$", gradle)
    code, = re.findall(r"(?m)^\s*versionCode\s+([0-9]+)\s*$", gradle)
    version(name)
    require(0 < int(code) <= 2147483647, "版本号超出范围")
    apk = ROOT / "dist" / f"InvestDesk-{name}.apk"
    require(0 < apk.stat().st_size <= MAX_APK, "APK 大小异常")
    data = apk.read_bytes()
    sdk = Path(os.environ.get("ANDROID_HOME") or Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk")
    build = sdk / "build-tools/36.0.0"
    java = Path(os.environ.get("JAVA_HOME") or Path(os.environ["ProgramFiles"]) / "Android/Android Studio/jbr")

    def run(*cmd):
        return subprocess.check_output(cmd, stderr=subprocess.STDOUT, timeout=45).decode("utf-8", "replace")

    badge = run(build / "aapt.exe", "dump", "badging", apk)
    require(badge.startswith(f"package: name='{PACKAGE}' versionCode='{code}' versionName='{name}'"),
            "APK 包名或版本与源码不符")
    cert = run(java / "bin/java.exe", "-jar", build / "lib/apksigner.jar", "verify", "--print-certs", apk)
    require(re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-f]+)", cert) == [CERT], "签名证书不符")
    resources = run(build / "aapt2.exe", "dump", "resources", apk)
    require(re.search(r'string/update_storage_base\s+\(\) "' + re.escape(url) + '"', resources),
            "APK 内置更新地址与目标不符")
    require(data == apk.read_bytes(), "检查期间 APK 有变化")
    manifest = dict(packageName=PACKAGE, version=name, versionCode=int(code),
                    size=len(data), sha256=hashlib.sha256(data).hexdigest())
    return url, apk.name, data, manifest


def request(base, name, data=None, key=None):
    # Fixed HTTPS origin. Never follow a redirect or send credentials on public reads.
    write = data is not None
    server = urlsplit(base)
    path = "/storage/v1/object/" + ("" if write else "public/") + BUCKET + "/" + name
    headers = {"Accept-Encoding": "identity", "Cache-Control": "no-cache"}
    if write:
        headers.update({"apikey": key, "x-upsert": "true" if name == META else "false",
                        "Cache-Control": "max-age=0, must-revalidate" if name == META else "max-age=3600",
                        "Content-Type": "application/json" if name == META else "application/vnd.android.package-archive"})
        if not key.startswith("sb_secret_"):
            headers["Authorization"] = "Bearer " + key
    conn = http.client.HTTPSConnection(server.hostname, server.port, timeout=75)
    try:
        conn.request("POST" if write else "GET", path, body=data, headers=headers)
        response = conn.getresponse()
        limit = MAX_APK if not write and name != META and response.status == 200 else 16384
        body = response.read(limit + 1)
        require(len(body) <= limit, "响应过大")
        if not write and name != META and response.status in (400, 404):
            error = json.loads(body)
            if error.get("error") == "not_found" and error.get("message") == "Object not found":
                return None
        require(response.status in ((200, 201) if write else (200,)), f"{name} HTTP {response.status}")
        return body
    finally:
        conn.close()


def current(old, target):
    if old == target:
        return True
    require(old.get("packageName") == PACKAGE and type(old.get("versionCode")) is int
            and 0 < old["versionCode"] < target["versionCode"]
            and version(old.get("version")) < version(target["version"]),
            "清单不匹配、同版本内容不同或线上已有更新版本，已停止")
    return False


def prompt(url, apk, digest):
    from tkinter import Tk, simpledialog
    window = Tk()
    window.withdraw()
    try:
        key = simpledialog.askstring("投研台 · Supabase 上传",
                                     f"{url}\n{apk}  和  {META}\nSHA-256  {digest}\n\n"
                                     "核对目标后输入有上传权限的 Key，仅用于本次发布",
                                     show="●", parent=window)
        key = (key or "").strip().removeprefix("Bearer ").strip()
        require(re.fullmatch(r"(?:eyJ[\w-]+\.[\w-]+\.[\w-]+|sb_secret_[\w-]{16,})", key, re.ASCII),
                "输入已取消或 Key 格式无效")
        return key
    finally:
        window.destroy()


def release(url, apk, data, target, publish=False):
    print(url, apk, json.dumps(target), sep="\n")
    old = json.loads(request(url, META))
    latest = current(old, target)
    existing = request(url, apk)
    require(existing is None or existing == data, "同名 APK 内容不同，保留原文件")
    if latest and existing == data:
        print("公开清单和 APK 逐字节检查通过，已是当前版本")
        return
    if not publish:
        print("只读检查完成，尚未发布。发布时追加 --publish")
        return
    key = prompt(url, apk, target["sha256"])
    require(json.loads(request(url, META)) == old, "等待期间线上清单有变化，请重新检查")

    def upload(name, content):
        request(url, name, content, key)
        for pause in (0, 1, 3):
            time.sleep(pause)
            if request(url, name) == content:
                print(name, "已上传并通过公开下载校验")
                return
        raise ValueError(name + " 公开下载校验失败")

    if existing is None:
        upload(apk, data)
    else:
        require(request(url, apk) == data, "已上传的 APK 有变化")
    require(json.loads(request(url, META)) == old, "线上清单已变化，停止更新清单")
    if not latest:
        upload(META, json.dumps(target, separators=(",", ":")).encode())


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--publish", action="store_true", help="在本地窗口输入 Key 并发布")
    args = parser.parse_args()
    try:
        release(*local(), publish=args.publish)
    except ValueError as exc:
        sys.exit(str(exc))
    except Exception as exc:
        sys.exit("发布检查中止，错误类型 " + type(exc).__name__)

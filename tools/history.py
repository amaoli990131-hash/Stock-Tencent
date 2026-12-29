"""Build pre-adjusted daily histories from Sohu batches and Tencent close quotes.

Run after the market closes: python tools/history.py
Requires Python 3.10+, requests and the exchange directory from universe.py.
Rerunning the same Beijing day reads successful downloads from the local cache.

Default: Sohu batches, ten stocks per request at most once a second. Their
raw prices are adjusted by the ratio of reference close to prior raw close,
including any missing final session from the Tencent post-close snapshot.
--source tencent: request pre-adjusted histories one stock at a time instead.
Alternate adjusted feeds use different rounding and ex-dividend conventions.
The 2026-12-29 snapshot has 3,626 Sohu, 1,594 Tencent, 2 BaoStock and 2
Eastmoney histories. Every published lot represents 100 shares.
"""
import argparse
import gzip
import json
import math
import re
import struct
import threading
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

import requests

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
DATE = datetime.now(timezone(timedelta(hours=8))).date().isoformat()
CACHE = ROOT / ".local/history" / DATE
BASE = "https://web.ifzq.gtimg.cn/appstock/app/fqkline/get?param="
local = threading.local()
gate = threading.Lock()
stop = threading.Event()
next_allowed = 0.0


def throttle(interval):
    global next_allowed
    with gate:
        if stop.is_set():
            return False
        time.sleep(max(0, next_allowed - time.monotonic()))
        next_allowed = time.monotonic() + interval
    return True


def fetch(code):
    cache = CACHE / (code + ".json")
    if cache.exists():
        return True
    if not hasattr(local, "session"):
        local.session = requests.Session()
    if not throttle(0.171):
        return False
    try:
        response = local.session.get(BASE + code + ",day,,,260,qfq",
                                     allow_redirects=False, timeout=(5, 12))
        if response.status_code in {403, 429, 501}:
            stop.set()
        response.raise_for_status()
        item = response.json()["data"][code]
        if not (item.get("qfqday") or item.get("day")):
            raise ValueError("empty data")
        tmp = cache.with_suffix(".part")
        tmp.write_bytes(response.content)
        tmp.replace(cache)
        return True
    except (requests.RequestException, ValueError, KeyError, TypeError) as exc:
        print("Unavailable", code, str(exc)[:120], flush=True)
        return False


def batch(codes):
    if not hasattr(local, "session"):
        local.session = requests.Session()
    if not throttle(1.0):
        return False
    names = {"cn_" + code[2:]: code for code in codes}
    params = {"code": ",".join(names), "start": (date.fromisoformat(DATE) - timedelta(days=460)).strftime("%Y%m%d"),
              "end": DATE.replace("-", ""), "order": "A", "period": "d", "rt": "json", "stat": "0"}
    try:
        result = local.session.get("https://q.stock.sohu.com/hisHq", params=params,
                                   allow_redirects=False, timeout=(8, 20))
        if result.status_code in {403, 429, 501}:
            stop.set()
        result.raise_for_status()
        for item in json.loads(result.content.decode("gb18030")):
            if item.get("status") != 0 or not item.get("hq"):
                continue
            code = names.pop(item["code"])
            cache = CACHE / (code + ".json")
            tmp = cache.with_suffix(".part")
            tmp.write_text(json.dumps({"sohu": item}, separators=(",", ":")), encoding="utf8")
            tmp.replace(cache)
        if names:
            print("No response for", list(names.values()), flush=True)
        return True
    except (requests.RequestException, ValueError, KeyError, TypeError) as exc:
        print("Failed batch", codes[0], str(exc)[:120], flush=True)
        return False


def download(codes, source):
    CACHE.mkdir(parents=True, exist_ok=True)
    missing = [code for code in codes if not (CACHE / (code + ".json")).exists()]
    print(f"{DATE} requested={len(codes)} cached={len(codes) - len(missing)} pending={len(missing)}", flush=True)
    started = time.monotonic()
    failures = 0
    bulk = source == "sohu"
    jobs = [missing[i:i+10] for i in range(0, len(missing), 10)] if bulk else missing
    with ThreadPoolExecutor(max_workers=2 if bulk else 3) as pool:
        for i, ok in enumerate(pool.map(batch if bulk else fetch, jobs), 1):
            if not ok:
                failures += 1
            if stop.is_set() or failures > max(3, i * 0.02):
                stop.set()
                raise RuntimeError("Request denied or excessive errors. Downloads paused.")
            if i % (10 if bulk else 200) == 0 or i == len(jobs):
                print(f"{i}/{len(jobs)} elapsed={time.monotonic()-started:.1f}s failures={failures}", flush=True)


def get_close(codes):
    """Get a fresh day for the batches which end at yesterday's close."""
    path = CACHE / "spot.txt"
    spot = json.loads(path.read_bytes()) if path.exists() else {}
    missing = []
    for code in codes:
        file = CACHE / (code + ".json")
        if code in spot or not file.is_file():
            continue
        payload = json.loads(file.read_bytes())
        if "sohu" in payload or "baostock" in payload:
            missing.append(code)
    for i in range(0, len(missing), 300):
        batch_ids = missing[i:i+300]
        if not throttle(0.65):
            break
        result = requests.get("https://qt.gtimg.cn/q=" + ",".join(batch_ids),
                              timeout=(5, 12), allow_redirects=False)
        result.raise_for_status()
        pattern = r'v_((?:sh|sz)[0-9]{6})="([^"\r\n]+)";'
        for key, raw in re.findall(pattern, result.content.decode("gb18030", "replace")):
            q = raw.split("~")
            if key in batch_ids and len(q) > 35 and q[2] == key[2:]:
                spot[key] = [q[30][:8], q[5], q[3], q[33], q[34], q[6], q[4], q[35]]
        path.write_text(json.dumps(spot), encoding="utf8")
    return spot


def adjusted(code, payload, quote):
    if "sohu" in payload:
        item = payload["sohu"]
        if item["code"] != "cn_" + code[2:]:
            raise ValueError(f"Sohu identifier mismatch for {code}")
        # day, open, close, absolute price change, % change, low, high, lots.
        # Today's reference price can differ from yesterday's raw close on
        # ex-dividend dates. Ascending rows carry their own reference price.
        raw = [[r[0], float(r[1]), float(r[2]), float(r[6]), float(r[5]), float(r[7]),
                round(float(r[2]) - float(r[3]), 2)] for r in item["hq"]]
    else:
        # Alternative cached BaoStock query_history_k_data_plus, adjustflag=2.
        # Historical OHLC is already adjusted to the last available session.
        raw = []
        for day, ticker, op, close, high, low, shares, flag in payload["baostock"]:
            if ticker != code[:2] + "." + code[2:] or flag != "2":
                raise ValueError(f"Unexpected BaoStock record {ticker}, {flag}")
            raw.append([day, float(op), float(close), float(high), float(low), float(shares)/100, None])
    if quote and quote[0] and float(quote[5] or 0) > 0:
        day = datetime.strptime(quote[0], "%Y%m%d").date().isoformat()
        if day > raw[-1][0]:
            volume = float(quote[5]) / (100 if code.startswith("sh688") else 1)
            raw.append([day, *map(float, quote[1:5]), volume, float(quote[6])])
    out = []
    factor = 1.0
    for i in range(len(raw)-1, -1, -1):
        day, op, close, high, low, lots, previous = raw[i]
        out.append([day, *(round(p * factor, 4) for p in (op, close, high, low)), lots])
        if i and previous is not None:
            if previous <= 0 or raw[i-1][2] <= 0:
                raise ValueError(f"Invalid ex-date prices {code} {day}")
            factor *= previous / raw[i-1][2]
    return out[::-1]


def history_rows(code, path, quote):
    payload = json.loads(path.read_bytes())
    if "sohu" in payload or "baostock" in payload:
        return adjusted(code, payload, quote), 1
    if "klines" in payload["data"]:
        # Eastmoney, klt=101, fqt=1 (already adjusted), volume in lots.
        if payload["data"]["code"] != code[2:]:
            raise ValueError(f"Eastmoney ticker mismatch for {code}")
        return [row.split(",") for row in payload["data"]["klines"]], 1
    stock = payload["data"][code]
    # Tencent supplies "day" in place of "qfqday" when no adjustment was
    # required, including recent IPOs. A 7th column may describe a dividend.
    rows = stock.get("qfqday") or stock["day"]
    quote = stock.get("qt", {}).get(code)
    if quote and quote[2] != code[2:]:
        raise ValueError(f"Quote code mismatch for {code}")
    # STAR board: Tencent reports shares. Other Shanghai/Shenzhen A-share
    # volume is already in board lots of 100 shares. Preserve fractional lots.
    return rows, (100 if code.startswith("sh688") else 1)


def bars_for(code, path, quote):
    rows, divisor = history_rows(code, path, quote)
    bars = []
    for row in rows:
        stamp = row[0]
        if date.fromisoformat(stamp).isoformat() != stamp or stamp > DATE:
            raise ValueError(f"Invalid timestamp for {code}: {stamp}")
        if bars and stamp <= bars[-1][0]:
            raise ValueError(f"Unordered dates for {code}: {stamp}")
        op, close, high, low, volume = map(float, row[1:6])
        if not (0 < low <= min(op, close) <= max(op, close) <= high and volume > 0
                and all(map(math.isfinite, (op, close, high, low, volume)))):
            # Do not create an artificial candle for a missing/invalid session.
            continue
        volume = volume / divisor
        bars.append([stamp, op, close, high, low, int(volume) if volume.is_integer() else volume])
    if not bars:
        raise ValueError(f"No valid daily bars for {code}")
    return bars[-260:]


def binary_pack(codes):
    """Little-endian header, followed by ticker blocks. Store exact 4-place prices."""
    latest = Counter()
    spot_file = CACHE / "spot.txt"
    spot = json.loads(spot_file.read_bytes()) if spot_file.is_file() else {}
    tmp = CACHE / "history.tmp.bin"
    epoch = date(1970, 1, 1)
    candle = struct.Struct("<HIIIId")
    days = {}
    count = 0
    with tmp.open("wb") as out:
        out.write(b"IDB1" + bytes(12))
        for code in codes:
            bars = bars_for(code, CACHE / (code + ".json"), spot.get(code))
            latest[bars[-1][0]] += 1
            out.write(struct.pack("<8sH", code.encode("ascii"), len(bars)))
            for stamp, *values in bars:
                if stamp not in days:
                    days[stamp] = (date.fromisoformat(stamp) - epoch).days
                prices = [round(x * 10000) for x in values[:4]]
                if any(p / 10000 != value for p, value in zip(prices, values)):
                    raise ValueError(f"Unsupported precision: {code} {stamp}")
                out.write(candle.pack(days[stamp], *prices, values[4]))
            count += len(bars)
        stamp = max(latest)
        if latest[stamp] < len(codes) * .95:
            raise ValueError(f"Insufficient coverage: {latest.most_common(5)}")
        out.seek(4)
        out.write(struct.pack("<10sH", stamp.encode("ascii"), len(codes)))
    tmp.replace(ASSETS / "history.bin")
    print(f"{len(codes)} tickers, {count:,} bars through {stamp} ({latest[stamp]} current)")


def pack(codes):
    # Write incrementally to limit peak memory. Each line after the header
    # contains one ticker. Only replace the packaged asset once fully validated.
    latest = Counter()
    histogram = Counter()
    spot_file = CACHE / "spot.txt"
    spot = json.loads(spot_file.read_bytes()) if spot_file.is_file() else {}
    missing = []
    body = CACHE / "data.tmp"
    with body.open("wb") as stream:
        for code in codes:
            src = CACHE / (code + ".json")
            if not src.is_file():
                missing.append(code)
                continue
            bars = bars_for(code, src, spot.get(code))
            if latest:
                stream.write(b",\n")
            stream.write(f'"{code}":'.encode("ascii"))
            stream.write(json.dumps(bars, separators=(",", ":"), allow_nan=False).encode("ascii"))
            latest[bars[-1][0]] += 1
            histogram[len(bars)] += 1
    if missing:
        raise RuntimeError(f"Missing {len(missing)} responses. Rerun to resume: {missing[:10]}")
    stamp = max(latest)
    if latest[stamp] < len(codes) * 0.95:
        raise ValueError(f"Latest date has insufficient coverage: {latest.most_common(5)}")
    target = CACHE / "history.tmp.gz"
    with target.open("wb") as raw, gzip.GzipFile(filename="", mode="wb", fileobj=raw,
                                                 compresslevel=6, mtime=0) as gz, body.open("rb") as src:
        gz.write(('{"date":"' + stamp + '","data":{\n').encode("ascii"))
        while chunk := src.read(1024 * 1024):
            gz.write(chunk)
        gz.write(b"\n}}\n")
    target.replace(ASSETS / "history.gz")
    body.unlink()
    print(f"{len(codes)} tickers, {sum(n * count for n, count in histogram.items()):,} daily bars, "
          f"{histogram[260]} full histories, {sum(count for n, count in histogram.items() if n >= 251)} "
          f"with at least 251 bars, {latest[stamp]} updated through {stamp}.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--pack-only", action="store_true", help="Use cached responses only")
    parser.add_argument("--download-only", action="store_true")
    parser.add_argument("--binary", action="store_true", help="Build fast Android history.bin instead of JSON gzip")
    parser.add_argument("--source", choices=["tencent", "sohu"], default="sohu")
    args = parser.parse_args()
    ids = sorted(json.loads((ASSETS / "universe.json").read_bytes())["stocks"])
    if not all(re.fullmatch(r"(?:sh(?:60[0135]|688)|sz(?:00[0123]|30[012]))[0-9]{3}", i) for i in ids):
        raise ValueError("Invalid stock identifier")
    if not args.pack_only:
        download(ids, args.source)
        get_close(ids)
    if not args.download_only:
        (binary_pack if args.binary else pack)(ids)

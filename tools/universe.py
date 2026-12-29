"""Refresh the offline Shanghai/Shenzhen A-share directory from the exchanges.

Python 3.10+ with requests and openpyxl. Run from any directory:
    python tools/universe.py --check-cninfo

The snapshot date is the retrieval date (Beijing time). The directory includes
ST and suspended listings. Trading eligibility is evaluated from fresh quotes.
"""
import argparse
import io
import json
import re
import unicodedata
import warnings
from collections import Counter
from datetime import datetime, timedelta, timezone
from pathlib import Path

import openpyxl
import requests
from requests.adapters import HTTPAdapter
from urllib3.util.retry import Retry

OUTPUT = Path(__file__).resolve().parents[1] / "app/src/main/assets/universe.json"
SSE_PAGE = "https://www.sse.com.cn/assortment/stock/list/share/"
SZSE_PAGE = "https://www.szse.cn/market/product/stock/list/index.html"
BEIJING = timezone(timedelta(hours=8))
SH = re.compile(r"(?:60[0135]|688)[0-9]{3}")
SZ = re.compile(r"(?:00[0123]|30[012])[0-9]{3}")


def download(session, url, page, **params):
    res = session.get(url, params=params, headers={"Referer": page}, timeout=(8, 30))
    res.raise_for_status()
    return res.content


def insert(out, ident, name):
    name = "".join(unicodedata.normalize("NFKC", name or "").split())
    if not name or name == "-" or ident in out:
        raise ValueError(f"Missing name or duplicate listing: {ident} {name!r}")
    out[ident] = name


def shanghai(session, today):
    url = "https://query.sse.com.cn/sseQuery/commonQuery.do"
    params = {"sqlId": "COMMON_SSE_CP_GPJCTPZ_GPLB_GP_L", "isPagination": "true",
              "pageHelp.pageSize": 5000, "pageHelp.pageNo": 1}
    report = json.loads(download(session, url, SSE_PAGE, **params))["pageHelp"]
    rows = report["data"]
    if len(rows) != int(report["total"]):
        raise ValueError("The SSE response is incomplete. Check its pagination.")
    stocks = {}
    for row in rows:
        # Type 2 is B-share, including issuers with a separate A-share listing.
        # Type 8 also includes 689... depository receipts.
        if row["STOCK_TYPE"] not in ("1", "8") or row["DELIST_DATE"] != "-":
            continue
        code = row["A_STOCK_CODE"]
        if code.startswith("689") or row["LIST_DATE"] > today.strftime("%Y%m%d"):
            continue
        if not SH.fullmatch(code):
            raise ValueError(f"Unrecognised SSE code {code}, check the allowed segments.")
        insert(stocks, "sh" + code, row["SEC_NAME_CN"])
    return stocks


def shenzhen(session, today):
    report = download(session, "https://www.szse.cn/api/report/ShowReport", SZSE_PAGE,
                      SHOWTYPE="xlsx", CATALOGID="1110", TABKEY="tab1")
    with warnings.catch_warnings():
        warnings.filterwarnings("ignore", message="Workbook contains no default style.*")
        workbook = openpyxl.load_workbook(io.BytesIO(report), read_only=True, data_only=True)
    stocks = {}
    try:
        sheet = workbook.active
        # The exchange sometimes advertises a single A1 cell in the XLSX metadata.
        sheet.reset_dimensions()
        rows = iter(sheet.values)
        header = next(rows)
        code_at, name_at, date_at = [header.index(key) for key in ("A股代码", "A股简称", "A股上市日期")]
        for row in rows:
            if not row[code_at]:
                continue
            code = str(row[code_at]).zfill(6)
            if not SZ.fullmatch(code):
                raise ValueError(f"Unrecognised SZSE code {code}, check the allowed segments.")
            if str(row[date_at])[:10] <= today.isoformat():
                insert(stocks, "sz" + code, row[name_at])
    finally:
        workbook.close()
    return stocks


def check_cninfo(session, stocks):
    payload = download(session, "https://www.cninfo.com.cn/new/data/szse_stock.json",
                       "https://www.cninfo.com.cn/")
    codes = {rec["code"] for rec in json.loads(payload)["stockList"]
             if rec["category"] == "A股" and (SH.fullmatch(rec["code"]) or SZ.fullmatch(rec["code"]))}
    listed = {ident[2:] for ident in stocks}
    print(f"CNInfo: {len(codes)} codes, {len(codes & listed)} in common, "
          f"{len(codes - listed)} only at CNInfo (may include delisted and pending listings).")
    if listed - codes:
        print("Exchange-only listings retained:", sorted(listed - codes))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check-cninfo", action="store_true", help="Compare codes to CNInfo before writing")
    args = parser.parse_args()
    today = datetime.now(BEIJING).date()
    with requests.Session() as session:
        session.headers["User-Agent"] = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) InvestDesk/1.0"
        session.mount("https://", HTTPAdapter(max_retries=Retry(
            total=2, backoff_factor=1, status_forcelist=[502, 503, 504])))
        stocks = shanghai(session, today) | shenzhen(session, today)
        counts = Counter(key[:4] for key in stocks)
        for board, minimum in {"sh60": 1500, "sh68": 500, "sz00": 1300, "sz30": 1350}.items():
            if counts[board] < minimum:
                raise ValueError(f"Unexpected {board} count. Original file preserved. Counts: {counts}")
        if len(stocks) < 5000:
            raise ValueError(f"Incomplete directory: {len(stocks)} listings.")
        if args.check_cninfo:
            check_cninfo(session, stocks)
    payload = {"date": today.isoformat(), "source": "上海证券交易所、深圳证券交易所",
               "stocks": dict(sorted(stocks.items()))}
    OUTPUT.parent.mkdir(parents=True, exist_ok=True)
    OUTPUT.write_text(json.dumps(payload, ensure_ascii=False, separators=(",", ":")) + "\n", encoding="utf-8")
    print(f"{today}: {len(stocks)} active listings {dict(counts)}. Saved to {OUTPUT}")


if __name__ == "__main__":
    main()

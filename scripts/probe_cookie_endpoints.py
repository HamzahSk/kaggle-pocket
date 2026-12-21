#!/usr/bin/env python3
"""Inspect cookie-auth JSON schemas (keys and types ONLY — never private values)."""
from __future__ import annotations

import json
import os
import urllib.error
import urllib.parse
import urllib.request
from typing import Any

UA = (
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
)


def extract_xsrf(cookie: str) -> str:
    for part in cookie.split(";"):
        item = part.strip()
        if item.startswith("XSRF-TOKEN="):
            return urllib.parse.unquote(item.split("=", 1)[1].strip())
    return ""


def schema_of(obj: Any, depth: int = 0) -> Any:
    if depth > 4:
        return type(obj).__name__
    if isinstance(obj, dict):
        return {k: schema_of(v, depth + 1) for k, v in list(obj.items())[:30]}
    if isinstance(obj, list):
        return [schema_of(obj[0], depth + 1)] if obj else []
    if isinstance(obj, bool):
        return "bool"
    if isinstance(obj, (int, float)):
        return "number"
    if isinstance(obj, str):
        return f"str(len={len(obj)})"
    return "null"


def post_json(url: str, cookie: str, xsrf: str, body: dict) -> tuple[int, Any]:
    headers = {
        "Accept": "application/json",
        "Content-Type": "application/json",
        "Origin": "https://www.kaggle.com",
        "Referer": "https://www.kaggle.com/code",
        "User-Agent": UA,
        "Cookie": cookie,
    }
    if xsrf:
        headers["X-XSRF-TOKEN"] = xsrf
    req = urllib.request.Request(
        url, data=json.dumps(body).encode("utf-8"), headers=headers, method="POST"
    )
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8", errors="replace"))
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            return exc.code, json.loads(raw)
        except json.JSONDecodeError:
            return exc.code, {"raw_len": len(raw)}


def get_json(url: str, cookie: str, xsrf: str) -> tuple[int, Any]:
    headers = {
        "Accept": "application/json",
        "Origin": "https://www.kaggle.com",
        "Referer": "https://www.kaggle.com/code",
        "User-Agent": UA,
        "Cookie": cookie,
    }
    if xsrf:
        headers["X-XSRF-TOKEN"] = xsrf
    req = urllib.request.Request(url, headers=headers, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8", errors="replace"))
    except urllib.error.HTTPError as exc:
        raw = exc.read().decode("utf-8", errors="replace")
        try:
            return exc.code, json.loads(raw)
        except json.JSONDecodeError:
            return exc.code, {"raw_len": len(raw)}


def main() -> int:
    cookie = os.environ.get("KAGGLE_COOKIE", "").strip()
    if not cookie:
        print("KAGGLE_COOKIE empty")
        return 2
    xsrf = extract_xsrf(cookie)

    out: dict[str, Any] = {}

    # 1) Inspect GetKernelLandingPage schema (keys/types only)
    st, data = post_json(
        "https://www.kaggle.com/api/i/kernels.KernelsService/GetKernelLandingPage",
        cookie,
        xsrf,
        {},
    )
    out["landing_page"] = {"status": st, "schema": schema_of(data)}
    if st == 200 and isinstance(data, dict) and data.get("shelves"):
        shelf_info = []
        for sh in data["shelves"][:6]:
            if isinstance(sh, dict):
                items = sh.get("kernels") or sh.get("items") or sh.get("documents") or []
                shelf_info.append({
                    "keys": sorted(sh.keys()),
                    "count": len(items) if isinstance(items, list) else 0,
                    "title_kind": sh.get("title") if isinstance(sh.get("title"), str) and len(sh.get("title")) < 40 else None,
                    "type": sh.get("type") or sh.get("shelfType"),
                })
        out["landing_shelves"] = shelf_info

    # 2) Probe v1/kernels/files & v1/kernels/output with cookie
    for name, url in [
        ("v1_files", "https://www.kaggle.com/api/v1/kernels/files?userName=alexisbcook&kernelSlug=titanic-tutorial&pageSize=5"),
        ("v1_output", "https://www.kaggle.com/api/v1/kernels/output?userName=alexisbcook&kernelSlug=titanic-tutorial&pageSize=5"),
    ]:
        st2, d2 = get_json(url, cookie, xsrf)
        out[name] = {"status": st2, "schema": schema_of(d2)}

    # 3) Capture ListSearchContent request/response schema in Playwright (keys only)
    try:
        from playwright.sync_api import sync_playwright

        captured: list[dict[str, Any]] = []
        with sync_playwright() as p:
            browser = p.chromium.launch(headless=True)
            context = browser.new_context(locale="en-US", viewport={"width": 1280, "height": 720})
            for part in cookie.split(";"):
                item = part.strip()
                if "=" not in item:
                    continue
                k, v = item.split("=", 1)
                k, v = k.strip(), v.strip()
                if k.startswith("__Host-"):
                    c = {"name": k, "value": v, "url": "https://www.kaggle.com/", "secure": True}
                else:
                    c = {"name": k, "value": v, "domain": ".kaggle.com", "path": "/", "secure": True}
                try:
                    context.add_cookies([c])
                except Exception:
                    pass
            page = context.new_page()

            def on_resp(resp):
                if "ListSearchContent" in resp.url or "GetKernelLandingPage" in resp.url or "ListKernels" in resp.url:
                    entry: dict[str, Any] = {
                        "path": urllib.parse.urlparse(resp.url).path,
                        "status": resp.status,
                    }
                    try:
                        req_body = resp.request.post_data
                        if req_body:
                            parsed_req = json.loads(req_body)
                            # Keep structure & safe enum values (strip free-text queries)
                            def safe_req(o):
                                if isinstance(o, dict):
                                    return {
                                        kk: ("<str>" if kk.lower() in ("query", "search", "username", "owner", "slug", "token", "pagetoken") else safe_req(vv))
                                        for kk, vv in o.items()
                                    }
                                if isinstance(o, list):
                                    return [safe_req(o[0])] if o else []
                                if isinstance(o, str) and len(o) <= 32:
                                    return o
                                if isinstance(o, (int, float, bool)) or o is None:
                                    return o
                                return type(o).__name__
                            entry["req_body"] = safe_req(parsed_req)
                    except Exception:
                        pass
                    try:
                        entry["resp_schema"] = schema_of(resp.json())
                    except Exception:
                        pass
                    captured.append(entry)

            page.on("response", on_resp)
            for target in [
                "https://www.kaggle.com/work/code",
                "https://www.kaggle.com/code?search=titanic",
            ]:
                try:
                    page.goto(target, wait_until="domcontentloaded", timeout=45000)
                    page.wait_for_timeout(4000)
                except Exception:
                    pass
            browser.close()
        out["captured_api"] = captured[:8]
    except Exception as exc:
        out["playwright_error"] = type(exc).__name__

    # 4) Also probe /api/i/search.SearchContentService/ListSearchContent with enum values if captured
    rendered = json.dumps(out, indent=2)
    print(rendered)

    token = os.environ.get("GH_TOKEN")
    repo = os.environ.get("REPO")
    sha = os.environ.get("HEAD_SHA")
    if token and repo and sha:
        payload = {
            "name": "Kaggle cookie schema probe",
            "head_sha": sha,
            "status": "completed",
            "conclusion": "success",
            "output": {
                "title": "Read-only /api/i JSON schemas (keys/types only)",
                "summary": "```json\n" + rendered[:64000] + "\n```",
            },
        }
        req = urllib.request.Request(
            f"https://api.github.com/repos/{repo}/check-runs",
            data=json.dumps(payload).encode("utf-8"),
            headers={
                "Accept": "application/vnd.github+json",
                "Authorization": f"Bearer {token}",
                "X-GitHub-Api-Version": "2022-11-28",
                "Content-Type": "application/json",
            },
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=30) as resp:
            created = json.loads(resp.read().decode("utf-8"))
            print(f"::notice title=schema-check-run-id::{created.get('id')}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

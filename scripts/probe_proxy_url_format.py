#!/usr/bin/env python3
"""Scan Kaggle's editor JS bundle for exact jupyterProxyUrl format & connectKernel protocol."""
from __future__ import annotations

import json
import os
import re
import sys
import urllib.parse
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

from playwright.sync_api import Response, sync_playwright

sys.path.insert(0, str(Path(__file__).resolve().parent))
from inspect_kaggle_editor import normalize_url  # noqa: E402
from inspect_kaggle_structure import parse_cookies_flexible  # noqa: E402


def main() -> int:
    raw_cookie = os.environ.get("KAGGLE_COOKIE", "")
    cookies, _, _, _ = parse_cookies_flexible(raw_cookie)
    if not cookies:
        return 2

    private_tokens: set[str] = set()
    snippets: dict[str, list[str]] = {}

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(
            user_agent="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            viewport={"width": 1280, "height": 800},
        )
        context.add_cookies(cookies)
        page = context.new_page()

        def on_resp(resp: Response) -> None:
            host, path, _ = normalize_url(resp.url, private_tokens)
            ct = (resp.headers.get("content-type") or "").lower()
            if ("javascript" in ct or path.endswith(".js")) and ("kaggle.com" in host or "jupyter-proxy" in host):
                try:
                    txt = resp.text()
                    for needle in (
                        "SET_JUPYTER_PROXY_URL",
                        "connectKernel",
                        "jupyterProxyUrl",
                        "jupyter-proxy.kaggle.net",
                        "api/kernels",
                        "StartSession",
                        "startSession",
                        "setJupyterProxyUrl",
                        "kernelProxy",
                    ):
                        if needle in txt and len(snippets.get(needle, [])) < 3:
                            for m in re.finditer(re.escape(needle), txt):
                                s = max(0, m.start() - 120)
                                e = min(len(txt), m.end() + 260)
                                snip = re.sub(r"\s+", " ", txt[s:e])
                                snippets.setdefault(needle, []).append(snip[:380])
                                if len(snippets[needle]) >= 3:
                                    break
                except Exception:
                    pass

        page.on("response", on_resp)
        page.goto("https://www.kaggle.com/work/code", wait_until="domcontentloaded", timeout=45000)
        page.wait_for_timeout(3000)
        xsrf = urllib.parse.unquote(
            next((c["value"] for c in context.cookies("https://www.kaggle.com") if c["name"] == "XSRF-TOKEN"), "")
        )
        user_obj = page.evaluate("""async (xsrf) => {
            const r = await fetch('/api/i/users.UsersService/GetCurrentUser', {
                method: 'POST', credentials: 'include',
                headers: {'Accept': 'application/json', 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf},
                body: '{}',
            });
            return r.json();
        }""", xsrf)
        uid = user_obj.get("id") if isinstance(user_obj, dict) else None
        uname = user_obj.get("userName") if isinstance(user_obj, dict) else None
        if isinstance(uname, str) and uname:
            private_tokens.add(uname.lower())
        list_obj = page.evaluate("""async ({xsrf, uid}) => {
            const r = await fetch('/api/i/search.SearchContentService/ListSearchContent', {
                method: 'POST', credentials: 'include',
                headers: {'Accept': 'application/json', 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf},
                body: JSON.stringify({pageSize: 5, skip: 0, filters: {query: '', documentTypes: ['KERNEL'], listType: 'LIST_TYPE_YOUR_WORK', privacy: 'ALL', ownerUserId: uid}}),
            });
            return r.json();
        }""", {"xsrf": xsrf, "uid": uid})
        docs = list_obj.get("documents", []) if isinstance(list_obj, dict) else []
        if docs:
            d = docs[0]
            url_val = ((d.get("enrichedInfo") or {}).get("url") or "")
            parts = [s for s in urlparse(url_val).path.split("/") if s]
            owner = (d.get("ownerUser") or {}).get("userName") or (parts[1] if len(parts) >= 3 else "")
            slug = d.get("slug") or (parts[2] if len(parts) >= 3 else "")
            private_tokens.update([owner.lower(), slug.lower()])
            page.goto(f"https://www.kaggle.com/code/{owner}/{slug}/edit", wait_until="domcontentloaded", timeout=45000)
            page.wait_for_timeout(12000)

        browser.close()

    out_dir = Path("structure-report")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "report.json").write_text(json.dumps(snippets, indent=2), encoding="utf-8")
    (out_dir / "summary.md").write_text(
        "# Jupyter Proxy URL Format & Protocol Snippets\n\n```json\n" + json.dumps(snippets, indent=2)[:60000] + "\n```\n",
        encoding="utf-8",
    )
    print("Done! keys:", list(snippets.keys()))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

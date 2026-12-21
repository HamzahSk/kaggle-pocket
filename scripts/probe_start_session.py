#!/usr/bin/env python3
"""Check exact CreateKernelSession error message + CommitAndRun & GetKernelSessionLog schemas (non-destructive)."""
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
    report: dict[str, Any] = {
        "create_session_error": {},
        "js_schemas": {},
        "firestore_or_ws": [],
    }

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
            if ("javascript" in ct or path.endswith(".js")) and "kaggle" in host:
                try:
                    txt = resp.text()
                    for needle in (
                        "recaptchaV3Token",
                        "getKernelSessionLog",
                        "listKernelSessionOutput",
                        "GetKernelSessionLog",
                        "kernelSessionId:",
                        "Worker created does not have",
                        "commitAndRun(",
                        "runAll",
                        "proxyUrl",
                        "jupyterProxy",
                        "kernels/channels",
                        "execute_request",
                    ):
                        if needle in txt and len(report["js_schemas"].get(needle, [])) < 2:
                            for m in re.finditer(re.escape(needle), txt):
                                s = max(0, m.start() - 120)
                                e = min(len(txt), m.end() + 260)
                                snip = re.sub(r"\s+", " ", txt[s:e])
                                report["js_schemas"].setdefault(needle, []).append(snip[:380])
                                if len(report["js_schemas"][needle]) >= 2:
                                    break
                except Exception:
                    pass

        page.on("response", on_resp)
        page.goto("https://www.kaggle.com/work/code", wait_until="domcontentloaded", timeout=45000)
        page.wait_for_timeout(3000)
        xsrf = urllib.parse.unquote(
            next((c["value"] for c in context.cookies("https://www.kaggle.com") if c["name"] == "XSRF-TOKEN"), "")
        )

        def call_rpc(svc_method: str, body: dict[str, Any]) -> tuple[int, Any]:
            res = page.evaluate(
                """async ({url, xsrf, body}) => {
                    const r = await fetch(url, {
                        method: 'POST', credentials: 'include',
                        headers: {'Accept': 'application/json', 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf},
                        body: JSON.stringify(body),
                    });
                    const t = await r.text();
                    let j = null; try { j = JSON.parse(t); } catch (e) {}
                    return {status: r.status, json: j, raw: t.slice(0, 300)};
                }""",
                {"url": f"/api/i/{svc_method}", "xsrf": xsrf, "body": body},
            )
            return int(res["status"]), res["json"] if res["json"] is not None else {"raw": res["raw"]}

        _, user_obj = call_rpc("users.UsersService/GetCurrentUser", {})
        uid = user_obj.get("id") if isinstance(user_obj, dict) else None
        uname = user_obj.get("userName") if isinstance(user_obj, dict) else None
        if isinstance(uname, str) and uname:
            private_tokens.add(uname.lower())
        _, list_obj = call_rpc("search.SearchContentService/ListSearchContent", {
            "pageSize": 5, "skip": 0,
            "filters": {"query": "", "documentTypes": ["KERNEL"], "listType": "LIST_TYPE_YOUR_WORK", "privacy": "ALL", **({"ownerUserId": uid} if uid else {})},
        })
        docs = list_obj.get("documents", []) if isinstance(list_obj, dict) else []
        if docs:
            d = docs[0]
            url_val = ((d.get("enrichedInfo") or {}).get("url") or "")
            parts = [s for s in urlparse(url_val).path.split("/") if s]
            owner = (d.get("ownerUser") or {}).get("userName") or (parts[1] if len(parts) >= 3 else "")
            slug = d.get("slug") or (parts[2] if len(parts) >= 3 else "")
            private_tokens.update([owner.lower(), slug.lower()])

            page.goto(f"https://www.kaggle.com/code/{owner}/{slug}/edit", wait_until="domcontentloaded", timeout=45000)
            page.wait_for_timeout(10000)

            _, gk = call_rpc("kernels.KernelsService/GetKernel", {"username": owner, "slug": slug})
            kid = gk.get("id")
            st_c, res_c = call_rpc("kernels.KernelsService/CreateKernelSession", {"kernelId": kid})
            report["create_session_error"]["empty"] = {"status": st_c, "error": (res_c.get("error") if isinstance(res_c, dict) else None)}
            st_c2, res_c2 = call_rpc("kernels.KernelsService/CreateKernelSession", {
                "kernelId": kid, "settings": {"accelerator": "ACCELERATOR_TYPE_NONE", "language": "LANGUAGE_PYTHON", "sourceType": "EDITOR_TYPE_NOTEBOOK", "isGpuEnabled": False}
            })
            report["create_session_error"]["with_settings"] = {"status": st_c2, "error": (res_c2.get("error") if isinstance(res_c2, dict) else None)}
            # Check what the real JupyterLab page's proxy console/API capabilities are
            report["iframe_titles"] = [
                {"host": normalize_url(fr.url, private_tokens)[0], "is_proxy": "jupyter-proxy" in normalize_url(fr.url, private_tokens)[0]}
                for fr in page.frames
            ]

            # Test CommitAndRun with empty body just to see if it requires reCAPTCHA (returns 400 without mutating anything!)
            st_car, res_car = call_rpc("kernels.KernelsService/CommitAndRun", {})
            report["commit_and_run_empty"] = {"status": st_car, "error": (res_car.get("error") if isinstance(res_car, dict) else res_car)}

        browser.close()

    out_dir = Path("structure-report")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    (out_dir / "summary.md").write_text(
        "# Exact Execution & CommitAndRun Schema Probe\n\n```json\n" + json.dumps(report, indent=2)[:60000] + "\n```\n",
        encoding="utf-8",
    )
    print("Done!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

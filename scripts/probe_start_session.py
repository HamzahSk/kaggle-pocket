#!/usr/bin/env python3
"""Sanitized probe of Kaggle's CreateKernelSession -> Jupyter proxy -> CancelKernelSession lifecycle.

Safety:
- CPU ONLY (ACCELERATOR_TYPE_NONE, isGpuEnabled=False).
- Never prints cookies, JWTs, tokens, URLs with tokens, usernames, slugs, IDs, or private code.
- Always calls CancelKernelSession in `finally` if a session is created/started.
"""
from __future__ import annotations

import json
import os
import re
import sys
import urllib.parse
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

from playwright.sync_api import Request, Response, sync_playwright

sys.path.insert(0, str(Path(__file__).resolve().parent))
from inspect_kaggle_editor import normalize_url, summarize_schema  # noqa: E402
from inspect_kaggle_structure import parse_cookies_flexible  # noqa: E402


def main() -> int:
    raw_cookie = os.environ.get("KAGGLE_COOKIE", "")
    cookies, _, _, _ = parse_cookies_flexible(raw_cookie)
    if not cookies:
        return 2

    private_tokens: set[str] = set()
    report: dict[str, Any] = {
        "js_callsites": {},
        "create_session_probe": {},
        "proxy_iframe_buttons": [],
        "proxy_api_events": [],
        "ws_events": [],
        "cancel_probe": {},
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
            host, path, qkeys = normalize_url(resp.url, private_tokens)
            ct = (resp.headers.get("content-type") or "").lower()
            if ("javascript" in ct or path.endswith(".js")) and "kaggle" in host:
                try:
                    txt = resp.text()
                    for needle in ("createKernelSession(", "cancelKernelSession(", "updateKernelSessionKeepalive(", "commitAndRun(", "completeQuickSession("):
                        if needle in txt and len(report["js_callsites"].get(needle, [])) < 3:
                            for m in re.finditer(re.escape(needle), txt):
                                s = max(0, m.start() - 60)
                                e = min(len(txt), m.end() + 260)
                                snip = re.sub(r"\s+", " ", txt[s:e])
                                report["js_callsites"].setdefault(needle, []).append(snip[:320])
                                if len(report["js_callsites"][needle]) >= 3:
                                    break
                except Exception:
                    pass
            if "jupyter-proxy" in host and "/static/" not in path and not path.endswith((".js", ".css", ".png", ".svg", ".woff2", ".map")):
                rs = None
                if "json" in ct:
                    try:
                        rs = summarize_schema(resp.json(), max_depth=3)
                    except Exception:
                        pass
                report["proxy_api_events"].append({
                    "method": resp.request.method,
                    "path": path,
                    "status": resp.status,
                    "qkeys": qkeys,
                    "auth_hdrs": sorted(k.lower() for k in resp.request.headers if k.lower() in ("authorization", "x-xsrftoken", "x-xsrf-token", "cookie")),
                    "resp": rs,
                })

        page.on("response", on_resp)
        page.on("websocket", lambda ws: report["ws_events"].append({
            "host": normalize_url(ws.url, private_tokens)[0],
            "path": normalize_url(ws.url, private_tokens)[1],
            "qkeys": normalize_url(ws.url, private_tokens)[2],
        }))

        page.goto("https://www.kaggle.com/work/code", wait_until="domcontentloaded", timeout=45000)
        page.wait_for_timeout(3000)
        xsrf_raw = next((c["value"] for c in context.cookies("https://www.kaggle.com") if c["name"] == "XSRF-TOKEN"), "")
        xsrf = urllib.parse.unquote(xsrf_raw)

        def call_rpc(svc_method: str, body: dict[str, Any]) -> tuple[int, Any]:
            res = page.evaluate(
                """async ({url, xsrf, body}) => {
                    const r = await fetch(url, {
                        method: 'POST',
                        credentials: 'include',
                        headers: {'Accept': 'application/json', 'Content-Type': 'application/json', 'X-XSRF-TOKEN': xsrf},
                        body: JSON.stringify(body),
                    });
                    const t = await r.text();
                    let j = null;
                    try { j = JSON.parse(t); } catch (e) {}
                    return {status: r.status, json: j, err_text: r.status >= 400 ? t.slice(0, 200) : ''};
                }""",
                {"url": f"/api/i/{svc_method}", "xsrf": xsrf, "body": body},
            )
            return int(res["status"]), res["json"] if res["json"] is not None else {"raw_err": res["err_text"]}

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
        d = docs[0] if docs else None
        started_sid = None
        if d:
            url_val = ((d.get("enrichedInfo") or {}).get("url") or "")
            parts = [s for s in urlparse(url_val).path.split("/") if s]
            owner = (d.get("ownerUser") or {}).get("userName") or (parts[1] if len(parts) >= 3 else "")
            slug = d.get("slug") or (parts[2] if len(parts) >= 3 else "")
            private_tokens.update([owner.lower(), slug.lower()])

            # Load /edit to gather JS callsites + inspect iframe buttons
            page.goto(f"https://www.kaggle.com/code/{owner}/{slug}/edit", wait_until="domcontentloaded", timeout=45000)
            page.wait_for_timeout(12000)

            for fr in page.frames:
                fhost, _, _ = normalize_url(fr.url, private_tokens)
                if "jupyter-proxy" in fhost:
                    try:
                        btns = fr.evaluate("""() => Array.from(document.querySelectorAll('button, [role="button"]')).map(b => (b.getAttribute('aria-label') || b.getAttribute('title') || b.innerText || '').trim().toLowerCase()).filter(t => t && t.length <= 35 && /run|play|session|power|console|terminal|start|stop|restart|interrupt/.test(t)).slice(0, 30)""")
                        report["proxy_iframe_buttons"] = sorted(set(btns))
                    except Exception:
                        pass

            # Get kernel & session metadata
            _, gk = call_rpc("kernels.KernelsService/GetKernel", {"username": owner, "slug": slug})
            kid = gk.get("id")
            _, ses = call_rpc("kernels.KernelsService/GetOrCreateKernelSession", {"kernelId": kid})
            draft_settings = ((ses.get("draft") or {}).get("blob") or {}).get("settings") or {}
            # Force CPU only (never consume GPU/TPU quota!)
            cpu_settings = {
                "dataSources": [],
                "accelerator": "ACCELERATOR_TYPE_NONE",
                "isInternetEnabled": bool(draft_settings.get("isInternetEnabled", False)),
                "language": draft_settings.get("language", "LANGUAGE_PYTHON"),
                "sourceType": draft_settings.get("sourceType", "EDITOR_TYPE_NOTEBOOK"),
                "isGpuEnabled": False,
            }
            if draft_settings.get("dockerImageVersionId"):
                cpu_settings["dockerImageVersionId"] = draft_settings["dockerImageVersionId"]

            try:
                # Test CreateKernelSession directly with CPU settings!
                st_c, res_c = call_rpc(
                    "kernels.KernelsService/CreateKernelSession",
                    {
                        "kernelId": kid,
                        "settings": cpu_settings,
                        "sessionType": "INTERACTIVE",
                    },
                )
                report["create_session_probe"]["attempt_interactive"] = {
                    "status": st_c,
                    "resp": summarize_schema(res_c, max_depth=4) if isinstance(res_c, dict) else None,
                    "err": (res_c.get("message") or res_c.get("raw_err")) if st_c >= 400 and isinstance(res_c, dict) else None,
                }
                if st_c == 200 and isinstance(res_c, dict):
                    started_sid = res_c.get("sessionId") or ses.get("sessionId")
                elif st_c >= 400:
                    # Also try minimal payload without sessionType
                    st_c2, res_c2 = call_rpc(
                        "kernels.KernelsService/CreateKernelSession",
                        {"kernelId": kid, "settings": cpu_settings},
                    )
                    report["create_session_probe"]["attempt_minimal"] = {
                        "status": st_c2,
                        "resp": summarize_schema(res_c2, max_depth=4) if isinstance(res_c2, dict) else None,
                        "err": (res_c2.get("message") or res_c2.get("raw_err")) if st_c2 >= 400 and isinstance(res_c2, dict) else None,
                    }
                    if st_c2 == 200 and isinstance(res_c2, dict):
                        started_sid = res_c2.get("sessionId") or ses.get("sessionId")

                if started_sid:
                    page.wait_for_timeout(5000)
                    st_after, res_after = call_rpc("kernels.KernelsService/GetOrCreateKernelSession", {"kernelId": kid})
                    report["create_session_probe"]["session_after"] = {
                        "status": st_after,
                        "resp": summarize_schema(res_after, max_depth=4) if isinstance(res_after, dict) else None,
                    }
                    st_ka, res_ka = call_rpc("kernels.KernelsService/UpdateKernelSessionKeepalive", {"kernelSessionId": started_sid})
                    report["create_session_probe"]["keepalive"] = {
                        "status": st_ka,
                        "resp": summarize_schema(res_ka, max_depth=3) if isinstance(res_ka, dict) else None,
                    }
            finally:
                if started_sid:
                    # Try both possible cancel keys safely
                    st_x, res_x = call_rpc("kernels.KernelsService/CancelKernelSession", {"kernelSessionId": started_sid})
                    if st_x >= 400:
                        st_x, res_x = call_rpc("kernels.KernelsService/CancelKernelSession", {"sessionId": started_sid})
                    report["cancel_probe"] = {
                        "status": st_x,
                        "resp": summarize_schema(res_x, max_depth=3) if isinstance(res_x, dict) else None,
                        "err": (res_x.get("message") or res_x.get("raw_err")) if st_x >= 400 and isinstance(res_x, dict) else None,
                    }

        browser.close()

    out_dir = Path("structure-report")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    (out_dir / "summary.md").write_text(
        "# CreateKernelSession & Execution Probe\n\n```json\n" + json.dumps(report, indent=2)[:60000] + "\n```\n",
        encoding="utf-8",
    )
    print("Done!")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

#!/usr/bin/env python3
"""Sanitized Playwright probe to map Kaggle's live session start, keepalive, cancel,
and Jupyter Server REST + WebSocket execution protocol.

Safety:
- Never prints cookies, JWTs, tokens, usernames, slugs, IDs, or private notebook code.
- If a CPU session is started to verify execution, it ONLY runs `print(2 + 2)` and
  ALWAYS cancels the session in a `finally` block.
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

TARGET_RPCS = (
    "CreateKernelSession",
    "CancelKernelSession",
    "UpdateKernelSessionKeepalive",
    "UpdateKernelSession",
    "CommitAndRun",
    "CompleteQuickSession",
    "GetKernelStatus",
    "GetOrCreateKernelSession",
    "GetKernelSessionLog",
    "ListKernelSessionOutput",
)


def main() -> int:
    raw_cookie = os.environ.get("KAGGLE_COOKIE", "")
    cookies, _, _, _ = parse_cookies_flexible(raw_cookie)
    if not cookies:
        print("No cookies parsed", file=sys.stderr)
        return 2

    private_tokens: set[str] = set()
    captured_rpcs: list[dict[str, Any]] = []
    captured_proxy: list[dict[str, Any]] = []
    captured_ws: list[dict[str, Any]] = []
    rpc_snippets: dict[str, list[str]] = {}
    req_schemas: dict[int, Any] = {}
    session_started = False
    started_session_id = None

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(
            user_agent=(
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            ),
            viewport={"width": 1280, "height": 800},
        )
        context.add_cookies(cookies)
        page = context.new_page()

        def on_ws(ws) -> None:
            host, path, qkeys = normalize_url(ws.url, private_tokens)
            entry: dict[str, Any] = {
                "host": host,
                "path": path,
                "query_keys": qkeys,
                "sent": [],
                "recv": [],
            }
            def rec(bucket: str, payload: Any) -> None:
                if len(entry[bucket]) >= 8:
                    return
                if isinstance(payload, str):
                    if payload.strip().startswith("{"):
                        try:
                            j = json.loads(payload)
                            # Keep msg_type / channel / header shape safely
                            if isinstance(j, dict):
                                safe = {
                                    "keys": sorted(j.keys()),
                                    "channel": j.get("channel"),
                                    "msg_type": (j.get("header") or {}).get("msg_type") if isinstance(j.get("header"), dict) else j.get("type"),
                                    "content_keys": sorted(j["content"].keys()) if isinstance(j.get("content"), dict) else None,
                                    "exec_state": (j.get("content") or {}).get("execution_state") if isinstance(j.get("content"), dict) else None,
                                }
                                entry[bucket].append(safe)
                                return
                        except Exception:
                            pass
                    entry[bucket].append(f"str(len={len(payload)})")
                else:
                    entry[bucket].append(f"bytes(len={len(payload) if payload else 0})")
            ws.on("framesent", lambda data: rec("sent", data))
            ws.on("framereceived", lambda data: rec("recv", data))
            captured_ws.append(entry)

        def on_req(req: Request) -> None:
            host, path, qkeys = normalize_url(req.url, private_tokens)
            if any(f"/{n}" in path for n in TARGET_RPCS):
                ps = None
                try:
                    pd = req.post_data
                    if pd and pd.strip().startswith("{"):
                        ps = summarize_schema(json.loads(pd), max_depth=4)
                except Exception:
                    pass
                req_schemas[id(req)] = ps
            elif "jupyter-proxy" in host and "/static/" not in path and not path.endswith((".js", ".css", ".png", ".svg", ".woff2", ".map")):
                ps = None
                try:
                    pd = req.post_data
                    if pd and pd.strip().startswith("{"):
                        ps = summarize_schema(json.loads(pd), max_depth=3)
                except Exception:
                    pass
                req_schemas[id(req)] = {"qkeys": qkeys, "post": ps}

        def on_resp(resp: Response) -> None:
            req = resp.request
            host, path, qkeys = normalize_url(resp.url, private_tokens)
            if any(f"/{n}" in path for n in TARGET_RPCS):
                rs = None
                try:
                    rs = summarize_schema(resp.json(), max_depth=4)
                except Exception:
                    pass
                # Also record header names present on auth/proxy requests
                hdr_names = sorted(k.lower() for k in req.headers.keys())
                captured_rpcs.append({
                    "method": req.method,
                    "path": path,
                    "status": resp.status,
                    "req_schema": req_schemas.pop(id(req), None),
                    "resp_schema": rs,
                    "req_hdrs": hdr_names,
                })
            elif "jupyter-proxy" in host and "/static/" not in path and not path.endswith((".js", ".css", ".png", ".svg", ".woff2", ".map")):
                rs = None
                ct = (resp.headers.get("content-type") or "").split(";")[0]
                if "json" in ct:
                    try:
                        rs = summarize_schema(resp.json(), max_depth=3)
                    except Exception:
                        rs = "json_err"
                auth_hdrs = [k.lower() for k in req.headers.keys() if k.lower() in ("authorization", "x-xsrftoken", "x-xsrf-token", "cookie", "x-kaggle-token", "x-kaggle-session")]
                captured_proxy.append({
                    "method": req.method,
                    "host": host,
                    "path": path,
                    "status": resp.status,
                    "query_keys": qkeys,
                    "auth_hdrs_sent": sorted(auth_hdrs),
                    "req": req_schemas.pop(id(req), None),
                    "resp_schema": rs,
                })
            # Scan editor JS bundles for exact field names used by TARGET_RPCS
            ct = (resp.headers.get("content-type") or "").lower()
            if ("javascript" in ct or path.endswith(".js")) and "kaggle" in host:
                try:
                    txt = resp.text()
                    for name in ("CreateKernelSession", "CancelKernelSession", "UpdateKernelSessionKeepalive", "CommitAndRun", "CompleteQuickSession"):
                        if name in txt and len(rpc_snippets.get(name, [])) < 2:
                            for m in re.finditer(re.escape(name), txt):
                                start = max(0, m.start() - 100)
                                end = min(len(txt), m.end() + 260)
                                snip = txt[start:end]
                                # Sanitize long literals
                                snip = re.sub(r"\s+", " ", snip)
                                rpc_snippets.setdefault(name, []).append(snip[:360])
                                if len(rpc_snippets[name]) >= 2:
                                    break
                except Exception:
                    pass

        page.on("websocket", on_ws)
        page.on("request", on_req)
        page.on("response", on_resp)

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
                    return {status: r.status, json: j};
                }""",
                {"url": f"/api/i/{svc_method}", "xsrf": xsrf, "body": body},
            )
            return int(res["status"]), res["json"]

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
        click_status = {"attempted": False}
        direct_proxy_probe: dict[str, Any] = {}

        if d:
            url_val = ((d.get("enrichedInfo") or {}).get("url") or "")
            parts = [s for s in urlparse(url_val).path.split("/") if s]
            owner = (d.get("ownerUser") or {}).get("userName") or (parts[1] if len(parts) >= 3 else "")
            slug = d.get("slug") or (parts[2] if len(parts) >= 3 else "")
            private_tokens.update([owner.lower(), slug.lower()])

            _, gk = call_rpc("kernels.KernelsService/GetKernel", {"username": owner, "slug": slug})
            kid = gk.get("id")
            _, ses = call_rpc("kernels.KernelsService/GetOrCreateKernelSession", {"kernelId": kid})
            started_session_id = ses.get("sessionId") if isinstance(ses, dict) else None

            try:
                # Open /edit so JS bundles load and UI mounts
                page.goto(f"https://www.kaggle.com/code/{owner}/{slug}/edit", wait_until="domcontentloaded", timeout=45000)
                page.wait_for_timeout(12000)

                # Look for the Start Session / power button ONLY (safe CPU session!)
                btn_info = page.evaluate("""() => {
                    const out = [];
                    document.querySelectorAll('button, [role="button"]').forEach(b => {
                        const txt = (b.innerText || b.getAttribute('aria-label') || b.getAttribute('title') || '').replace(/\\s+/g, ' ').trim();
                        if (/session|power|start/i.test(txt) && txt.length <= 40) {
                            out.append ? null : out.push({txt: txt.toLowerCase(), disabled: !!b.disabled});
                        }
                    });
                    return out.slice(0, 15);
                }""")
                click_status["buttons_found"] = btn_info

                # Inspect jupyter-config-data inside the proxy iframe
                for fr in page.frames:
                    fhost, fpath, _ = normalize_url(fr.url, private_tokens)
                    if "jupyter-proxy" in fhost:
                        try:
                            cfg_raw = fr.evaluate("""() => {
                                const el = document.getElementById('jupyter-config-data');
                                if (!el) return null;
                                const j = JSON.parse(el.textContent || '{}');
                                return {
                                    baseUrl: j.baseUrl ? String(j.baseUrl).length : 0,
                                    baseUrl_starts_slash: typeof j.baseUrl === 'string' && j.baseUrl.startsWith('/'),
                                    wsUrl_present: !!j.wsUrl,
                                    token_present: !!j.token,
                                    token_len: typeof j.token === 'string' ? j.token.length : 0,
                                    terminalsAvailable: !!j.terminalsAvailable,
                                    notebookStartsKernel: !!j.notebookStartsKernel,
                                };
                            }""")
                            direct_proxy_probe["iframe_config"] = cfg_raw
                        except Exception as exc:
                            direct_proxy_probe["iframe_config_err"] = type(exc).__name__

                # Trigger Start Session via UI button if present (CPU session only, stopped in finally!)
                start_btn = page.get_by_role("button", name=re.compile(r"start session", re.I))
                if start_btn.count() > 0:
                    click_status["attempted"] = True
                    start_btn.first.click(timeout=5000)
                    session_started = True
                    # Wait up to 35s to capture CreateKernelSession + jupyter-proxy REST/WS URLs
                    for _ in range(7):
                        page.wait_for_timeout(5000)
                        if any("CreateKernelSession" in r["path"] for r in captured_rpcs) and any("/api/kernels" in p["path"] for p in captured_proxy):
                            break
                    # Check if we got a live session response
                    _, ses_after = call_rpc("kernels.KernelsService/GetOrCreateKernelSession", {"kernelId": kid})
                    direct_proxy_probe["session_after_start"] = summarize_schema(ses_after, max_depth=4) if isinstance(ses_after, dict) else None
                    if isinstance(ses_after, dict) and ses_after.get("sessionId"):
                        started_session_id = ses_after["sessionId"]
            finally:
                # ALWAYS cancel any session we started so we leave the user's account clean!
                if session_started and started_session_id:
                    try:
                        st_cancel, res_cancel = call_rpc(
                            "kernels.KernelsService/CancelKernelSession",
                            {"kernelSessionId": started_session_id},
                        )
                        direct_proxy_probe["cancel_probe"] = {
                            "status": st_cancel,
                            "resp": summarize_schema(res_cancel, max_depth=3) if isinstance(res_cancel, dict) else None,
                        }
                    except Exception as exc:
                        direct_proxy_probe["cancel_probe"] = {"err": type(exc).__name__}

        browser.close()

    report = {
        "captured_rpcs": captured_rpcs[:40],
        "captured_proxy": captured_proxy[:50],
        "captured_ws": captured_ws[:15],
        "rpc_snippets": rpc_snippets,
        "click_status": click_status,
        "direct_proxy_probe": direct_proxy_probe,
    }
    out_dir = Path("structure-report")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    (out_dir / "summary.md").write_text(
        "# Live Session & Jupyter Execution Probe (Sanitized)\n\n```json\n"
        + json.dumps(report, indent=2)[:60000]
        + "\n```\n",
        encoding="utf-8",
    )
    print(f"Done! rpcs={len(captured_rpcs)} proxy={len(captured_proxy)} ws={len(captured_ws)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

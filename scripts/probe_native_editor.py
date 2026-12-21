#!/usr/bin/env python3
"""Sanitized Playwright probe to map Kaggle's interactive kernel/editor RPC APIs.

Never logs or writes cookies, tokens, URLs with secrets, usernames, slugs, IDs, or cell code.
"""
from __future__ import annotations

import base64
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

RPC_RE = re.compile(r"kernels\.(?:KernelsService|LegacyKernelsService)/([A-Za-z][A-Za-z0-9]{2,60})")
JUPYTER_API_RE = re.compile(r"(/api/(?:kernels|sessions|contents|terminals|status|events|nbconvert|spec)[A-Za-z0-9_/${}-]{0,60})")


def describe_token_shape(val: str) -> dict[str, Any]:
    info: dict[str, Any] = {"len": len(val)}
    if val.count(".") == 2:
        info["looks_like"] = "jwt"
        try:
            payload_b64 = val.split(".")[1]
            payload_b64 += "=" * (-len(payload_b64) % 4)
            obj = json.loads(base64.urlsafe_b64decode(payload_b64))
            if isinstance(obj, dict):
                info["jwt_keys"] = sorted(obj.keys())
        except Exception:
            pass
    elif val.startswith("{"):
        info["looks_like"] = "json"
        try:
            info["json_keys"] = sorted(json.loads(val).keys())
        except Exception:
            pass
    else:
        try:
            padded = urllib.parse.unquote(val)
            padded += "=" * (-len(padded) % 4)
            dec = base64.b64decode(padded)
            text = dec.decode("utf-8", errors="ignore")
            if text.startswith("{"):
                info["looks_like"] = "base64_json"
                info["json_keys"] = sorted(json.loads(text).keys())
        except Exception:
            info["looks_like"] = "opaque"
    return info


def main() -> int:
    raw_cookie = os.environ.get("KAGGLE_COOKIE", "")
    cookies, fmt, known_names, _ = parse_cookies_flexible(raw_cookie)
    if not cookies:
        print("No cookies parsed", file=sys.stderr)
        return 2

    private_tokens: set[str] = set()
    captured: dict[str, Any] = {}
    iframe_param_shapes: list[dict[str, Any]] = []
    req_map: dict[int, Any] = {}
    discovered_rpcs: set[str] = set()
    discovered_jupyter_paths: set[str] = set()
    ws_details: list[dict[str, Any]] = []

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
            item: dict[str, Any] = {"host": host, "path": path, "query_keys": qkeys, "frames_sent": [], "frames_recv": []}
            ws.on("framesent", lambda payload: item["frames_sent"].append(
                summarize_schema(json.loads(payload)) if isinstance(payload, str) and payload.startswith("{") else f"len={len(str(payload))}"
            ) if len(item["frames_sent"]) < 5 else None)
            ws.on("framereceived", lambda payload: item["frames_recv"].append(
                summarize_schema(json.loads(payload)) if isinstance(payload, str) and payload.startswith("{") else f"len={len(str(payload))}"
            ) if len(item["frames_recv"]) < 5 else None)
            ws_details.append(item)

        page.on("websocket", on_ws)
        page.goto("https://www.kaggle.com/work/code", wait_until="domcontentloaded", timeout=45000)
        page.wait_for_timeout(3000)

        xsrf_raw = next((c["value"] for c in context.cookies("https://www.kaggle.com") if c["name"] == "XSRF-TOKEN"), "")
        xsrf = urllib.parse.unquote(xsrf_raw)

        def fetch_in_page(method: str, url: str, body: dict[str, Any] | None = None) -> tuple[int, Any]:
            headers = {"Accept": "application/json"}
            if method != "GET":
                headers["Content-Type"] = "application/json"
            if xsrf:
                headers["X-XSRF-TOKEN"] = xsrf
            res = page.evaluate(
                """async ({method, url, headers, body}) => {
                    const opts = {method, headers, credentials: 'include'};
                    if (body !== null) opts.body = JSON.stringify(body);
                    const r = await fetch(url, opts);
                    let json = null;
                    try { json = await r.json(); } catch (e) {}
                    return {status: r.status, json};
                }""",
                {"method": method, "url": url, "headers": headers, "body": body},
            )
            return int(res["status"]), res["json"]

        _, user_obj = fetch_in_page("POST", "/api/i/users.UsersService/GetCurrentUser", {})
        uid = user_obj.get("id") if isinstance(user_obj, dict) else None
        uname = user_obj.get("userName") if isinstance(user_obj, dict) else None
        if isinstance(uname, str) and uname:
            private_tokens.add(uname.lower())

        _, list_obj = fetch_in_page(
            "POST",
            "/api/i/search.SearchContentService/ListSearchContent",
            {
                "pageSize": 10,
                "skip": 0,
                "filters": {
                    "query": "",
                    "documentTypes": ["KERNEL"],
                    "listType": "LIST_TYPE_YOUR_WORK",
                    "privacy": "ALL",
                    **({"ownerUserId": uid} if uid else {}),
                },
            },
        )
        docs = list_obj.get("documents", []) if isinstance(list_obj, dict) else []
        picked = None
        for d in docs:
            url_val = ((d.get("enrichedInfo") or {}).get("url") or "")
            parts = [s for s in urlparse(url_val).path.split("/") if s]
            owner_c = (d.get("ownerUser") or {}).get("userName") or (parts[1] if len(parts) >= 3 and parts[0] == "code" else "")
            slug_c = d.get("slug") or (parts[2] if len(parts) >= 3 and parts[0] == "code" else "")
            if owner_c and slug_c:
                picked = (owner_c, slug_c, d.get("id"), bool(d.get("isPrivate")))
                break

        if picked:
            owner, slug, kid, _ = picked
            private_tokens.add(owner.lower())
            private_tokens.add(slug.lower())

            target_names = (
                "UpdateKernelDraft",
                "ListKernelSessions",
                "ListDockerImages",
                "GetOrCreateKernelSession",
                "GetKernelSession",
                "StartKernelSession",
                "CancelKernelSession",
                "GetKernel",
                "ListKernelVersions",
                "GetAcceleratorQuotaStatistics",
                "GetDefaultSessionSettings",
                "GetKernelSessionDataSources",
            )

            def on_req(req: Request) -> None:
                host, path, qkeys = normalize_url(req.url, private_tokens)
                if "jupyter-proxy" in host and "jupyterlab-index" in path:
                    parsed_q = urllib.parse.parse_qs(urlparse(req.url).query, keep_blank_values=True)
                    iframe_param_shapes.append({
                        "host": host,
                        "path": path,
                        "params": {k: describe_token_shape(vs[0]) for k, vs in parsed_q.items()},
                    })
                if any(name in path for name in target_names):
                    ps = None
                    try:
                        pd = req.post_data
                        if pd and pd.strip().startswith("{"):
                            ps = summarize_schema(json.loads(pd), max_depth=4)
                    except Exception:
                        pass
                    req_map[id(req)] = ps

            def on_resp(resp: Response) -> None:
                req = resp.request
                host, path, _ = normalize_url(resp.url, private_tokens)
                if any(name in path for name in target_names):
                    rs = None
                    try:
                        rs = summarize_schema(resp.json(), max_depth=4)
                    except Exception:
                        pass
                    captured[path] = {
                        "status": resp.status,
                        "req_schema": req_map.pop(id(req), None),
                        "resp_schema": rs,
                    }
                # Scan JS bundles for RPC method names only (zero user content!)
                ct = (resp.headers.get("content-type") or "").lower()
                if ("javascript" in ct or path.endswith(".js")) and ("kaggle.com" in host or "jupyter-proxy" in host):
                    try:
                        if "kernels" in path or "editor" in path or "app" in path or "main" in path or "bundle" in path or "runtime" in path:
                            text = resp.text()
                            for m in RPC_RE.findall(text):
                                discovered_rpcs.add(m)
                            for m in JUPYTER_API_RE.findall(text):
                                discovered_jupyter_paths.add(m)
                    except Exception:
                        pass

            page.on("request", on_req)
            page.on("response", on_resp)
            page.goto(f"https://www.kaggle.com/code/{owner}/{slug}/edit", wait_until="domcontentloaded", timeout=45000)
            page.wait_for_timeout(14000)

            # Also inspect iframe JS / window config keys safely (never values!)
            frame_info = []
            for fr in page.frames:
                fhost, fpath, fq = normalize_url(fr.url, private_tokens)
                if "jupyter-proxy" in fhost:
                    try:
                        cfg = fr.evaluate("""() => {
                            const cfgEl = document.getElementById('jupyter-config-data');
                            let cfgKeys = [];
                            if (cfgEl) {
                                try { cfgKeys = Object.keys(JSON.parse(cfgEl.textContent || '{}')).sort(); } catch (e) {}
                            }
                            const globals = Object.keys(window).filter(k => /kaggle|jupyter|kernel|session/i.test(k)).slice(0, 30);
                            return {cfgKeys, globals, titleLen: (document.title || '').length};
                        }""")
                        frame_info.append({"host": fhost, "path": fpath, "qkeys": fq, "config": cfg})
                    except Exception as exc:
                        frame_info.append({"host": fhost, "path": fpath, "err": type(exc).__name__})

            # Scan loaded JS scripts via in-page fetch on kaggle-static? No, response listener already got them!
            # Also check specifically named RPC strings inside main/editor scripts if few found
            if len(discovered_rpcs) < 10:
                script_urls = page.evaluate("""() => Array.from(document.scripts).map(s => s.src).filter(u => u && u.includes('kaggle'))""")
                for su in script_urls[:12]:
                    try:
                        js_text = page.evaluate("async u => { const r = await fetch(u); return r.ok ? await r.text() : ''; }", su)
                        for m in RPC_RE.findall(js_text):
                            discovered_rpcs.add(m)
                        for m in JUPYTER_API_RE.findall(js_text):
                            discovered_jupyter_paths.add(m)
                    except Exception:
                        pass

            # Check Kaggle RPC service methods directly with harmless probe names? No, JS scan gives exact names!
            # Also check if ListKernelVersions / GetKernelSession / StartKernelSession appear in strings
            rpc_keywords = ("Start", "Run", "Save", "Create", "Cancel", "Stop", "Session", "Draft", "Version", "Execute", "Commit", "Output", "Source", "File", "Delete", "Update", "Accelerator", "Docker", "Heartbeat", "Status")
            filtered_rpcs = sorted(r for r in discovered_rpcs if any(k.lower() in r.lower() for k in rpc_keywords))

            # Inspect exact keys inside UpdateKernelDraft / ListKernelSessions / ListDockerImages
            report = {
                "cookie_count": len(cookies),
                "known_cookies": known_names,
                "captured_endpoints": captured,
                "iframe_param_shapes": iframe_param_shapes,
                "frame_info": frame_info,
                "ws_details": ws_details[:10],
                "discovered_kernel_rpcs": filtered_rpcs[:120],
                "all_discovered_rpcs_count": len(discovered_rpcs),
                "discovered_jupyter_api_paths": sorted(discovered_jupyter_paths)[:60],
            }
            page.remove_listener("request", on_req)
            page.remove_listener("response", on_resp)
        else:
            report = {"error": "no owned notebook"}

        browser.close()

    out_dir = Path("structure-report")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    summary = "# Native Editor & Kernel RPC Probe (Sanitized)\n\n```json\n" + json.dumps(report, indent=2)[:60000] + "\n```\n"
    (out_dir / "summary.md").write_text(summary, encoding="utf-8")
    print("Done! RPCs found:", report.get("all_discovered_rpcs_count", 0))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

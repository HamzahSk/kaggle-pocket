#!/usr/bin/env python3
"""Focused read-only Playwright probe for private owned notebook pull + Jupyter session APIs.

Strictly sanitized: never prints cookies, tokens, emails, usernames, slugs, IDs, or cell source.
"""
from __future__ import annotations

import json
import os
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
    cookies, fmt, known_names, _ = parse_cookies_flexible(raw_cookie)
    if not cookies:
        print("No cookies parsed", file=sys.stderr)
        return 2

    private_tokens: set[str] = set()
    report: dict[str, Any] = {
        "cookie_format": fmt,
        "cookie_count": len(cookies),
        "known_cookies": known_names,
        "probes": {},
        "editor_api_events": [],
        "jupyter_proxy_non_static": [],
        "websockets": [],
    }

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(
            user_agent=(
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            ),
            viewport={"width": 412, "height": 915},
        )
        context.add_cookies(cookies)
        page = context.new_page()

        ws_list: list[dict[str, Any]] = []
        page.on("websocket", lambda ws: ws_list.append({
            "host": normalize_url(ws.url, private_tokens)[0],
            "path": normalize_url(ws.url, private_tokens)[1],
            "query_keys": normalize_url(ws.url, private_tokens)[2],
        }))

        page.goto("https://www.kaggle.com/work/code", wait_until="domcontentloaded", timeout=45000)
        page.wait_for_timeout(3500)

        xsrf_raw = next((c["value"] for c in context.cookies("https://www.kaggle.com") if c["name"] == "XSRF-TOKEN"), "")
        xsrf = urllib.parse.unquote(xsrf_raw)

        def fetch_in_page(method: str, url: str, body: dict[str, Any] | None = None) -> tuple[int, str, Any]:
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
                    const text = await r.text();
                    let json = null;
                    try { json = JSON.parse(text); } catch (e) {}
                    return {status: r.status, text_len: text.length, json, ct: r.headers.get('content-type') || ''};
                }""",
                {"method": method, "url": url, "headers": headers, "body": body},
            )
            return int(res["status"]), str(res["ct"]), res["json"]

        _, _, user_obj = fetch_in_page("POST", "/api/i/users.UsersService/GetCurrentUser", {})
        uid = user_obj.get("id") if isinstance(user_obj, dict) else None
        uname = user_obj.get("userName") if isinstance(user_obj, dict) else None
        if isinstance(uname, str) and uname:
            private_tokens.add(uname.lower())

        _, _, list_obj = fetch_in_page(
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
                if picked is None or (d.get("isPrivate") and not picked[3]):
                    picked = (owner_c, slug_c, d.get("id"), bool(d.get("isPrivate")))

        if not picked:
            report["error"] = "no owned notebook found"
        else:
            owner, slug, kid, is_priv = picked
            private_tokens.add(owner.lower())
            private_tokens.add(slug.lower())
            q = urllib.parse.urlencode({"userName": owner, "kernelSlug": slug})

            # 1) Compare v1 endpoints on PRIVATE owned notebook
            st_pull, _, j_pull = fetch_in_page("GET", f"/api/v1/kernels/pull?{q}")
            st_out, _, j_out = fetch_in_page("GET", f"/api/v1/kernels/output?{q}&pageSize=50")
            st_files, _, j_files = fetch_in_page("GET", f"/api/v1/kernels/files?{q}&pageSize=50")
            report["probes"]["v1"] = {
                "is_private": is_priv,
                "pull": {"status": st_pull, "msg": j_pull.get("message") if isinstance(j_pull, dict) else None},
                "output": {"status": st_out, "msg": j_out.get("message") if isinstance(j_out, dict) else None},
                "files": {"status": st_files, "msg": j_files.get("message") if isinstance(j_files, dict) else None},
            }

            # 2) GetKernel -> kernel id & metadata
            st_gk, _, gk = fetch_in_page("POST", "/api/i/kernels.KernelsService/GetKernel", {"username": owner, "slug": slug})
            kernel_id = gk.get("id") if isinstance(gk, dict) else kid
            report["probes"]["GetKernel"] = {"status": st_gk, "keys": list(gk.keys()) if isinstance(gk, dict) else None}

            # 3) GetKernelViewModel -> full top-level keys + source/output fields
            st_vm, _, vm = fetch_in_page(
                "POST",
                "/api/i/kernels.LegacyKernelsService/GetKernelViewModel",
                {"authorUserName": owner, "kernelSlug": slug, "kernelVersionId": 0},
            )
            report["probes"]["GetKernelViewModel"] = {
                "status": st_vm,
                "top_keys": list(vm.keys()) if isinstance(vm, dict) else None,
                "schema": summarize_schema(vm, max_depth=3) if isinstance(vm, dict) else None,
            }

            # 4) GetOrCreateKernelSession -> test downloading draft.blob.sourceUrl!
            st_ses, _, ses = fetch_in_page("POST", "/api/i/kernels.KernelsService/GetOrCreateKernelSession", {"kernelId": kernel_id})
            ses_info: dict[str, Any] = {
                "status": st_ses,
                "schema": summarize_schema(ses, max_depth=4) if isinstance(ses, dict) else None,
            }
            source_url = (((ses or {}).get("draft") or {}).get("blob") or {}).get("sourceUrl") if isinstance(ses, dict) else None
            if isinstance(source_url, str) and source_url.startswith("https://"):
                # Fetch from Node/Python/browser WITHOUT credentials to see if it's a signed GCS URL!
                res_src = page.evaluate(
                    """async (u) => {
                        try {
                            const r = await fetch(u, {method: 'GET', credentials: 'omit'});
                            const text = await r.text();
                            let keys = null; let cellCount = null; let nbformat = null; let lang = null;
                            try {
                                const j = JSON.parse(text);
                                keys = Object.keys(j).slice(0, 15);
                                if (Array.isArray(j.cells)) cellCount = j.cells.length;
                                if (typeof j.nbformat === 'number') nbformat = j.nbformat;
                                if (j.metadata && j.metadata.language_info && j.metadata.language_info.name) {
                                    lang = String(j.metadata.language_info.name).slice(0, 20);
                                }
                            } catch (e) {}
                            return {status: r.status, len: text.length, ct: r.headers.get('content-type') || '', keys, cellCount, nbformat, lang};
                        } catch (e) {
                            return {error: String(e).slice(0, 120)};
                        }
                    }""",
                    source_url,
                )
                ses_info["source_url_fetch_browser"] = res_src

                # Also test plain Python urllib (same as OkHttp without Kaggle cookie!)
                import urllib.request
                try:
                    req_plain = urllib.request.Request(source_url, headers={"Accept": "*/*"})
                    with urllib.request.urlopen(req_plain, timeout=20) as r_plain:
                        body_plain = r_plain.read().decode("utf-8", errors="replace")
                        parsed_nb = json.loads(body_plain) if body_plain.strip().startswith("{") else None
                        ses_info["source_url_fetch_plain"] = {
                            "status": r_plain.status,
                            "len": len(body_plain),
                            "is_ipynb": isinstance(parsed_nb, dict) and "cells" in parsed_nb,
                            "keys": list(parsed_nb.keys())[:15] if isinstance(parsed_nb, dict) else None,
                            "cell_count": len(parsed_nb["cells"]) if isinstance(parsed_nb, dict) and isinstance(parsed_nb.get("cells"), list) else None,
                            "nbformat": parsed_nb.get("nbformat") if isinstance(parsed_nb, dict) else None,
                        }
                except Exception as exc:
                    ses_info["source_url_fetch_plain"] = {"error": type(exc).__name__}

            # 5) Test GetKernelSessionDataSources with includeOutputFiles=true
            session_id = ses.get("sessionId") if isinstance(ses, dict) else None
            if session_id:
                st_ds, _, ds = fetch_in_page(
                    "POST",
                    "/api/i/kernels.KernelsService/GetKernelSessionDataSources",
                    {"kernelSessionId": session_id, "includeOutputFiles": True, "hierarchicalOutputFiles": True},
                )
                ses_info["session_datasources_output"] = {
                    "status": st_ds,
                    "schema": summarize_schema(ds, max_depth=3) if isinstance(ds, dict) else None,
                }
            report["probes"]["GetOrCreateKernelSession"] = ses_info

            # 6) Check /edit non-static requests on mobile viewport (412x915)
            def on_resp(resp: Response) -> None:
                req: Request = resp.request
                host, path, qkeys = normalize_url(resp.url, private_tokens)
                if "/static/" in path or path.endswith((".js", ".css", ".woff2", ".png", ".svg", ".map")):
                    return
                if "jupyter-proxy" in host:
                    ct = (resp.headers.get("content-type") or "").split(";")[0]
                    schema = None
                    if "json" in ct:
                        try:
                            schema = summarize_schema(resp.json(), max_depth=3)
                        except Exception:
                            schema = "json_err"
                    report["jupyter_proxy_non_static"].append({
                        "method": req.method,
                        "path": path,
                        "status": resp.status,
                        "query_keys": qkeys,
                        "ct": ct,
                        "resp_schema": schema,
                    })
                elif path.startswith("/api/i/kernels.") or path.startswith("/api/i/kernel"):
                    report["editor_api_events"].append({
                        "method": req.method,
                        "path": path,
                        "status": resp.status,
                    })

            page.on("response", on_resp)
            page.goto(f"https://www.kaggle.com/code/{owner}/{slug}/edit", wait_until="domcontentloaded", timeout=45000)
            page.wait_for_timeout(12000)
            page.remove_listener("response", on_resp)

            report["mobile_editor_dom"] = page.evaluate("""() => {
                const iframes = Array.from(document.querySelectorAll('iframe')).map(f => {
                    let origin = '';
                    try { origin = new URL(f.src || '', location.href).origin; } catch (e) {}
                    const r = f.getBoundingClientRect();
                    return {origin, w: Math.round(r.width), h: Math.round(r.height)};
                });
                return {
                    url_has_edit: location.pathname.includes('/edit'),
                    iframes,
                    body_scroll_w: document.documentElement.scrollWidth,
                    viewport_w: window.innerWidth,
                };
            }""")

        report["websockets"] = ws_list[:20]
        browser.close()

    out_dir = Path("structure-report")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")
    summary = "# Private Notebook & Jupyter Proxy Follow-up Probe\n\n```json\n" + json.dumps(report, indent=2)[:60000] + "\n```\n"
    (out_dir / "summary.md").write_text(summary, encoding="utf-8")
    print("Done! jupyter_proxy_non_static:", len(report["jupyter_proxy_non_static"]))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

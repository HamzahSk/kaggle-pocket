#!/usr/bin/env python3
"""Read-only probe for GetKernelStatus, ListKernelSessionOutput, GetKernelSessionLog, and exact session RPC schemas."""
from __future__ import annotations

import json
import os
import re
import sys
import urllib.parse
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

from playwright.sync_api import sync_playwright

sys.path.insert(0, str(Path(__file__).resolve().parent))
from inspect_kaggle_editor import normalize_url, summarize_schema  # noqa: E402
from inspect_kaggle_structure import parse_cookies_flexible  # noqa: E402


def main() -> int:
    raw_cookie = os.environ.get("KAGGLE_COOKIE", "")
    cookies, _, _, _ = parse_cookies_flexible(raw_cookie)
    if not cookies:
        return 2

    private_tokens: set[str] = set()
    results: dict[str, Any] = {}

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(
            user_agent="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            viewport={"width": 1280, "height": 800},
        )
        context.add_cookies(cookies)
        page = context.new_page()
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
                    return {status: r.status, json: j, text_len: t.length};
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
        if d:
            url_val = ((d.get("enrichedInfo") or {}).get("url") or "")
            parts = [s for s in urlparse(url_val).path.split("/") if s]
            owner = (d.get("ownerUser") or {}).get("userName") or (parts[1] if len(parts) >= 3 else "")
            slug = d.get("slug") or (parts[2] if len(parts) >= 3 else "")
            private_tokens.update([owner.lower(), slug.lower()])

            _, gk = call_rpc("kernels.KernelsService/GetKernel", {"username": owner, "slug": slug})
            kid = gk.get("id")
            run_id = gk.get("currentRunId") or gk.get("mostRecentRunId")
            _, ses = call_rpc("kernels.KernelsService/GetOrCreateKernelSession", {"kernelId": kid})
            sid = ses.get("sessionId")
            _, vm = call_rpc("kernels.LegacyKernelsService/GetKernelViewModel", {"authorUserName": owner, "kernelSlug": slug, "kernelVersionId": 0})
            ver_id = (ses.get("draft") or {}).get("kernelVersionId")

            # Test read-only endpoints with candidate key shapes
            candidates = [
                ("GetKernelStatus_by_kernelId", "kernels.KernelsService/GetKernelStatus", {"kernelId": kid}),
                ("GetKernelStatus_by_sessionId", "kernels.KernelsService/GetKernelStatus", {"kernelSessionId": sid}),
                ("GetKernelSessionLog_by_sid", "kernels.KernelsService/GetKernelSessionLog", {"kernelSessionId": sid}),
                ("GetKernelSessionLog_by_run", "kernels.KernelsService/GetKernelSessionLog", {"kernelSessionId": run_id}),
                ("ListKernelSessionOutput_by_sid", "kernels.KernelsService/ListKernelSessionOutput", {"kernelSessionId": sid}),
                ("ListKernelSessionOutput_by_run", "kernels.KernelsService/ListKernelSessionOutput", {"kernelSessionId": run_id}),
                ("ListKernelSessionOutput_by_ver", "kernels.KernelsService/ListKernelSessionOutput", {"kernelVersionId": ver_id}),
                ("ListOutputHier_by_run", "kernels.KernelsService/ListKernelSessionOutputFilesHierarchical", {"kernelSessionId": run_id}),
                ("ListOutputHier_by_sid", "kernels.KernelsService/ListKernelSessionOutputFilesHierarchical", {"kernelSessionId": sid}),
                ("GetKernelSessionSource_by_run", "kernels.KernelsService/GetKernelSessionSource", {"kernelSessionId": run_id}),
                ("GetKernelVersion_by_id", "kernels.KernelsService/GetKernelVersion", {"kernelVersionId": ver_id}),
                ("GetKernelSessionDataSources_run", "kernels.KernelsService/GetKernelSessionDataSources", {"kernelSessionId": run_id, "includeOutputFiles": True, "hierarchicalOutputFiles": True}),
                ("GetKernelSessionDataSources_kid", "kernels.KernelsService/GetKernelSessionDataSources", {"kernelId": kid, "includeOutputFiles": True, "hierarchicalOutputFiles": True}),
            ]
            for label, method, payload in candidates:
                st, obj = call_rpc(method, payload)
                err = obj.get("message") if (st >= 400 and isinstance(obj, dict)) else None
                results[label] = {
                    "status": st,
                    "err": str(err)[:160] if err else None,
                    "schema": summarize_schema(obj, max_depth=3) if st == 200 else None,
                }

        browser.close()

    out_dir = Path("structure-report")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "report.json").write_text(json.dumps(results, indent=2), encoding="utf-8")
    (out_dir / "summary.md").write_text("# Read-Only Kernel Session RPC Probe\n\n```json\n" + json.dumps(results, indent=2)[:60000] + "\n```\n", encoding="utf-8")
    print("Done!", len(results))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

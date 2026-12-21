#!/usr/bin/env python3
"""Deep read-only Playwright inspector for Kaggle notebook viewing + Jupyter editor.

Strictly sanitized for public repositories:
- Never logs or writes cookie values, tokens, headers, emails, usernames, slugs,
  numeric IDs, notebook titles, source code, or raw URLs containing user refs.
- Captures ONLY endpoint paths (normalized), HTTP methods/statuses, JSON key schemas,
  iframe origins/attributes, WebSocket host/path shapes, and generic UI labels.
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

from playwright.sync_api import Page, Request, Response, sync_playwright

# Reuse flexible cookie parser & safe UI labels from inspect_kaggle_structure.py
sys.path.insert(0, str(Path(__file__).resolve().parent))
from inspect_kaggle_structure import SAFE_UI_LABELS, parse_cookies_flexible  # noqa: E402

UUID_RE = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
DIGITS_RE = re.compile(r"^\d+$")
LONG_HEX_RE = re.compile(r"^[0-9a-fA-F]{16,}$")

# Extra labels relevant to Kaggle's Jupyter editor / interactive sessions
EDITOR_UI_LABELS = SAFE_UI_LABELS | frozenset({
    "turn on", "turn off", "draft", "starting", "running", "idle", "queued",
    "offline", "connected", "connecting", "reconnect", "reconnect session",
    "factory reset", "quick save", "save & run all", "commit", "schedule",
    "share", "input", "output", "add data", "add model", "add notebook",
    "session options", "language", "docker", "notebook options", "variables",
    "terminal", "packages", "secrets", "submit", "competition", "pin to latest",
    "always use latest environment", "gpu t4 x2", "gpu p100", "tpu v3-8", "none",
    "internet on", "internet off", "persistence", "files only", "variables only",
    "variables and files", "no persistence", "code cell", "markdown cell",
    "move up", "move down", "delete cell", "cut", "paste", "clear output",
    "restart & clear cell outputs", "restart & run all", "stop", "interrupt",
    "copy", "download notebook", "upload notebook", "file", "edit", "view",
    "add-ons", "help", "settings", "kaggle", "cpu", "ram", "disk", "hdd",
})

# Keep enum-like uppercase tokens safely; redact everything else.
ENUM_LIKE_RE = re.compile(r"^[A-Z][A-Z0-9_]{1,40}$")
SENSITIVE_KEYS = frozenset({
    "source", "code", "body", "content", "script", "raw", "blob", "text",
    "username", "displayname", "email", "avatarurl", "thumbnailurl", "slug",
    "currenturlslug", "title", "subtitle", "description", "token", "jwt",
    "jwe", "xsrf", "csrf", "cookie", "password", "secret", "auth", "key",
    "authorization", "signature", "url", "scripturl", "proxyurl", "baseUrl",
    "baseurl", "sessionurl", "notebookurl", "websocketurl", "wsurl",
})


def summarize_schema(obj: Any, depth: int = 0, max_depth: int = 4, parent_key: str = "") -> Any:
    """Convert any JSON value into a safe structural type/key schema."""
    if depth >= max_depth:
        if isinstance(obj, dict):
            return f"dict(keys={len(obj)})"
        if isinstance(obj, list):
            return f"list(len={len(obj)})"
        return type(obj).__name__

    if obj is None:
        return "null"
    if isinstance(obj, bool):
        return f"bool({obj})"
    if isinstance(obj, (int, float)):
        return "num"
    if isinstance(obj, str):
        pk = parent_key.lower()
        if pk in SENSITIVE_KEYS or "token" in pk or "secret" in pk or "email" in pk or "name" in pk:
            return f"str(len={len(obj)})"
        if pk in ("status", "state", "language", "kerneltype", "listtype", "privacy", "accelerator", "type", "kind", "role"):
            if ENUM_LIKE_RE.match(obj) or obj.lower() in ("python", "r", "notebook", "script", "all", "public", "private", "none", "gpu", "tpu", "cpu"):
                return f"enum:{obj}"
            return f"str(len={len(obj)})"
        if obj.startswith("http://") or obj.startswith("https://") or obj.startswith("wss://"):
            p = urlparse(obj)
            return f"url({p.scheme}://{p.hostname or ''}, path_segs={len([s for s in p.path.split('/') if s])})"
        if obj.startswith("{") and len(obj) > 20:
            # Might be stringified JSON (e.g. ipynb blob.source!)
            try:
                inner = json.loads(obj)
                if isinstance(inner, dict):
                    return f"json_str(keys={list(inner.keys())[:10]})"
            except Exception:
                pass
        if ENUM_LIKE_RE.match(obj):
            return f"enum:{obj}"
        if obj in ("", "0", "1"):
            return f"str({obj!r})"
        return f"str(len={len(obj)})"
    if isinstance(obj, list):
        if not obj:
            return []
        return [summarize_schema(obj[0], depth + 1, max_depth, parent_key), f"...total={len(obj)}"]
    if isinstance(obj, dict):
        out: dict[str, Any] = {}
        keys = list(obj.keys())
        for k in keys[:35]:
            out[k] = summarize_schema(obj[k], depth + 1, max_depth, k)
        if len(keys) > 35:
            out["__more_keys__"] = len(keys) - 35
        return out
    return type(obj).__name__


def normalize_url(url_str: str, private_tokens: set[str]) -> tuple[str, str, list[str]]:
    p = urlparse(url_str)
    host = (p.hostname or "").lower()
    raw_path = p.path or "/"
    segs = [s for s in raw_path.split("/") if s]
    norm: list[str] = []
    i = 0
    while i < len(segs):
        seg = segs[i]
        seg_l = seg.lower()
        if seg_l in private_tokens:
            norm.append("<redacted>")
        elif i >= 1 and segs[i - 1] == "code" and i + 1 < len(segs):
            norm.append("<owner>")
            norm.append("<slug>")
            i += 2
            continue
        elif UUID_RE.match(seg):
            norm.append("<uuid>")
        elif LONG_HEX_RE.match(seg):
            norm.append("<hex>")
        elif DIGITS_RE.match(seg):
            norm.append("<id>")
        elif len(seg) > 40:
            norm.append("<tok>")
        else:
            norm.append(seg)
        i += 1
    qkeys = sorted(set(urllib.parse.parse_qs(p.query, keep_blank_values=True).keys()))
    return host, "/" + "/".join(norm), qkeys


def is_interesting_api(host: str, path: str) -> bool:
    if "jupyter-proxy" in host or "kaggleusercontent" in host:
        return True
    if path.startswith("/api/i/") or path.startswith("/api/v1/"):
        # Skip noisy analytics/telemetry
        skip_fragments = (
            "Analytics", "Telemetry", "Tracking", "Notifications", "FeatureFlags",
            "Experimentation", "LogEvent", "ClientEvent", "AdService", "Banner",
            "GetAnnouncement", "GetSiteBanner", "RecordEvent",
        )
        return not any(s.lower() in path.lower() for s in skip_fragments)
    return False


def collect_dom_info(page: Page) -> dict[str, Any]:
    return page.evaluate(
        """(safeLabels) => {
            const labelSet = new Set(safeLabels);
            const norm = s => (s || '').replace(/\\s+/g, ' ').trim().toLowerCase();
            const iframes = Array.from(document.querySelectorAll('iframe')).map(f => {
                let origin = '';
                let pathSegs = 0;
                try {
                    const u = new URL(f.src || f.getAttribute('src') || '', location.href);
                    origin = u.origin;
                    pathSegs = u.pathname.split('/').filter(Boolean).length;
                } catch (e) {}
                return {
                    origin,
                    pathSegs,
                    hasSrcdoc: f.hasAttribute('srcdoc'),
                    sandbox: f.getAttribute('sandbox') || '',
                    allow: (f.getAttribute('allow') || '').slice(0, 120),
                    titleLen: (f.getAttribute('title') || '').length,
                    w: Math.round(f.getBoundingClientRect().width),
                    h: Math.round(f.getBoundingClientRect().height),
                };
            });
            const labels = new Set();
            document.querySelectorAll('button, [role="button"], [role="tab"], [role="menuitem"], a').forEach(el => {
                const txt = norm(el.innerText || el.getAttribute('aria-label') || el.getAttribute('title') || '');
                if (txt && txt.length <= 40 && labelSet.has(txt)) labels.add(txt);
            });
            const testids = new Set();
            document.querySelectorAll('[data-testid]').forEach(el => {
                const v = (el.getAttribute('data-testid') || '').trim();
                if (/^[A-Za-z][A-Za-z0-9_.:-]{0,50}$/.test(v)) testids.add(v);
            });
            const urlShape = location.pathname.split('/').filter(Boolean).map((s, i, a) => {
                if (i >= 1 && a[i-1] === 'code') return '<owner>';
                if (i >= 2 && a[i-2] === 'code') return '<slug>';
                if (/^\\d+$/.test(s)) return '<id>';
                return s;
            }).join('/');
            return {
                finalPathShape: '/' + urlShape,
                hasEditInPath: location.pathname.includes('/edit'),
                iframeCount: iframes.length,
                iframes,
                matchedLabels: Array.from(labels).sort(),
                sampleTestIds: Array.from(testids).sort().slice(0, 40),
                hasCodeMirror: !!document.querySelector('.CodeMirror, .cm-editor'),
                hasMonaco: !!document.querySelector('.monaco-editor'),
                hasJupyterLab: !!document.querySelector('.jp-Notebook, .jp-Cell, #jp-main-content-panel'),
                hasSignInButton: Array.from(document.querySelectorAll('a, button')).some(el => norm(el.innerText) === 'sign in'),
                cellLikeCount: document.querySelectorAll('.jp-Cell, .CodeMirror, .cm-editor, [data-testid*="cell" i], .rendered_html').length,
            };
        }""",
        sorted(EDITOR_UI_LABELS),
    )


def main() -> int:
    raw_cookie = os.environ.get("KAGGLE_COOKIE", "")
    cookies, fmt, known_names, other_count = parse_cookies_flexible(raw_cookie)
    if not cookies:
        print("No cookies parsed from KAGGLE_COOKIE", file=sys.stderr)
        return 2

    report: dict[str, Any] = {
        "cookie_format": fmt,
        "cookie_count": len(cookies),
        "known_cookies": known_names,
        "other_cookie_count": other_count,
        "owned_notebook_probe": {},
        "api_v1_pull_probe": {},
        "viewer_capture": {},
        "editor_capture": {},
        "websockets": [],
        "extra_endpoints_tested": {},
    }

    private_tokens: set[str] = set()
    active_events: list[dict[str, Any]] = []
    req_bodies: dict[str, Any] = {}
    ws_events: list[dict[str, Any]] = []

    def make_req_handler(stage: str):
        def on_req(req: Request) -> None:
            host, path, qkeys = normalize_url(req.url, private_tokens)
            if not is_interesting_api(host, path):
                return
            post_schema: Any = None
            try:
                pd = req.post_data
                if pd:
                    if pd.strip().startswith("{") or pd.strip().startswith("["):
                        post_schema = summarize_schema(json.loads(pd))
                    else:
                        post_schema = f"raw(len={len(pd)})"
            except Exception:
                post_schema = "unparseable"
            key = f"{stage}:{id(req)}:{req.method}:{host}:{path}"
            req_bodies[key] = {"qkeys": qkeys, "post_schema": post_schema}
        return on_req

    def make_resp_handler(stage: str):
        def on_resp(resp: Response) -> None:
            req = resp.request
            host, path, qkeys = normalize_url(resp.url, private_tokens)
            if not is_interesting_api(host, path):
                return
            key = f"{stage}:{id(req)}:{req.method}:{host}:{path}"
            req_info = req_bodies.pop(key, {"qkeys": qkeys, "post_schema": None})
            ct = (resp.headers.get("content-type") or "").split(";")[0].strip().lower()
            resp_schema: Any = None
            if "json" in ct and resp.status < 500:
                try:
                    data = resp.json()
                    resp_schema = summarize_schema(data)
                except Exception:
                    resp_schema = f"json_parse_error(ct={ct})"
            else:
                resp_schema = f"ct={ct or 'none'}"
            active_events.append({
                "stage": stage,
                "method": req.method,
                "host": host,
                "path": path,
                "status": resp.status,
                "query_keys": req_info["qkeys"],
                "req_schema": req_info["post_schema"],
                "resp_schema": resp_schema,
            })
        return on_resp

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(
            user_agent=(
                "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            ),
            viewport={"width": 1280, "height": 800},
        )
        context.add_cookies(cookies)
        page = context.new_page()

        # Track WebSockets (jupyter-proxy / kernel channels)
        def on_ws(ws) -> None:
            host, path, qkeys = normalize_url(ws.url, private_tokens)
            ws_events.append({"host": host, "path": path, "query_keys": qkeys})
        page.on("websocket", on_ws)

        # Warm up on kaggle.com to obtain live cookie jar + XSRF token
        page.goto("https://www.kaggle.com/work/code", wait_until="domcontentloaded", timeout=45000)
        page.wait_for_timeout(4000)

        ctx_cookies = context.cookies("https://www.kaggle.com")
        xsrf_raw = next((c["value"] for c in ctx_cookies if c["name"] == "XSRF-TOKEN"), "")
        xsrf = urllib.parse.unquote(xsrf_raw)
        report["xsrf_present"] = bool(xsrf)

        def fetch_json_in_page(method: str, url: str, body: dict[str, Any] | None = None) -> tuple[int, Any]:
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
                    return {status: r.status, json, len: text.length};
                }""",
                {"method": method, "url": url, "headers": headers, "body": body},
            )
            return int(res["status"]), res["json"]

        # 1) Current user
        st, user_obj = fetch_json_in_page("POST", "/api/i/users.UsersService/GetCurrentUser", {})
        uid = user_obj.get("id") if isinstance(user_obj, dict) else None
        uname = user_obj.get("userName") if isinstance(user_obj, dict) else None
        if isinstance(uname, str) and uname:
            private_tokens.add(uname.lower())
        report["current_user_status"] = st
        report["has_uid"] = bool(uid)
        report["has_username"] = bool(uname)

        # 2) Find an owned notebook (prefer private to reproduce 403 kernels.get!)
        st_list, list_obj = fetch_json_in_page(
            "POST",
            "/api/i/search.SearchContentService/ListSearchContent",
            {
                "pageSize": 20,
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
        report["your_work_status"] = st_list
        report["your_work_count"] = len(docs)
        if docs:
            report["your_work_sample_doc_schema"] = summarize_schema(docs[0], max_depth=3)

        target_owner = ""
        target_slug = ""
        target_id = None
        target_is_private = None
        picked = None
        for d in docs:
            if not isinstance(d, dict):
                continue
            url_val = ((d.get("enrichedInfo") or {}).get("url") or "")
            parts = [s for s in urlparse(url_val).path.split("/") if s]
            owner_cand = (d.get("ownerUser") or {}).get("userName") or (parts[1] if len(parts) >= 3 and parts[0] == "code" else "")
            slug_cand = d.get("slug") or (parts[2] if len(parts) >= 3 and parts[0] == "code" else "")
            if owner_cand and slug_cand:
                is_priv = bool(d.get("isPrivate"))
                if picked is None or (is_priv and not picked[3]):
                    picked = (owner_cand, slug_cand, d.get("id"), is_priv)
        if picked:
            target_owner, target_slug, target_id, target_is_private = picked
            private_tokens.add(target_owner.lower())
            private_tokens.add(target_slug.lower())
            report["owned_notebook_probe"] = {
                "found": True,
                "is_private": target_is_private,
                "has_id": target_id is not None,
                "owner_slug_shape": bool(re.fullmatch(r"[a-z0-9-]+", target_owner)),
                "kernel_slug_shape": bool(re.fullmatch(r"[a-z0-9-]+", target_slug)),
                "private_count": sum(1 for d in docs if isinstance(d, dict) and d.get("isPrivate")),
                "public_count": sum(1 for d in docs if isinstance(d, dict) and not d.get("isPrivate")),
            }

            # 3) Reproduce /api/v1/kernels/pull with owned notebook
            q = urllib.parse.urlencode({"userName": target_owner, "kernelSlug": target_slug})
            st_pull, pull_obj = fetch_json_in_page("GET", f"/api/v1/kernels/pull?{q}")
            report["api_v1_pull_probe"] = {
                "status": st_pull,
                "error_code": pull_obj.get("code") if isinstance(pull_obj, dict) else None,
                "error_message": pull_obj.get("message") if isinstance(pull_obj, dict) and st_pull >= 400 else None,
                "resp_schema": summarize_schema(pull_obj, max_depth=2) if st_pull == 200 else None,
            }

            # 4) Capture viewer page requests
            viewer_req = make_req_handler("viewer")
            viewer_resp = make_resp_handler("viewer")
            page.on("request", viewer_req)
            page.on("response", viewer_resp)
            viewer_url = f"https://www.kaggle.com/code/{target_owner}/{target_slug}"
            page.goto(viewer_url, wait_until="domcontentloaded", timeout=45000)
            page.wait_for_timeout(8000)
            report["viewer_capture"] = {
                "dom": collect_dom_info(page),
                "endpoints": [e for e in active_events if e["stage"] == "viewer"],
            }
            page.remove_listener("request", viewer_req)
            page.remove_listener("response", viewer_resp)

            # 5) Capture Jupyter editor page requests (/edit)
            editor_req = make_req_handler("editor")
            editor_resp = make_resp_handler("editor")
            page.on("request", editor_req)
            page.on("response", editor_resp)
            editor_url = f"https://www.kaggle.com/code/{target_owner}/{target_slug}/edit"
            page.goto(editor_url, wait_until="domcontentloaded", timeout=45000)
            page.wait_for_timeout(14000)
            report["editor_capture"] = {
                "dom": collect_dom_info(page),
                "endpoints": [e for e in active_events if e["stage"] == "editor"],
            }
            page.remove_listener("request", editor_req)
            page.remove_listener("response", editor_resp)

        # Also check desktop viewport on editor once? Mobile UA vs Desktop UA matters!
        report["websockets"] = ws_events[:30]
        browser.close()

    # Check desktop viewport note & write outputs
    out_dir = Path("structure-report")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "report.json").write_text(json.dumps(report, indent=2), encoding="utf-8")

    # Build concise Markdown summary
    lines = ["# Kaggle Owned Notebook & Jupyter Editor Inspection (Sanitized)", ""]
    lines.append(f"- Cookie format: `{fmt}`, count: `{len(cookies)}`, known: `{known_names}`")
    lines.append(f"- `GetCurrentUser`: HTTP `{report.get('current_user_status')}`, has_uid=`{report.get('has_uid')}`")
    lines.append(f"- `ListSearchContent` (Your Work): HTTP `{report.get('your_work_status')}`, count=`{report.get('your_work_count')}`")
    op = report.get("owned_notebook_probe", {})
    lines.append(f"- Owned notebook picked: `{json.dumps(op)}`")
    lines.append(f"- `/api/v1/kernels/pull` probe: `{json.dumps(report.get('api_v1_pull_probe', {}))}`")

    for stage_key, title in [("viewer_capture", "Viewer (`/code/<owner>/<slug>`)"), ("editor_capture", "Editor (`/code/<owner>/<slug>/edit`)")]:
        cap = report.get(stage_key, {})
        dom = cap.get("dom", {})
        eps = cap.get("endpoints", [])
        lines.append("")
        lines.append(f"## {title}")
        lines.append(f"- Final path shape: `{dom.get('finalPathShape')}`, signInBtn=`{dom.get('hasSignInButton')}`, iframes=`{dom.get('iframeCount')}`, cellLike=`{dom.get('cellLikeCount')}`")
        lines.append(f"- CodeMirror=`{dom.get('hasCodeMirror')}`, Monaco=`{dom.get('hasMonaco')}`, JupyterLab=`{dom.get('hasJupyterLab')}`")
        if dom.get("iframes"):
            lines.append(f"- Iframes: `{json.dumps(dom['iframes'])}`")
        if dom.get("matchedLabels"):
            lines.append(f"- UI labels: `{', '.join(dom['matchedLabels'][:35])}`")
        lines.append(f"- Captured API endpoints (`{len(eps)}`):")
        for e in eps[:40]:
            lines.append(f"  - `{e['method']} {e['host']}{e['path']}` → `{e['status']}` q=`{e['query_keys']}`")

    lines.append("")
    lines.append(f"## WebSockets (`{len(ws_events)}`)")
    for w in ws_events[:15]:
        lines.append(f"- `{w['host']}{w['path']}` q=`{w['query_keys']}`")

    (out_dir / "summary.md").write_text("\n".join(lines), encoding="utf-8")
    print("Done! Captured viewer endpoints:", len(report.get("viewer_capture", {}).get("endpoints", [])),
          "editor endpoints:", len(report.get("editor_capture", {}).get("endpoints", [])))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

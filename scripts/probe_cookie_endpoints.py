#!/usr/bin/env python3
"""Quick schema check for ListSearchContent (public) and GetKernelLandingPage author dict."""
from __future__ import annotations
import json, os, urllib.error, urllib.parse, urllib.request
from typing import Any

UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

def xsrf_of(cookie: str) -> str:
    for p in cookie.split(";"):
        it = p.strip()
        if it.startswith("XSRF-TOKEN="):
            return urllib.parse.unquote(it.split("=", 1)[1].strip())
    return ""

def post(url: str, cookie: str, xsrf: str, body: dict) -> tuple[int, Any]:
    hdrs = {
        "Accept": "application/json",
        "Content-Type": "application/json",
        "Origin": "https://www.kaggle.com",
        "Referer": "https://www.kaggle.com/code",
        "User-Agent": UA,
        "Cookie": cookie,
    }
    if xsrf:
        hdrs["X-XSRF-TOKEN"] = xsrf
    req = urllib.request.Request(url, data=json.dumps(body).encode(), headers=hdrs, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            return r.status, json.loads(r.read().decode("utf-8", errors="replace"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            return e.code, json.loads(raw)
        except Exception:
            return e.code, {"len": len(raw)}

def main() -> int:
    cookie = os.environ.get("KAGGLE_COOKIE", "").strip()
    xsrf = xsrf_of(cookie)
    out: dict[str, Any] = {}

    # 1) Public ListSearchContent variations
    for label, body in [
        ("public_default", {"pageSize": 5, "skip": 0, "filters": {"query": "", "documentTypes": ["KERNEL"]}}),
        ("public_hotness", {"pageSize": 5, "skip": 0, "canonicalOrderBy": "HOTNESS", "filters": {"query": "", "documentTypes": ["KERNEL"], "listType": "LIST_TYPE_EVERYTHING", "privacy": "PUBLIC"}}),
        ("public_votes", {"pageSize": 5, "skip": 0, "canonicalOrderBy": "VOTE_COUNT", "filters": {"query": "titanic", "documentTypes": ["KERNEL"], "listType": "LIST_TYPE_EVERYTHING", "privacy": "PUBLIC"}}),
        ("public_date_run", {"pageSize": 5, "skip": 0, "canonicalOrderBy": "DATE_RUN", "filters": {"query": "", "documentTypes": ["KERNEL"], "privacy": "PUBLIC"}}),
        ("public_newest", {"pageSize": 5, "skip": 0, "canonicalOrderBy": "NEWEST", "filters": {"query": "", "documentTypes": ["KERNEL"], "privacy": "PUBLIC"}}),
    ]:
        st, d = post("https://www.kaggle.com/api/i/search.SearchContentService/ListSearchContent", cookie, xsrf, body)
        out[label] = {
            "status": st,
            "docs": len(d.get("documents", [])) if isinstance(d, dict) else 0,
            "total": d.get("totalDocuments") if isinstance(d, dict) else None,
            "err": d.get("message") if isinstance(d, dict) and st >= 400 else None,
        }

    # 2) Landing page kernel author keys
    st, lp = post("https://www.kaggle.com/api/i/kernels.KernelsService/GetKernelLandingPage", cookie, xsrf, {})
    if st == 200 and isinstance(lp, dict) and lp.get("shelves"):
        k = lp["shelves"][0]["kernels"][0]
        out["landing_author_keys"] = sorted(list((k.get("author") or {}).keys()))
        out["landing_script_url_shape"] = "/".join(p if i < 2 else "<seg>" for i, p in enumerate(str(k.get("scriptUrl", "")).split("/")))
        out["landing_data_source_keys"] = sorted(list((k["dataSources"][0]).keys())) if k.get("dataSources") else []
        out["landing_has_more_req"] = list((lp["shelves"][0].get("moreKernelsRequest") or {}).keys())

    # 3) GetCurrentUser keys
    st, cu = post("https://www.kaggle.com/api/i/users.UsersService/GetCurrentUser", cookie, xsrf, {})
    out["current_user_keys"] = sorted(list(cu.keys())) if isinstance(cu, dict) else None
    out["current_user_has_id"] = bool(isinstance(cu, dict) and (cu.get("id") or cu.get("userId")))

    rendered = json.dumps(out, indent=2)
    print(rendered)
    token, repo, sha = os.environ.get("GH_TOKEN"), os.environ.get("REPO"), os.environ.get("HEAD_SHA")
    if token and repo and sha:
        payload = {
            "name": "Kaggle cookie search probe",
            "head_sha": sha,
            "status": "completed",
            "conclusion": "success",
            "output": {"title": "ListSearchContent enum & landing keys", "summary": "```json\n" + rendered + "\n```"},
        }
        req = urllib.request.Request(
            f"https://api.github.com/repos/{repo}/check-runs",
            data=json.dumps(payload).encode(),
            headers={"Accept": "application/vnd.github+json", "Authorization": f"Bearer {token}", "X-GitHub-Api-Version": "2022-11-28", "Content-Type": "application/json"},
            method="POST",
        )
        with urllib.request.urlopen(req, timeout=30) as resp:
            print(f"::notice title=search-check-run-id::{json.loads(resp.read().decode()).get('id')}")
    return 0

if __name__ == "__main__":
    raise SystemExit(main())

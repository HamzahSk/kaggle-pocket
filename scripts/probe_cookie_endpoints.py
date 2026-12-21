#!/usr/bin/env python3
"""Read-only HTTP probe comparing Kaggle /api/v1 vs /api/i with session Cookie.

Safe for public repositories: never prints cookies, tokens, account info, or
response bodies — only HTTP status codes, top-level JSON key names, and error
code/message strings.
"""
from __future__ import annotations

import json
import os
import urllib.error
import urllib.parse
import urllib.request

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


def probe(
    label: str,
    method: str,
    url: str,
    cookie: str,
    xsrf: str,
    body: dict | None = None,
    include_xsrf: bool = True,
    use_browser_ua: bool = True,
) -> dict:
    headers = {
        "Accept": "application/json",
        "Origin": "https://www.kaggle.com",
        "Referer": "https://www.kaggle.com/code",
        "User-Agent": UA if use_browser_ua else "Rocky-Android/1.0 (Kaggle notebook reader)",
        "Cookie": cookie,
    }
    if include_xsrf and xsrf:
        headers["X-XSRF-TOKEN"] = xsrf
    data = None
    if body is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(body).encode("utf-8")

    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            info = {"label": label, "method": method, "status": resp.status}
            try:
                parsed = json.loads(raw)
                if isinstance(parsed, dict):
                    info["top_keys"] = sorted(list(parsed.keys()))[:12]
                    if "kernels" in parsed and isinstance(parsed["kernels"], list):
                        info["kernels_count"] = len(parsed["kernels"])
                    if "items" in parsed and isinstance(parsed["items"], list):
                        info["items_count"] = len(parsed["items"])
                elif isinstance(parsed, list):
                    info["list_len"] = len(parsed)
                    if parsed and isinstance(parsed[0], dict):
                        info["first_keys"] = sorted(list(parsed[0].keys()))[:12]
            except json.JSONDecodeError:
                info["non_json_len"] = len(raw)
            return info
    except urllib.error.HTTPError as exc:
        err_body = exc.read().decode("utf-8", errors="replace")
        info = {"label": label, "method": method, "status": exc.code}
        try:
            parsed = json.loads(err_body)
            if isinstance(parsed, dict):
                if "code" in parsed:
                    info["err_code"] = parsed["code"]
                if "message" in parsed:
                    info["err_message"] = str(parsed["message"])[:80]
        except json.JSONDecodeError:
            pass
        return info
    except Exception as exc:
        return {"label": label, "method": method, "error": type(exc).__name__}


def main() -> int:
    cookie = os.environ.get("KAGGLE_COOKIE", "").strip()
    if not cookie:
        print("KAGGLE_COOKIE empty")
        return 2
    xsrf = extract_xsrf(cookie)
    meta = {
        "has_host_kaggleid": "__Host-KAGGLEID=" in cookie,
        "has_xsrf": bool(xsrf),
        "has_ka_sessionid": "ka_sessionid=" in cookie,
        "cookie_parts": len([p for p in cookie.split(";") if "=" in p]),
    }

    checks = [
        probe(
            "v1_kernels_list_with_xsrf",
            "GET",
            "https://www.kaggle.com/api/v1/kernels/list?page=1&pageSize=1&sortBy=hotness",
            cookie,
            xsrf,
        ),
        probe(
            "v1_kernels_list_rocky_ua_raw_xsrf",
            "GET",
            "https://www.kaggle.com/api/v1/kernels/list?page=1&pageSize=1&sortBy=hotness",
            cookie,
            xsrf,
            use_browser_ua=False,
        ),
        probe(
            "v1_kernels_list_no_xsrf",
            "GET",
            "https://www.kaggle.com/api/v1/kernels/list?page=1&pageSize=1&sortBy=hotness",
            cookie,
            xsrf,
            include_xsrf=False,
        ),
        probe(
            "v1_kernels_pull_public",
            "GET",
            "https://www.kaggle.com/api/v1/kernels/pull?userName=alexisbcook&kernelSlug=titanic-tutorial",
            cookie,
            xsrf,
        ),
        probe(
            "v1_kernels_status_public",
            "GET",
            "https://www.kaggle.com/api/v1/kernels/status?userName=alexisbcook&kernelSlug=titanic-tutorial",
            cookie,
            xsrf,
        ),
        probe(
            "api_i_get_current_user_theme",
            "POST",
            "https://www.kaggle.com/api/i/users.UsersService/GetCurrentUserTheme",
            cookie,
            xsrf,
            body={},
        ),
        probe(
            "api_i_get_current_user_theme_no_xsrf",
            "POST",
            "https://www.kaggle.com/api/i/users.UsersService/GetCurrentUserTheme",
            cookie,
            xsrf,
            body={},
            include_xsrf=False,
        ),
        probe(
            "api_i_get_kernel_landing_page",
            "POST",
            "https://www.kaggle.com/api/i/kernels.KernelsService/GetKernelLandingPage",
            cookie,
            xsrf,
            body={},
        ),
        probe(
            "api_i_list_search_content",
            "POST",
            "https://www.kaggle.com/api/i/search.SearchContentService/ListSearchContent",
            cookie,
            xsrf,
            body={"filters": {"query": "", "listType": "LIST_TYPE_KERNELS"}, "pageSize": 5},
        ),
        probe(
            "api_i_get_kernel_view_model",
            "POST",
            "https://www.kaggle.com/api/i/kernels.LegacyKernelsService/GetKernelViewModel",
            cookie,
            xsrf,
            body={"userName": "alexisbcook", "kernelSlug": "titanic-tutorial"},
        ),
    ]

    result = {"meta": meta, "checks": checks}
    out = json.dumps(result, indent=2)
    print(out)
    # Publish to Check Run if GH_TOKEN is available
    token = os.environ.get("GH_TOKEN")
    repo = os.environ.get("REPO")
    sha = os.environ.get("HEAD_SHA")
    if token and repo and sha:
        payload = {
            "name": "Kaggle cookie endpoint probe",
            "head_sha": sha,
            "status": "completed",
            "conclusion": "success",
            "output": {
                "title": "Read-only /api/v1 vs /api/i cookie auth probe",
                "summary": "```json\n" + out + "\n```",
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
            print(f"::notice title=probe-check-run-id::{created.get('id')}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

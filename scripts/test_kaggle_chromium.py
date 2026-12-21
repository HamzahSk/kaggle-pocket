#!/usr/bin/env python3
"""Headless Chromium smoke test for an authenticated Kaggle notebook page.

The session cookie is read only from KAGGLE_COOKIE. Never print page content,
notebook title, cookies, browser console messages, or screenshots.
"""
import os
import re
import sys
from urllib.parse import urlparse

from playwright.sync_api import sync_playwright


def parse_cookie_header(raw: str) -> list[dict[str, str | bool]]:
    cookies = []
    for part in raw.split(";"):
        item = part.strip()
        if not item or "=" not in item:
            continue
        name, value = item.split("=", 1)
        name, value = name.strip(), value.strip()
        if not name or not re.fullmatch(r"[!#$%&'*+.^_`|~0-9A-Za-z-]+", name):
            continue
        if name.startswith("__Host-"):
            cookie: dict[str, str | bool] = {
                "name": name,
                "value": value,
                "url": "https://www.kaggle.com/",
                "secure": True,
            }
        else:
            cookie = {
                "name": name,
                "value": value,
                "domain": ".kaggle.com",
                "path": "/",
                "secure": True,
            }
        cookies.append(cookie)
    return cookies


def main() -> int:
    ref = os.environ.get("KERNEL_REF", "").strip().strip("/")
    raw_cookie = os.environ.get("KAGGLE_COOKIE", "").strip()
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", ref):
        print("Invalid KERNEL_REF; expected owner/slug", file=sys.stderr)
        return 2
    cookies = parse_cookie_header(raw_cookie)
    if not cookies or not any(cookie["name"] == "__Host-KAGGLEID" for cookie in cookies):
        print("KAGGLE_COOKIE secret is missing required Kaggle session cookie", file=sys.stderr)
        return 2

    url = f"https://www.kaggle.com/code/{ref}"
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(locale="en-US")
        context.add_cookies(cookies)
        page = context.new_page()
        try:
            response = page.goto(url, wait_until="domcontentloaded", timeout=60000)
            page.wait_for_timeout(5000)
            final_url = urlparse(page.url)
            page_text = page.locator("body").inner_text(timeout=15000).lower()
            redirected_to_login = any(term in final_url.path.lower() for term in ("/account/login", "/login"))
            looks_signed_out = "sign in" in page_text or "log in" in page_text
            if response is None or response.status >= 400 or redirected_to_login or looks_signed_out:
                status = response.status if response else "no-response"
                print(f"Chromium smoke test failed (HTTP {status}; authenticated notebook page not confirmed).")
                return 1
            print(f"Chromium smoke test passed (HTTP {response.status}; notebook route rendered).")
            return 0
        finally:
            context.close()
            browser.close()


if __name__ == "__main__":
    raise SystemExit(main())

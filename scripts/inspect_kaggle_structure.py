#!/usr/bin/env python3
"""Inspect Kaggle notebook website structure in headless Chromium (read-only).

Security rules (safe for public repositories):
- Session cookies are read only from KAGGLE_COOKIE env var (never printed).
- Never print cookie values, headers, HTML bodies, notebook titles, cell content,
  usernames, emails, full query strings, private slugs, or screenshots.
- Report only structural metadata: auth booleans, DOM tag counts, framework hints,
  iframe origins/attributes, sanitized CSS/testid tokens, generic UI labels,
  scroll/layout metrics, and normalized API endpoint patterns.
"""
from __future__ import annotations

import json
import os
import re
import sys
from collections import Counter
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

from playwright.sync_api import Page, Request, Response, sync_playwright

KNOWN_COOKIE_NAMES = frozenset({
    "__Host-KAGGLEID",
    "KAGGLEID",
    "XSRF-TOKEN",
    "CSRF-TOKEN",
    "KA_SID",
    "GCLB",
    "accepted_cookies",
    "client_theme",
    "CLIENT-TOKEN",
    "__Secure-next-auth.session-token",
    "SESSION",
    "__cf_bm",
    "cf_clearance",
})

SAFE_UI_LABELS = frozenset({
    "code", "notebook", "notebooks", "output", "outputs", "logs", "log",
    "comments", "comment", "settings", "setting", "edit", "copy & edit",
    "copy and edit", "fork", "share", "download", "run", "run all", "run cell",
    "save", "save version", "version", "versions", "console", "session",
    "sessions", "start session", "stop session", "restart", "add cell",
    "add code", "add markdown", "markdown", "table of contents", "input",
    "inputs", "data", "datasets", "dataset", "models", "model", "competitions",
    "competition", "discussions", "discussion", "courses", "learn", "home",
    "your work", "shared with you", "recently viewed", "bookmarks", "bookmark",
    "trending", "hotness", "most votes", "newest", "recently run", "all",
    "filters", "filter", "sort", "search", "new notebook", "create", "more",
    "more actions", "upvote", "upvotes", "follow", "view", "views", "menu",
    "close", "back", "next", "previous", "sign in", "log in", "register",
    "sign out", "log out", "account", "profile", "notifications", "help",
    "about", "viewer", "editor", "accelerator", "gpu", "tpu", "cpu",
    "internet", "persistence", "environment", "language", "python", "r",
    "submit to competition", "pin", "delete", "rename", "history", "compare",
    "fullscreen", "collapse", "expand", "copy", "raw", "preview",
    "show code", "hide code", "show output", "hide output", "open in viewer",
    "open in editor", "add input", "upload", "file", "files", "view menu",
    "run menu", "file menu", "edit menu", "add-ons", "addons",
    "power off", "draft session", "kernel", "scheduled", "bookmarks",
    "favorites", "public", "private", "tags", "license", "citation",
    "suggest edits", "report", "embed", "export", "import", "factory reset",
    "cancel", "ok", "done", "apply", "reset", "clear", "refresh",
})

UUID_RE = re.compile(
    r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"
)
LONG_HEX_RE = re.compile(r"^[0-9a-fA-F]{16,}$")
DIGITS_RE = re.compile(r"^\d+$")
SAFE_TOKEN_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_-]{0,48}$")
COOKIE_NAME_RE = re.compile(r"^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")
REF_RE = re.compile(r"^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
HASHED_CLASS_RE = re.compile(r"^(sc|css|MuiBox-root|jsx|emotion)-([A-Za-z0-9]+)$")
DATA_TESTID_SAFE_RE = re.compile(r"^[A-Za-z][A-Za-z0-9_.:/-]{0,60}$")


def parse_cookies_flexible(raw: str) -> tuple[list[dict[str, Any]], str, list[str], int]:
    """Parse cookie header, JSON array/object, or Netscape cookies.txt.

    Returns (playwright_cookies, detected_format, known_names_present, other_count).
    Never includes cookie values in returned metadata.
    """
    text = raw.strip()
    if not text:
        return [], "empty", [], 0

    parsed: list[dict[str, Any]] = []
    detected_format = "header"

    # Strip optional leading "Cookie:" header label
    if text.lower().startswith("cookie:"):
        text = text.split(":", 1)[1].strip()

    # 1) JSON formats (Cookie-Editor / EditThisCookie / Playwright storage_state / dict)
    if text.startswith("[") or text.startswith("{"):
        try:
            obj = json.loads(text)
            if isinstance(obj, dict) and isinstance(obj.get("cookies"), list):
                items = obj["cookies"]
                detected_format = "json_storage_state"
            elif isinstance(obj, list):
                items = obj
                detected_format = "json_array"
            elif isinstance(obj, dict):
                items = [{"name": k, "value": v} for k, v in obj.items()]
                detected_format = "json_object"
            else:
                items = []

            for item in items:
                if not isinstance(item, dict):
                    continue
                name = str(item.get("name", "")).strip()
                value = str(item.get("value", ""))
                if not name or not COOKIE_NAME_RE.match(name):
                    continue
                domain = str(item.get("domain", "")).strip()
                if domain and "kaggle" not in domain.lower():
                    continue
                if name.startswith("__Host-"):
                    entry = {
                        "name": name,
                        "value": value,
                        "url": "https://www.kaggle.com/",
                        "secure": True,
                    }
                else:
                    entry = {
                        "name": name,
                        "value": value,
                        "path": str(item.get("path") or "/"),
                        "domain": domain or ".kaggle.com",
                        "secure": True if name.startswith("__Secure-") else bool(item.get("secure", True)),
                    }
                if "httpOnly" in item and isinstance(item["httpOnly"], bool):
                    entry["httpOnly"] = item["httpOnly"]
                same_site = str(item.get("sameSite", "")).strip().lower()
                if same_site in ("strict", "lax", "none"):
                    entry["sameSite"] = same_site.capitalize()
                parsed.append(entry)
        except json.JSONDecodeError:
            parsed = []

    # 2) Netscape cookies.txt (multiline tab-separated)
    if not parsed and "\t" in text and "\n" in text:
        detected_format = "netscape"
        for line in text.splitlines():
            s = line.strip()
            if not s:
                continue
            if s.startswith("#HttpOnly_"):
                s = s[len("#HttpOnly_"):]
            elif s.startswith("#"):
                continue
            parts = s.split("\t")
            if len(parts) < 7:
                continue
            domain, _flag, path, secure_str, _exp, name, value = parts[:7]
            if "kaggle" not in domain.lower():
                continue
            name = name.strip()
            if not name or not COOKIE_NAME_RE.match(name):
                continue
            if name.startswith("__Host-"):
                entry = {
                    "name": name,
                    "value": value.strip(),
                    "url": "https://www.kaggle.com/",
                    "secure": True,
                }
            else:
                entry = {
                    "name": name,
                    "value": value.strip(),
                    "path": path.strip() or "/",
                    "domain": domain.strip(),
                    "secure": True if name.startswith("__Secure-") else (secure_str.upper() == "TRUE"),
                }
            parsed.append(entry)

    # 3) Standard Cookie header: "name=value; name2=value2"
    if not parsed:
        detected_format = "header"
        # Flatten accidental newlines
        flat = text.replace("\r", " ").replace("\n", "; ")
        for part in flat.split(";"):
            item = part.strip()
            if not item or "=" not in item:
                continue
            name, value = item.split("=", 1)
            name, value = name.strip(), value.strip()
            if not name or not COOKIE_NAME_RE.match(name):
                continue
            if name.startswith("__Host-"):
                entry = {
                    "name": name,
                    "value": value,
                    "url": "https://www.kaggle.com/",
                    "secure": True,
                }
            else:
                entry = {
                    "name": name,
                    "value": value,
                    "path": "/",
                    "domain": ".kaggle.com",
                    "secure": True,
                }
            parsed.append(entry)

    known_present = sorted({c["name"] for c in parsed if c["name"] in KNOWN_COOKIE_NAMES})
    other_count = sum(1 for c in parsed if c["name"] not in KNOWN_COOKIE_NAMES)
    return parsed, detected_format, known_present, other_count


def normalize_api_path(url_str: str) -> tuple[str, str]:
    """Return (host, normalized_path) with query, fragment, IDs, slugs, and tokens stripped."""
    p = urlparse(url_str)
    host = (p.hostname or "").lower()
    raw_path = p.path or "/"
    segments = [seg for seg in raw_path.split("/") if seg]
    norm: list[str] = []
    i = 0
    while i < len(segments):
        seg = segments[i]
        if i >= 1 and segments[i - 1] == "code" and i + 1 < len(segments):
            norm.append("<owner>")
            norm.append("<slug>")
            i += 2
            continue
        if DIGITS_RE.match(seg):
            norm.append("<num>")
        elif UUID_RE.match(seg):
            norm.append("<uuid>")
        elif LONG_HEX_RE.match(seg):
            norm.append("<hex>")
        elif seg.startswith("eyJ") or ".." in seg:
            norm.append("<jwe>")
        elif re.match(r"^[a-z]+\.[A-Z][A-Za-z]+Service$", seg):
            norm.append(seg)
        elif re.match(r"^[A-Z][A-Za-z0-9]+$", seg) and len(seg) <= 48:
            norm.append(seg)
        elif re.match(r"^[A-Za-z0-9_.-]{28,}$", seg) and not seg.endswith((".html", ".js", ".css", ".json")):
            norm.append("<token>")
        else:
            norm.append(seg[:60])
        i += 1
    return host, "/" + "/".join(norm)


def is_interesting_network(url_str: str, resource_type: str) -> bool:
    p = urlparse(url_str)
    host = (p.hostname or "").lower()
    if resource_type in ("xhr", "fetch", "websocket", "document"):
        return True
    if "kaggle" in host and resource_type in ("script",):
        return False
    return False


def sanitize_label(value: str | None) -> str | None:
    if not value:
        return None
    norm = " ".join(value.strip().lower().split())
    if not norm or len(norm) > 40:
        return None
    if norm in SAFE_UI_LABELS:
        return norm
    # Match safe prefixes like "upvote (42)" -> "upvote"
    for prefix in (
        "upvote", "downvote", "copy & edit", "save version", "run all",
        "table of contents", "add cell", "add code", "add markdown",
        "more options", "more actions", "show code", "hide code",
        "show output", "hide output", "comment", "version", "search",
    ):
        if norm.startswith(prefix):
            return prefix
    return None


def sanitize_class_token(cls: str) -> str | None:
    if not cls or len(cls) > 50:
        return None
    m = HASHED_CLASS_RE.match(cls)
    if m:
        return f"{m.group(1)}-*"
    if cls.startswith(("jp-", "cm-", "CodeMirror", "monaco-", "ace_", "Mui", "kaggle", "notebook", "cell", "output", "input", "markdown", "rendered")):
        return re.sub(r"[0-9a-fA-F]{6,}", "*", cls)[:48]
    if SAFE_TOKEN_RE.match(cls) and not re.search(r"\d{4,}", cls):
        return cls
    return None


def sanitize_testid(val: str | None) -> str | None:
    if not val:
        return None
    val = val.strip()
    if not DATA_TESTID_SAFE_RE.match(val):
        return None
    if "@" in val or "http" in val.lower():
        return None
    return val


def sanitize_url_pattern(url_str: str) -> str:
    host, path = normalize_api_path(url_str)
    return f"{host}{path}"


DOM_INSPECT_JS = """
() => {
  const tagList = [
    'header', 'nav', 'main', 'aside', 'footer', 'section', 'article',
    'iframe', 'form', 'button', 'a', 'input', 'textarea', 'select',
    'pre', 'code', 'table', 'canvas', 'svg', 'img', 'script', 'style',
    'link', 'dialog', 'h1', 'h2', 'h3', 'h4'
  ];
  const tagCounts = {};
  for (const t of tagList) {
    tagCounts[t] = document.getElementsByTagName(t).length;
  }

  const roleCounts = {};
  const trackedRoles = [
    'tablist', 'tab', 'tabpanel', 'menu', 'menuitem', 'dialog',
    'toolbar', 'navigation', 'main', 'complementary', 'banner',
    'contentinfo', 'search', 'region', 'button', 'link', 'textbox',
    'code', 'list', 'listitem', 'grid', 'table', 'tree'
  ];
  for (const r of trackedRoles) {
    roleCounts[r] = document.querySelectorAll(`[role="${r}"]`).length;
  }

  const selectorHints = {
    // Jupyter / JupyterLab
    'jp-Notebook': document.querySelectorAll('.jp-Notebook').length,
    'jp-Cell': document.querySelectorAll('.jp-Cell').length,
    'jp-CodeCell': document.querySelectorAll('.jp-CodeCell').length,
    'jp-MarkdownCell': document.querySelectorAll('.jp-MarkdownCell').length,
    'jp-InputArea': document.querySelectorAll('.jp-InputArea').length,
    'jp-OutputArea': document.querySelectorAll('.jp-OutputArea').length,
    'jp-RenderedHTMLCommon': document.querySelectorAll('.jp-RenderedHTMLCommon').length,
    'jp-RenderedMarkdown': document.querySelectorAll('.jp-RenderedMarkdown').length,
    'jp-RenderedImage': document.querySelectorAll('.jp-RenderedImage').length,
    'jp-Toolbar': document.querySelectorAll('.jp-Toolbar').length,
    // Classic notebook / nbconvert
    'nb-cell': document.querySelectorAll('.cell').length,
    'nb-code_cell': document.querySelectorAll('.code_cell').length,
    'nb-text_cell': document.querySelectorAll('.text_cell').length,
    'nb-inner_cell': document.querySelectorAll('.inner_cell').length,
    'nb-input_area': document.querySelectorAll('.input_area').length,
    'nb-output_area': document.querySelectorAll('.output_area').length,
    'nb-output_subarea': document.querySelectorAll('.output_subarea').length,
    'nb-rendered_html': document.querySelectorAll('.rendered_html').length,
    'nb-prompt': document.querySelectorAll('.prompt, .input_prompt, .output_prompt').length,
    // Code editors
    'CodeMirror-classic': document.querySelectorAll('.CodeMirror').length,
    'cm-editor-v6': document.querySelectorAll('.cm-editor').length,
    'monaco-editor': document.querySelectorAll('.monaco-editor').length,
    'ace_editor': document.querySelectorAll('.ace_editor').length,
    'contenteditable': document.querySelectorAll('[contenteditable="true"]').length,
    // Data/math/widgets
    'katex': document.querySelectorAll('.katex').length,
    'mathjax': document.querySelectorAll('.MathJax, mjx-container').length,
    'plotly': document.querySelectorAll('.plotly-graph-div, .js-plotly-plot').length,
    'dataframe': document.querySelectorAll('table.dataframe').length,
    'widget': document.querySelectorAll('.jupyter-widgets, .widget-area').length,
    // Kaggle/MUI/React
    'root-el': document.querySelectorAll('#root, #__next, #site-content, #site-body, #site-container').length,
    'data-testid-count': document.querySelectorAll('[data-testid]').length,
    'data-component-count': document.querySelectorAll('[data-component]').length,
    'aria-label-count': document.querySelectorAll('[aria-label]').length,
    'shadow-hosts': Array.from(document.querySelectorAll('*')).filter(el => !!el.shadowRoot).length,
    'mui-elements': document.querySelectorAll('[class*="Mui"]').length,
  };

  const frameworks = {
    has_next_data: !!document.getElementById('__NEXT_DATA__'),
    has_react_root: !!(document.querySelector('#root')?._reactRootContainer || Object.keys(document.querySelector('#root') || {}).some(k => k.startsWith('__react'))),
    has_site_content: !!document.getElementById('site-content'),
    has_site_body: !!document.getElementById('site-body'),
    has_site_container: !!document.getElementById('site-container'),
    has_kaggle_global: typeof window.Kaggle !== 'undefined',
    kaggle_global_keys: typeof window.Kaggle === 'object' && window.Kaggle ? Object.keys(window.Kaggle).slice(0, 25) : [],
    has_mathjax_global: typeof window.MathJax !== 'undefined',
    has_plotly_global: typeof window.Plotly !== 'undefined',
    has_jupyter_global: typeof window.Jupyter !== 'undefined' || typeof window.jupyterapp !== 'undefined',
    has_monaco_global: typeof window.monaco !== 'undefined',
    has_codemirror_global: typeof window.CodeMirror !== 'undefined',
    has_service_worker: !!navigator.serviceWorker?.controller,
  };

  const rootIds = ['site-container', 'site-body', 'site-content', 'root', '__next', 'app', 'rendered-kernel-content', 'notebook', 'notebook-container']
    .filter(id => !!document.getElementById(id));

  // Head metadata (structural only)
  const viewportMeta = document.querySelector('meta[name="viewport"]')?.getAttribute('content') || null;
  const stylesheetCount = document.querySelectorAll('link[rel="stylesheet"]').length;
  const inlineStyleCount = document.querySelectorAll('style').length;
  const scriptEls = Array.from(document.querySelectorAll('script[src]'));
  const scriptHosts = {};
  for (const s of scriptEls) {
    try {
      const h = new URL(s.src, location.href).hostname.toLowerCase();
      scriptHosts[h] = (scriptHosts[h] || 0) + 1;
    } catch {}
  }

  // Raw iframe descriptors (sanitized later in Python)
  const iframes = Array.from(document.querySelectorAll('iframe')).slice(0, 20).map((f) => {
    const rect = f.getBoundingClientRect();
    let origin = '';
    let pathHead = '';
    try {
      if (f.src) {
        const u = new URL(f.src, location.href);
        origin = u.origin;
        pathHead = u.pathname.split('/').slice(0, 3).join('/');
      }
    } catch {}
    return {
      id: f.id || null,
      name_present: !!f.name,
      origin,
      path_head: pathHead,
      has_srcdoc: f.hasAttribute('srcdoc'),
      sandbox: f.getAttribute('sandbox') || null,
      allow: f.getAttribute('allow') || null,
      loading: f.getAttribute('loading') || null,
      width: Math.round(rect.width),
      height: Math.round(rect.height),
      top: Math.round(rect.top),
      visible: rect.width > 0 && rect.height > 0,
      cross_origin: origin && origin !== location.origin,
    };
  });

  // Collect candidate UI labels (filtered against whitelist in Python)
  const rawLabels = [];
  const labelEls = document.querySelectorAll('button, a, [role="tab"], [role="menuitem"], [aria-label]');
  let idx = 0;
  for (const el of labelEls) {
    if (idx++ > 400) break;
    const aria = el.getAttribute('aria-label');
    if (aria) rawLabels.push(aria);
    const txt = (el.innerText || '').trim();
    if (txt && txt.length <= 40) rawLabels.push(txt);
  }

  // Raw data-testid values (sanitized in Python)
  const rawTestIds = Array.from(document.querySelectorAll('[data-testid]'))
    .slice(0, 150)
    .map(el => el.getAttribute('data-testid'));

  // Raw data-component values (sanitized in Python)
  const rawComponents = Array.from(document.querySelectorAll('[data-component]'))
    .slice(0, 100)
    .map(el => el.getAttribute('data-component'));

  // Layout / scroll metrics (crucial for mobile WebView UX)
  const de = document.documentElement;
  const scrollablesX = [];
  const scrollablesY = [];
  const fixedOrSticky = [];
  const allEls = Array.from(document.querySelectorAll('body *')).slice(0, 2000);
  for (const el of allEls) {
    const cs = getComputedStyle(el);
    const rect = el.getBoundingClientRect();
    if (rect.width === 0 || rect.height === 0) continue;
    if ((cs.overflowX === 'auto' || cs.overflowX === 'scroll') && el.scrollWidth > el.clientWidth + 4) {
      scrollablesX.push({
        tag: el.tagName.toLowerCase(),
        role: el.getAttribute('role') || null,
        client_w: Math.round(el.clientWidth),
        scroll_w: Math.round(el.scrollWidth),
        client_h: Math.round(el.clientHeight),
      });
    }
    if ((cs.overflowY === 'auto' || cs.overflowY === 'scroll') && el.scrollHeight > el.clientHeight + 20) {
      scrollablesY.push({
        tag: el.tagName.toLowerCase(),
        role: el.getAttribute('role') || null,
        client_h: Math.round(el.clientHeight),
        scroll_h: Math.round(el.scrollHeight),
      });
    }
    if ((cs.position === 'fixed' || cs.position === 'sticky') && rect.height >= 24 && rect.width >= 100) {
      fixedOrSticky.push({
        tag: el.tagName.toLowerCase(),
        position: cs.position,
        height: Math.round(rect.height),
        width: Math.round(rect.width),
        top: Math.round(rect.top),
      });
    }
  }

  // Auth hints (boolean only — never read account name/email)
  const bodyTextLower = (document.body?.innerText || '').slice(0, 15000).toLowerCase();
  const hasSignInText = /\\bsign in\\b/.test(bodyTextLower) || /\\blog in\\b/.test(bodyTextLower);
  const hasRegisterText = /\\bregister\\b/.test(bodyTextLower);
  const hasSignOutHint = /\\bsign out\\b/.test(bodyTextLower) || /\\blog out\\b/.test(bodyTextLower);
  const hasYourWorkHint = /\\byour work\\b/.test(bodyTextLower);
  const hasAvatarImg = document.querySelectorAll('img[alt*="avatar" i], img[src*="thumbnails/user"], [data-testid*="avatar" i], [data-testid*="profile" i]').length > 0;
  const hasNewNotebookBtn = Array.from(document.querySelectorAll('button, a')).some(el => /new notebook/i.test((el.innerText || '').trim()));
  const hasEditAction = Array.from(document.querySelectorAll('button, a')).some(el => /^(edit|copy & edit|copy and edit)$/i.test((el.innerText || '').trim()));

  // Compact DOM outline (max depth 5, max 120 nodes, structural attributes only)
  const outline = [];
  const skipTags = new Set(['SCRIPT', 'STYLE', 'SVG', 'PATH', 'NOSCRIPT', 'LINK', 'META']);
  function walk(el, depth) {
    if (outline.length >= 120 || depth > 5 || !el || el.nodeType !== 1) return;
    if (skipTags.has(el.tagName)) return;
    const classes = typeof el.className === 'string'
      ? el.className.split(/\\s+/).filter(Boolean).slice(0, 4)
      : [];
    const node = {
      d: depth,
      t: el.tagName.toLowerCase(),
      id: el.id && ['site-container','site-body','site-content','root','__next','app','notebook','notebook-container','rendered-kernel-content'].includes(el.id) ? el.id : null,
      r: el.getAttribute('role') || null,
      c: classes,
      tid: el.getAttribute('data-testid') || null,
      ch: el.children.length,
    };
    outline.push(node);
    // Walk children prioritized by structural tags
    let walked = 0;
    for (const child of el.children) {
      if (walked >= 10 || outline.length >= 120) break;
      if (skipTags.has(child.tagName)) continue;
      walk(child, depth + 1);
      walked++;
    }
  }
  if (document.body) walk(document.body, 0);

  // Links structure on /code (count only + route categories)
  const linkCategories = {};
  let firstCodeNotebookHref = null;
  let editHrefPatternPresent = false;
  for (const a of Array.from(document.querySelectorAll('a[href]')).slice(0, 600)) {
    const href = a.getAttribute('href') || '';
    if (href.startsWith('/code/')) {
      const parts = href.split('?')[0].split('/').filter(Boolean);
      if (parts.length === 3 && /^[-_.A-Za-z0-9]+$/.test(parts[1]) && /^[-_.A-Za-z0-9]+$/.test(parts[2])) {
        linkCategories['code_notebook'] = (linkCategories['code_notebook'] || 0) + 1;
        if (!firstCodeNotebookHref) firstCodeNotebookHref = `/${parts[0]}/${parts[1]}/${parts[2]}`;
      } else if (parts.length === 4 && parts[3] === 'edit') {
        linkCategories['code_notebook_edit'] = (linkCategories['code_notebook_edit'] || 0) + 1;
        editHrefPatternPresent = true;
      } else if (parts.length === 4) {
        const tab = parts[3].toLowerCase();
        if (['input','output','logs','comments','settings','competitions','models'].includes(tab)) {
          linkCategories[`code_tab_${tab}`] = (linkCategories[`code_tab_${tab}`] || 0) + 1;
        } else {
          linkCategories['code_other'] = (linkCategories['code_other'] || 0) + 1;
        }
      }
    } else if (href === '/code') {
      linkCategories['code_index'] = (linkCategories['code_index'] || 0) + 1;
    } else if (href.startsWith('/work')) {
      linkCategories['work'] = (linkCategories['work'] || 0) + 1;
    } else if (href.startsWith('/datasets')) {
      linkCategories['datasets'] = (linkCategories['datasets'] || 0) + 1;
    } else if (href.startsWith('/competitions')) {
      linkCategories['competitions'] = (linkCategories['competitions'] || 0) + 1;
    } else if (href.startsWith('/models')) {
      linkCategories['models'] = (linkCategories['models'] || 0) + 1;
    } else if (href.startsWith('/account/login')) {
      linkCategories['login'] = (linkCategories['login'] || 0) + 1;
    }
  }

  return {
    layout: {
      inner_width: window.innerWidth,
      inner_height: window.innerHeight,
      scroll_width: de.scrollWidth,
      scroll_height: de.scrollHeight,
      horizontal_overflow: de.scrollWidth > window.innerWidth + 2,
      scrollable_x_count: scrollablesX.length,
      scrollable_x_sample: scrollablesX.slice(0, 10),
      scrollable_y_count: scrollablesY.length,
      scrollable_y_sample: scrollablesY.slice(0, 10),
      fixed_or_sticky_count: fixedOrSticky.length,
      fixed_or_sticky_sample: fixedOrSticky.slice(0, 10),
    },
    head: {
      viewport_meta: viewportMeta,
      stylesheet_count: stylesheetCount,
      inline_style_count: inlineStyleCount,
      external_script_count: scriptEls.length,
      script_hosts: scriptHosts,
    },
    tag_counts: tagCounts,
    role_counts: roleCounts,
    selector_hints: selectorHints,
    frameworks,
    root_ids: rootIds,
    iframes,
    raw_labels: rawLabels,
    raw_testids: rawTestIds,
    raw_components: rawComponents,
    outline,
    link_categories: linkCategories,
    first_code_notebook_href: firstCodeNotebookHref,
    edit_href_pattern_present: editHrefPatternPresent,
    auth_hints: {
      has_sign_in_text: hasSignInText,
      has_register_text: hasRegisterText,
      has_sign_out_hint: hasSignOutHint,
      has_your_work_hint: hasYourWorkHint,
      has_avatar_img: hasAvatarImg,
      has_new_notebook_btn: hasNewNotebookBtn,
      has_edit_action: hasEditAction,
    },
    body_text_length: (document.body?.innerText || '').length,
  };
}
"""


def sanitize_dom_snapshot(raw: dict[str, Any]) -> tuple[dict[str, Any], str | None]:
    first_href = raw.pop("first_code_notebook_href", None)
    raw_labels = raw.pop("raw_labels", [])
    raw_testids = raw.pop("raw_testids", [])
    raw_components = raw.pop("raw_components", [])
    raw_outline = raw.pop("outline", [])

    label_counts = Counter()
    for lbl in raw_labels:
        safe = sanitize_label(lbl)
        if safe:
            label_counts[safe] += 1

    safe_testids = sorted({t for t in (sanitize_testid(x) for x in raw_testids) if t})[:60]
    safe_components = sorted({c for c in (sanitize_testid(x) for x in raw_components) if c})[:40]

    # Strip any risky fields from outline classes/testids
    safe_outline = []
    for node in raw_outline:
        safe_classes = [sc for sc in (sanitize_class_token(c) for c in node.get("c", [])) if sc]
        entry: dict[str, Any] = {"d": node["d"], "t": node["t"], "ch": node["ch"]}
        if node.get("id"):
            entry["id"] = node["id"]
        if node.get("r"):
            entry["r"] = node["r"]
        if safe_classes:
            entry["c"] = safe_classes[:3]
        tid = sanitize_testid(node.get("tid"))
        if tid:
            entry["tid"] = tid
        safe_outline.append(entry)

    # Filter kaggle_global_keys to safe identifier names
    fw = raw.get("frameworks") or {}
    fw["kaggle_global_keys"] = [k for k in fw.get("kaggle_global_keys", []) if SAFE_TOKEN_RE.match(str(k))]

    # Filter iframe path_head to safe tokens only
    for iframe in raw.get("iframes", []):
        ph = str(iframe.get("path_head") or "")
        if ph:
            parts = []
            for seg in ph.split("/"):
                if not seg:
                    continue
                if DIGITS_RE.match(seg) or UUID_RE.match(seg) or LONG_HEX_RE.match(seg) or len(seg) > 32:
                    parts.append("<id>")
                elif SAFE_TOKEN_RE.match(seg):
                    parts.append(seg)
                else:
                    parts.append("<seg>")
            iframe["path_head"] = "/" + "/".join(parts)

    raw["ui_labels_detected"] = dict(label_counts.most_common(50))
    raw["data_testids_sample"] = safe_testids
    raw["data_components_sample"] = safe_components
    raw["dom_outline"] = safe_outline
    return raw, first_href


def inspect_frames(page: Page) -> list[dict[str, Any]]:
    results = []
    for idx, frame in enumerate(page.frames):
        if idx == 0:
            continue
        frame_url = frame.url or ""
        origin_host, norm_path = normalize_api_path(frame_url) if frame_url.startswith("http") else (frame_url.split(":", 1)[0], "")
        info: dict[str, Any] = {
            "index": idx,
            "host": origin_host,
            "normalized_path": norm_path,
        }
        try:
            snap = frame.evaluate(DOM_INSPECT_JS)
            sanitized, _ = sanitize_dom_snapshot(snap)
            # Keep frame snapshot compact
            info["inspected"] = True
            info["body_text_length"] = sanitized.get("body_text_length", 0)
            info["tag_counts"] = {k: v for k, v in sanitized.get("tag_counts", {}).items() if v > 0}
            info["role_counts"] = {k: v for k, v in sanitized.get("role_counts", {}).items() if v > 0}
            info["selector_hints"] = {k: v for k, v in sanitized.get("selector_hints", {}).items() if v > 0}
            info["frameworks"] = sanitized.get("frameworks", {})
            info["layout"] = {
                "inner_width": sanitized["layout"]["inner_width"],
                "scroll_width": sanitized["layout"]["scroll_width"],
                "scroll_height": sanitized["layout"]["scroll_height"],
                "horizontal_overflow": sanitized["layout"]["horizontal_overflow"],
                "scrollable_x_count": sanitized["layout"]["scrollable_x_count"],
                "scrollable_y_count": sanitized["layout"]["scrollable_y_count"],
            }
            info["ui_labels_detected"] = sanitized.get("ui_labels_detected", {})
            info["dom_outline_head"] = sanitized.get("dom_outline", [])[:40]
        except Exception as exc:
            info["inspected"] = False
            info["error_type"] = type(exc).__name__
        results.append(info)
    return results


def visit_and_inspect(
    page: Page,
    url: str,
    label: str,
    network_log: list[dict[str, Any]],
) -> tuple[dict[str, Any], str | None]:
    network_log.clear()
    response: Response | None = None
    nav_error: str | None = None
    try:
        response = page.goto(url, wait_until="domcontentloaded", timeout=60000)
        try:
            page.wait_for_load_state("networkidle", timeout=15000)
        except Exception:
            pass
        page.wait_for_timeout(4000)
    except Exception as exc:
        nav_error = type(exc).__name__

    final_parsed = urlparse(page.url)
    final_host, final_path = normalize_api_path(page.url)
    redirected_to_login = any(term in final_parsed.path.lower() for term in ("/account/login", "/login"))
    status_code = response.status if response else None

    result: dict[str, Any] = {
        "label": label,
        "http_status": status_code,
        "navigation_error": nav_error,
        "final_route": f"{final_host}{final_path}",
        "redirected_to_login": redirected_to_login,
    }
    first_href: str | None = None
    try:
        raw_snap = page.evaluate(DOM_INSPECT_JS)
        sanitized, first_href = sanitize_dom_snapshot(raw_snap)
        auth_hints = sanitized.get("auth_hints", {})
        result["authenticated_likely"] = bool(
            (not redirected_to_login)
            and (status_code is not None and status_code < 400)
            and (
                auth_hints.get("has_sign_out_hint")
                or (auth_hints.get("has_avatar_img") and not auth_hints.get("has_sign_in_text"))
                or (not auth_hints.get("has_sign_in_text") and not auth_hints.get("has_register_text"))
            )
        )
        if response is not None:
            try:
                hdrs = {k.lower(): v for k, v in response.headers.items()}
                csp = hdrs.get("content-security-policy", "")
                result["doc_headers_summary"] = {
                    "content_type": hdrs.get("content-type", "").split(";")[0].strip() or None,
                    "x_frame_options": hdrs.get("x-frame-options") or None,
                    "csp_present": bool(csp),
                    "csp_has_frame_ancestors": "frame-ancestors" in csp.lower(),
                }
            except Exception:
                pass
        result["dom"] = sanitized
        result["child_frames"] = inspect_frames(page)
    except Exception as exc:
        result["inspect_error"] = type(exc).__name__
        result["authenticated_likely"] = False

    # Aggregate unique normalized API/fetch/document calls
    seen: dict[tuple[str, str, str, str], dict[str, Any]] = {}
    for entry in network_log:
        key = (entry["method"], entry["resource_type"], entry["host"], entry["path"])
        if key not in seen:
            seen[key] = {**entry, "count": 1}
        else:
            seen[key]["count"] += 1
            if entry.get("status") is not None:
                seen[key]["status"] = entry["status"]
    result["network_patterns"] = list(seen.values())[:60]

    # Refine auth status using actual API 401 signals (Kaggle can render avatar placeholder when signed out)
    api_401_endpoints = [
        n["path"] for n in result["network_patterns"]
        if n.get("host") == "www.kaggle.com"
        and n.get("status") == 401
        and any(k in n.get("path", "") for k in ("GetCurrentUserTheme", "CheckForNudge", "GetRecentlyViewedItems"))
    ]
    result["auth_api_401_count"] = len(api_401_endpoints)
    if api_401_endpoints or redirected_to_login:
        result["authenticated_likely"] = False
    return result, first_href


def render_markdown_summary(report: dict[str, Any]) -> str:
    lines = ["# Kaggle Notebook Website Structure Report", ""]
    cookie_meta = report.get("cookie_meta", {})
    lines.append("## Session / Cookie")
    lines.append(f"- Secret source: `{cookie_meta.get('secret_source', 'unknown')}`")
    lines.append(f"- Parsed format: `{cookie_meta.get('format', 'unknown')}`")
    lines.append(f"- Cookies parsed: `{cookie_meta.get('parsed_count', 0)}` / loaded: `{cookie_meta.get('loaded_count', 0)}` / failed: `{cookie_meta.get('failed_count', 0)}`")
    lines.append(f"- Known Kaggle cookie names present: `{', '.join(cookie_meta.get('known_names_present', [])) or 'none'}`")
    if cookie_meta.get("failed_known_names"):
        lines.append(f"- Failed known cookies: `{', '.join(cookie_meta['failed_known_names'])}`")
    lines.append(f"- Other cookie count (redacted): `{cookie_meta.get('other_count', 0)}`")
    lines.append("")

    for section in report.get("inspections", []):
        lines.append(f"## {section.get('label')}")
        lines.append(f"- HTTP status: `{section.get('http_status')}` | Final route: `{section.get('final_route')}`")
        lines.append(f"- Redirected to login: `{section.get('redirected_to_login')}` | Authenticated likely: `{section.get('authenticated_likely')}` | Auth API 401s: `{section.get('auth_api_401_count', 0)}`")
        dom = section.get("dom") or {}
        if dom:
            layout = dom.get("layout", {})
            lines.append(
                f"- Viewport: `{layout.get('inner_width')}x{layout.get('inner_height')}` | "
                f"Scroll: `{layout.get('scroll_width')}x{layout.get('scroll_height')}` | "
                f"Horizontal overflow: `{layout.get('horizontal_overflow')}` | "
                f"Scrollable X/Y: `{layout.get('scrollable_x_count')}/{layout.get('scrollable_y_count')}` | "
                f"Fixed/Sticky: `{layout.get('fixed_or_sticky_count')}`"
            )
            auth = dom.get("auth_hints", {})
            lines.append(
                f"- Auth hints: sign_in={auth.get('has_sign_in_text')}, register={auth.get('has_register_text')}, "
                f"sign_out={auth.get('has_sign_out_hint')}, your_work={auth.get('has_your_work_hint')}, "
                f"avatar={auth.get('has_avatar_img')}, new_notebook={auth.get('has_new_notebook_btn')}, "
                f"edit_action={auth.get('has_edit_action')}"
            )
            doc_h = section.get("doc_headers_summary") or {}
            if doc_h:
                lines.append(f"- Doc headers: `content_type={doc_h.get('content_type')}`, `x_frame_options={doc_h.get('x_frame_options')}`, `csp_present={doc_h.get('csp_present')}`, `csp_has_frame_ancestors={doc_h.get('csp_has_frame_ancestors')}`")
            fw = dom.get("frameworks", {})
            lines.append(f"- Root IDs: `{dom.get('root_ids')}` | Frameworks: `next_data={fw.get('has_next_data')}`, `react={fw.get('has_react_root')}`, `kaggle_global={fw.get('has_kaggle_global')}`, `mathjax={fw.get('has_mathjax_global')}`, `plotly={fw.get('has_plotly_global')}`, `jupyter={fw.get('has_jupyter_global')}`, `codemirror={fw.get('has_codemirror_global')}`, `monaco={fw.get('has_monaco_global')}`")
            nonzero_sel = {k: v for k, v in (dom.get("selector_hints") or {}).items() if v}
            lines.append(f"- Non-zero selectors: `{json.dumps(nonzero_sel)}`")
            iframes = dom.get("iframes", [])
            lines.append(f"- Iframes (`{len(iframes)}`):")
            for ifr in iframes[:10]:
                lines.append(f"  - origin=`{ifr.get('origin')}` path=`{ifr.get('path_head')}` cross_origin=`{ifr.get('cross_origin')}` size=`{ifr.get('width')}x{ifr.get('height')}` sandbox=`{ifr.get('sandbox')}`")
            frames = section.get("child_frames", [])
            if frames:
                lines.append(f"- Child frames inspected (`{len(frames)}`):")
                for fr in frames[:10]:
                    fr_sel = fr.get("selector_hints") or {}
                    lines.append(f"  - `[{fr.get('index')}]` host=`{fr.get('host')}` path=`{fr.get('normalized_path')}` inspected=`{fr.get('inspected')}` body_len=`{fr.get('body_text_length')}` selectors=`{json.dumps(fr_sel)}`")
            labels = list((dom.get("ui_labels_detected") or {}).keys())[:30]
            lines.append(f"- UI labels detected: `{', '.join(labels)}`")
            testids = (dom.get("data_testids_sample") or [])[:25]
            if testids:
                lines.append(f"- `data-testid` sample: `{', '.join(testids)}`")
            net = [n for n in section.get("network_patterns", []) if n.get("resource_type") in ("xhr", "fetch")]
            if net:
                lines.append(f"- API/XHR/Fetch calls (`{len(net)}`):")
                for n in net[:25]:
                    lines.append(f"  - `{n.get('method')} {n.get('host')}{n.get('path')}` -> `{n.get('status')}` (x{n.get('count')})")
        lines.append("")
    return "\n".join(lines)


def main() -> int:
    raw_ref = os.environ.get("KERNEL_REF", "").strip().strip("/")
    raw_cookie = os.environ.get("KAGGLE_COOKIE", "")
    secret_source = os.environ.get("COOKIE_SECRET_SOURCE", "unknown")

    if not raw_cookie.strip():
        print("Cookie secret is empty (set COOKIE or KAGGLE_COOKIE in GitHub Actions secrets).", file=sys.stderr)
        return 2

    cookies, detected_fmt, known_names, other_count = parse_cookies_flexible(raw_cookie)
    if not cookies:
        print(f"No valid Kaggle cookies parsed from secret (detected_format={detected_fmt}).", file=sys.stderr)
        return 2

    explicit_ref = raw_ref if (raw_ref and raw_ref.lower() != "auto") else None
    if explicit_ref and not REF_RE.match(explicit_ref):
        print("Invalid KERNEL_REF; expected 'owner/slug' or 'auto'.", file=sys.stderr)
        return 2

    cookie_meta: dict[str, Any] = {
        "secret_source": secret_source,
        "format": detected_fmt,
        "parsed_count": len(cookies),
        "loaded_count": 0,
        "known_names_present": known_names,
        "other_count": other_count,
        "has_host_kaggleid": "__Host-KAGGLEID" in known_names,
        "has_xsrf_token": "XSRF-TOKEN" in known_names,
    }

    report: dict[str, Any] = {
        "mode": "explicit_ref" if explicit_ref else "auto_discover",
        "cookie_meta": cookie_meta,
        "inspections": [],
    }

    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True)
        context = browser.new_context(
            locale="en-US",
            viewport={"width": 1280, "height": 720},
            user_agent=(
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 "
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            ),
        )
        loaded = 0
        failed_cookies = 0
        failed_known_names: list[str] = []
        for c in cookies:
            try:
                context.add_cookies([c])
                loaded += 1
            except Exception:
                failed_cookies += 1
                if c.get("name") in KNOWN_COOKIE_NAMES:
                    failed_known_names.append(str(c["name"]))
        cookie_meta["loaded_count"] = loaded
        cookie_meta["failed_count"] = failed_cookies
        cookie_meta["failed_known_names"] = sorted(set(failed_known_names))

        page = context.new_page()
        network_log: list[dict[str, Any]] = []
        req_index: dict[Any, dict[str, Any]] = {}

        def _req_key(req: Request) -> Any:
            return (req.method, req.resource_type, req.url)

        def on_request(req: Request) -> None:
            if not is_interesting_network(req.url, req.resource_type):
                return
            host, path = normalize_api_path(req.url)
            item = {
                "method": req.method,
                "resource_type": req.resource_type,
                "host": host,
                "path": path,
                "status": None,
            }
            req_index[_req_key(req)] = item
            network_log.append(item)

        def on_response(resp: Response) -> None:
            item = req_index.get(_req_key(resp.request))
            if item is not None:
                item["status"] = resp.status

        page.on("request", on_request)
        page.on("response", on_response)

        try:
            # 1) Inspect /code listing page (desktop)
            code_res, first_href = visit_and_inspect(
                page,
                "https://www.kaggle.com/code",
                "code_index_desktop",
                network_log,
            )
            report["inspections"].append(code_res)

            # Determine notebook target URL (read-only)
            target_url: str | None = None
            target_source: str = "none"
            if explicit_ref:
                target_url = f"https://www.kaggle.com/code/{explicit_ref}"
                target_source = "explicit_input"
            elif first_href:
                target_url = f"https://www.kaggle.com{first_href}"
                target_source = "discovered_from_code_index"

            report["notebook_target_source"] = target_source

            if target_url:
                # 2) Inspect notebook viewer page (desktop 1280x720)
                nb_desktop, _ = visit_and_inspect(
                    page,
                    target_url,
                    "notebook_viewer_desktop",
                    network_log,
                )
                report["inspections"].append(nb_desktop)

                # 3) Inspect notebook viewer page (mobile 390x844 — relevant for Rocky Android WebView)
                mobile_context = browser.new_context(
                    locale="en-US",
                    viewport={"width": 390, "height": 844},
                    is_mobile=True,
                    has_touch=True,
                    user_agent=(
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 "
                        "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
                    ),
                )
                for c in cookies:
                    try:
                        mobile_context.add_cookies([c])
                    except Exception:
                        continue
                mobile_page = mobile_context.new_page()
                mobile_net: list[dict[str, Any]] = []
                mobile_req_idx: dict[Any, dict[str, Any]] = {}

                def on_m_req(req: Request) -> None:
                    if not is_interesting_network(req.url, req.resource_type):
                        return
                    host, path = normalize_api_path(req.url)
                    item = {"method": req.method, "resource_type": req.resource_type, "host": host, "path": path, "status": None}
                    mobile_req_idx[(req.method, req.resource_type, req.url)] = item
                    mobile_net.append(item)

                def on_m_resp(resp: Response) -> None:
                    r = resp.request
                    item = mobile_req_idx.get((r.method, r.resource_type, r.url))
                    if item is not None:
                        item["status"] = resp.status

                mobile_page.on("request", on_m_req)
                mobile_page.on("response", on_m_resp)
                try:
                    nb_mobile, _ = visit_and_inspect(
                        mobile_page,
                        target_url,
                        "notebook_viewer_mobile",
                        mobile_net,
                    )
                    report["inspections"].append(nb_mobile)
                finally:
                    mobile_context.close()

            # 4) Always check /work/code briefly (read-only) to definitively test session authentication
            work_res, _ = visit_and_inspect(
                page,
                "https://www.kaggle.com/work/code",
                "work_code_desktop",
                network_log,
            )
            report["inspections"].append(work_res)
        finally:
            context.close()
            browser.close()

    out_dir = Path("structure-report")
    out_dir.mkdir(exist_ok=True)
    report_path = out_dir / "report.json"
    summary_path = out_dir / "summary.md"
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    summary_md = render_markdown_summary(report)
    summary_path.write_text(summary_md + "\n", encoding="utf-8")

    # Write to GitHub Step Summary if available
    gh_summary = os.environ.get("GITHUB_STEP_SUMMARY")
    if gh_summary:
        with open(gh_summary, "a", encoding="utf-8") as fh:
            fh.write(summary_md + "\n")

    print(summary_md)
    print("\n--- REPORT_JSON_SAVED: structure-report/report.json ---")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

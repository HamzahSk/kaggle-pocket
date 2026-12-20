#!/usr/bin/env python3
"""Fetch one Kaggle notebook through the native kernels API; never log session secrets."""
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path


def main() -> int:
    ref = os.environ.get("KERNEL_REF", "").strip().strip("/")
    cookie = os.environ.get("KAGGLE_COOKIE", "").strip()
    if not re.fullmatch(r"[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+", ref):
        print("KERNEL_REF harus berformat owner/slug", file=sys.stderr)
        return 2
    if not cookie:
        print("Secret KAGGLE_COOKIE belum diset", file=sys.stderr)
        return 2

    owner, slug = ref.split("/", 1)
    params = urllib.parse.urlencode({"userName": owner, "kernelSlug": slug})
    url = f"https://www.kaggle.com/api/v1/kernels/pull?{params}"
    headers = {
        "Accept": "application/json",
        "Cookie": cookie,
        "Origin": "https://www.kaggle.com",
        "Referer": f"https://www.kaggle.com/code/{ref}",
        "User-Agent": "Rocky-Notebook-Workflow/1.0",
    }
    xsrf = next((part.split("=", 1)[1] for part in cookie.split(";")
                 if part.strip().startswith("XSRF-TOKEN=")), "")
    if xsrf:
        headers["X-XSRF-TOKEN"] = urllib.parse.unquote(xsrf)

    request = urllib.request.Request(url, headers=headers)
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            payload = json.loads(response.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        # Never print response bodies; they may contain user/session-related data.
        print(f"Kaggle API mengembalikan HTTP {exc.code}; periksa izin notebook dan secret cookie.", file=sys.stderr)
        return 1
    except (urllib.error.URLError, TimeoutError, json.JSONDecodeError) as exc:
        print(f"Gagal mengambil notebook ({type(exc).__name__}).", file=sys.stderr)
        return 1

    blob = payload.get("blob") or {}
    source = blob.get("source")
    if isinstance(source, str):
        try:
            notebook = json.loads(source)
        except json.JSONDecodeError:
            print("Source yang diterima bukan JSON notebook yang valid.", file=sys.stderr)
            return 1
    elif isinstance(source, dict):
        notebook = source
    else:
        print("Respons tidak berisi source notebook.", file=sys.stderr)
        return 1

    cells = notebook.get("cells") or []
    structure = {
        "ref": ref,
        "format": "Jupyter Notebook",
        "nbformat": notebook.get("nbformat"),
        "nbformat_minor": notebook.get("nbformat_minor"),
        "cell_count": len(cells),
        "cells": [
            {
                "index": index,
                "cell_type": cell.get("cell_type", "unknown"),
                "source_lines": len(cell.get("source", [])) if isinstance(cell.get("source"), list)
                    else len(str(cell.get("source", "")).splitlines()),
                "execution_count": cell.get("execution_count"),
                "output_count": len(cell.get("outputs") or []),
            }
            for index, cell in enumerate(cells)
        ],
        "metadata": payload.get("metadata") or {},
    }
    out = Path("scraped-notebook")
    out.mkdir(exist_ok=True)
    (out / f"{slug}.ipynb").write_text(json.dumps(notebook, ensure_ascii=False, indent=1) + "\n", encoding="utf-8")
    (out / "structure.json").write_text(json.dumps(structure, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Notebook berhasil diambil: {ref} ({len(cells)} cells). Data tersedia pada artifact workflow.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

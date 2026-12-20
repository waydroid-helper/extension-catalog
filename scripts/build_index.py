#!/usr/bin/env python3
"""Build index.json from categories.yaml and packages/."""

from __future__ import annotations

import json
import os
import re
import shlex
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path
from typing import Any

import yaml

REPO_ROOT = Path(__file__).resolve().parents[1]
CATEGORIES_FILE = REPO_ROOT / "categories.yaml"
PACKAGES_DIR = REPO_ROOT / "packages"
OUTPUT_FILE = REPO_ROOT / "index.json"

ARCH_KEYS = ("x86_64", "x86", "arm64", "arm")
HOOK_PHASES = (
    "pre_install",
    "post_install",
    "pre_upgrade",
    "post_upgrade",
    "pre_remove",
    "post_remove",
)


def substitute_variables(value: str, variables: dict[str, Any]) -> str:
    pattern = re.compile(r"\$\{([^}]+)\}")

    def replace(match: re.Match[str]) -> str:
        var_name = match.group(1)
        resolved = variables.get(var_name)
        if isinstance(resolved, str):
            return resolved
        return match.group(0)

    return pattern.sub(replace, value)


def parse_extension_script(script_text: str) -> dict[str, Any]:
    """Parse top-level variable assignments from an AUR-style EXTENSION script."""
    lexer = shlex.shlex(script_text, posix=True)
    lexer.wordchars += "/.+-_"

    result: dict[str, Any] = {}
    key: str | None = None
    inside_list = False
    inside_function = False
    braces = 0
    current_list: list[str] = []

    token_iter = iter(lexer)
    for token in token_iter:
        if inside_function:
            if token == "{":
                braces += 1
            elif token == "}":
                braces -= 1
                if braces == 0:
                    inside_function = False
            continue

        if token == "=":
            continue

        if token == "(":
            next_token = next(token_iter, None)
            if next_token is None:
                continue
            if key and next_token == ")":
                next_after = next(token_iter, None)
                if next_after == "{":
                    inside_function = True
                    braces = 1
                    key = None
                    continue
                if key:
                    result[key] = []
                    key = None
                if next_after is not None and next_after != "=":
                    key = next_after
            else:
                inside_list = True
                current_list = []
                if next_token != ")":
                    current_list.append(next_token)
        elif token == ")":
            inside_list = False
            if key:
                result[key] = current_list
                key = None
        elif token == "{":
            inside_function = True
            braces = 1
        else:
            if inside_list:
                current_list.append(token)
            elif key is None:
                key = token
            else:
                result[key] = token
                key = None

    # Resolve ${var} references iteratively so chained references work cleanly.
    for _ in range(3):
        for k, v in list(result.items()):
            if isinstance(v, list):
                result[k] = [substitute_variables(item, result) for item in v]
            elif isinstance(v, str):
                result[k] = substitute_variables(v, result)

    return result


def parse_sources(meta: dict[str, Any]) -> dict[str, list[dict[str, str]]]:
    """Normalize source/sha256sums/md5sums arrays into arch-keyed source objects."""
    sources_by_arch: dict[str, list[dict[str, str]]] = {}

    def extract_for_suffix(arch_key: str, suffix: str) -> None:
        raw_sources = meta.get(f"source{suffix}")
        if not raw_sources:
            return
        if isinstance(raw_sources, str):
            raw_sources = [raw_sources]
        sha256s = meta.get(f"sha256sums{suffix}", [])
        md5s = meta.get(f"md5sums{suffix}", [])
        if isinstance(sha256s, str):
            sha256s = [sha256s]
        if isinstance(md5s, str):
            md5s = [md5s]

        entries: list[dict[str, str]] = []
        for idx, spec in enumerate(raw_sources):
            if "::" in spec:
                filename, url = spec.split("::", 1)
            else:
                url = spec
                filename = os.path.basename(url.split("?", 1)[0]) or f"source-{idx}"
            entry: dict[str, str] = {"filename": filename, "url": url}
            if idx < len(sha256s) and sha256s[idx]:
                entry["sha256"] = sha256s[idx]
            if idx < len(md5s) and md5s[idx]:
                entry["md5"] = md5s[idx]
            entries.append(entry)
        sources_by_arch[arch_key] = entries

    extract_for_suffix("any", "")
    for arch in ARCH_KEYS:
        extract_for_suffix(arch, f"_{arch}")

    return sources_by_arch


def load_git_creation_times(root: Path) -> dict[str, int]:
    """First commit timestamp for every path in git history."""
    try:
        output = subprocess.check_output(
            ["git", "log", "--reverse", "--name-only", "--pretty=format:COMMIT %ct"],
            cwd=root,
            text=True,
        )
    except (OSError, subprocess.CalledProcessError):
        return {}

    times: dict[str, int] = {}
    current_ts: int | None = None
    for line in output.splitlines():
        if line.startswith("COMMIT "):
            current_ts = int(line.split()[1])
            continue
        if not line or current_ts is None:
            continue
        path = line
        while path and path != ".":
            times.setdefault(path, current_ts)
            path = os.path.dirname(path)
    return times


def normalize_hooks(hooks_raw: dict[str, Any] | None) -> dict[str, Any]:
    raw = hooks_raw or {}
    props = raw.get("props") or {}
    notices = raw.get("notices") or {}
    normalized: dict[str, Any] = {
        "props": {str(k): str(v) for k, v in props.items()},
    }
    if "seccomp_allow" in raw:
        normalized["seccomp_allow"] = raw["seccomp_allow"]
    if "systemd_user" in raw:
        normalized["systemd_user"] = raw["systemd_user"]
    for phase in HOOK_PHASES:
        normalized[phase] = list(raw.get(phase) or [])
    normalized["notices"] = {str(k): str(v) for k, v in notices.items()}
    return normalized


def normalize_str_list(value: Any) -> list[str]:
    if value is None:
        return []
    if isinstance(value, str):
        return [value] if value else []
    return [str(v) for v in value if str(v)]


def build_release(
    ext_meta: dict[str, Any],
    release_dir: Path,
    git_times: dict[str, int],
) -> dict[str, Any]:
    extension_script_path = release_dir / "EXTENSION"
    if not extension_script_path.is_file():
        raise FileNotFoundError(f"Missing EXTENSION script in {release_dir}")

    script_meta = parse_extension_script(extension_script_path.read_text(encoding="utf-8"))

    release_yaml_path = release_dir / "release.yaml"
    release_overrides: dict[str, Any] = {}
    if release_yaml_path.is_file():
        release_overrides = yaml.safe_load(release_yaml_path.read_text(encoding="utf-8")) or {}

    hooks_yaml_path = release_dir / "hooks.yaml"
    hooks_raw: dict[str, Any] | None = None
    if hooks_yaml_path.is_file():
        hooks_raw = yaml.safe_load(hooks_yaml_path.read_text(encoding="utf-8"))

    version = str(release_overrides.get("version") or script_meta["version"])
    variant = release_overrides.get("variant") or script_meta.get("variant") or None
    if variant is not None:
        variant = str(variant)

    release_id = f"{variant}/{version}" if variant else version
    rel_path = release_dir.relative_to(REPO_ROOT).as_posix()

    created_at = release_overrides.get("created_at")
    if created_at is None:
        created_at = git_times.get(rel_path)
    if created_at is None:
        created_at = int(release_dir.stat().st_mtime)

    android_versions = normalize_str_list(
        release_overrides.get("android_versions")
        or script_meta.get("android_versions")
        or script_meta.get("android_version")
    )
    arch = normalize_str_list(release_overrides.get("arch") or script_meta.get("arch"))

    files = sorted(
        entry.name
        for entry in release_dir.iterdir()
        if entry.is_file() and entry.name != "release.yaml"
    )

    package_name = str(script_meta.get("name") or ext_meta["id"])
    description = str(
        release_overrides.get("description")
        or script_meta.get("description")
        or ext_meta.get("summary")
        or ""
    )

    release_obj: dict[str, Any] = {
        "id": release_id,
        "package_name": package_name,
        "version": version,
        "variant": variant,
        "path": rel_path,
        "description": description,
        "android_versions": android_versions,
        "arch": arch,
        "created_at": int(created_at),
        "files": files,
        "sources": parse_sources(script_meta),
        "hooks": normalize_hooks(hooks_raw),
    }
    for key in ("min_helper", "settings"):
        if key in release_overrides:
            release_obj[key] = release_overrides[key]

    release_notes = release_overrides.get("release_notes") or script_meta.get("release_notes")
    if release_notes:
        release_obj["release_notes"] = str(release_notes)

    return release_obj


def build_index() -> dict[str, Any]:
    categories_doc = yaml.safe_load(CATEGORIES_FILE.read_text(encoding="utf-8"))
    categories = sorted(categories_doc["categories"], key=lambda c: (c.get("order", 999), c["id"]))
    category_ids = {c["id"] for c in categories}

    git_times = load_git_creation_times(REPO_ROOT)

    extensions: list[dict[str, Any]] = []
    for pkg_dir in sorted(p for p in PACKAGES_DIR.iterdir() if p.is_dir()):
        ext_yaml_path = pkg_dir / "extension.yaml"
        if not ext_yaml_path.is_file():
            raise FileNotFoundError(f"Missing extension.yaml in {pkg_dir}")

        ext_meta = yaml.safe_load(ext_yaml_path.read_text(encoding="utf-8"))
        if ext_meta["category"] not in category_ids:
            raise ValueError(
                f"Extension {ext_meta['id']} references unknown category {ext_meta['category']}"
            )

        versions_dir = pkg_dir / "versions"
        if not versions_dir.is_dir():
            raise FileNotFoundError(f"Missing versions directory in {pkg_dir}")

        releases = [
            build_release(ext_meta, rel_dir, git_times)
            for rel_dir in sorted(p for p in versions_dir.iterdir() if p.is_dir())
        ]

        # Order newest first, with deterministic tie-breaker.
        releases.sort(key=lambda r: (-r["created_at"], r["path"]))

        variants = ext_meta.get("variants") or []
        ext_obj: dict[str, Any] = {
            "id": str(ext_meta["id"]),
            "name": str(ext_meta["name"]),
            "category": str(ext_meta["category"]),
            "summary": str(ext_meta.get("summary") or ""),
            "description": str(ext_meta.get("description") or ext_meta.get("summary") or ""),
            "homepage": str(ext_meta.get("homepage") or ""),
            "tags": normalize_str_list(ext_meta.get("tags")),
            "provides": normalize_str_list(ext_meta.get("provides")),
            "conflicts": normalize_str_list(ext_meta.get("conflicts")),
            "legacy_names": normalize_str_list(ext_meta.get("legacy_names")),
            "legacy_variant_map": dict(ext_meta.get("legacy_variant_map") or {}),
            "variants": variants,
            "releases": releases,
        }
        if "gpu_driver" in ext_meta:
            ext_obj["gpu_driver"] = ext_meta["gpu_driver"]
        extensions.append(ext_obj)

    cat_order = {c["id"]: c.get("order", 999) for c in categories}
    extensions.sort(key=lambda e: (cat_order.get(e["category"], 999), e["name"].lower()))

    return {
        "schema_version": 2,
        "generated_at": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "categories": categories,
        "extensions": extensions,
    }


def main() -> int:
    index = build_index()
    OUTPUT_FILE.write_text(
        json.dumps(index, indent=2, ensure_ascii=False) + "\n",
        encoding="utf-8",
    )
    print(
        f"Wrote {OUTPUT_FILE} with {len(index['categories'])} categories, "
        f"{len(index['extensions'])} extensions, "
        f"{sum(len(e['releases']) for e in index['extensions'])} releases."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())

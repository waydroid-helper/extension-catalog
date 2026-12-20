#!/usr/bin/env python3
"""Validate index.json and the package definitions it references."""

from __future__ import annotations

import argparse
import json
import re
import sys
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[1]
INDEX_FILE = REPO_ROOT / "index.json"

ALLOWED_ARCHS = {"x86_64", "x86", "arm64", "arm"}
ALLOWED_HOOK_ACTIONS = {
    "rm_overlay_rw",
    "rm_data",
    "cp_to_data",
    "rm_apk",
    "clear_apk_data",
}
HOOK_PHASES = (
    "pre_install",
    "post_install",
    "pre_upgrade",
    "post_upgrade",
    "pre_remove",
    "post_remove",
)


def validate_settings(settings: Any, props: dict[str, str]) -> None:
    def text(value: Any) -> bool:
        return isinstance(value, str) and bool(value.strip()) and value.isprintable()

    if not isinstance(settings, list) or not settings:
        raise ValueError("settings must be a non-empty list")
    ids, keys = set(), set()
    for field in settings:
        if not isinstance(field, dict) or set(field) - {"subtitle"} != {"id", "type", "property", "choices"}:
            raise ValueError("expected id, type, property, choices and an optional subtitle")
        name, key = field["id"], field["property"]
        if not text(name) or not re.fullmatch(r"[A-Za-z0-9_-]+", name) or name in ids:
            raise ValueError(f"invalid or duplicate setting id {name!r}")
        if field["type"] != "enum":
            raise ValueError(f"{name}: expected enum")
        if "subtitle" in field and not text(field["subtitle"]):
            raise ValueError(f"{name}: subtitle must be a non-empty line of plain text")
        if not text(key) or not re.fullmatch(r"[A-Za-z0-9_.-]+", key) or key not in props or key.lower() in keys:
            raise ValueError(f"{name}: property must refer to a unique key in hooks.props")
        ids.add(name)
        keys.add(key.lower())
        choices = field["choices"]
        if not isinstance(choices, list) or not choices:
            raise ValueError(f"{name}: expected a non-empty list of choices")
        values = set()
        for value in choices:
            if not text(value) or value.strip() != value or "%" in value or value in values:
                raise ValueError(f"{name}: invalid or duplicate choice {value!r}")
            values.add(value)
        if props[key] not in values:
            raise ValueError(f"{name}: hooks.props default for {key} must be one of the choices")


def validate_index(data: dict[str, Any], previous: dict[str, Any] | None = None) -> list[str]:
    legacy_releases = {
        (ext["id"], rel["id"])
        for ext in (previous or {}).get("extensions", [])
        for rel in ext["releases"] if "min_helper" not in rel
    }
    errors: list[str] = []

    if data.get("schema_version") != 2:
        errors.append(f"Expected schema_version=2, got {data.get('schema_version')!r}")

    categories = data.get("categories") or []
    cat_ids: set[str] = set()
    for cat in categories:
        cid = cat.get("id")
        if not cid:
            errors.append(f"Category missing id: {cat}")
            continue
        if cid in cat_ids:
            errors.append(f"Duplicate category id: {cid}")
        cat_ids.add(cid)

    extensions = data.get("extensions") or []
    ext_ids: set[str] = set()
    seen_legacy_names: set[str] = set()

    for ext in extensions:
        eid = ext.get("id")
        if not eid:
            errors.append(f"Extension missing id: {ext}")
            continue
        if eid in ext_ids:
            errors.append(f"Duplicate extension id: {eid}")
        ext_ids.add(eid)

        if ext.get("category") not in cat_ids:
            errors.append(f"{eid}: unknown category {ext.get('category')!r}")

        if "gpu_driver" in ext:
            driver = ext["gpu_driver"]
            if not isinstance(driver, str) or not re.fullmatch(r"[A-Za-z0-9_-]+", driver):
                errors.append(f"{eid}: gpu_driver expects a kernel driver name")

        for token in ext.get("provides", []) + ext.get("conflicts", []):
            if " " in token:
                errors.append(f"{eid}: provides/conflicts token contains space: {token!r}")

        for legacy in ext.get("legacy_names", []):
            if legacy in seen_legacy_names:
                errors.append(f"{eid}: duplicate legacy_name {legacy!r}")
            seen_legacy_names.add(legacy)

        variants = ext.get("variants") or []
        variant_ids = {v["id"] for v in variants}
        if len(variant_ids) != len(variants):
            errors.append(f"{eid}: duplicate variant ids")

        releases = ext.get("releases") or []
        if not releases:
            errors.append(f"{eid}: extension has no releases")

        seen_release_ids: set[str] = set()
        for rel in releases:
            rid = rel.get("id")
            if rid in seen_release_ids:
                errors.append(f"{eid}: duplicate release id {rid!r}")
            seen_release_ids.add(rid)

            rel_variant = rel.get("variant")
            if variants and rel_variant not in variant_ids:
                errors.append(f"{eid}@{rid}: variant {rel_variant!r} not in {sorted(variant_ids)}")
            if not variants and rel_variant is not None:
                errors.append(f"{eid}@{rid}: unexpected variant {rel_variant!r} on non-variant extension")

            rel_dir = REPO_ROOT / rel["path"]
            if not rel_dir.is_dir():
                errors.append(f"{eid}@{rid}: path does not exist: {rel['path']}")
            else:
                for fname in rel.get("files", []):
                    if not (rel_dir / fname).is_file():
                        errors.append(f"{eid}@{rid}: listed file missing: {fname}")
                if "EXTENSION" not in rel.get("files", []):
                    errors.append(f"{eid}@{rid}: EXTENSION missing from files list")

            for arch in rel.get("arch", []):
                if arch not in ALLOWED_ARCHS:
                    errors.append(f"{eid}@{rid}: invalid arch {arch!r}")

            sources = rel.get("sources") or {}
            if not sources:
                errors.append(f"{eid}@{rid}: no download sources defined")
            for arch_key, items in sources.items():
                if arch_key != "any" and arch_key not in ALLOWED_ARCHS:
                    errors.append(f"{eid}@{rid}: invalid source arch key {arch_key!r}")
                for src in items:
                    if not src.get("filename") or not src.get("url"):
                        errors.append(f"{eid}@{rid}: malformed source entry {src}")
                    if not src.get("sha256") and not src.get("md5"):
                        errors.append(f"{eid}@{rid}: source missing checksum: {src.get('filename')}")

            hooks = rel.get("hooks") or {}
            if "min_helper" in rel:
                minimum = rel["min_helper"]
                if not isinstance(minimum, str) or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", minimum):
                    errors.append(f"{eid}@{rid}: min_helper expects a quoted X.Y.Z version")
            elif "settings" in rel or (previous is not None and (eid, rid) not in legacy_releases):
                errors.append(f"{eid}@{rid}: missing min_helper in release.yaml")
            if "settings" in rel:
                try:
                    validate_settings(rel["settings"], hooks.get("props", {}))
                except ValueError as exc:
                    errors.append(f"{eid}@{rid}: settings: {exc}")

            syscalls = hooks.get("seccomp_allow", [])
            if not isinstance(syscalls, list) or not all(
                isinstance(name, str) and re.fullmatch(r"[a-z_][a-z0-9_]*", name) for name in syscalls
            ):
                errors.append(f"{eid}@{rid}: seccomp_allow expects a list of syscall names")
            systemd_user = hooks.get("systemd_user", {})
            if not isinstance(systemd_user, dict) or systemd_user.keys() - {"link", "enable"}:
                errors.append(f"{eid}@{rid}: systemd_user expects link and enable lists")
            else:
                units = []
                for action, paths in systemd_user.items():
                    if not isinstance(paths, list) or not all(
                        isinstance(path, str) and re.fullmatch(r"host/[A-Za-z0-9_.-]+\.(service|socket)", path)
                        for path in paths
                    ):
                        errors.append(f"{eid}@{rid}: systemd_user.{action} expects service or socket units under host/")
                    else:
                        units.extend(paths)
                if len(units) != len(set(units)):
                    errors.append(f"{eid}@{rid}: systemd_user unit paths must be unique")
            for phase in HOOK_PHASES:
                for step in hooks.get(phase, []):
                    if not isinstance(step, dict) or len(step) != 1:
                        errors.append(f"{eid}@{rid}: invalid hook step in {phase}: {step!r}")
                        continue
                    action, args = next(iter(step.items()))
                    if action not in ALLOWED_HOOK_ACTIONS:
                        errors.append(f"{eid}@{rid}: unknown hook action {action!r} in {phase}")
                    elif action == "cp_to_data":
                        if not isinstance(args, dict) or not args.get("src") or not args.get("dest"):
                            errors.append(f"{eid}@{rid}: invalid cp_to_data args in {phase}: {args!r}")
                    else:
                        if not isinstance(args, list) or not all(isinstance(x, str) for x in args):
                            errors.append(f"{eid}@{rid}: action {action} expects list[str] in {phase}")

    return errors


def main() -> int:
    if not INDEX_FILE.is_file():
        print(f"ERROR: {INDEX_FILE} does not exist. Run build_index.py first.", file=sys.stderr)
        return 1

    data = json.loads(INDEX_FILE.read_text(encoding="utf-8"))
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--previous", type=Path, help="Published index used to identify historical releases")
    args = parser.parse_args()
    previous = json.loads(args.previous.read_text(encoding="utf-8")) if args.previous else None
    errors = validate_index(data, previous)
    if errors:
        print(f"Validation FAILED with {len(errors)} error(s):", file=sys.stderr)
        for err in errors:
            print(f"  - {err}", file=sys.stderr)
        return 1

    ext_count = len(data["extensions"])
    rel_count = sum(len(e["releases"]) for e in data["extensions"])
    print(f"Validation PASSED: {len(data['categories'])} categories, {ext_count} extensions, {rel_count} releases.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

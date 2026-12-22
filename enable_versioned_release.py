#!/usr/bin/env python3
"""Switch GitHub Releases from rolling 'latest' to versioned 'v1.0.<commit_count>' + auto release notes.
Uses surgical text edits (never re-dumps YAML) so top-level 'on:' keys are always preserved.
"""
import os
import re
import yaml

WORKFLOWS = [
    ".github/workflows/apple-build.yml",
    ".github/workflows/android-build.yml",
    ".github/workflows/windows-build.yml",
]

VERSION_STEP_TEMPLATE = """      - name: Compute Version Tag
        id: version
        shell: bash
        run: |
          COUNT=$(git rev-list --count HEAD)
          echo "tag=v1.0.${COUNT}" >> "$GITHUB_OUTPUT"
          echo "Version tag: v1.0.${COUNT}"
"""

def patch_file(path):
    if not os.path.exists(path):
        print(f"[SKIP] {path} not found")
        return

    with open(path, "r", encoding="utf-8") as f:
        text = f.read()

    # 1. Ensure checkout uses fetch-depth: 0 so commit count is identical across all 3 workflows
    if "fetch-depth: 0" not in text:
        text = re.sub(
            r"(^[ \t]*-[ \t]*uses:[ \t]*actions/checkout@v4[ \t]*\n)",
            r"\1        with:\n          fetch-depth: 0\n",
            text,
            count=1,
            flags=re.M,
        )

    # 2. Insert Compute Version Tag step right before 'Publish to GitHub Releases' if missing
    if "id: version" not in text:
        text = re.sub(
            r"(^[ \t]*-[ \t]*name:[ \t]*Publish to GitHub Releases\b)",
            VERSION_STEP_TEMPLATE + r"\1",
            text,
            count=1,
            flags=re.M,
        )

    # 3. Replace fixed tag_name: latest & name: ... with dynamic version tag + auto release notes
    text = re.sub(
        r"^([ \t]*tag_name:[ \t]*).*$",
        r"\1${{ steps.version.outputs.tag }}",
        text,
        flags=re.M,
    )
    text = re.sub(
        r"^([ \t]*name:[ \t]*).*bulusky TV.*$",
        r"\1bulusky TV ${{ steps.version.outputs.tag }}",
        text,
        flags=re.M,
    )

    if "generate_release_notes:" not in text:
        text = re.sub(
            r"(^[ \t]*make_latest:[ \t]*.*\n)",
            r"\1          generate_release_notes: true\n",
            text,
            count=1,
            flags=re.M,
        )

    # Safety guard: ensure top-level 'on:' never became 'true:'
    assert not re.search(r"^true:", text, flags=re.M), f"Found unexpected 'true:' key in {path}"

    # Validate YAML syntax without rewriting the file
    yaml.safe_load(text)

    with open(path, "w", encoding="utf-8") as f:
        f.write(text)
    print(f"[OK] {path} -> versioned release v1.0.<commit_count> + generate_release_notes: true")

def main():
    for wf in WORKFLOWS:
        patch_file(wf)
    print("[DONE] All 3 workflows now publish versioned releases with history & auto changelogs.")

if __name__ == "__main__":
    main()

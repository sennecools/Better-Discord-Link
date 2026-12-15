#!/usr/bin/env python3
"""Release notes and Modrinth publishing for the packaged jars of every target.

  modrinth.py notes   --slug S --out FILE
  modrinth.py publish --slug S --title T --dist DIR [--dry-run]

Needs MODRINTH_TOKEN for publish. A (version_number, loader, game_version) that is already on the project is skipped.
"""

import argparse
import json
import os
import re
import sys
import time
import urllib.error
import urllib.request
import uuid
from pathlib import Path

API = "https://api.modrinth.com/v2"
FABRIC_API_PROJECT = "P7dR8mSH"
LOADER_NAMES = {"fabric": "Fabric", "neoforge": "NeoForge"}
ROOT = Path(__file__).resolve().parents[2]
USER_AGENT = f"{os.environ.get('GITHUB_REPOSITORY', 'local')} release workflow"


def read_properties():
    properties = {}
    for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.lstrip().startswith("#"):
            key, _, value = line.partition("=")
            properties[key.strip()] = value.strip()
    return properties


def request(method, path, token, body=None, content_type=None):
    headers = {"User-Agent": USER_AGENT}
    if token:
        headers["Authorization"] = token
    if content_type:
        headers["Content-Type"] = content_type
    for attempt in range(6):
        req = urllib.request.Request(API + path, data=body, headers=headers, method=method)
        try:
            with urllib.request.urlopen(req, timeout=300) as response:
                return json.load(response)
        except urllib.error.HTTPError as error:
            detail = error.read().decode("utf-8", "replace")
            retry = error.code == 429 or (method == "GET" and error.code >= 500)
            if not retry or attempt == 5:
                raise SystemExit(f"{method} {path} failed with HTTP {error.code}: {detail}")
            delay = int(error.headers.get("X-Ratelimit-Reset", "0") or 0) or 2 ** attempt
            print(f"HTTP {error.code} from {path}, retrying in {delay}s", flush=True)
            time.sleep(delay)


def list_versions(slug, token):
    return request("GET", f"/project/{slug}/version", token)


def existing_keys(versions):
    return {(v["version_number"], loader, game)
            for v in versions for loader in v["loaders"] for game in v["game_versions"]}


def resolve_notes(slug, token, version):
    for entry in list_versions(slug, token):
        if entry["version_number"] == version and entry["changelog"].strip():
            return entry["changelog"].strip()
    changelog = ROOT / "CHANGELOG.md"
    if changelog.is_file():
        sections = re.split(r"(?m)^## ", changelog.read_text(encoding="utf-8").replace("\r\n", "\n"))[1:]
        for section in sections:
            heading, _, body = section.partition("\n")
            if version in heading and body.strip():
                return body.strip()
    return f"Release {version}"


def multipart(fields, file_field, file_name, file_bytes):
    boundary = uuid.uuid4().hex
    parts = []
    for name, value in fields.items():
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{name}"\r\n\r\n{value}\r\n'.encode())
    parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="{file_field}"; filename="{file_name}"\r\n'
                  "Content-Type: application/java-archive\r\n\r\n").encode())
    parts.append(file_bytes)
    parts.append(f"\r\n--{boundary}--\r\n".encode())
    return b"".join(parts), f"multipart/form-data; boundary={boundary}"


def collect_jars(dist, mod_id, version):
    pattern = re.compile(rf"^{re.escape(mod_id)}-(fabric|neoforge)-(.+)-{re.escape(version)}\.jar$")
    jars = []
    for path in sorted(Path(dist).glob("*.jar")):
        match = pattern.match(path.name)
        if not match:
            raise SystemExit(f"Unexpected jar name in {dist}: {path.name}")
        jars.append((match.group(1), match.group(2), path))
    if not jars:
        raise SystemExit(f"No jars found in {dist}")
    return jars


def publish(args, mod, token):
    version = mod["mod_version"]
    jars = collect_jars(args.dist, mod["mod_id"], version)
    project_id = request("GET", f"/project/{args.slug}", token)["id"]
    done = existing_keys(list_versions(args.slug, token))
    notes = resolve_notes(args.slug, token, version)

    uploaded = skipped = 0
    for loader, game, path in jars:
        if (version, loader, game) in done:
            print(f"skip   {version} {loader} {game} (already on Modrinth)", flush=True)
            skipped += 1
            continue
        if args.dry_run:
            print(f"would upload {path.name}", flush=True)
            continue
        dependencies = [{"project_id": FABRIC_API_PROJECT, "dependency_type": "required"}] if loader == "fabric" else []
        data = {
            "name": f"{args.title} {version} for {game} [{LOADER_NAMES[loader]}]",
            "version_number": version,
            "changelog": notes,
            "dependencies": dependencies,
            "game_versions": [game],
            "version_type": "release",
            "loaders": [loader],
            "featured": False,
            "project_id": project_id,
            "file_parts": ["file"],
            "primary_file": "file",
        }
        body, content_type = multipart({"data": json.dumps(data)}, "file", path.name, path.read_bytes())
        request("POST", "/version", token, body, content_type)
        print(f"upload {version} {loader} {game}", flush=True)
        uploaded += 1

    summary = f"{args.slug}: {uploaded} uploaded, {skipped} skipped, {len(jars)} targets"
    print(summary)
    if args.dry_run:
        return 0
    present = existing_keys(list_versions(args.slug, token))
    missing = [(loader, game) for loader, game, _ in jars if (version, loader, game) not in present]
    if missing:
        print(f"::error::Missing on Modrinth after publishing: {missing}")
        return 1
    summary_file = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_file:
        with open(summary_file, "a", encoding="utf-8") as handle:
            handle.write(f"Modrinth `{args.slug}` {version}: {uploaded} uploaded, {skipped} already present.\n")
    return 0


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    notes = commands.add_parser("notes")
    notes.add_argument("--slug", required=True)
    notes.add_argument("--out", required=True)
    release = commands.add_parser("publish")
    release.add_argument("--slug", required=True)
    release.add_argument("--title", required=True)
    release.add_argument("--dist", required=True)
    release.add_argument("--dry-run", action="store_true")
    args = parser.parse_args()

    mod = read_properties()
    token = os.environ.get("MODRINTH_TOKEN", "")
    if args.command == "notes":
        Path(args.out).write_text(resolve_notes(args.slug, token, mod["mod_version"]) + "\n", encoding="utf-8")
        return 0
    if not token:
        raise SystemExit("MODRINTH_TOKEN is not set")
    return publish(args, mod, token)


if __name__ == "__main__":
    sys.exit(main())

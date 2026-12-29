#!/usr/bin/env python3
import argparse
import gzip
import hashlib
import json
import shutil
import tarfile
import tempfile
import urllib.request
from pathlib import Path

VERSION = "0.180.0"
TARGET = "aarch64-unknown-linux-musl"
ARTIFACTS = {
    "codex": {
        "archive": "4ed8e88d543f90fb5d695303f739f3ec50a515cf1d8cf04f6c24e3d5c9b7409c",
        "binary": "d18547f82cd1c96d6610efd397cf313a64da3803bc2ee037fe20002ff65d624e",
    },
    "codex-code-mode-host": {
        "archive": "e8bf862489d767f387807ddfd3b1c2c5fd51ecfba38d9fc432a35c83b92590e8",
        "binary": "5b04ca9d454276596cfe9eae0b86122f6ce48cf999162dd72de374df59745773",
    },
}
ROOT = Path(__file__).resolve().parents[1]
SOURCE = f"https://raw.githubusercontent.com/openai/codex/rust-v{VERSION}"


def fetch(url, destination):
    with urllib.request.urlopen(url, timeout=120) as response, open(destination, "wb") as output:
        shutil.copyfileobj(response, output)


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def executable(name, binary, archive, scratch):
    expected = ARTIFACTS[name]
    if binary is None:
        supplied_archive = archive is not None
        archive = archive or scratch / f"{name}.tar.gz"
        if not supplied_archive:
            fetch(f"https://github.com/openai/codex/releases/download/rust-v{VERSION}/{name}-{TARGET}.tar.gz", archive)
        if sha256(archive) != expected["archive"]:
            raise SystemExit(f"{name} archive SHA-256 mismatch")
        binary = scratch / name
        with tarfile.open(archive, "r:gz") as bundle:
            members = [member for member in bundle if member.isfile() and Path(member.name).name == f"{name}-{TARGET}"]
            if len(members) != 1:
                raise SystemExit(f"Expected exactly one ARM64 {name} executable")
            with bundle.extractfile(members[0]) as source, binary.open("wb") as output:
                shutil.copyfileobj(source, output)
    if sha256(binary) != expected["binary"]:
        raise SystemExit(f"{name} executable SHA-256 mismatch")
    return binary


def main():
    parser = argparse.ArgumentParser(description="Bundle the pinned ARM64 Codex and Code Mode host, with schemas")
    parser.add_argument("--binary", type=Path)
    parser.add_argument("--host-binary", type=Path)
    parser.add_argument("--archive", type=Path)
    parser.add_argument("--host-archive", type=Path)
    parser.add_argument("--models", type=Path)
    parser.add_argument("--schema", type=Path)
    parser.add_argument("--license", type=Path)
    parser.add_argument("--notice", type=Path)
    args = parser.parse_args()
    if (args.binary and args.archive) or (args.host_binary and args.host_archive):
        parser.error("Supply a binary or its source archive, not both")
    with tempfile.TemporaryDirectory() as temporary:
        scratch = Path(temporary)
        binaries = {
            "codex": executable("codex", args.binary, args.archive, scratch),
            "codex-code-mode-host": executable("codex-code-mode-host", args.host_binary, args.host_archive, scratch),
        }
        archive = scratch / "codex-arm64.bin"
        with archive.open("wb") as output, gzip.GzipFile(filename="", mode="wb", fileobj=output, mtime=0) as compressed:
            with tarfile.open(fileobj=compressed, mode="w", format=tarfile.USTAR_FORMAT) as bundle:
                for name, binary in binaries.items():
                    entry = tarfile.TarInfo(name)
                    entry.size, entry.mode, entry.mtime = binary.stat().st_size, 0o700, 0
                    with binary.open("rb") as source:
                        bundle.addfile(entry, source)
        metadata = {
            "formatVersion": 2,
            "version": VERSION,
            "target": TARGET,
            "archiveSha256": sha256(archive),
            "executables": [
                {"name": name, "sha256": ARTIFACTS[name]["binary"], "sourceArchiveSha256": ARTIFACTS[name]["archive"]}
                for name in binaries
            ],
        }
        schema = args.schema or scratch / "config.schema.json"
        if not args.schema:
            fetch(f"{SOURCE}/codex-rs/core/config.schema.json", schema)
        models_file = args.models or scratch / "models.json"
        if not args.models:
            fetch(f"{SOURCE}/codex-rs/models-manager/models.json", models_file)
        models = json.loads(models_file.read_text(encoding="utf-8"))
        for model in models["models"]:
            model["apply_patch_tool_type"] = None
        documents = {}
        for name in ("LICENSE", "NOTICE"):
            supplied = getattr(args, name.lower())
            document = supplied or scratch / name
            if not supplied:
                fetch(f"{SOURCE}/{name}", document)
            documents[name] = document
        arm_assets = ROOT / "app/src/_armAssets/codex"
        common_assets = ROOT / "app/src/main/assets/codex"
        arm_assets.mkdir(parents=True, exist_ok=True)
        common_assets.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(archive, arm_assets / "codex-arm64.bin")
        (common_assets / "runtime.json").write_text(json.dumps(metadata, indent=2) + chr(10), encoding="utf-8")
        (common_assets / "config.schema.json").write_text(schema.read_text(encoding="utf-8").rstrip() + chr(10), encoding="utf-8")
        (common_assets / "models.json").write_text(json.dumps(models, ensure_ascii=False, indent=2) + chr(10), encoding="utf-8")
        for name, document in documents.items():
            shutil.copyfile(document, common_assets / name)
        print(f"Bundled Codex {VERSION} + Code Mode host ({TARGET}), archive={metadata['archiveSha256']}")


if __name__ == "__main__":
    main()

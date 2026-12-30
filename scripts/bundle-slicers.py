"""Stage verified, platform-specific slicer releases as slicer-impl resources."""

import hashlib
import json
import os
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.parse
import zipfile
from pathlib import Path

PRUSA = "https://github.com/prusa3d/PrusaSlicer/releases/download/version_2.9.8/"
PRUSA_LINUX = "https://github.com/pkgforge-dev/PrusaSlicer-AppImage/releases/download/2.9.8-3%402026-12-21_1797870673/"
ORCA = "https://github.com/OrcaSlicer/OrcaSlicer/releases/download/v2.5.5/"
ASSETS = {
    "windows": (
        ("PrusaSlicer-2.9.8.zip", "225b91c988d06b0d6a41baf3bbe213dd6c0b6d4d3513f2f693d564207d080246"),
        ("OrcaSlicer_Windows_V2.5.5_x64_portable.zip", "19c4abb7d29fc779bdd40c5cd3c2e2ec4b9f02dec4ca3f14325f6677e58a4a3e"),
    ),
    "linux": (
        ("PrusaSlicer-2.9.8-3-anylinux-x86_64.AppImage", "3e7a1dddcd6a2e2776cd66b38c1dc7e34dfacbb65eeb79b5ca9547cdaf8d9ddf"),
        ("OrcaSlicer_Linux_AppImage_Ubuntu2404_V2.5.5.AppImage", "9b54233d2d9bea7f670a5a80db4b4c27c8368e9f07950832caf476ea811586d6"),
    ),
    "macos": (
        ("PrusaSlicer-2.9.8.dmg", "5197755e24f3f11d354b8920b95dbaed20049ad4cea70656d2a7f7e98171a2c3"),
        ("OrcaSlicer_Mac_universal_V2.5.5.dmg", "ff1657329ed3492f3e4f55812a50257c74f2988c6fdfcecebb7f4fd07b2ae24c"),
    ),
}
ORCA_SOURCE = "https://codeload.github.com/OrcaSlicer/OrcaSlicer/tar.gz/refs/tags/v2.5.5"
ORCA_SOURCE_SHA256 = "49f41e9dc97987e44e274cb0aff92a5a7331726c910dcbbffb3ff6d400d2f3e5"
MACOS_EXECUTABLE_NAMES = {"prusaslicer", "orcaslicer", "orca-slicer"}


def sha256(file):
    digest = hashlib.sha256()
    with file.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def fetch(cache, name, expected, url):
    destination = cache / name
    if destination.is_file() and sha256(destination) == expected:
        return destination
    if os.environ.get("VOXELBREW_BUNDLE_OFFLINE") == "true":
        raise ValueError(f"Offline build requires a checksum-matching {destination}")
    print(f"Downloading {name}", flush=True)
    with tempfile.TemporaryDirectory(dir=cache) as temp:
        partial = Path(temp) / name
        subprocess.run(["curl", "-fLsS", "--retry", "3", "--connect-timeout", "30", "-o", partial, url], check=True)
        if sha256(partial) != expected:
            raise ValueError(f"Checksum mismatch for {name}")
        partial.replace(destination)
    return destination


def resolve_library_filament(library, name):
    # Resolve in the library's namespace before combining with vendor files.
    # Both catalogs may use the same basename for different base profiles.
    preset = json.loads(library[name])
    result = {}
    if parent := preset.pop("inherits", None):
        result.update(resolve_library_filament(library, parent))
    for included in preset.pop("include", []):
        result.update(resolve_library_filament(library, included))
    result.update(preset)
    return result


def copy_orca_presets(source, target, vendor="BBL"):
    prefix = f"OrcaSlicer-2.5.5/resources/profiles/{vendor}/"
    shared = "OrcaSlicer-2.5.5/resources/profiles/OrcaFilamentLibrary/filament/"
    library = {}
    parents = set()
    with tarfile.open(source, "r:gz") as archive:
        for entry in archive:
            if entry.isfile() and entry.name.startswith(shared) and entry.name.endswith(".json"):
                with archive.extractfile(entry) as data:
                    library[Path(entry.name).stem] = data.read()
                continue
            category, _, name = entry.name.removeprefix(prefix).partition("/")
            if (entry.isfile() and entry.name.startswith(prefix)
                    and category in {"machine", "process", "filament"}
                    and "/" not in name and name.endswith(".json")):
                destination = target / category / name
                destination.parent.mkdir(parents=True, exist_ok=True)
                with archive.extractfile(entry) as data, destination.open("wb") as output:
                    shutil.copyfileobj(data, output)
                if category == "filament":
                    parent = json.loads(destination.read_bytes()).get("inherits", "")
                    if parent.endswith(" @System"):
                        parents.add(parent)
    for parent in sorted(parents):
        destination = target / "filament" / (parent + ".json")
        if not destination.exists():
            profile = resolve_library_filament(library, parent)
            destination.write_bytes(json.dumps(profile, sort_keys=True).encode("utf-8"))


def macos_applications(directory):
    return [
        app
        for app in directory.rglob("*.app")
        if any(
            executable.is_file() and executable.name.lower() in MACOS_EXECUTABLE_NAMES
            for executable in (app / "Contents/MacOS").glob("*")
        )
    ]


def extract_macos(image, target, work):
    mount = work / "mount"
    mount.mkdir()
    subprocess.run(["hdiutil", "attach", "-nobrowse", "-readonly", "-mountpoint", mount, image], check=True)
    try:
        # Vendor images may put the application or installer inside a subdirectory.
        applications = macos_applications(mount)
        if not applications:
            packages = list(mount.rglob("*.pkg"))
            if len(packages) != 1:
                raise ValueError(f"Expected one application or installer package in {image.name}")
            expanded = work / "expanded"
            subprocess.run(["pkgutil", "--expand-full", packages[0], expanded], check=True)
            applications = macos_applications(expanded)
        if len(applications) != 1:
            raise ValueError(f"Expected one application in {image.name}")
        app = applications[0]
        subprocess.run(["ditto", app, target / app.name], check=True)
    finally:
        subprocess.run(["hdiutil", "detach", mount], check=True)


def prepare(platform, provider, vendor, orca_source, output):
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        work = Path(temp)
        payload = work / "payload"
        payload.mkdir()
        if platform == "windows":
            with zipfile.ZipFile(vendor) as archive:
                archive.extractall(payload)
            names = {"prusa-slicer-console.exe"} if provider == "prusa-slicer" else {"orca-slicer.exe"}
            candidates = [p for p in payload.rglob("*.exe") if p.name.lower() in names]
        elif platform == "macos":
            extract_macos(vendor, payload, work)
            candidates = [p for p in payload.glob("*.app/Contents/MacOS/*")
                          if p.name.lower() in MACOS_EXECUTABLE_NAMES]
        else:
            image = work / vendor.name
            shutil.copyfile(vendor, image)
            image.chmod(0o700)
            subprocess.run([image, "--appimage-extract"], cwd=payload, stdout=subprocess.DEVNULL, check=True)
            candidates = [payload / ("AppDir/AppRun" if provider == "prusa-slicer" else "squashfs-root/AppRun")]
        if len(candidates) != 1 or not candidates[0].is_file():
            raise ValueError(f"Cannot find the {provider} executable in {vendor.name}")
        if provider == "orca":
            copy_orca_presets(orca_source, payload / "voxelbrew-bbl")
            if not (payload / "voxelbrew-bbl/machine/Bambu Lab A1 0.4 nozzle.json").is_file():
                raise ValueError("Orca source archive is missing Bambu presets")
        executable = candidates[0].relative_to(payload).as_posix()
        if platform == "windows":
            name = provider + ".zip"
            with zipfile.ZipFile(output / name, "w", zipfile.ZIP_DEFLATED, compresslevel=1) as archive:
                for path in sorted(payload.rglob("*")):
                    if path.is_file():
                        archive.write(path, path.relative_to(payload).as_posix())
        else:
            name = provider + ".tar.gz"
            subprocess.run(["tar", "-czf", output / name, "-C", payload, "."], check=True)
        (output / (provider + ".properties")).write_text(f"archive={name}\nexecutable={executable}\n", encoding="ascii")


def main(platform, cache, destination):
    cache.mkdir(parents=True, exist_ok=True)
    destination.parent.mkdir(parents=True, exist_ok=True)
    source = fetch(cache, "orca-v2.5.5-source.tar.gz", ORCA_SOURCE_SHA256, ORCA_SOURCE)
    with tempfile.TemporaryDirectory(dir=destination.parent) as temporary:
        output = Path(temporary) / "bundled"
        output.mkdir()
        for provider, base, (name, digest) in zip(("prusa-slicer", "orca"), (PRUSA_LINUX if platform == "linux" else PRUSA, ORCA), ASSETS[platform]):
            vendor = fetch(cache, name, digest, base + urllib.parse.quote(name))
            prepare(platform, provider, vendor, source, output)
        if destination.exists():
            shutil.rmtree(destination)
        output.replace(destination)


def write_preset_archive(source, target, vendor="BBL"):
    if sha256(source) != ORCA_SOURCE_SHA256:
        raise ValueError("Orca source checksum mismatch")
    with tempfile.TemporaryDirectory() as temporary:
        directory = Path(temporary)
        copy_orca_presets(source, directory, vendor)
        with zipfile.ZipFile(target, "w") as archive:
            for preset in sorted(directory.rglob("*.json")):
                name = f"voxelbrew-{vendor.lower()}/" + preset.relative_to(directory).as_posix()
                archive.writestr(zipfile.ZipInfo(name), preset.read_bytes(), zipfile.ZIP_DEFLATED, 9)


if __name__ == "__main__" and sys.argv[1] == "presets":
    write_preset_archive(Path(sys.argv[2]), Path(sys.argv[3]), *sys.argv[4:])
elif __name__ == "__main__" and sys.argv[1] == "test-downloads":
    platform = sys.argv[2]
    cache = Path(sys.argv[3])
    cache.mkdir(parents=True, exist_ok=True)
    for base, (name, digest) in zip((PRUSA_LINUX if platform == "linux" else PRUSA, ORCA), ASSETS[platform]):
        fetch(cache, name, digest, base + urllib.parse.quote(name))
elif __name__ == "__main__":
    main(sys.argv[1], Path(sys.argv[2]).resolve(), Path(sys.argv[3]).resolve())

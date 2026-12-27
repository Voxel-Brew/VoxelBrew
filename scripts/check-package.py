"""Public packaged-launcher acceptance; stdlib only, no Java installation in child PATH."""
import json
import hashlib
import math
import os
from pathlib import Path
import platform
import shutil
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET
import zipfile

sys.dont_write_bytecode = True
from test_workspace import temporary_workspace

kind, image_arg, root_arg, artifacts_arg = sys.argv[1:]
image, root, artifacts = map(Path, (image_arg, root_arg, artifacts_arg))
artifacts.mkdir(parents=True, exist_ok=True)
for report in ("result.json", "commands.json"):
    (artifacts / report).unlink(missing_ok=True)
evidence = artifacts / "launcher-evidence"
workspace = temporary_workspace(root / kind / "build/test-work", "package with spaces ",
                                evidence, excluded=("trusted plugins with spaces",))
name = "VoxelBrew" if kind == "gui" else "VoxelBrewCLI"
if sys.platform == "win32":
    launcher = image / (name + ".exe")
    app = image / "app"
    runtime = image / "runtime"
elif sys.platform == "darwin":
    launcher = image / "Contents/MacOS" / name
    app = image / "Contents/app"
    runtime = image / "Contents/runtime/Contents/Home"
else:
    launcher = image / "bin" / name
    app = image / "lib/app"
    runtime = image / "lib/runtime"
assert launcher.is_file(), launcher
if sys.platform in ("win32", "linux"):
    if sys.platform == "linux":
        libraries = [lib.name.split(".so")[0] for lib in (app / "native").glob("libTK*.so*")]
        assert libraries and len(libraries) == len(set(libraries)), "Expected one copy per OCCT toolkit"
    slicer_jar, = app.glob("slicer-impl-*.jar")
    with zipfile.ZipFile(slicer_jar) as jar:
        embedded = [name for name in jar.namelist() if "/slicer/bundled/" in name and name.endswith((".zip", ".tar.gz"))]
        assert not embedded, f"Unexpected embedded slicer engines: {embedded}"



def digest(path):
    checksum = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(1024 * 1024), b""):
            checksum.update(chunk)
    return checksum.hexdigest()


def properties(path):
    return dict(line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines()
                if "=" in line and not line.lstrip().startswith("#"))


def architecture(value):
    return {"amd64": "x64", "x86_64": "x64", "aarch64": "arm64", "arm64": "arm64"}[value.lower()]


version = properties(root / "gradle.properties")["projectVersion"]
installation = properties(app / "voxelbrew-install.properties")
expected_installation = properties(root / kind / "build/installation-metadata/voxelbrew-install.properties")
assert installation == expected_installation, installation
expected_platform = {"win32": "windows", "darwin": "macos", "linux": "linux"}[sys.platform]
expected_platform += "-" + architecture(platform.machine())
assert installation["format"] == "1" and installation["component"] == kind.upper(), installation
assert installation["version"] == version and installation["platform"] == expected_platform, installation
assert installation["engineJar"] == f"engine-{version}.jar", installation
assert installation["mainJar"] == f"{kind}-{version}.jar", installation
assert installation["utilJar"] == f"util-{version}.jar", installation
assert installation["importJar"] == f"importer-impl-{version}.jar", installation
assert installation["exportJar"] == f"exporter-impl-{version}.jar", installation
for module in ("import-api", "export-api", "slicer-api", "model-api", "printer-api"):
    api = module.removesuffix("-api")
    api_version = installation[module + "Version"]
    assert installation[module + "Jar"] == f"{api}-{api_version}.jar", installation
    assert (app / installation[module + "Jar"]).is_file()
    api_jars = [path for path in app.glob(f"{api}-*.jar") if not path.name.startswith(f"{api}-impl-")]
    assert api_jars == [app / installation[module + "Jar"]]
for jar in (f"engine-{version}.jar", f"util-{version}.jar", f"importer-impl-{version}.jar", f"exporter-impl-{version}.jar", f"{kind}-{version}.jar"):
    assert (app / jar).is_file(), "Missing application dependency: " + jar

assert not list(app.glob("dagger*.jar")), "Dagger must not ship at runtime"
assert not list(app.glob("lombok*.jar")), "Lombok must stay compile-only"
assert len(list(app.glob("slf4j-api-*.jar"))) == 1, "Exactly one SLF4J API must ship"
assert len(list(app.glob("slf4j-jdk14-*.jar"))) == 1, "The configured JUL logging provider must ship"
assert not list(app.glob("jul-to-slf4j*.jar")), "Do not install a recursive JUL/SLF4J bridge"
with zipfile.ZipFile(app / installation["mainJar"]) as main_jar:
    graph = "Cli" if kind == "cli" else "Gui"
    assert f"dev/voxelbrew/{kind}/Default{graph}Factory.class" in main_jar.namelist(), "Application factory is missing"
    descriptor = f"META-INF/services/dev.voxelbrew.{kind}.{graph}Component$Factory"
    assert main_jar.read(descriptor).decode().strip() == f"dev.voxelbrew.{kind}.Default{graph}Factory", "Application factory registration is missing"

notices = [root / "LICENSE", root / "THIRD_PARTY_NOTICES.md"]
notices += sorted(path for path in (root / "third_party").rglob("*") if path.is_file())
for source in notices:
    relative = source.relative_to(root)
    assert (app / relative).is_file(), "Missing bundled notice: " + str(relative)
    assert digest(app / relative) == digest(source), "Changed bundled notice: " + str(relative)
for notice in ("LICENSE", "ASSEMBLY_EXCEPTION", "ADDITIONAL_LICENSE_INFO"):
    assert (runtime / "legal/java.base" / notice).is_file(), "Missing Java runtime notice: " + notice

native_source = root / "engine/build/native/runtime"
native_libraries = {}
built_app = root / kind / "build/app-image" / image.name / app.relative_to(image)
occt_abi = properties(root / "scripts/native-versions.properties")["occt.version"].rsplit(".", 1)[0]
for source in sorted(path for path in native_source.rglob("*") if path.is_file()):
    relative = source.relative_to(native_source)
    if sys.platform == "linux" and source.name.startswith("libTK") and ".so" in source.name:
        relative = relative.with_name(source.name.split(".so")[0] + ".so." + occt_abi)
    bundled = app / "native" / relative
    assert bundled.is_file(), "Missing native dependency: " + str(relative)
    checksum = digest(source)
    if sys.platform == "darwin":
        # jpackage signs Mach-O libraries. Verify its input and compare relocated
        # signed libraries with the original app image, not the unsigned build.
        prepared = root / kind / "build/package-input/native" / relative
        assert digest(prepared) == checksum, "Mismatched packaging input: " + str(relative)
        checksum = digest(built_app / "native" / relative)
    assert digest(bundled) == checksum, "Mismatched native dependency: " + str(relative)
    native_libraries[str(relative)] = checksum
assert native_libraries, "No built native dependencies to qualify"
if sys.platform == "win32" and kind == "gui":
    shell_name = "voxelbrew_shell.dll"
    shell_source = native_source.parent / "desktop-shell" / shell_name
    shell_checksum = digest(shell_source)
    assert digest(app / "native" / shell_name) == shell_checksum, "Mismatched Windows Jump List bridge"
    native_libraries[shell_name] = shell_checksum
env = dict(os.environ)
for key in ("JAVA_HOME", "JDK_HOME", "JAVA_OPTS", "JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "CLASSPATH",
            "LD_LIBRARY_PATH", "DYLD_LIBRARY_PATH", "DYLD_FALLBACK_LIBRARY_PATH"):
    env.pop(key, None)
env["PATH"] = str(workspace)
env["_JAVA_OPTIONS"] = '-Djava.util.prefs.userRoot="' + str(workspace / "preferences") + '" -Dvoxelbrew.home="' + str(workspace / "settings") + '"'
if kind == "cli":
    env.pop("DISPLAY", None)
    env.pop("WAYLAND_DISPLAY", None)
if sys.platform in ("linux", "darwin") and kind == "gui":
    env["_JAVA_OPTIONS"] += " -Dprism.order=es2 -Dprism.forceGPU=true -Dprism.verbose=true"
if sys.platform == "win32" and kind == "gui":
    env["_JAVA_OPTIONS"] += " -Dvoxelbrew.windows.appId=dev.voxelbrew.gui.packagingCheck"
transcript = []


def execute(command):
    result = subprocess.run(command, cwd=workspace, env=env, capture_output=True, text=True, timeout=90)
    transcript.append({"command": command, "exit": result.returncode, "stdout": result.stdout, "stderr": result.stderr})
    (artifacts / "commands.json").write_text(json.dumps(transcript, indent=2), encoding="utf-8")
    assert "SLF4J:" not in result.stderr, "Logging provider configuration failed: " + result.stderr
    assert result.returncode == 0, transcript[-1]
    return result.stdout, result.stderr


def run(*args):
    return execute([str(launcher), *map(str, args)])[0]


java = runtime / "bin" / ("java.exe" if sys.platform == "win32" else "java")
assert java.is_file(), "Missing bundled Java launcher: " + str(java)
stdout, stderr = execute([str(java), "-XshowSettings:properties", "-version"])
(workspace / "runtime.txt").write_text(stdout + stderr, encoding="utf-8")
settings = dict(tuple(part.strip() for part in line.split(" = ", 1))
                for line in stderr.splitlines() if " = " in line)
assert settings["java.specification.version"] == "21", settings
assert Path(settings["java.home"]).resolve() == runtime.resolve(), settings
assert architecture(settings["os.arch"]) == architecture(platform.machine()), settings


plugins = workspace / "trusted plugins with spaces"
plugins.mkdir()
shutil.copy2(root / "fixtures/exporter-plugin/build/libs/fixture-exporter-1.0.jar", plugins / "external.jar")
if kind == "gui":
    cli = launcher.with_name("VoxelBrewCLI" + launcher.suffix)
    assert "throughHole=true" in execute([str(cli), "designer", "native-demo"])[0]
    screenshot = workspace / ("packaged-gui-\u672c-\u0416.png" if sys.platform == "win32" else "packaged-gui.png")
    run("--plugin-dir", plugins, "--smoke-test", "--smoke-output", screenshot)
    assert screenshot.is_file() and screenshot.stat().st_size > 10000
    assert screenshot.with_suffix(".txt").read_text().startswith("GUI_SMOKE_PASS")
    if sys.platform == "win32":
        screenshot.rename(workspace / "packaged-gui.png")
        screenshot.with_suffix(".txt").rename(workspace / "packaged-gui.txt")
else:
    assert run("--version").strip() == f"VoxelBrew {version} / vxb schema 10"
    document = workspace / "reference.vxb"
    shutil.copy2(root / "fixtures/reference-8mm.vxb", document)
    history = run("designer", "history", "list", document)
    run("designer", "body", "style", "set", document, "--body", "thickness.body", "--material", "PETG", "--color", "#FF0000")
    run("designer", "feature", "set", document, "--feature", "thickness", "--field", "distance", "--value", 5)
    run("designer", "feature", "set", document, "--feature", "thickness", "--field", "distance", "--value", 8)
    assert "thickness.body\tPETG\t#FF0000" in run("designer", "body", "style", "set", document)
    inspection = run("designer", "inspect", document, "--point", "10,10,4")
    assert "19099.469" in inspection and "false" in inspection, inspection
    assert "thickness" in run("designer", "history", "list", document) and "thickness" in history
    for format_id in ("stl", "3mf"):
        run("document", "export", document, "--format", format_id, "--output", workspace / ("plate." + format_id))
    data = (workspace / "plate.stl").read_bytes()
    count = struct.unpack_from("<I", data, 80)[0]
    assert len(data) == 84 + 50 * count
    vertices = [struct.unpack_from("<3f", data, 84 + 50 * t + 12 + 12 * v) for t in range(count) for v in range(3)]
    assert all(math.isfinite(c) for v in vertices for c in v)
    for axis, maximum in enumerate((60, 40, 8)):
        assert abs(min(v[axis] for v in vertices)) < .001
        assert abs(max(v[axis] for v in vertices) - maximum) < .001
    with zipfile.ZipFile(workspace / "plate.3mf") as archive:
        model = ET.fromstring(archive.read("3D/3dmodel.model"))
        assert model.attrib["unit"] == "millimeter"
        assert len(model.findall(".//{*}build/{*}item")) == 1
    assert "document-probe\t" in run("document", "exporters", "--plugin-dir", plugins)
    report = workspace / "external.txt"
    run("document", "export", document, "--format", "document-probe", "--plugin-dir", plugins,
        "--output", report)
    assert history.startswith("document="), history
    assert report.read_text() == history.split()[0]
    assert "example.spacer/spacer" in run("designer", "feature", "types", "--plugin-dir", plugins)
    spacer = workspace / "custom spacer.vxb"
    run("document", "new", spacer)
    run("designer", "feature", "add", spacer, "--id", "spacer", "--provider", "example.spacer", "--type", "spacer",
        "--parameter", "height=5", "--plugin-dir", plugins)
    run("designer", "feature", "set", spacer, "--feature", "spacer", "--field", "height", "--value", 8, "--plugin-dir", plugins)
    inspection = run("designer", "inspect", spacer, "--point", "0,0,4", "--plugin-dir", plugins)
    assert "volume=2412.743" in inspection and "contains=false" in inspection, inspection
    run("document", "export", spacer, "--format", "3mf", "--output", workspace / "spacer.3mf", "--plugin-dir", plugins)
    with zipfile.ZipFile(workspace / "spacer.3mf") as archive:
        model = ET.fromstring(archive.read("3D/3dmodel.model"))
        assert model.find(".//{*}object").attrib["name"] == "spacer.body"
(artifacts / "result.json").write_text(json.dumps({"result": "PASS", "platform": platform.platform(),
    "architecture": platform.machine(), "image": str(image), "artifacts": str(evidence),
    "installation": installation, "native_libraries": native_libraries, "notices_verified": len(notices),
    "runtime": {key: settings[key] for key in ("java.version", "java.vendor", "java.home", "os.arch")},
    "java_on_path": False, "headless": kind == "cli"}, indent=2), encoding="utf-8")
print("PACKAGE_PASS", kind, platform.platform(), evidence)

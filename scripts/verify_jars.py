#!/usr/bin/env python3
"""Check test results and packaged jars of all targets, or only those named as arguments (e.g. 1.21.1-neoforge)."""

import json
import sys
import tomllib
import xml.etree.ElementTree as ElementTree
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MINECRAFT_VERSIONS = ["1.21"] + [f"1.21.{patch}" for patch in range(1, 12)]
TARGETS = [f"{mc}-{loader}" for mc in MINECRAFT_VERSIONS for loader in ("fabric", "neoforge")]
MINIMUM_TESTS = 100
MOD_PACKAGE = "com/betterdiscordlink/"
FABRIC_ENTRYPOINT = "com.betterdiscordlink.minecraft.FabricEntrypoint"
FORBIDDEN_PREFIXES = (
    ("com/google/gson/", "bundles Gson classes"),
    ("com/google/common/", "bundles Guava classes"),
    ("org/slf4j/", "bundles slf4j classes"),
    ("org/apache/logging/", "bundles log4j classes"),
    ("org/spongepowered/", "bundles mixin classes"),
    ("net/minecraft/", "bundles Minecraft classes"),
    ("net/fabricmc/", "bundles Fabric classes"),
    ("net/neoforged/", "bundles NeoForge classes"),
)


def read_properties(path):
    properties = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip() and not line.lstrip().startswith("#"):
            key, _, value = line.partition("=")
            properties[key.strip()] = value.strip()
    return properties


def require(errors, label, actual, expected):
    if actual != expected:
        errors.append(f"{label} is {actual!r}, expected {expected!r}")


def class_file(name):
    return name.replace(".", "/") + ".class"


def check_tests(errors, directory):
    totals = dict.fromkeys(("tests", "skipped", "failures", "errors"), 0)
    for report in directory.glob("*.xml"):
        suite = ElementTree.parse(report).getroot()
        for key in totals:
            totals[key] += int(suite.get(key, "0"))
    executed = totals["tests"] - totals["skipped"]
    if executed < MINIMUM_TESTS:
        errors.append(f"{executed} tests executed, expected at least {MINIMUM_TESTS}")
    if totals["failures"] or totals["errors"]:
        errors.append(f"{totals['failures']} test failures, {totals['errors']} test errors")


def check_contents(errors, jar):
    names = jar.namelist()
    if not any(name.startswith(MOD_PACKAGE) and name.endswith(".class") for name in names):
        errors.append(f"no {MOD_PACKAGE} classes")
    for prefix, problem in FORBIDDEN_PREFIXES:
        if any(name.startswith(prefix) for name in names):
            errors.append(problem)
    nested = [name for name in names if name.endswith(".jar")]
    if nested:
        errors.append(f"nests jars: {nested}")
    for name in ("META-INF/jarjar/metadata.json", "META-INF/jars"):
        if any(entry == name or entry.startswith(name + "/") for entry in names):
            errors.append(f"contains {name}")


def mixin_configs(mod, loader):
    configs = [f"{mod['mod_id']}.mixins.json"]
    if loader == "fabric":
        configs.append(f"{mod['mod_id']}.events.mixins.json")
    return configs


def check_mixins(errors, jar, mod, loader):
    names = jar.namelist()
    configs = mixin_configs(mod, loader)
    require(errors, "mixin configs",
            sorted(name for name in names if name.endswith(".mixins.json")), sorted(configs))
    if "META-INF/MANIFEST.MF" in names and b"MixinConfigs" in jar.read("META-INF/MANIFEST.MF"):
        errors.append("manifest declares MixinConfigs")
    for config_name in configs:
        if config_name not in names:
            continue
        config = json.loads(jar.read(config_name))
        package = config.get("package", "")
        if not package.startswith(MOD_PACKAGE.replace("/", ".")):
            errors.append(f"{config_name}: mixin package {package!r} is outside {MOD_PACKAGE}")
        for key in ("mixins", "client", "server"):
            for mixin in config.get(key, []):
                if class_file(f"{package}.{mixin}") not in names:
                    errors.append(f"{config_name}: mixin class {package}.{mixin} is missing")
        if config.get("plugin") and class_file(config["plugin"]) not in names:
            errors.append(f"{config_name}: mixin plugin class is missing")


def check_neoforge(errors, jar, mod, target):
    names = jar.namelist()
    if class_file("com.betterdiscordlink.minecraft.NeoForgeEntrypoint") not in names:
        errors.append("NeoForge entrypoint class is missing")
    if "fabric.mod.json" in names:
        errors.append("contains fabric.mod.json")
    if "META-INF/neoforge.mods.toml" not in names:
        errors.append("META-INF/neoforge.mods.toml is missing")
        return
    text = jar.read("META-INF/neoforge.mods.toml").decode("utf-8")
    if "${" in text:
        errors.append("neoforge.mods.toml has unexpanded placeholders")
    metadata = tomllib.loads(text)
    require(errors, "mixin declarations", [entry.get("config") for entry in metadata.get("mixins", [])],
            mixin_configs(mod, "neoforge"))
    require(errors, "modLoader", metadata.get("modLoader"), "javafml")
    require(errors, "loaderVersion", metadata.get("loaderVersion"), target["loader_version_range"])
    require(errors, "license", metadata.get("license"), mod["mod_license"])
    require(errors, "mods",
            [(entry.get("modId"), entry.get("version"), entry.get("authors"), entry.get("displayTest"))
             for entry in metadata.get("mods", [])],
            [(mod["mod_id"], mod["mod_version"], mod["mod_authors"], "IGNORE_SERVER_VERSION")])
    dependencies = {entry.get("modId"): entry
                    for entry in metadata.get("dependencies", {}).get(mod["mod_id"], [])}
    require(errors, "dependencies", sorted(dependencies), ["minecraft", "neoforge"])
    for name, key in (("minecraft", "minecraft_version_range"), ("neoforge", "neo_version_range")):
        entry = dependencies.get(name, {})
        require(errors, f"{name} range", entry.get("versionRange"), target[key])
        require(errors, f"{name} dependency type", entry.get("type"), "required")


def check_fabric(errors, jar, mod, target):
    names = jar.namelist()
    if "META-INF/neoforge.mods.toml" in names:
        errors.append("contains META-INF/neoforge.mods.toml")
    if "fabric.mod.json" not in names:
        errors.append("fabric.mod.json is missing")
        return
    text = jar.read("fabric.mod.json").decode("utf-8")
    if "${" in text:
        errors.append("fabric.mod.json has unexpanded placeholders")
    metadata = json.loads(text)
    require(errors, "mixin declarations",
            [entry if isinstance(entry, str) else entry.get("config") for entry in metadata.get("mixins", [])],
            mixin_configs(mod, "fabric"))
    require(errors, "id", metadata.get("id"), mod["mod_id"])
    require(errors, "version", metadata.get("version"), mod["mod_version"])
    require(errors, "license", metadata.get("license"), mod["mod_license"])
    require(errors, "authors", metadata.get("authors"), [mod["mod_authors"]])
    require(errors, "environment", metadata.get("environment"), "server")
    depends = metadata.get("depends", {})
    require(errors, "minecraft range", depends.get("minecraft"), target["minecraft_version_range"])
    require(errors, "fabricloader range", depends.get("fabricloader"), f">={target['fabric_loader_version']}")
    if "fabric-api" not in depends:
        errors.append("fabric-api dependency is missing")
    require(errors, "entrypoints", metadata.get("entrypoints"), {"server": [FABRIC_ENTRYPOINT]})
    if class_file(FABRIC_ENTRYPOINT) not in names:
        errors.append(f"entrypoint class {class_file(FABRIC_ENTRYPOINT)} is missing")
    if metadata.get("jars"):
        errors.append(f"declares nested jars: {metadata['jars']}")


def check_target(name, mod):
    minecraft, loader = name.rsplit("-", 1)
    project = ROOT / "versions" / name
    errors = []
    check_tests(errors, project / "build" / "test-results" / "test")
    path = project / "build" / "libs" / f"{mod['mod_id']}-{loader}-{minecraft}-{mod['mod_version']}.jar"
    if not path.is_file():
        return errors + [f"missing jar {path.relative_to(ROOT)}"]
    target = read_properties(project / "gradle.properties")
    with zipfile.ZipFile(path) as jar:
        check_contents(errors, jar)
        check_mixins(errors, jar, mod, loader)
        check = check_neoforge if loader == "neoforge" else check_fabric
        check(errors, jar, mod, target)
    return errors


def main(arguments):
    unknown = [name for name in arguments if name not in TARGETS]
    if unknown:
        print(f"unknown targets: {', '.join(unknown)}", file=sys.stderr)
        return 2
    mod = read_properties(ROOT / "gradle.properties")
    targets = arguments or TARGETS
    failed = 0
    for name in targets:
        errors = check_target(name, mod)
        if errors:
            failed += 1
            for error in errors:
                print(f"{name}: {error}")
    print(f"{len(targets) - failed}/{len(targets)} targets passed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))

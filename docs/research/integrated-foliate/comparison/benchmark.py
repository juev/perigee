#!/usr/bin/env python3
"""Matched same-runner build comparison: ordinary Perigee vs isolated Foliate trial.

Both variants are built as signed F-Droid debug APKs with the same tasks, exact
same ABIs and the same pinned reader assets.  Dependencies are warmed explicitly
(Gradle cache and engine/.deps), timed builds run offline, and before every cold
build the project outputs and native build caches are removed.  Repeats alternate
control/trial order.  Each incremental build applies and restores the same real
source edit to a production Kotlin file.

The script writes measurements (JSON, Markdown summary, logs) and both signed
debug APKs.  The ordinary APK is only a matched control: its artifact name and
sidecar say that it is NOT FOR INSTALL.  No production signing key is used.
"""

from __future__ import annotations

import argparse
import json
import os
import platform
import re
import shutil
import statistics
import subprocess
import sys
import time
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[3]
sys.path.insert(0, str(HERE))
import measure  # noqa: E402

PINNED_ASSETS_REVISION = "78914aef4466eb960965702401634c2cb348e9b1"
DEFAULT_APK = Path("app/build/outputs/apk/fdroid/debug/app-fdroid-debug.apk")
PROBE_FILE = Path("app/src/main/kotlin/org/evsyukov/perigee/PlainHttp.kt")
PROBE_OLD = '"plain-http-send"'
PROBE_NEW = '"plain-http-send-comparison-probe"'
MODULES = ("app", "engine", "data", "opds", "sync", "sync-fake", "contract")
CLEAN_BASENAMES = ("build", ".gradle", ".kotlin", ".cxx")
PRODUCTION_KEY_VARIABLES = (
    "PERIGEE_UPLOAD_KEYSTORE",
    "PERIGEE_UPLOAD_PASSWORD",
    "PERIGEE_RELEASE_KEYSTORE",
    "PERIGEE_RELEASE_PASSWORD",
)
GRADLE_PROPERTY_ENVIRONMENT = (
    "ORG_GRADLE_PROJECT_perigeeFoliate",
    "ORG_GRADLE_PROJECT_perigeeAbis",
    "ORG_GRADLE_PROJECT_perigeeDiagnostics",
)
NATIVE_TASK = re.compile(r"(externalnativebuild|buildcmake|configurecmake|ndkbuild)", re.I)
CMAKE_CONFIGURE_TASK = re.compile(r"^configureCMake", re.I)
CMAKE_BUILD_TASK = re.compile(r"^buildCMake", re.I)
TASK_ABI = re.compile(r"\[([^\]]+)\]\s*$")
TASK_LINE = re.compile(r"^> Task (\S+)(?: ([A-Z][A-Z-]*))?\s*$")
ANSI = re.compile(r"\x1b\[[0-9;]*m")
# Filesystem timestamps can be truncated to whole seconds on some runners.
FRESHNESS_TOLERANCE_SECONDS = 1.0

VARIANTS = {
    "control": {
        "properties": (),
        "application_id": "org.evsyukov.perigee",
        "label": "Perigee",
        "artifact": "control-debug-NOT-FOR-INSTALL.apk",
        "install_note": "CONTROL — NOT FOR INSTALL",
    },
    "trial": {
        "properties": ("-PperigeeFoliate=true",),
        "application_id": "org.evsyukov.perigee.foliatetrial",
        "label": "Perigee Foliate Trial",
        "artifact": "trial-debug.apk",
        "install_note": "matched trial debug build (not a release)",
    },
}


class BenchmarkError(Exception):
    """A build or a check did not match the comparison protocol."""


def parse_abis(value: str | list[str]) -> list[str]:
    if isinstance(value, str):
        items = [item.strip() for item in value.split(",") if item.strip()]
    else:
        items = [str(item).strip() for item in value if str(item).strip()]
    if not items or len(set(items)) != len(items):
        raise ValueError(f"ABIs must be a non-empty unique list: {value!r}")
    for abi in items:
        if not re.fullmatch(r"[a-z0-9][a-z0-9_-]*", abi):
            raise ValueError(f"Invalid ABI name: {abi!r}")
    return items


def assert_debug_only_environment(env: dict[str, str]) -> None:
    set_keys = [name for name in PRODUCTION_KEY_VARIABLES if env.get(name)]
    if set_keys:
        raise BenchmarkError(
            "This comparison uses only the Android debug key, but production signing "
            f"variables are set: {', '.join(set_keys)}"
        )


def gradle_environment(env: dict[str, str]) -> dict[str, str]:
    """A child environment whose Gradle properties come only from explicit flags."""
    child = dict(env)
    for name in GRADLE_PROPERTY_ENVIRONMENT:
        child.pop(name, None)
    return child


def schedule(repeats: int) -> list[tuple[str, str]]:
    """Variant order per repeat, alternating to cancel order and drift."""
    if repeats < 1:
        raise ValueError("repeats must be at least 1")
    orders: list[tuple[str, str]] = []
    for repeat in range(repeats):
        orders.append(("control", "trial") if repeat % 2 == 0 else ("trial", "control"))
    return orders


def gradle_command(gradlew: str, abis: list[str], variant: str, *, offline: bool) -> list[str]:
    command = [
        str(gradlew),
        "--console=plain",
        "--no-daemon",
        "--no-build-cache",
        "--no-configuration-cache",
    ]
    if offline:
        command.append("--offline")
    command.extend([":app:assembleFdroidDebug", f"-PperigeeAbis={','.join(abis)}"])
    command.extend(VARIANTS[variant]["properties"])
    return command


def clean_targets() -> list[str]:
    targets = list(CLEAN_BASENAMES)
    for module in MODULES:
        for leaf in ("build", ".cxx", ".kotlin"):
            targets.append(f"{module}/{leaf}")
    return sorted(set(targets))


def _reject_symlink_components(path: Path, description: str) -> None:
    """Refuse a path that is or is below a symlink, without resolving it first."""
    absolute = Path(os.path.abspath(os.fspath(path)))
    for candidate in (absolute, *absolute.parents):
        if candidate.is_symlink():
            raise BenchmarkError(f"Refusing {description} through symlink: {candidate}")


def _validate_clean_targets(root: Path, targets: list[str]) -> None:
    """Check all target parents before deleting anything."""
    for relative in targets:
        current = root
        for part in Path(relative).parts[:-1]:
            current = current / part
            if current.is_symlink():
                raise BenchmarkError(
                    f"Refusing to clean through symlinked parent directory: {current}"
                )


def clean_outputs(root: Path) -> list[str]:
    """Remove project outputs and native caches, keeping warm dependency caches."""
    root = Path(os.path.abspath(os.fspath(root)))
    if root.is_symlink():
        raise BenchmarkError(f"Refusing to clean symlinked repository root: {root}")
    targets = clean_targets()
    _validate_clean_targets(root, targets)
    removed: list[str] = []
    for relative in targets:
        path = root / relative
        if path.is_symlink() or path.is_file():
            path.unlink()
            removed.append(relative)
        elif path.is_dir():
            resolved = path.resolve()
            if resolved != root and root not in resolved.parents:
                raise BenchmarkError(f"Refusing to remove outside the repository: {path}")
            shutil.rmtree(path)
            removed.append(relative)
    return removed


def assert_clean(root: Path) -> None:
    root = Path(root)
    remaining = [
        relative
        for relative in clean_targets()
        if (root / relative).exists() or (root / relative).is_symlink()
    ]
    if remaining:
        raise BenchmarkError(f"Clean outputs or native caches remain: {', '.join(remaining)}")


def _directory_stats(path: Path) -> dict:
    if not path.is_dir():
        return {"present": False, "files": 0, "bytes": 0}
    files = 0
    total = 0
    for entry in path.rglob("*"):
        if entry.is_file():
            files += 1
            total += entry.stat().st_size
    return {"present": True, "files": files, "bytes": total}


def _gradle_home(env: dict[str, str]) -> Path:
    configured = env.get("GRADLE_USER_HOME")
    return Path(configured) if configured else Path.home() / ".gradle"


def dependency_snapshot(root: Path, env: dict[str, str]) -> dict:
    """Evidence that dependency caches, not build outputs, are what is warm."""
    engine_deps = Path(root) / "engine/.deps"
    files = []
    if engine_deps.is_dir():
        for path in sorted(engine_deps.iterdir()):
            if path.is_file():
                files.append(
                    {
                        "name": path.name,
                        "bytes": path.stat().st_size,
                        "sha256": measure.sha256_file(path),
                    }
                )
    gradle_home = _gradle_home(env)
    modules = _directory_stats(gradle_home / "caches/modules-2/files-2.1")
    wrapper = _directory_stats(gradle_home / "wrapper/dists")
    return {
        "timed_builds_offline": True,
        "engine_deps": {
            "path": "engine/.deps",
            "present": engine_deps.is_dir(),
            "files": files,
        },
        "gradle_user_home": {
            "modules_cache": modules,
            "wrapper": wrapper,
        },
    }


def warm_dependencies_intact(root: Path, env: dict[str, str], snapshot: dict) -> bool:
    engine_deps = Path(root) / "engine/.deps"
    if not engine_deps.is_dir():
        return False
    expected = sorted(
        (entry["name"], entry["bytes"]) for entry in snapshot["engine_deps"]["files"]
    )
    actual = sorted(
        (path.name, path.stat().st_size)
        for path in engine_deps.iterdir()
        if path.is_file()
    )
    if actual != expected:
        return False
    gradle_home = _gradle_home(env)
    modules = snapshot["gradle_user_home"]["modules_cache"]
    wrapper = snapshot["gradle_user_home"]["wrapper"]
    if modules["present"] and not (gradle_home / "caches/modules-2/files-2.1").is_dir():
        return False
    if wrapper["present"] and not (gradle_home / "wrapper/dists").is_dir():
        return False
    return True


def check_assets(root: Path) -> dict:
    """Check the pinned foliate assets manifest and every listed file hash."""
    assets_dir = Path(root) / "app/src/foliate/assets"
    manifest_path = assets_dir / "UPSTREAM.json"
    if not manifest_path.is_file():
        raise BenchmarkError(f"Pinned assets manifest missing: {manifest_path}")
    try:
        manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise BenchmarkError(f"Could not read {manifest_path}: {error}") from error
    revision = manifest.get("revision")
    if revision != PINNED_ASSETS_REVISION:
        raise BenchmarkError(
            f"Pinned assets revision is {revision!r}, expected {PINNED_ASSETS_REVISION!r}"
        )
    files = manifest.get("files")
    if not isinstance(files, dict) or not files:
        raise BenchmarkError("Pinned assets manifest lists no files")
    for member, metadata in sorted(files.items()):
        member_path = Path(member)
        if member_path.is_absolute() or ".." in member_path.parts:
            raise BenchmarkError(f"Unsafe asset path in manifest: {member!r}")
        expected = metadata.get("sha256") if isinstance(metadata, dict) else None
        if not isinstance(expected, str) or not re.fullmatch(r"[0-9a-f]{64}", expected):
            raise BenchmarkError(f"Manifest has no SHA-256 for {member!r}")
        path = assets_dir / member_path
        if not path.is_file():
            raise BenchmarkError(f"Pinned asset missing: {member}")
        actual = measure.sha256_file(path)
        if actual != expected:
            raise BenchmarkError(
                f"Pinned asset hash mismatch for {member}: expected {expected}, actual {actual}"
            )
    return {
        "revision": revision,
        "manifest": "UPSTREAM.json",
        "manifest_sha256": measure.sha256_file(manifest_path),
        "files": len(files),
        "verified": True,
    }


def apply_probe_edit(
    root: Path,
    relative: Path = PROBE_FILE,
    old: str = PROBE_OLD,
    new: str = PROBE_NEW,
) -> bytes:
    """Apply the same real source edit to a production file; return the original bytes."""
    path = Path(root) / relative
    original = path.read_bytes()
    old_bytes = old.encode("utf-8")
    new_bytes = new.encode("utf-8")
    if original.count(old_bytes) != 1:
        raise BenchmarkError(
            f"Expected exactly one {old!r} in {relative.as_posix()}, "
            f"found {original.count(old_bytes)}"
        )
    if new_bytes in original:
        raise BenchmarkError(f"{new!r} is already present in {relative.as_posix()}")
    changed = original.replace(old_bytes, new_bytes, 1)
    if changed == original:
        raise BenchmarkError("The source probe edit did not change the file")
    path.write_bytes(changed)
    return original


def restore_probe_edit(root: Path, original: bytes, relative: Path = PROBE_FILE) -> None:
    path = Path(root) / relative
    path.write_bytes(original)
    if path.read_bytes() != original:
        raise BenchmarkError(f"Could not restore {relative.as_posix()}")


def parse_tasks(log_text: str) -> list[dict]:
    """Parse Gradle task headers, collapsing repeated headers for one task."""
    order: list[str] = []
    states: dict[str, str] = {}
    for line in log_text.splitlines():
        match = TASK_LINE.match(ANSI.sub("", line).strip())
        if not match:
            continue
        name = match.group(1)
        state = match.group(2) or "EXECUTED"
        if name not in states:
            order.append(name)
            states[name] = state
        elif state == "EXECUTED":
            # A console can reprint the same task header; execution evidence wins.
            states[name] = "EXECUTED"
    return [{"task": name, "state": states[name]} for name in order]


def _task_leaf(task: str) -> str:
    return task.rsplit(":", 1)[-1]


def _task_abi(task: str) -> str | None:
    match = TASK_ABI.search(_task_leaf(task))
    return match.group(1) if match else None


def native_task_kind(task: str) -> str | None:
    """Classify CMake configure tasks separately from tasks that build native code."""
    leaf = _task_leaf(task)
    if CMAKE_CONFIGURE_TASK.match(leaf):
        return "configure"
    if CMAKE_BUILD_TASK.match(leaf):
        return "build"
    if NATIVE_TASK.search(leaf):
        return "native"
    return None


def native_build_executed_abis(tasks: list[dict]) -> list[str]:
    return sorted(
        {
            abi
            for task in tasks
            if task["state"] == "EXECUTED"
            and native_task_kind(task["task"]) == "build"
            for abi in [_task_abi(task["task"])]
            if abi
        }
    )


def task_summary(tasks: list[dict]) -> dict:
    native_tasks = [task for task in tasks if NATIVE_TASK.search(task["task"])]
    configure_tasks = [
        task for task in native_tasks if native_task_kind(task["task"]) == "configure"
    ]
    build_tasks = [
        task for task in native_tasks if native_task_kind(task["task"]) == "build"
    ]

    def executed(tasks: list[dict]) -> list[str]:
        return [task["task"] for task in tasks if task["state"] == "EXECUTED"]

    def not_executed(tasks: list[dict]) -> list[str]:
        return [task["task"] for task in tasks if task["state"] != "EXECUTED"]

    build_executed = executed(build_tasks)
    configure_executed = executed(configure_tasks)
    return {
        "task_count": len(tasks),
        "executed_count": sum(task["state"] == "EXECUTED" for task in tasks),
        "native_tasks": native_tasks,
        "native_executed": executed(native_tasks),
        "native_up_to_date": not_executed(native_tasks),
        "native_configure_executed": configure_executed,
        "native_configure_up_to_date": not_executed(configure_tasks),
        "native_configure_executed_abis": sorted(
            {abi for task in configure_executed for abi in [_task_abi(task)] if abi}
        ),
        "native_build_executed": build_executed,
        "native_build_up_to_date": not_executed(build_tasks),
        "native_build_executed_abis": native_build_executed_abis(tasks),
    }


def compile_kotlin_executed(tasks: list[dict]) -> bool:
    return any(
        task["task"] == ":app:compileFdroidDebugKotlin" and task["state"] == "EXECUTED"
        for task in tasks
    )


def find_built_native(root: Path, *, newer_than: float | None = None) -> list[str]:
    root = Path(root).resolve()
    bases = (
        root / "engine/build",
        root / "engine/.cxx",
        root / "app/build",
        root / ".cxx",
    )
    found: set[str] = set()
    for base in bases:
        if base.is_dir():
            for path in base.rglob(measure.ENGINE_LIBRARY):
                if not path.is_file():
                    continue
                if newer_than is not None:
                    try:
                        if path.stat().st_mtime < newer_than:
                            continue
                    except OSError:
                        continue
                found.add(path.relative_to(root).as_posix())
    return sorted(found)


def validate_native_cold_evidence(
    label: str,
    root: Path,
    tasks: list[dict],
    abis: list[str],
    started_wall: float,
) -> dict:
    """Require per-ABI buildCMake execution and fresh native libraries."""
    executed_abis = native_build_executed_abis(tasks)
    missing_tasks = [abi for abi in abis if abi not in executed_abis]
    if missing_tasks:
        raise BenchmarkError(
            f"{label}: CMake buildCMake did not execute for ABI(s): "
            + ", ".join(missing_tasks)
        )
    fresh = find_built_native(
        root, newer_than=started_wall - FRESHNESS_TOLERANCE_SECONDS
    )
    by_abi = {
        abi: [path for path in fresh if abi in Path(path).parts] for abi in abis
    }
    missing_outputs = [abi for abi in abis if not by_abi[abi]]
    if missing_outputs:
        raise BenchmarkError(
            f"{label}: no fresh {measure.ENGINE_LIBRARY} output for ABI(s): "
            + ", ".join(missing_outputs)
        )
    return {
        "build_cmake_executed_abis": executed_abis,
        "fresh_native_outputs": fresh,
        "fresh_native_outputs_by_abi": by_abi,
        "verified": True,
    }


def streaming_runner(command: list[str], cwd: Path, env: dict[str, str], log_path: Path) -> dict:
    started = time.monotonic()
    rendered = " ".join(str(part) for part in command)
    with Path(log_path).open("w", encoding="utf-8", errors="replace") as log:
        log.write(f"$ {rendered}\n")
        log.flush()
        print(f"$ {rendered}", flush=True)
        process = subprocess.Popen(
            [str(part) for part in command],
            cwd=str(cwd),
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
            text=True,
            errors="replace",
        )
        assert process.stdout is not None
        for line in process.stdout:
            log.write(line)
            log.flush()
            sys.stdout.write(line)
            sys.stdout.flush()
        returncode = process.wait()
    return {"returncode": returncode, "seconds": time.monotonic() - started}


def execute_build(
    label: str,
    command: list[str],
    root: Path,
    env: dict[str, str],
    logs_dir: Path,
    runner,
) -> tuple[dict, list[dict]]:
    log_path = Path(logs_dir) / f"{label}.log"
    if log_path.exists():
        log_path.unlink()
    try:
        result = runner(command, Path(root), env, log_path)
    except OSError as error:
        raise BenchmarkError(f"Could not start {label}: {error}") from error
    if not log_path.is_file():
        log_path.write_text(str(result.get("output", "")), encoding="utf-8")
    text = log_path.read_text(encoding="utf-8", errors="replace")
    tasks = parse_tasks(text)
    record = {
        "seconds": round(float(result["seconds"]), 3),
        "log": f"logs/{log_path.name}",
        "returncode": int(result["returncode"]),
        "tasks": task_summary(tasks),
        "compile_kotlin_executed": compile_kotlin_executed(tasks),
    }
    if record["returncode"] != 0:
        raise BenchmarkError(
            f"{label} failed with exit code {record['returncode']}; see {record['log']}"
        )
    return record, tasks


def default_measure(apk_path: Path, variant: str, abis: list[str]) -> dict:
    spec = VARIANTS[variant]
    return measure.check_apk(
        apk_path,
        spec["application_id"],
        spec["label"],
        abis,
    )


def validate_measurement(measurement: dict, variant: str, abis: list[str]) -> None:
    spec = VARIANTS[variant]
    if measurement.get("application_id") != spec["application_id"]:
        raise BenchmarkError(
            f"{variant}: expected package {spec['application_id']}, "
            f"measured {measurement.get('application_id')}"
        )
    if measurement.get("label") != spec["label"]:
        raise BenchmarkError(
            f"{variant}: expected label {spec['label']!r}, measured {measurement.get('label')!r}"
        )
    if not measurement.get("debuggable"):
        raise BenchmarkError(f"{variant}: APK is not debuggable")
    if not measurement.get("debug_signed"):
        raise BenchmarkError(f"{variant}: APK is not signed with the Android debug key")
    if not measurement.get("native_present"):
        raise BenchmarkError(f"{variant}: native reader library is missing from the APK")
    if measurement.get("abis") != sorted(abis):
        raise BenchmarkError(
            f"{variant}: expected ABIs {sorted(abis)}, measured {measurement.get('abis')}"
        )
    size = measurement.get("size") or {}
    if not isinstance(size.get("bytes"), int) or size["bytes"] <= 0:
        raise BenchmarkError(f"{variant}: APK size is missing")
    if not isinstance(size.get("sha256"), str) or not re.fullmatch(
        r"[0-9a-f]{64}", size["sha256"]
    ):
        raise BenchmarkError(f"{variant}: APK SHA-256 is missing")


def _apk_files_text() -> str:
    return (
        "Matched build-comparison artifacts (#337 stage 4).\n\n"
        "control-debug-NOT-FOR-INSTALL.apk\n"
        "  Ordinary Perigee F-Droid debug build used only as the matched control.\n"
        "  CONTROL — NOT FOR INSTALL. Do not install it on a phone. It is signed\n"
        "  with the CI runner's debug key and is not a release.\n\n"
        "trial-debug.apk\n"
        "  Isolated Foliate trial F-Droid debug build with the same tasks, ABIs\n"
        "  and pinned assets. It is also a debug comparison artifact, not a release.\n"
    )


def _control_label_text() -> str:
    return (
        "CONTROL APK — NOT FOR INSTALL\n\n"
        "File: control-debug-NOT-FOR-INSTALL.apk\n"
        "This is the ordinary Perigee F-Droid debug build used only as the\n"
        "same-runner matched build control. It is signed with the runner's\n"
        "debug key, is not a release, and is not for installation on a phone.\n"
    )


def _median(values: list[float]) -> float | None:
    return round(statistics.median(values), 3) if values else None


def _delta(trial: float | None, control: float | None) -> float | None:
    if trial is None or control is None:
        return None
    return round(trial - control, 3)


def format_summary(results: dict) -> str:
    lines: list[str] = []
    lines.append("# Matched Foliate build comparison (#337, stage 4)")
    lines.append("")
    lines.append("Same runner, same tasks, same variants and exact same ABIs.")
    lines.append("")
    config = results.get("config", {})
    lines.append("## Configuration")
    lines.append("")
    lines.append(f"- Source SHA: `{results.get('source', {}).get('sha') or 'unknown'}`")
    lines.append(f"- Workflow run: `{results.get('source', {}).get('workflow_run_id') or 'unknown'}`")
    lines.append(f"- ABIs: `{', '.join(config.get('abis', []))}`")
    lines.append(f"- Tasks: `{', '.join(config.get('tasks', []))}`")
    lines.append(f"- Repeats: {config.get('repeats')}")
    if config.get("order"):
        orders = " → ".join("/".join(order) for order in config["order"])
        lines.append(f"- Alternating order: {orders}")
    assets = results.get("assets", {})
    lines.append(
        "- Pinned assets: "
        f"`{assets.get('revision')}` ({assets.get('files')} files, manifest "
        f"`{assets.get('manifest_sha256')}`)"
    )
    lines.append("- Signing: Android debug key only; production signing variables refused.")
    lines.append("")
    lines.append("## Cache and clean policy")
    lines.append("")
    lines.append("- Dependencies are warmed explicitly before timed builds: Gradle cache and")
    lines.append("  `engine/.deps` are kept; timed builds run with `--offline`.")
    lines.append("- Build cache and configuration cache are disabled.")
    lines.append("- Before every cold build, project `build/` outputs, `.gradle`, `.kotlin`")
    lines.append("  and native `.cxx` caches are removed; pinned assets and `engine/.deps` stay.")
    deps = results.get("warm_dependencies", {})
    engine_deps = deps.get("engine_deps", {})
    lines.append(
        f"- Warm engine archives: {len(engine_deps.get('files', []))} files in `engine/.deps`."
    )
    prewarm = results.get("prewarm") or {}
    if prewarm:
        lines.append(
            f"- Untimed prewarm control build: {prewarm.get('seconds')} s "
            f"(`{prewarm.get('log')}`)."
        )
    lines.append("")

    runs = results.get("runs", [])
    cold = [run for run in runs if run.get("phase") == "cold"]
    incremental = [run for run in runs if run.get("phase") == "incremental"]

    lines.append("## Cold builds (clean outputs, native caches reset)")
    lines.append("")
    lines.append(
        "| Repeat | Order | Variant | Seconds | APK bytes | Native present | "
        "Configure tasks | Build ABIs | Fresh native | SHA-256 |"
    )
    lines.append("|---:|---|---|---:|---:|---|---:|---|---|---|")
    for run in cold:
        measurement = run.get("measurement", {})
        size = measurement.get("size", {})
        tasks = run.get("tasks", {})
        lines.append(
            "| {repeat} | {order} | {variant} | {seconds} | {bytes} | {native} | "
            "{configure} | {build_abis} | {fresh} | `{sha}` |".format(
                repeat=run.get("repeat"),
                order=" → ".join(run.get("order", [])),
                variant=run.get("variant"),
                seconds=run.get("seconds"),
                bytes=size.get("bytes"),
                native="yes" if measurement.get("native_present") else "no",
                configure=len(tasks.get("native_configure_executed", [])),
                build_abis=", ".join(tasks.get("native_build_executed_abis", [])) or "none",
                fresh="yes" if run.get("native_cold_compilation") else "no",
                sha=(size.get("sha256") or "")[:12],
            )
        )
    lines.append("")

    lines.append("## Incremental builds (same real source edit, then restored)")
    lines.append("")
    lines.append(
        "| Repeat | Order | Variant | Seconds | APK bytes | Compile task | "
        "Native build ABIs | APK SHA differs | Probe restored | SHA-256 |"
    )
    lines.append("|---:|---|---|---:|---:|---|---|---|---|---|")
    for run in incremental:
        measurement = run.get("measurement", {})
        size = measurement.get("size", {})
        tasks = run.get("tasks", {})
        edit = run.get("probe_edit", {})
        lines.append(
            "| {repeat} | {order} | {variant} | {seconds} | {bytes} | {compile} | "
            "{build_abis} | {changed} | {restored} | `{sha}` |".format(
                repeat=run.get("repeat"),
                order=" → ".join(run.get("order", [])),
                variant=run.get("variant"),
                seconds=run.get("seconds"),
                bytes=size.get("bytes"),
                compile="yes" if run.get("compile_kotlin_executed") else "no",
                build_abis=", ".join(tasks.get("native_build_executed_abis", [])) or "none",
                changed="yes" if run.get("apk_changed_from_cold") else "no",
                restored="yes" if edit.get("restored") else "no",
                sha=(size.get("sha256") or "")[:12],
            )
        )
    if incremental:
        lines.append("")
        for run in incremental:
            tasks = run.get("tasks", {})
            edit = run.get("probe_edit", {})
            lines.append(
                f"- Repeat {run.get('repeat')} {run.get('variant')}: "
                "`compileFdroidDebugKotlin` executed: "
                f"{'yes' if run.get('compile_kotlin_executed') else 'no'}; "
                "native `buildCMake` executed ABIs: "
                f"{', '.join(tasks.get('native_build_executed_abis', [])) or 'none'}; "
                f"probe edit restored: {'yes' if edit.get('restored') else 'no'}; "
                "APK SHA differs from cold: "
                f"{'yes' if run.get('apk_changed_from_cold') else 'no'}. "
                "This is not a cold native build."
            )
    lines.append("")

    lines.append("## Summary")
    lines.append("")
    lines.append("| Metric | Control | Trial | Trial − Control |")
    lines.append("|---|---:|---:|---:|")
    for phase, label in (("cold", "Cold median seconds"), ("incremental", "Incremental median seconds")):
        phase_runs = cold if phase == "cold" else incremental
        control = _median(
            [run["seconds"] for run in phase_runs if run.get("variant") == "control"]
        )
        trial = _median(
            [run["seconds"] for run in phase_runs if run.get("variant") == "trial"]
        )
        lines.append(
            f"| {label} | {control} | {trial} | {_delta(trial, control)} |"
        )
    for variant in ("control", "trial"):
        sizes = [
            run.get("measurement", {}).get("size", {}).get("bytes")
            for run in cold
            if run.get("variant") == variant
        ]
        sizes = [size for size in sizes if isinstance(size, int)]
        median_size = int(statistics.median(sizes)) if sizes else None
        if variant == "control":
            control_size = median_size
        else:
            trial_size = median_size
    lines.append(
        f"| Cold APK median bytes | {control_size} | {trial_size} | {_delta(trial_size, control_size)} |"
    )
    lines.append("")

    lines.append("## Native code")
    lines.append("")
    if cold:
        all_present = all(
            run.get("measurement", {}).get("native_present") for run in cold
        )
        all_verified = all(
            run.get("native_cold_compilation")
            and run.get("native_cold_evidence", {}).get("verified")
            for run in cold
        )
        verified = all_present and all_verified
        configure_executed = sorted(
            {
                task
                for run in cold
                for task in run.get("tasks", {}).get("native_configure_executed", [])
            }
        )
        build_executed = sorted(
            {
                task
                for run in cold
                for task in run.get("tasks", {}).get("native_build_executed", [])
            }
        )
        lines.append(
            f"- Native code still built in every clean build: **{'yes' if verified else 'no'}** "
            "(per-ABI `buildCMake` executed and fresh `libperigee_engine.so` outputs verified)."
        )
        for variant in ("control", "trial"):
            variant_runs = [run for run in cold if run.get("variant") == variant]
            if not variant_runs:
                continue
            measurement = variant_runs[-1].get("measurement", {})
            libs = measurement.get("native_engine_entries", [])
            detail = ", ".join(
                f"{entry.get('abi')}: {entry.get('uncompressed_bytes')} bytes"
                for entry in libs
            )
            lines.append(f"- {variant.capitalize()} `libperigee_engine.so`: {detail or 'none'}.")
        lines.append(
            "- CMake configure tasks executed in clean builds: "
            + (", ".join(f"`{task}`" for task in configure_executed) or "none")
            + "."
        )
        lines.append(
            "- CMake build tasks executed in clean builds: "
            + (", ".join(f"`{task}`" for task in build_executed) or "none")
            + "."
        )
        if not build_executed:
            lines.append(
                "- Native build task names were not matched in the logs; "
                "see the logs and the APK native entries above."
            )
        built_files = sorted(
            {
                path
                for run in cold
                for path in run.get("native_build_files", [])
            }
        )
        if built_files:
            lines.append(f"- Fresh `.so` paths observed: {len(built_files)}.")
    else:
        lines.append("- No completed cold builds.")
    lines.append("")

    lines.append("## Artifacts")
    lines.append("")
    lines.append(
        "- `control-debug-NOT-FOR-INSTALL.apk` — **CONTROL, NOT FOR INSTALL**. "
        "Ordinary Perigee debug control saved for size and native checks only."
    )
    lines.append(
        "- `trial-debug.apk` — isolated Foliate trial debug build with the same tasks and ABIs."
    )
    lines.append("")
    if results.get("error"):
        lines.append("## Error")
        lines.append("")
        lines.append(f"- {results['error']}")
        lines.append("")
    return "\n".join(lines)


def write_outputs(out: Path, results: dict) -> None:
    out = Path(out)
    _reject_symlink_components(out, "output")
    measurements = out / "measurements"
    _reject_symlink_components(measurements, "output")
    measurements.mkdir(parents=True, exist_ok=True)
    (measurements / "results.json").write_text(
        json.dumps(results, indent=2, sort_keys=True) + "\n", encoding="utf-8"
    )
    (measurements / "summary.md").write_text(format_summary(results), encoding="utf-8")


def run_comparison(
    root: Path,
    out: Path,
    *,
    gradlew: str,
    abis: list[str],
    repeats: int,
    runner=streaming_runner,
    measure_fn=None,
    clean_fn=clean_outputs,
    env: dict[str, str] | None = None,
    prewarm: bool = True,
) -> dict:
    _reject_symlink_components(Path(out), "output")
    root = Path(root).resolve()
    out = Path(out).resolve()
    abis = parse_abis(abis)
    orders = schedule(repeats)
    base_env = dict(os.environ if env is None else env)
    assert_debug_only_environment(base_env)
    child_env = gradle_environment(base_env)
    measure_fn = measure_fn or default_measure

    measurements_dir = out / "measurements"
    logs_dir = measurements_dir / "logs"
    apks_dir = out / "apks"
    if out.exists() and (not out.is_dir() or any(out.iterdir())):
        raise BenchmarkError("Choose a fresh output directory; existing results are never deleted")
    for directory in (measurements_dir, logs_dir, apks_dir):
        _reject_symlink_components(directory, "output")
        directory.mkdir(parents=True, exist_ok=True)

    assets = check_assets(root)
    shutil.copyfile(root / "app/src/foliate/assets/UPSTREAM.json", measurements_dir / "UPSTREAM.json")
    (apks_dir / "README.txt").write_text(_apk_files_text(), encoding="utf-8")
    (apks_dir / "control-debug-NOT-FOR-INSTALL.txt").write_text(
        _control_label_text(), encoding="utf-8"
    )

    results: dict = {
        "issue": 337,
        "stage": 4,
        "experiment": "matched integrated Foliate build comparison",
        "generated_utc": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "source": {
            "sha": base_env.get("GITHUB_SHA"),
            "workflow_run_id": base_env.get("GITHUB_RUN_ID"),
        },
        "runner": {
            "platform": platform.platform(),
            "machine": platform.machine(),
            "cpu_count": os.cpu_count(),
            "python": platform.python_version(),
        },
        "toolchain": {
            "ndk": base_env.get("NDK_VERSION"),
            "cmake": base_env.get("CMAKE_VERSION"),
        },
        "config": {
            "variants": {
                name: {
                    "properties": list(spec["properties"]),
                    "application_id": spec["application_id"],
                    "label": spec["label"],
                    "artifact": spec["artifact"],
                    "install_note": spec["install_note"],
                }
                for name, spec in VARIANTS.items()
            },
            "tasks": [":app:assembleFdroidDebug"],
            "abis": abis,
            "repeats": repeats,
            "order": [list(order) for order in orders],
            "gradle_flags": [
                "--console=plain",
                "--no-daemon",
                "--no-build-cache",
                "--no-configuration-cache",
                "--offline",
            ],
            "signing": "Android debug key only; production signing variables refused",
            "probe_edit": {
                "file": PROBE_FILE.as_posix(),
                "old": PROBE_OLD,
                "new": PROBE_NEW,
                "identical_for_both_variants": True,
            },
            "offline_timed_builds": True,
        },
        "assets": assets,
        "warm_dependencies": {},
        "prewarm": None,
        "runs": [],
        "apk_artifacts": {},
    }
    write_outputs(out, results)

    try:
        if prewarm:
            clean_before = clean_fn(root)
            command = gradle_command(gradlew, abis, "control", offline=False)
            build_record, _ = execute_build(
                "prewarm-control", command, root, child_env, logs_dir, runner
            )
            clean_after = clean_fn(root)
            assert_clean(root)
            snapshot = dependency_snapshot(root, child_env)
            if not snapshot["engine_deps"]["files"]:
                raise BenchmarkError(
                    "Warm engine dependency archives are missing after prewarm"
                )
            results["warm_dependencies"] = snapshot
            results["prewarm"] = {
                "variant": "control",
                "offline": False,
                **build_record,
                "cleaned_before": clean_before,
                "cleaned_after": clean_after,
            }
        else:
            results["warm_dependencies"] = dependency_snapshot(root, child_env)
        results["cache_policy"] = {
            "warm_dependencies_explicit": True,
            "timed_builds_offline": True,
            "build_cache": False,
            "configuration_cache": False,
            "clean_before_each_cold": clean_targets(),
            "preserved": ["engine/.deps", "Gradle dependency cache", "pinned reader assets"],
        }
        write_outputs(out, results)

        for repeat, order in enumerate(orders, start=1):
            for position, variant in enumerate(order, start=1):
                assert_debug_only_environment(base_env)
                clean_fn(root)
                assert_clean(root)
                if not warm_dependencies_intact(root, child_env, results["warm_dependencies"]):
                    raise BenchmarkError(
                        f"Warm dependency caches were not intact before repeat {repeat} {variant}"
                    )

                cold_label = f"cold-r{repeat}-p{position}-{variant}"
                cold_cmd = gradle_command(gradlew, abis, variant, offline=True)
                cold_started = time.time()
                cold_record, cold_tasks = execute_build(
                    cold_label, cold_cmd, root, child_env, logs_dir, runner
                )
                cold_native = validate_native_cold_evidence(
                    cold_label, root, cold_tasks, abis, cold_started
                )
                apk_path = root / DEFAULT_APK
                if not apk_path.is_file():
                    raise BenchmarkError(f"{cold_label}: no APK at {DEFAULT_APK}")
                cold_measurement = measure_fn(apk_path, variant, list(abis))
                validate_measurement(cold_measurement, variant, abis)
                cold_run = {
                    "repeat": repeat,
                    "position": position,
                    "order": list(order),
                    "variant": variant,
                    "phase": "cold",
                    **cold_record,
                    "measurement": cold_measurement,
                    "native_cold_compilation": True,
                    "native_cold_evidence": cold_native,
                    "native_build_files": cold_native["fresh_native_outputs"],
                    "warm_dependencies_intact": True,
                }
                results["runs"].append(cold_run)

                artifact_name = VARIANTS[variant]["artifact"]
                artifact_path = apks_dir / artifact_name
                shutil.copyfile(apk_path, artifact_path)
                artifact_sha = measure.sha256_file(artifact_path)
                if artifact_sha != cold_measurement["size"]["sha256"]:
                    raise BenchmarkError(f"{cold_label}: saved APK hash differs from measurement")
                results["apk_artifacts"][variant] = {
                    "file": artifact_name,
                    "bytes": artifact_path.stat().st_size,
                    "sha256": artifact_sha,
                    "label": VARIANTS[variant]["label"],
                    "install_note": VARIANTS[variant]["install_note"],
                    "phase_saved": "cold",
                    "repeat_saved": repeat,
                }
                write_outputs(out, results)

                original = apply_probe_edit(root)
                edit_info = {
                    "file": PROBE_FILE.as_posix(),
                    "old": PROBE_OLD,
                    "new": PROBE_NEW,
                    "sha256_before": measure.sha256_bytes(original),
                    "sha256_after": measure.sha256_file(root / PROBE_FILE),
                }
                try:
                    incremental_label = f"incremental-r{repeat}-p{position}-{variant}"
                    incremental_cmd = gradle_command(gradlew, abis, variant, offline=True)
                    incremental_record, incremental_tasks = execute_build(
                        incremental_label, incremental_cmd, root, child_env, logs_dir, runner
                    )
                    if not compile_kotlin_executed(incremental_tasks):
                        raise BenchmarkError(
                            f"{incremental_label}: :app:compileFdroidDebugKotlin did not "
                            "execute for the real source edit"
                        )
                    if not apk_path.is_file():
                        raise BenchmarkError(f"{incremental_label}: no APK at {DEFAULT_APK}")
                    incremental_measurement = measure_fn(apk_path, variant, list(abis))
                    validate_measurement(incremental_measurement, variant, abis)
                    apk_changed = (
                        incremental_measurement["size"]["sha256"]
                        != cold_measurement["size"]["sha256"]
                    )
                    if not apk_changed:
                        raise BenchmarkError(
                            f"{incremental_label}: APK did not change after the source edit"
                        )
                    incremental_run = {
                        "repeat": repeat,
                        "position": position,
                        "order": list(order),
                        "variant": variant,
                        "phase": "incremental",
                        **incremental_record,
                        "measurement": incremental_measurement,
                        "probe_edit": edit_info,
                        "apk_changed_from_cold": apk_changed,
                        "native_cold_compilation": False,
                        "native_build_executed_abis": native_build_executed_abis(
                            incremental_tasks
                        ),
                    }
                    results["runs"].append(incremental_run)
                finally:
                    restore_probe_edit(root, original)
                    edit_info["restored_sha256"] = measure.sha256_file(root / PROBE_FILE)
                    edit_info["restored"] = (
                        edit_info["restored_sha256"] == edit_info["sha256_before"]
                    )
                write_outputs(out, results)

        for variant, spec in VARIANTS.items():
            artifact_path = apks_dir / spec["artifact"]
            if not artifact_path.is_file():
                raise BenchmarkError(f"Missing final artifact {artifact_path.name}")
            digest = measure.sha256_file(artifact_path)
            (apks_dir / f"{spec['artifact']}.sha256").write_text(
                f"{digest}  {spec['artifact']}\n", encoding="utf-8"
            )
        write_outputs(out, results)
        return results
    except Exception as error:
        results["error"] = str(error)
        write_outputs(out, results)
        raise


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, required=True, help="output directory")
    parser.add_argument("--root", type=Path, default=ROOT, help="repository root")
    parser.add_argument("--gradlew", default="./gradlew", help="Gradle wrapper path")
    parser.add_argument("--abis", default="arm64-v8a,x86_64")
    parser.add_argument("--repeats", type=int, default=2)
    args = parser.parse_args(argv)
    try:
        abis = parse_abis(args.abis)
        if args.repeats < 2:
            parser.error("--repeats must be at least 2 for alternating matched repeats")
        results = run_comparison(
            args.root,
            args.out,
            gradlew=args.gradlew,
            abis=abis,
            repeats=args.repeats,
        )
    except BenchmarkError as error:
        print(f"::error::{error}", file=sys.stderr)
        return 1
    except ValueError as error:
        parser.error(str(error))
    print(f"Wrote {Path(args.out) / 'measurements' / 'results.json'}")
    print(f"Wrote {Path(args.out) / 'measurements' / 'summary.md'}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

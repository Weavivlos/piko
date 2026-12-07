#!/usr/bin/env python
"""Weavivlos/piko fork: build a patched X APK in one command (see FORK.md).

  python -X utf8 fork-tools/build.py all [--apkm X.apkm] [--keystore Morphe.keystore] [--run RUN_ID]
  python -X utf8 fork-tools/build.py mpp  [--run RUN_ID]   # download patches-bundle of the latest green "Fork build"
  python -X utf8 fork-tools/build.py apk  [--apkm X.apkm]  # Morphe CLI patch -> unsigned APK
  python -X utf8 fork-tools/build.py sign [--keystore K]   # zipalign + apksigner with Morphe Manager's key
  python -X utf8 fork-tools/build.py status                # what exists in the work dir
  python -X utf8 fork-tools/build.py --selftest            # replay recorded outputs in fork-tools/fixtures

Work dir: %LOCALAPPDATA%\\PikoNewX (override with PIKO_WORK). Expects there:
  x-<ver>.apkm (original X), morphe-cli\\morphe-desktop-*-all.jar, Morphe.keystore or Morphe.p12
  (exported from Morphe Manager: Settings > Signing key > Export; alias and password "Morphe").
Prints one OK/NG line per step; full logs go to <work>\\build\\*.log.
The keystore is only read in place; it is never printed or copied.
"""
import glob
import json
import os
import shutil
import subprocess
import sys
from typing import NamedTuple, Optional

WORK = os.environ.get("PIKO_WORK") or os.path.join(os.environ.get("LOCALAPPDATA", "."), "PikoNewX")
BUILD = os.path.join(WORK, "build")
HERE = os.path.dirname(os.path.abspath(__file__))
REPO = "Weavivlos/piko"
SDK = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk")
OUR_PATCH = "NewX: Filter posts by account keyword"
# Morphe Manager's Settings > Signing key > Export: older versions wrote Morphe.keystore,
# 2.6.0 writes Morphe.p12 (PKCS12, alias "morphe"; aliases are case-insensitive there).
KEYSTORE_NAMES = ("Morphe.keystore", "Morphe.p12")
JAVA_CANDIDATES = [
    os.environ.get("PIKO_JAVA", ""),
    r"C:\Program Files\Android\Android Studio\jbr\bin\java.exe",
    "java",
]


# ---- boundary types: external outputs become these once, nothing else reads raw fields ----

class Run(NamedTuple):
    run_id: str
    head_sha: str


class PatchResult(NamedTuple):
    success: bool
    version: str
    applied: tuple
    failed: tuple  # names (or raw text) of failed patches


def parse_runs(text: str) -> list:
    """`gh run list --json databaseId,headSha` -> [Run]. Unknown shapes give [] (caller says NG)."""
    try:
        raw = json.loads(text or "[]")
    except json.JSONDecodeError:
        return []
    runs = []
    for item in raw if isinstance(raw, list) else []:
        if isinstance(item, dict) and "databaseId" in item:
            runs.append(Run(str(item["databaseId"]), str(item.get("headSha", ""))))
    return runs


def parse_patch_result(raw) -> Optional[PatchResult]:
    """Morphe CLI `-r` result JSON -> PatchResult, or None when the shape is unknown."""
    if not isinstance(raw, dict) or "success" not in raw:
        return None

    def names(value):
        if isinstance(value, int):  # older CLI builds reported counts
            return tuple("?" for _ in range(value))
        out = []
        for entry in value if isinstance(value, list) else []:
            if isinstance(entry, str):
                out.append(entry)
            elif isinstance(entry, dict):
                out.append(str(entry.get("name") or entry.get("patch") or entry))
            else:
                out.append(str(entry))
        return tuple(out)

    return PatchResult(
        success=raw.get("success") is True,
        version=str(raw.get("packageVersion", "")),
        applied=names(raw.get("appliedPatches")),
        failed=names(raw.get("failedPatches")),
    )


# ---- helpers ----

def die(msg):
    print("NG " + msg)
    sys.exit(1)


def arg(name, default=None):
    if name in sys.argv:
        i = sys.argv.index(name)
        if i + 1 < len(sys.argv):
            return sys.argv[i + 1]
    return default


def newest(pattern):
    files = sorted(glob.glob(pattern), key=os.path.getmtime)
    return files[-1] if files else None


def java():
    for j in JAVA_CANDIDATES:
        if j and (shutil.which(j) or os.path.exists(j)):
            return j
    die("java not found (set PIKO_JAVA to a JDK 17+ java.exe)")


def build_tool(name):
    found = sorted(glob.glob(os.path.join(SDK, "build-tools", "*", name)))
    if not found:
        die(f"{name} not found under {SDK}\\build-tools")
    return found[-1]


def run(cmd, log, env=None):
    with open(log, "w", encoding="utf-8", errors="replace") as f:
        return subprocess.run(cmd, stdout=f, stderr=subprocess.STDOUT, env=env).returncode


# ---- steps ----

def step_mpp():
    run_id = arg("--run")
    if not run_id:
        out = subprocess.run(
            ["gh", "run", "list", "-R", REPO, "-w", "fork_build.yml", "-s", "success", "-L", "1",
             "--json", "databaseId,headSha"], capture_output=True, text=True)
        runs = parse_runs(out.stdout)
        if not runs:
            die("no successful Fork build run (push to feat/** first)")
        run_id = runs[0].run_id
    dest = os.path.join(BUILD, "mpp")
    # The artifact download took ~3 min (2026/12/7, 11.8 MB); reuse the bundle of the same run.
    marker = os.path.join(dest, "run-id.txt")
    cached = newest(os.path.join(dest, "*.mpp"))
    if cached and os.path.exists(marker):
        with open(marker, encoding="utf-8") as f:
            if f.read().strip() == str(run_id):
                print(f"OK mpp run={run_id} {os.path.basename(cached)} (cached)")
                return
    shutil.rmtree(dest, ignore_errors=True)
    os.makedirs(dest, exist_ok=True)
    code = subprocess.run(["gh", "run", "download", run_id, "-R", REPO, "-n", "patches-bundle", "-D", dest]).returncode
    mpp = newest(os.path.join(dest, "*.mpp"))
    if code != 0 or not mpp:
        die(f"download of run {run_id} failed")
    with open(marker, "w", encoding="utf-8") as f:
        f.write(str(run_id))
    print(f"OK mpp run={run_id} {os.path.basename(mpp)} {os.path.getsize(mpp) // 1024}KB")


def step_apk():
    mpp = newest(os.path.join(BUILD, "mpp", "*.mpp")) or die("no .mpp (run: build.py mpp)")
    apkm = arg("--apkm") or newest(os.path.join(WORK, "x-*.apkm")) or die(f"no x-*.apkm in {WORK}")
    cli = newest(os.path.join(WORK, "morphe-cli", "morphe-desktop-*-all.jar")) or die("no Morphe CLI jar")
    out = os.path.join(BUILD, "x-patched-unsigned.apk")
    result_path = os.path.join(BUILD, "patch-result.json")
    for f in (out, result_path):
        if os.path.exists(f):
            os.remove(f)
    # wait-cap: ok (patching a 100MB APKM takes about 55s of local CPU work)
    code = run([java(), "-jar", cli, "patch", "-p", mpp, "--unsigned", "-r", result_path, "-o", out, apkm],
               os.path.join(BUILD, "patch.log"))
    if code != 0 or not os.path.exists(result_path):
        die(f"Morphe CLI failed (exit {code}); see {BUILD}\\patch.log")
    with open(result_path, encoding="utf-8") as f:
        result = parse_patch_result(json.load(f))
    if result is None:
        die(f"unknown result format in {result_path} (record it under fork-tools/fixtures and update parse_patch_result)")
    if not result.success or result.failed:
        die(f"patching reported failures: {', '.join(result.failed) or 'success=false'}")
    mine = OUR_PATCH in result.applied
    print(f"OK apk {result.version} applied={len(result.applied)} failed=0 account-keyword={'yes' if mine else 'NO'}")
    if not mine:
        die("the account keyword patch was not applied")


def step_sign():
    unsigned = os.path.join(BUILD, "x-patched-unsigned.apk")
    if not os.path.exists(unsigned):
        die("no unsigned APK (run: build.py apk)")
    keystore = arg("--keystore") or default_keystore()
    if not keystore or not os.path.exists(keystore):
        die(f"no keystore ({' or '.join(KEYSTORE_NAMES)}) in {WORK} "
            "(export it from Morphe Manager: Settings > Signing key > Export)")
    aligned = os.path.join(BUILD, "x-patched-aligned.apk")
    signed = os.path.join(BUILD, "x-patched.apk")
    for f in (aligned, signed):
        if os.path.exists(f):
            os.remove(f)
    if run([build_tool("zipalign.exe"), "-f", "-p", "4", unsigned, aligned], os.path.join(BUILD, "zipalign.log")):
        die("zipalign failed")
    env = dict(os.environ, PIKO_KS_PASS=os.environ.get("PIKO_KEYSTORE_PASS", "Morphe"))
    code = run([build_tool("apksigner.bat"), "sign", "--ks", keystore, "--ks-key-alias", arg("--alias", "Morphe"),
                "--ks-pass", "env:PIKO_KS_PASS", "--key-pass", "env:PIKO_KS_PASS", "--out", signed, aligned],
               os.path.join(BUILD, "apksigner.log"), env=env)
    if code or not os.path.exists(signed):
        die(f"apksigner failed; see {BUILD}\\apksigner.log (alias/password are 'Morphe' for Morphe keystores)")
    os.remove(aligned)
    certs = subprocess.run([build_tool("apksigner.bat"), "verify", "--print-certs", signed],
                           capture_output=True, text=True).stdout
    sha = next((line.split(":", 1)[1].strip() for line in certs.splitlines() if "SHA-256" in line), "?")
    print(f"OK signed {signed} cert-sha256={sha[:16]}...")


def default_keystore() -> Optional[str]:
    """First Manager export present in the work dir (Manager 2.6.0 exports Morphe.p12)."""
    return next((p for p in (os.path.join(WORK, n) for n in KEYSTORE_NAMES) if os.path.exists(p)), None)


def step_status():
    for p in ("x-*.apkm", *KEYSTORE_NAMES, os.path.join("morphe-cli", "*.jar"),
              os.path.join("build", "mpp", "*.mpp"), os.path.join("build", "x-patched*.apk")):
        hits = glob.glob(os.path.join(WORK, p))
        print(("OK " if hits else "-- ") + p + (" " + ", ".join(os.path.basename(h) for h in hits) if hits else ""))


def selftest():
    fx = os.path.join(HERE, "fixtures")
    with open(os.path.join(fx, "gh-run-list-success.json"), encoding="utf-8") as f:
        runs = parse_runs(f.read())
    assert len(runs) == 1 and runs[0].run_id.isdigit(), runs
    with open(os.path.join(fx, "gh-run-list-empty.json"), encoding="utf-8") as f:
        assert parse_runs(f.read()) == []
    assert parse_runs("not json") == []
    with open(os.path.join(fx, "morphe-desktop-2.6.3-patch-result-ok.json"), encoding="utf-8") as f:
        ok = parse_patch_result(json.load(f))
    assert ok and ok.success and not ok.failed and OUR_PATCH in ok.applied and len(ok.applied) == 47, ok
    bad = parse_patch_result({"success": False, "failedPatches": [{"name": "X"}], "appliedPatches": 3})
    assert bad and not bad.success and bad.failed == ("X",) and len(bad.applied) == 3, bad
    assert parse_patch_result(["unexpected"]) is None
    print("selftest OK")


def main():
    if len(sys.argv) < 2 or sys.argv[1] in ("-h", "--help"):
        print(__doc__)
        return
    if sys.argv[1] == "--selftest":
        selftest()
        return
    os.makedirs(BUILD, exist_ok=True)
    steps = {"mpp": [step_mpp], "apk": [step_apk], "sign": [step_sign], "status": [step_status],
             "all": [step_mpp, step_apk, step_sign]}
    if sys.argv[1] not in steps:
        die(f"unknown command {sys.argv[1]}")
    for step in steps[sys.argv[1]]:
        step()


if __name__ == "__main__":
    main()

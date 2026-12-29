#!/usr/bin/env python
"""Weavivlos/piko fork: build a patched X APK in one command (see FORK.md).

  python -X utf8 fork-tools/build.py all [--apkm X.apkm] [--keystore Morphe.keystore] [--run RUN_ID]
  python -X utf8 fork-tools/build.py mpp  [--run RUN_ID]   # download patches-bundle of the green "Fork build" for HEAD
                                                           # (an older green run only if HEAD changed just *.md / fork-tools)
  python -X utf8 fork-tools/build.py apk  [--apkm X.apkm] [--disable "<patch name>"]  # Morphe CLI patch -> unsigned APK
  python -X utf8 fork-tools/build.py sign [--keystore K] [--out NAME.apk]  # zipalign + apksigner with Morphe Manager's key
                                                           # (--out for trial builds: keeps x-patched.apk for queued installs)
  python -X utf8 fork-tools/build.py status                # what exists in the work dir
  python -X utf8 fork-tools/build.py --selftest            # replay recorded outputs in fork-tools/fixtures

When X updates (FORK.md "When X updates"), run these first; each prints one NEXT line:
  python -X utf8 fork-tools/build.py upstream              # fetch upstream x-lite: new commits, supported X versions,
                                                           # upstream files the fork touches that upstream also changed
  python -X utf8 fork-tools/build.py merge                 # merge upstream/x-lite (no force push); lists conflicts
  python -X utf8 fork-tools/build.py probe [--apkm X.apkm] # are the strings the fork relies on still in X's dex?

Work dir: %LOCALAPPDATA%\\PikoNewX (override with PIKO_WORK). Expects there:
  x-<ver>.apkm (original X), morphe-cli\\morphe-desktop-*-all.jar, Morphe.keystore or Morphe.p12
  (exported from Morphe Manager: Settings > Signing key > Export; alias and password "Morphe").
Prints one OK/NG line per step; full logs go to <work>\\build\\*.log.
The keystore is only read in place; it is never printed or copied.
"""
import glob
import io
import json
import os
import re
import shutil
import zipfile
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
UPSTREAM = "upstream/x-lite"
CONSTANTS_KT = "patches/src/main/kotlin/app/crimera/patches/newx/utils/Constants.kt"
# Strings in X's dex the fork relies on. "patch" ones fail loudly in `build.py apk` (fingerprint);
# "runtime" ones break silently (the APK builds, posts just stop being hidden) -> check with `probe`.
# Exact = a whole dex string (enum constant names); otherwise a substring (toString labels).
ANCHORS = (
    ("Success(timelineType=", False, "patch", "hook point: NewXTimelineSuccessFingerprint"),
    (", timelineItems=", False, "patch", "hook point: parameter 2 = timeline items"),
    ("canonicalPost=", False, "runtime", "AccountKeywordReplies: the post itself (first canonicalPost)"),
    ("repliedToUserScreenName=", False, "runtime", "AccountKeywordReplies: whom a reply answers"),
    ("rePostedPost=", False, "runtime", "repost model (judged by the reposting account)"),
    (", screenName=", False, "runtime", "upstream author bridge (TimelineTextModelAdapterPatch)"),
    ("PostOptionsState(showOptionsDialog=", False, "patch", "post menu state (upstream post options)"),
    (", postAuthor=", False, "runtime", "AccountTimelineHideOption: author of the open menu"),
    ("current_user_id", True, "runtime", "CurrentAccount: X's stored signed-in account (rules per account)"),
    ("ReactWithVideo", True, "runtime", "AccountTimelineHideOption.CARRIER (post menu item carrier)"),
    ("Mute", True, "runtime", "AccountTimelineHideOption: item goes above Mute"),
    ("timeline_post", True, "patch", "PostHeaderGrokSpacingPatch (off by default): the post header Grok button"),
    (", isGrokAnalysisButtonEnabled=", False, "patch", "PostHeaderGrokMenuPatch: the post model's Grok button flag"),
    ("SendToGrokBot", True, "runtime", "GrokPostOption.CARRIER (post menu \"Ask Grok\" carrier)"),
    ("TimelineCursor(cursorType=", False, "runtime", "AccountKeywordShowMore: thread cursor toString"),
    ("ShowMore", True, "runtime", "AccountKeywordShowMore: the thread's \"Show more replies\" cursor type"),
    ("FOLLOWING", True, "runtime", "surfaceOf: timeline enum still exists"),
    ("NOTIFICATIONS", True, "runtime", "surfaceOf: NOTIFICATION prefix"),
    ("USER_PROFILE_POSTS_ONLY", True, "runtime", "surfaceOf: USER_PROFILE_ prefix"),
    ("IMMERSIVE_MEDIA_PLAYER_PROFILE", True, "runtime", "surfaceOf: profile"),
    ("CONVERSATION", True, "runtime", "surfaceOf: post detail"),
    ("HIDDEN_REPLIES", True, "runtime", "surfaceOf: post detail"),
    ("EDIT_HISTORY", True, "runtime", "surfaceOf: post detail"),
)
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


class Apkm(NamedTuple):
    version: str
    package: str


def parse_targets(kotlin: str) -> tuple:
    """Constants.kt text -> X versions listed in COMPATIBILITY_NEW_X targets (file order), () if absent."""
    m = re.search(r"COMPATIBILITY_NEW_X.*?targets\s*=\s*listOf\((.*?)\n\s*\)", kotlin or "", re.S)
    return tuple(re.findall(r'AppTarget\(\s*version\s*=\s*"([^"]+)"', m.group(1))) if m else ()


def parse_apkm_info(raw) -> Optional[Apkm]:
    """APKMirror bundle info.json -> Apkm, or None when the shape is unknown."""
    if not isinstance(raw, dict) or not raw.get("release_version"):
        return None
    return Apkm(str(raw["release_version"]), str(raw.get("pname", "")))


def parse_lines(text: str) -> list:
    """git --name-only / ls-tree output -> non-empty lines."""
    return [line.strip() for line in (text or "").splitlines() if line.strip()]


def missing_anchors(dex_blobs) -> list:
    """ANCHORS not found in any of the dex files (exact = a whole dex string entry, len < 128)."""
    missing = []
    for text, exact, kind, why in ANCHORS:
        raw = text.encode("utf-8")
        needle = bytes([len(text)]) + raw + b"\x00" if exact else raw
        if not any(needle in blob for blob in dex_blobs):
            missing.append((text, kind, why))
    return missing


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


def git(*args, timeout=30):
    """(returncode, stdout+stderr) of git in this repo; never prompts for credentials."""
    p = subprocess.run(["git", "-C", os.path.dirname(HERE), *args], capture_output=True, text=True,
                       encoding="utf-8", errors="replace", timeout=timeout,
                       env=dict(os.environ, GIT_TERMINAL_PROMPT="0"))
    return p.returncode, (p.stdout + p.stderr).strip()


def apkm_arg() -> str:
    """--apkm, else the newest x-*.apkm in WORK. A missing path stops here, not inside the CLI
    (a shell that ate the backslashes of %LOCALAPPDATA% gave the CLI C:UsersgochiAppData... on 2026/12/9)."""
    given = arg("--apkm")
    if given and not os.path.isfile(given):
        local = newest(os.path.join(WORK, "x-*.apkm"))
        die(f"apkm not found: {given}" + (f" (use --apkm {local.replace(os.sep, chr(47))})" if local else ""))
    return given or newest(os.path.join(WORK, "x-*.apkm")) or die(f"no x-*.apkm in {WORK}")


def apkm_version(path) -> Optional[Apkm]:
    with zipfile.ZipFile(path) as z:
        if "info.json" not in z.namelist():
            return None
        return parse_apkm_info(json.loads(z.read("info.json")))


# ---- steps ----

def bundle_neutral(path: str) -> bool:
    """Files that never change the patches bundle (.mpp)."""
    return path.endswith(".md") or path.startswith("fork-tools/")


def step_mpp():
    run_id = arg("--run")
    if not run_id:
        # The green run must be for the local HEAD. Taking "the latest green run" built an APK
        # without the new code while HEAD's run had failed (2026/12/10, back door). --run overrides.
        # A green run for an older commit is fine when HEAD only changed files that do not go into
        # the bundle (docs, fork-tools): no 4-minute CI wait after a doc commit.
        head = git("rev-parse", "HEAD")[1].strip()
        out = subprocess.run(
            ["gh", "run", "list", "-R", REPO, "-w", "fork_build.yml", "-s", "success",
             "-L", "1", "--json", "databaseId,headSha"], capture_output=True, text=True)
        runs = parse_runs(out.stdout)
        changed = []
        if runs and runs[0].head_sha != head:
            code, diff = git("diff", "--name-only", runs[0].head_sha, head)
            changed = parse_lines(diff) if code == 0 else ["(diff failed)"]
        if not runs or [p for p in changed if not bundle_neutral(p)]:
            die(f"no green Fork build for HEAD {head[:8]} (failed, running or not pushed): "
                f"gh run list -R {REPO} -c {head[:8]}; wait with gh run watch <id> --exit-status, "
                "fix and push, or pass --run <id> to build an older bundle on purpose")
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
    apkm = apkm_arg()
    cli = newest(os.path.join(WORK, "morphe-cli", "morphe-desktop-*-all.jar")) or die("no Morphe CLI jar")
    out = os.path.join(BUILD, "x-patched-unsigned.apk")
    result_path = os.path.join(BUILD, "patch-result.json")
    for f in (out, result_path):
        if os.path.exists(f):
            os.remove(f)
    # wait-cap: ok (patching a 100MB APKM takes about 55s of local CPU work)
    # --disable "<patch name>" (repeatable): build without that patch, e.g. a before/after screenshot.
    disabled = [sys.argv[i + 1] for i, a in enumerate(sys.argv[:-1]) if a == "--disable"]
    code = run([java(), "-jar", cli, "patch", "-p", mpp, "--unsigned", "-r", result_path, "-o", out,
                *[x for name in disabled for x in ("-d", name)], apkm],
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


# cap: 外 Android の versionCode(符号つき32bit int の最大)2147483647。元の 12.19.1 もこの値で Play の更新を止めていた
VERSION_CODE_MAX = 2147483647
ANDROID_VERSION_CODE_RES = 0x0101021B   # android:versionCode in the resource map


def _axml_str(data: bytes, off: int, utf8: bool) -> str:
    if utf8:   # u16 length (1-2 bytes), u8 length (1-2 bytes), bytes
        off += 2 if data[off] & 0x80 else 1
        n = data[off]
        if n & 0x80:
            n, off = ((n & 0x7F) << 8) | data[off + 1], off + 2
        else:
            off += 1
        return data[off:off + n].decode("utf-8", "replace")
    n = int.from_bytes(data[off:off + 2], "little")
    if n & 0x8000:
        n, off = ((n & 0x7FFF) << 16) | int.from_bytes(data[off + 2:off + 4], "little"), off + 4
    else:
        off += 2
    return data[off:off + 2 * n].decode("utf-16-le", "replace")


def find_version_code(axml: bytes) -> Optional[tuple]:
    """Binary AndroidManifest.xml -> (offset of the versionCode value, value) of the <manifest> element, or None.
    Parsed once at the boundary: string pool + resource map + the first start tag (2026/12/11: OPPO had X at
    versionCode 2147483647, so the 12.43 build (312430001) could only go in by uninstalling = losing the logins)."""
    import struct
    try:
        if struct.unpack_from("<H", axml, 0)[0] != 0x0003:
            return None
        pos, strings, resids = struct.unpack_from("<H", axml, 2)[0], [], ()
        while pos + 8 <= len(axml):
            ctype, hsize, csize = struct.unpack_from("<HHI", axml, pos)
            if csize < 8:
                return None
            if ctype == 0x0001:
                count, _styles, flags, sstart = struct.unpack_from("<IIII", axml, pos + 8)
                offs = struct.unpack_from(f"<{count}I", axml, pos + hsize)
                strings = [_axml_str(axml, pos + sstart + o, bool(flags & 0x100)) for o in offs]
            elif ctype == 0x0180:
                resids = struct.unpack_from(f"<{(csize - hsize) // 4}I", axml, pos + hsize)
            elif ctype == 0x0102:
                _ns, name, astart, asize, acount = struct.unpack_from("<IIHHH", axml, pos + hsize)
                if name >= len(strings) or strings[name] != "manifest":
                    return None
                for i in range(acount):
                    a = pos + hsize + astart + i * asize
                    _ans, aname, _raw, _size, _res0, dtype, val = struct.unpack_from("<IIIHBBI", axml, a)
                    named = aname < len(strings) and strings[aname] == "versionCode"
                    if (named or (aname < len(resids) and resids[aname] == ANDROID_VERSION_CODE_RES)) and dtype in (0x10, 0x11):
                        return a + 16, val
                return None
            pos += csize
    except (struct.error, IndexError):
        return None
    return None


def bump_version_code(src: str, dst: str, code: int) -> int:
    """Copy the APK with the manifest's versionCode set to `code` (other entries byte-identical, same compression).
    Returns the old versionCode. Sign after this (the signature covers the manifest)."""
    import struct
    with zipfile.ZipFile(src) as zi:
        axml = zi.read("AndroidManifest.xml")
        hit = find_version_code(axml)
        if not hit:
            die("versionCode not found in AndroidManifest.xml")
        new = axml[:hit[0]] + struct.pack("<I", code) + axml[hit[0] + 4:]
        with zipfile.ZipFile(dst, "w") as zo:
            for info in zi.infolist():
                zo.writestr(info, new if info.filename == "AndroidManifest.xml" else zi.read(info), compress_type=info.compress_type)
    return hit[1]


def step_sign():
    unsigned = os.path.join(BUILD, "x-patched-unsigned.apk")
    if not os.path.exists(unsigned):
        die("no unsigned APK (run: build.py apk)")
    keystore = arg("--keystore") or default_keystore()
    if not keystore or not os.path.exists(keystore):
        die(f"no keystore ({' or '.join(KEYSTORE_NAMES)}) in {WORK} "
            "(export it from Morphe Manager: Settings > Signing key > Export)")
    aligned = os.path.join(BUILD, "x-patched-aligned.apk")
    # --out: a trial build (e.g. with --disable) must not overwrite x-patched.apk, which a queued
    # phone_guard install (device offline) still points at (2026/12/10).
    signed = os.path.join(BUILD, arg("--out") or "x-patched.apk")
    for f in (aligned, signed):
        if os.path.exists(f):
            os.remove(f)
    # versionCode: max by default (like the 12.19.1 the phones started from), so an install never stops on
    # VERSION_DOWNGRADE (= uninstall = logins and Piko settings lost) and Play cannot offer its own X over it.
    want = arg("--version-code", "max")
    src = unsigned
    if want != "keep":
        src = os.path.join(BUILD, "x-patched-vc.apk")
        old = bump_version_code(unsigned, src, VERSION_CODE_MAX if want == "max" else int(want))
        print(f"OK version-code {old} -> {VERSION_CODE_MAX if want == 'max' else int(want)}")
    if run([build_tool("zipalign.exe"), "-f", "-p", "4", src, aligned], os.path.join(BUILD, "zipalign.log")):
        die("zipalign failed")
    if src != unsigned:
        os.remove(src)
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


def step_upstream():
    """Where the fork stands against upstream x-lite, and the one next step."""
    # wait-cap: ok (network fetch of upstream x-lite; a few seconds, 90s cap for a slow line)
    code, out = git("fetch", "upstream", "x-lite", timeout=90)
    if code:
        die(f"git fetch upstream x-lite failed: {out[-200:]}")
    behind = int(git("rev-list", "--count", f"HEAD..{UPSTREAM}")[1] or 0)
    base = git("merge-base", "HEAD", UPSTREAM)[1]
    up_targets = parse_targets(git("show", f"{UPSTREAM}:{CONSTANTS_KT}")[1])
    here_targets = parse_targets(git("show", f"HEAD:{CONSTANTS_KT}")[1])
    upstream_files = set(parse_lines(git("ls-tree", "-r", "--name-only", UPSTREAM)[1]))
    touched = [f for f in parse_lines(git("diff", "--name-only", base, "HEAD")[1]) if f in upstream_files]
    changed_upstream = set(parse_lines(git("diff", "--name-only", base, UPSTREAM)[1]))
    risky = [f for f in touched if f in changed_upstream]
    marks = len(parse_lines(git("grep", "-h", "Weavivlos fork", "HEAD", "--", *touched)[1])) if touched else 0
    new_x = [v for v in up_targets if v not in here_targets]
    latest = up_targets[-1] if up_targets else "?"
    print(f"OK upstream new-commits={behind} supported-X={','.join(up_targets) or '?'} new-X={','.join(new_x) or '-'}")
    print(f"OK fork touches {len(touched)} upstream files ({marks} lines marked 'Weavivlos fork'); "
          f"also changed upstream (conflict candidates): {', '.join(os.path.basename(f) for f in risky) or 'none'}")
    local = {}
    for p in glob.glob(os.path.join(WORK, "x-*.apkm")):
        info = apkm_version(p)
        if info:
            local[info.version] = p
    print(f"OK local APKM: {', '.join(sorted(local)) or 'none'}")
    if behind:
        print("NEXT python -X utf8 fork-tools/build.py merge   (then git push -> CI 'Fork build')")
    if latest not in local:
        print(f"NEXT get X {latest} APKM into {WORK} as x-{latest}.apkm (APKMirror, skill x-twitter-know-how "
              "piko-install), then build.py probe --apkm <it>")
    if not behind and latest in local:
        print(f"NEXT nothing to merge; build with: python -X utf8 fork-tools/build.py all --apkm {local[latest]}")


def step_merge():
    """Merge upstream x-lite into the fork branch (a normal push, no force push needed)."""
    if git("status", "--porcelain", "--untracked-files=no")[1]:
        die("uncommitted changes in the piko repo; commit them first")
    branch = git("rev-parse", "--abbrev-ref", "HEAD")[1]
    code, out = git("merge", "--no-edit", UPSTREAM, timeout=60)
    if code == 0:
        print(f"OK merged {UPSTREAM} into {branch}: {(parse_lines(out) or ['?'])[-1]}")
        print("NEXT git push origin " + branch + "  -> gh run watch (CI 'Fork build': tests + .mpp), then build.py probe")
        return
    conflicts = parse_lines(git("diff", "--name-only", "--diff-filter=U")[1])
    print(f"NG merge conflicts ({len(conflicts)}): {', '.join(conflicts) or out[-200:]}")
    print("NEXT keep both sides (fork lines end with 'Weavivlos fork'; FORK.md 'Upstream touch points' says what "
          "each one does) -> git add <files> -> git commit --no-edit; give up with git merge --abort")
    sys.exit(1)


def step_probe():
    """Are the strings the fork relies on still in the new X? Catches silent runtime breaks before building."""
    apkm = apkm_arg()
    info = apkm_version(apkm)
    with zipfile.ZipFile(apkm) as z:
        with zipfile.ZipFile(io.BytesIO(z.read("base.apk"))) as base:
            dex = [base.read(n) for n in base.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
    supported = parse_targets(git("show", f"HEAD:{CONSTANTS_KT}")[1])
    version = info.version if info else "?"
    missing = missing_anchors(dex)
    print(f"OK probe X {version} dex={len(dex)} anchors={len(ANCHORS) - len(missing)}/{len(ANCHORS)} "
          f"supported-by-this-branch={'yes' if version in supported else 'NO'}")
    for text, kind, why in missing:
        print(f"NG missing {kind} anchor '{text}' ({why})")
    if missing:
        print("NEXT FORK.md 'When X updates' step for each missing anchor (find the new label/name, fix the code + test)")
        sys.exit(1)
    if version not in supported:
        print("NEXT upstream does not list this X yet: build.py upstream / wait for upstream (do not patch from scratch)")
    else:
        print(f"NEXT python -X utf8 fork-tools/build.py all --apkm {apkm}")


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
    with open(os.path.join(fx, "newx-constants-12.43.kt.txt"), encoding="utf-8") as f:
        targets = parse_targets(f.read())
    assert targets[-1] == "12.43.0-prod.01" and len(targets) == 5, targets
    assert parse_targets("") == () and parse_targets("val OTHER = 1") == ()
    with open(os.path.join(fx, "apkm-info-12.41.0.json"), encoding="utf-8") as f:
        apkm = parse_apkm_info(json.load(f))
    assert apkm == Apkm("12.41.0-prod.01", "com.twitter.android"), apkm
    assert parse_apkm_info([]) is None and parse_apkm_info({"pname": "x"}) is None
    assert parse_lines(" a\n\nb \n") == ["a", "b"]
    assert bundle_neutral("FORK.md") and bundle_neutral("fork-tools/build.py")
    assert not bundle_neutral("extensions/newx/src/main/java/A.java") and not bundle_neutral("patches/x.kt")
    full = b"".join((bytes([len(t)]) + t.encode() + b"\x00") if exact else t.encode() for t, exact, _, _ in ANCHORS)
    assert missing_anchors([full]) == []
    gone = full.replace(b"repliedToUserScreenName=", b"repliedTo=")
    assert [m[0] for m in missing_anchors([gone])] == ["repliedToUserScreenName="]
    renamed = full.replace(bytes([12]) + b"CONVERSATION\x00", bytes([13]) + b"CONVERSATION2\x00")
    assert [m[0] for m in missing_anchors([renamed])] == ["CONVERSATION"]
    # versionCode in a binary manifest (UTF-16 string pool, like X's): found by name, and by resource id when names are stripped
    import struct

    def axml(names, vc_name_idx, value=312430001):
        pool = b"".join(struct.pack("<H", len(s)) + s.encode("utf-16-le") + b"\0\0" for s in names)
        offs, o = [], 0
        for s in names:
            offs.append(o); o += 2 + 2 * len(s) + 2
        pool += b"\0" * (-len(pool) % 4)
        sp_h = 28 + 4 * len(names)
        sp = struct.pack("<HHIIIIII", 1, 28, sp_h + len(pool), len(names), 0, 0, sp_h, 0) + struct.pack(f"<{len(names)}I", *offs) + pool
        rm = struct.pack("<HHI", 0x0180, 8, 8 + 4 * 2) + struct.pack("<II", 0x0101021C, ANDROID_VERSION_CODE_RES)
        attr = struct.pack("<IIIHBBI", 0xFFFFFFFF, vc_name_idx, 0xFFFFFFFF, 8, 0, 0x10, value)
        el = struct.pack("<HHIII", 0x0102, 16, 16 + 20 + 20, 1, 0xFFFFFFFF) + struct.pack("<IIHHHHHH", 0xFFFFFFFF, 2, 20, 20, 1, 0, 0, 0) + attr
        body = sp + rm + el
        return struct.pack("<HHI", 3, 8, 8 + len(body)) + body

    m = axml(["versionName", "versionCode", "manifest"], 1)
    off, val = find_version_code(m)
    assert val == 312430001 and struct.unpack_from("<I", m, off)[0] == 312430001, (off, val)
    stripped = axml(["", "", "manifest"], 1)          # name gone, resource map still says android:versionCode
    assert find_version_code(stripped)[1] == 312430001
    assert find_version_code(axml(["versionName", "other", "manifest"], 0)) is None   # android:versionName -> do not touch
    assert find_version_code(b"junk") is None and find_version_code(m[:40]) is None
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
             "all": [step_mpp, step_apk, step_sign],
             "upstream": [step_upstream], "merge": [step_merge], "probe": [step_probe]}
    if sys.argv[1] not in steps:
        die(f"unknown command {sys.argv[1]}")
    for step in steps[sys.argv[1]]:
        step()


if __name__ == "__main__":
    main()

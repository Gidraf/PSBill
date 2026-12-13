#!/usr/bin/env python3
"""
Ajiriwa app builder agent (runs on the CVPAP server as a systemd service).

  • every few seconds: tells CVPAP it is online and claims the next build job
    (jobs are created by the super-admin: partner + app + modules);
  • builds only what the super-admin picks (partner + app). Automatic builds on new commits (AUTO_APPS,
    presets) are off: CVPAP refuses them unless APP_AUTO_BUILDS=1 there (owner 2026-12-13);
  • a job: fetch code → get the signing key from CVPAP (kept encrypted there,
    written to a private temp dir only for the build) → build in Docker with the
    job's modules → verify the signature → upload the APK → CVPAP marks it DONE
    and assigns it to the partner.

Only the Python standard library is used. Settings come from the environment
(EnvironmentFile written by setup.sh): CVPAP_URL, BUILDER_TOKEN, REPO_DIR, BRANCH,
BUILDER_NAME, IMAGE, VERSION_OFFSET, VERSION_PREFIX, AUTO_APPS, PRESET_EVERY_HOURS, STATE_DIR.
"""
import collections
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.request
import uuid
import base64
import io
import hashlib

CVPAP_URL = os.environ.get("CVPAP_URL", "https://api.ajiriwa.gidraf.dev").rstrip("/")
TOKEN = os.environ.get("BUILDER_TOKEN", "")
REPO_DIR = os.environ.get("REPO_DIR", "/opt/psbill-build/PSBill")
BRANCH = os.environ.get("BRANCH", "main")
NAME = os.environ.get("BUILDER_NAME") or os.uname().nodename
IMAGE = os.environ.get("IMAGE", "psbill-android-builder")
VERSION_OFFSET = int(os.environ.get("VERSION_OFFSET", "100"))
VERSION_PREFIX = os.environ.get("VERSION_PREFIX", "1")
AUTO_APPS = os.environ.get("AUTO_APPS", "").split()   # owner 2026-12-13: no automatic builds by default
# apps built twice: attendant (business phone, SMS/calls/GPS) and owner (no sensitive permission)
VARIANT_APPS = {"ajiriwa"}
# Per-business-type preset builds (list from CVPAP, e.g. Ajiriwa for CV / shop / housing): built after
# the full builds, at most once per this many hours so the builder is not busy all day. 0 = never.
PRESET_EVERY_HOURS = float(os.environ.get("PRESET_EVERY_HOURS", "24"))
STATE_DIR = os.environ.get("STATE_DIR", "/opt/psbill-build/state")
POLL = 5
FETCH_EVERY = 120

state = {"busy": False, "head": None}


def log(*a):
    print(time.strftime("[%F %T]"), *a, flush=True)


# ── CVPAP API ────────────────────────────────────────────────────────────────

def api(path, body=None, method=None, raw=None, headers=None, timeout=60):
    h = {"X-Builder-Token": TOKEN, **(headers or {})}
    data = raw
    if body is not None:
        data = json.dumps(body).encode()
        h["Content-Type"] = "application/json"
    req = urllib.request.Request(CVPAP_URL + path, data=data, method=method or ("POST" if data is not None else "GET"), headers=h)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            txt = r.read().decode() or "{}"
            return r.status, (json.loads(txt) if txt.strip() else {})
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read().decode() or "{}")
        except Exception:
            return e.code, {}


def upload(job_id, apk_path, fields):
    """multipart/form-data POST of the APK + fields."""
    boundary = "----ajiriwa" + uuid.uuid4().hex
    parts = []
    for k, v in fields.items():
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode())
    with open(apk_path, "rb") as f:
        apk = f.read()
    parts.append((f'--{boundary}\r\nContent-Disposition: form-data; name="apk"; filename="app-release.apk"\r\n'
                  f"Content-Type: application/vnd.android.package-archive\r\n\r\n").encode() + apk + b"\r\n")
    parts.append(f"--{boundary}--\r\n".encode())
    return api(f"/api/v1/app-builds/worker/jobs/{job_id}/finish", raw=b"".join(parts), method="POST",
               headers={"Content-Type": f"multipart/form-data; boundary={boundary}"}, timeout=600)


# ── git ──────────────────────────────────────────────────────────────────────

def git(*args):
    return subprocess.run(["git", "-C", REPO_DIR, *args], check=True, capture_output=True, text=True).stdout.strip()


def fetch_head():
    git("fetch", "--quiet", "origin", BRANCH)
    return git("rev-parse", f"origin/{BRANCH}")


def checkout_latest():
    git("checkout", "--quiet", BRANCH)
    git("reset", "--quiet", "--hard", f"origin/{BRANCH}")
    git("clean", "-qfd", "-e", "local.properties")
    commit = git("rev-parse", "HEAD")
    count = int(git("rev-list", "--count", "HEAD"))
    return commit, VERSION_OFFSET + count


# ── one build ────────────────────────────────────────────────────────────────

STAGES = [
    (re.compile(r"Downloading|Download https?://"), "Downloading build tools"),
    (re.compile(r"compiling modules"), "Selecting modules"),
    (re.compile(r":compile\w*Kotlin"), "Compiling"),
    (re.compile(r":(merge|process)\w*Resources"), "Preparing resources"),
    (re.compile(r":(dex|mergeDex|minify)\w*"), "Converting code"),
    (re.compile(r":package\w*"), "Packaging"),
    (re.compile(r"apksigner|Verifies"), "Checking the signature"),
    (re.compile(r"BUILD SUCCESSFUL"), "Built"),
]


def progress(job_id, stage=None, lines=None, commit=None):
    body = {}
    if stage:
        body["stage"] = stage
    if lines is not None:
        body["log"] = "\n".join(lines)
    if commit:
        body["git_commit"] = commit
    try:
        api(f"/api/v1/app-builds/worker/jobs/{job_id}/progress", body)
    except Exception as e:
        log("progress failed:", e)


def ensure_image(jid, tail):
    """Build the Android image when it is missing (never built, or removed by a prune)
    or when tools/server-build/Dockerfile changed. Docker would otherwise try to pull
    IMAGE from Docker Hub, where it doesn't exist."""
    ctx = os.path.join(REPO_DIR, "tools", "server-build")
    with open(os.path.join(ctx, "Dockerfile"), "rb") as f:
        want = hashlib.sha256(f.read()).hexdigest()[:16]
    have = subprocess.run(["docker", "image", "inspect", "-f", '{{index .Config.Labels "psbill.dockerfile"}}', IMAGE],
                          capture_output=True, text=True)
    if have.returncode == 0 and have.stdout.strip() == want:
        return
    why = "missing" if have.returncode != 0 else "out of date"
    log(f"build image {IMAGE} {why}: building it")
    progress(jid, "Preparing the build image (first time takes about 10 minutes)")
    p = subprocess.Popen(["docker", "build", "--label", f"psbill.dockerfile={want}", "-t", IMAGE, ctx],
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
    last = 0.0
    for line in p.stdout:
        tail.append(line.rstrip())
        if time.time() - last > 5:
            progress(jid, "Preparing the build image (first time takes about 10 minutes)", list(tail)[-60:])
            last = time.time()
    if p.wait() != 0:
        raise RuntimeError(f"could not build the Docker image {IMAGE} (see log); check disk space and internet on the build server")


WINE_IMAGE = os.environ.get("WINE_IMAGE", "ajiriwa-winagent-builder")


def ensure_wine_image(jid, tail):
    """Build the PyInstaller-in-Wine image once (from Dockerfile.winebuild next to
    this script). Lets the Linux build server produce a Windows .exe with no manual
    setup; Docker would otherwise try to pull a non-existent image."""
    ctx = os.path.dirname(os.path.abspath(__file__))
    df = os.path.join(ctx, "Dockerfile.winebuild")
    with open(df, "rb") as f:
        want = hashlib.sha256(f.read()).hexdigest()[:16]
    have = subprocess.run(["docker", "image", "inspect", "-f",
                           '{{index .Config.Labels "ajiriwa.dockerfile"}}', WINE_IMAGE],
                          capture_output=True, text=True)
    if have.returncode == 0 and have.stdout.strip() == want:
        return
    progress(jid, "Preparing the Windows build image (first time takes ~15 minutes)")
    p = subprocess.Popen(["docker", "build", "--label", f"ajiriwa.dockerfile={want}",
                          "-f", df, "-t", WINE_IMAGE, ctx],
                         stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
    for line in p.stdout:
        tail.append(line.rstrip())
    if p.wait() != 0:
        raise RuntimeError(f"could not build the Windows build image {WINE_IMAGE} (see log)")


def build_winagent(job):
    """Compile ajiriwa-agent.exe from the CVPAP agent source using PyInstaller in Wine.
    The source is fetched from CVPAP (no PSBill checkout needed); no token is baked in."""
    jid = job["id"]
    tail = collections.deque(maxlen=120)
    work = tempfile.mkdtemp(prefix="winagent-")
    try:
        progress(jid, "Fetching the agent source")
        req = urllib.request.Request(CVPAP_URL + "/api/v1/win-agent/worker/payload",
                                     headers={"X-Builder-Token": TOKEN})
        with urllib.request.urlopen(req, timeout=120) as r:
            zbytes = r.read()
        src = os.path.join(work, "src")
        os.makedirs(src, exist_ok=True)
        import zipfile
        with zipfile.ZipFile(io.BytesIO(zbytes)) as z:
            z.extractall(src)
        ensure_wine_image(jid, tail)

        # read the agent version for a friendly name
        name = "1.0"
        try:
            m = re.search(r'AGENT_VERSION\s*=\s*"([^"]+)"', open(os.path.join(src, "agent.py")).read())
            if m:
                name = m.group(1)
        except Exception:
            pass
        code = int(time.time())

        progress(jid, f"Compiling ajiriwa-agent.exe v{name}")
        cmd = ["docker", "run", "--rm", "-v", f"{src}:/src", "-w", "/src", WINE_IMAGE,
               "sh", "-c", "wine python -m PyInstaller --onefile --noconsole --clean "
               "--name ajiriwa-agent --hidden-import collectors --hidden-import executor "
               "--hidden-import httpc --hidden-import outbox agent.py"]
        p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        last = 0.0
        for line in p.stdout:
            tail.append(line.rstrip())
            if time.time() - last > 3:
                progress(jid, None, list(tail)[-60:])
                last = time.time()
        if p.wait() != 0:
            raise RuntimeError("PyInstaller failed")
        exe = os.path.join(src, "dist", "ajiriwa-agent.exe")
        if not os.path.exists(exe):
            raise RuntimeError("ajiriwa-agent.exe not produced")
        progress(jid, "Uploading", list(tail)[-60:])
        status, res = upload(jid, exe, {"version_code": code, "version_name": name,
                                        "notes": "Windows agent", "log": "\n".join(list(tail)[-60:])})
        if status >= 300:
            raise RuntimeError(f"upload refused: {res.get('error') or status}")
        log(f"job {jid}: ajiriwa-agent.exe v{name} ready")
    except Exception as e:
        log(f"job {jid} (winagent) failed: {e}")
        try:
            api(f"/api/v1/app-builds/worker/jobs/{jid}/finish", {"error": str(e)[:1500], "log": "\n".join(list(tail)[-80:])})
        except Exception:
            pass
    finally:
        shutil.rmtree(work, ignore_errors=True)


BRAND_ICON_MAX = 5 * 1024 * 1024


def write_brand(app, brand):
    """<repo>/<app>/build/brand/{brand.properties, icon.png} for a white-label build (paths as seen in Docker)."""
    d = os.path.join(REPO_DIR, app, "build", "brand")
    shutil.rmtree(d, ignore_errors=True)
    os.makedirs(d, exist_ok=True)
    icon = ""
    url = str(brand.get("icon_url") or "")
    if url.startswith("https://") or url.startswith("http://"):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "ajiriwa-builder"}),
                                        timeout=30) as r:
                data = r.read(BRAND_ICON_MAX + 1)
            if len(data) <= BRAND_ICON_MAX and (data[:8] == b"\x89PNG\r\n\x1a\n" or data[:3] == b"\xff\xd8\xff"):
                with open(os.path.join(d, "icon.png"), "wb") as f:
                    f.write(data)
                icon = f"/src/{app}/build/brand/icon.png"
        except Exception as e:
            log(f"brand icon not downloaded ({e}): building with the colour only")

    def prop(v):   # java.util.Properties escaping, ASCII only
        v = str(v or "").encode("ascii", "ignore").decode()
        return v.replace("\\", "\\\\").replace("\n", " ").replace("=", "\\=").replace(":", "\\:")
    with open(os.path.join(d, "brand.properties"), "w", encoding="ascii") as f:
        f.write(f"name={prop(brand.get('name'))}\ncolor={prop(brand.get('color'))}\nicon={icon}\n")


def run_job(job):
    jid, app = job["id"], job["app"]
    if app == "winagent":
        build_winagent(job)
        return
    modules = ",".join(job.get("modules") or [])
    # attendant (default) | owner: the owner build of ajiriwa has no sensitive Android permission
    variant = job.get("variant") or "attendant"
    if variant not in ("attendant", "owner"):
        variant = "attendant"
    tail = collections.deque(maxlen=120)
    tmp = tempfile.mkdtemp(prefix="apk-sign-")
    os.chmod(tmp, 0o700)
    try:
        progress(jid, "Getting the latest code")
        fetch_head()
        commit, code = checkout_latest()
        ensure_image(jid, tail)
        name = f"{VERSION_PREFIX}.{code}"
        progress(jid, f"Building v{name} {variant if app in VARIANT_APPS else ''} ({modules or 'all modules'})", commit=commit)

        status, sig = api("/api/v1/app-builds/worker/signing")
        if status != 200:
            raise RuntimeError(f"signing key unavailable: {sig.get('error') or status}")
        ks_path = os.path.join(tmp, "release.p12")
        with open(ks_path, "wb") as f:
            f.write(base64.b64decode(sig["keystore_b64"]))
        os.chmod(ks_path, 0o600)

        mod_flag = f"-P{app}.modules={modules}" if modules else ""
        if app in VARIANT_APPS:
            mod_flag += f" -P{app}.variant={variant}"
        branded = bool(job.get("brand")) and app == "ajiriwa"
        if branded:
            # white label (CVPAP app_brand): the partner's name, colour and logo; read by ajiriwa/build.gradle.kts
            write_brand(app, job["brand"])
            mod_flag += f" -P{app}.brandFile=/src/{app}/build/brand/brand.properties"
        inner = (
            "set -e\n"
            "printf 'sdk.dir=/opt/android-sdk\\n' > local.properties\n"
            # gradle.properties carries a macOS-only truststore flag: override the JVM args
            f"./gradlew --no-daemon --console=plain '-Dorg.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8' "
            f"-PappVersionCode={code} -PappVersionName={name} {mod_flag} :{app}:assembleRelease\n"
            "BT=$(ls -d /opt/android-sdk/build-tools/* | sort -V | tail -1)\n"
            f"$BT/apksigner verify --print-certs {app}/build/outputs/apk/release/{app}-release.apk\n"
        )
        env = dict(os.environ, ANDROID_KEYSTORE_PASSWORD=sig["password"], ANDROID_KEY_PASSWORD=sig["password"],
                   ANDROID_KEY_ALIAS=sig["alias"])
        cmd = ["docker", "run", "--rm", "-v", f"{REPO_DIR}:/src", "-v", "psbill-gradle-cache:/root/.gradle",
               "-v", f"{tmp}:/keys:ro", "-e", "ANDROID_KEYSTORE_PATH=/keys/release.p12",
               "-e", "ANDROID_KEYSTORE_PASSWORD", "-e", "ANDROID_KEY_PASSWORD", "-e", "ANDROID_KEY_ALIAS",
               IMAGE, "bash", "-c", inner]
        p = subprocess.Popen(cmd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, bufsize=1)
        last_sent, stage = 0.0, None
        for line in p.stdout:
            line = line.rstrip()
            if sig["password"] in line:
                line = line.replace(sig["password"], "***")
            tail.append(line)
            for rx, label in STAGES:
                if rx.search(line):
                    stage = label
            if time.time() - last_sent > 3:
                progress(jid, stage, list(tail)[-60:])
                last_sent = time.time()
        rc = p.wait()
        if rc != 0:
            raise RuntimeError(f"build failed (exit {rc})")
        apk = os.path.join(REPO_DIR, app, "build", "outputs", "apk", "release", f"{app}-release.apk")
        if not os.path.exists(apk):
            raise RuntimeError("signed APK not found")
        progress(jid, "Uploading", list(tail)[-60:])
        subject = git("log", "-1", "--pretty=%s")[:300]
        status, res = upload(jid, apk, {"version_code": code, "version_name": name, "git_commit": commit,
                                        "notes": subject, "variant": variant, "branded": "1" if branded else "",
                                        "log": "\n".join(list(tail)[-60:])})
        if status >= 300:
            raise RuntimeError(f"upload refused: {res.get('error') or status}")
        log(f"job {jid}: {app} {variant} v{name} ready ({modules or 'all'})")
    except Exception as e:
        log(f"job {jid} failed: {e}")
        try:
            api(f"/api/v1/app-builds/worker/jobs/{jid}/finish", {"error": str(e)[:1500], "log": "\n".join(list(tail)[-80:])})
        except Exception:
            pass
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
        shutil.rmtree(os.path.join(REPO_DIR, app, "build", "brand"), ignore_errors=True)


# ── main loop ────────────────────────────────────────────────────────────────

def heartbeat_loop():
    while True:
        try:
            api("/api/v1/app-builds/worker/heartbeat", {"name": NAME, "head_commit": state["head"], "busy": state["busy"]})
        except Exception as e:
            log("heartbeat failed:", e)
        time.sleep(10)


def auto_builds(head):
    """New commits on main → full builds (CVPAP answers DONE if already built)."""
    marker = os.path.join(STATE_DIR, "auto-head")
    if open(marker).read().strip() == head if os.path.exists(marker) else False:
        return
    ok = True
    for app in AUTO_APPS:
        for variant in (("attendant", "owner") if app in VARIANT_APPS else ("attendant",)):
            # name the commit: the heartbeat may not have reported it yet, and CVPAP would answer with the old build
            try:
                status, res = api("/api/v1/app-builds/worker/jobs", {"app": app, "modules": "all", "reason": "AUTO",
                                                                     "variant": variant, "head_commit": head})
            except Exception as e:
                status, res = 0, {"error": str(e)}
            ok = ok and status == 200
            log(f"auto build {app} {variant}: {res.get('status', status)}")
    if not ok:   # CVPAP restarting (deploy = 502): try again on the next fetch instead of skipping this commit
        log("auto builds not all queued; retrying next round")
        return
    with open(marker, "w") as f:
        f.write(head)


def auto_preset_builds(head):
    """The default app of each business type (CVPAP /worker/presets). Queued after the full builds,
    so those come first; CVPAP answers DONE at once when that preset is already built from this commit."""
    if PRESET_EVERY_HOURS <= 0:
        return
    marker = os.path.join(STATE_DIR, "auto-presets")
    try:
        last_head, last_at = open(marker).read().split()
        if last_head == head or time.time() - float(last_at) < PRESET_EVERY_HOURS * 3600:
            return
    except (OSError, ValueError):
        pass
    status, res = api("/api/v1/app-builds/worker/presets")
    if status != 200:
        log(f"presets unavailable: {res.get('error') or status}")
        return
    for p in res.get("items") or []:
        status, job = api("/api/v1/app-builds/worker/jobs",
                          {"app": p["app"], "modules": p["modules"], "reason": "AUTO",
                           "variant": p.get("variant") or "attendant", "head_commit": head})
        log(f"preset build {p['app']} {p.get('variant') or 'attendant'} {','.join(p.get('business_types') or [])}: {job.get('status', status)}")
    with open(marker, "w") as f:
        f.write(f"{head} {time.time()}")


_SELF_HASH = None


def _self_hash():
    try:
        with open(os.path.abspath(__file__), "rb") as f:
            return hashlib.sha256(f.read()).hexdigest()
    except OSError:
        return None


def restart_if_changed():
    """A build checks out the latest main, which may carry a newer builder_agent.py: run that one
    (before this, a new agent needed a hand restart on the build server)."""
    now = _self_hash()
    if _SELF_HASH and now and now != _SELF_HASH:
        log("builder_agent.py changed on main: restarting with the new code")
        os.execv(sys.executable, [sys.executable, os.path.abspath(__file__)] + sys.argv[1:])


def main():
    global _SELF_HASH
    _SELF_HASH = _self_hash()
    if not TOKEN:
        sys.exit("BUILDER_TOKEN is not set (run setup.sh)")
    os.makedirs(STATE_DIR, exist_ok=True)
    threading.Thread(target=heartbeat_loop, daemon=True).start()
    log(f"builder {NAME} watching {CVPAP_URL} ({REPO_DIR} @ {BRANCH})")
    last_fetch = 0.0
    while True:
        try:
            if time.time() - last_fetch > FETCH_EVERY:
                state["head"] = fetch_head()
                last_fetch = time.time()
                if AUTO_APPS:
                    auto_builds(state["head"])
                    auto_preset_builds(state["head"])
            # variants=True: this agent passes -P<app>.variant, so CVPAP may hand it owner builds
            # brands=True: this agent applies white-label name / colour / icon (app_brand), so CVPAP may hand it those
            status, job = api("/api/v1/app-builds/worker/claim", {"name": NAME, "variants": True, "brands": True})
            if status == 200 and job.get("id"):
                state["busy"] = True
                log(f"job {job['id']}: {job['app']} {job.get('modules')}")
                run_job(job)
                state["busy"] = False
                restart_if_changed()
                continue
        except Exception as e:
            log("loop error:", e)
            state["busy"] = False
        time.sleep(POLL)


if __name__ == "__main__":
    main()

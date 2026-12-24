"""Installs the APK on an emulator, reads a local manga and reports crashes and timings."""

import base64
import io
import pathlib
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

from PIL import Image, ImageDraw

PKG = sys.argv[2]
OUT = pathlib.Path("emulator-results")
OUT.mkdir(exist_ok=True)
shots = 0


def adb(*args, check=False):
    return subprocess.run(["adb", *args], capture_output=True, text=True, errors="replace", check=check).stdout


def sh(command):
    return adb("shell", command)


def shot(name):
    global shots
    shots += 1
    data = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout
    (OUT / f"{shots:02d}-{name}.png").write_bytes(data)
    # A small copy in the log, readable without downloading the artifact
    small = Image.open(io.BytesIO(data)).convert("RGB")
    small.thumbnail((400, 800))
    buffer = io.BytesIO()
    small.save(buffer, "JPEG", quality=60)
    print(f"SHOT {name} {base64.b64encode(buffer.getvalue()).decode()}")


def nodes():
    for _ in range(4):
        sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml")
        text = sh("cat /sdcard/ui.xml")
        if "<hierarchy" in text:
            return list(ET.fromstring(text[text.index("<") :]).iter("node"))
        time.sleep(1)
    return []


def tap(*labels, timeout=30):
    """Taps the first of the labels found, in order of preference."""
    end = time.time() + timeout
    while True:
        found = nodes()
        for label in labels:
            for node in found:
                texts = (node.get("text", ""), node.get("content-desc", ""))
                if any(t.strip().lower() == label.lower() for t in texts):
                    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
                    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
                    time.sleep(1.5)
                    return label
        if time.time() > end:
            return None
        time.sleep(1)


def must_tap(*labels, timeout=30):
    label = tap(*labels, timeout=timeout)
    if label is None:
        shot("stuck")
        texts = [n.get("text") or n.get("content-desc") for n in nodes()]
        fail(f"none of {labels} on screen; visible: {[t for t in texts if t]}")
    return label


def crash_log():
    return adb("logcat", "-d", "-b", "crash")


def fail(reason):
    print("RESULT: FAILED -", reason)
    print(crash_log()[-6000:])
    (OUT / "logcat.txt").write_text(adb("logcat", "-d"))
    sys.exit(1)


def make_manga():
    root = pathlib.Path("manga/MihonTest/local/Prova Manga")
    for chapter in (1, 2):
        folder = root / f"Chapter {chapter}"
        folder.mkdir(parents=True, exist_ok=True)
        for page in range(1, 21):
            image = Image.effect_noise((1080, 2400), 60).convert("RGB")
            draw = ImageDraw.Draw(image)
            draw.rectangle((90, 200, 990, 700), fill=(20, 60, 120))
            draw.text((150, 330), f"Cap {chapter}  Pag {page}", fill="white", font_size=110)
            image.save(folder / f"{page:03d}.jpg", quality=85)
    adb("push", "manga/MihonTest", "/sdcard/", check=True)


def cold_starts(count=5):
    times = []
    for _ in range(count):
        sh(f"am force-stop {PKG}")
        time.sleep(2)
        match = re.search(r"TotalTime: (\d+)", sh(f"am start -W -n {PKG}/eu.kanade.tachiyomi.ui.main.MainActivity"))
        times.append(int(match.group(1)) if match else None)
        time.sleep(3)
    return times


def use_webtoon_mode():
    sh(f"am force-stop {PKG}")
    path = f"/data/data/{PKG}/shared_prefs/{PKG}_preferences.xml"
    sh(f"""sed -i 's#</map>#<int name="pref_default_reading_mode_key" value="4" /></map>#' {path}""")


def frames(label, action):
    sh(f"dumpsys gfxinfo {PKG} reset")
    action()
    stats = sh(f"dumpsys gfxinfo {PKG}")
    for key in ("Total frames rendered", "Janky frames", "50th percentile", "90th percentile", "99th percentile"):
        match = re.search(rf"^{key}: .*$", stats, re.M)
        print(f"  {label}: {match.group(0) if match else key + ' n/a'}")


def swipes(count):
    for _ in range(count):
        sh("input swipe 540 1900 540 500 180")
        time.sleep(0.25)


adb("root")
adb("wait-for-device")
for scale in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
    sh(f"settings put global {scale} 0")
sh("settings put secure immersive_mode_confirmations confirmed")
make_manga()
print("install:", subprocess.run(["adb", "install", "-r", sys.argv[1]], capture_output=True, text=True))
sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
adb("logcat", "-c")

sh(f"am start -W -n {PKG}/eu.kanade.tachiyomi.ui.main.MainActivity")
time.sleep(8)
shot("first-launch")
must_tap("Next")
must_tap("Select a folder")
shot("folder-picker")
must_tap("MihonTest")
must_tap("Use this folder")
must_tap("Allow")
for _ in range(4):
    if must_tap("Get started", "Next") == "Get started":
        break
time.sleep(3)
shot("home")

print("cold start ms:", cold_starts())
use_webtoon_mode()
sh(f"am start -W -n {PKG}/eu.kanade.tachiyomi.ui.main.MainActivity")
time.sleep(5)
must_tap("Browse")
must_tap("Local source")
time.sleep(5)
shot("source-with-badge")
print("texts:", [n.get("text") for n in nodes() if n.get("text")])
must_tap("Prova Manga")
time.sleep(4)
shot("manga")
must_tap("Chapter 1")
time.sleep(5)
shot("reader")
frames("reader scroll", lambda: swipes(20))
shot("reader-scrolled")
frames("into next chapter", lambda: swipes(25))
shot("reader-next-chapter")

if not sh(f"pidof {PKG}").strip():
    fail("the app is not running any more")
crashes = crash_log()
if PKG in crashes:
    fail("the app crashed")
(OUT / "logcat.txt").write_text(adb("logcat", "-d"))
print("RESULT: OK - no crashes")

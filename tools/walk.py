#!/usr/bin/env python3
"""Walks the real app on an emulator: the core, an addon, a film, the next tab. Pictures go to walk/."""
import http.server, json, os, re, subprocess, sys, threading, time
import xml.etree.ElementTree as ET

PKG = "org.pyfold.yolostream"
os.makedirs("walk/site", exist_ok=True)
failed = []

def adb(*a, **k):
    return subprocess.run(["adb", *a], capture_output=True, timeout=60, **k).stdout

def shot(name):
    open(f"walk/{name}.png", "wb").write(adb("exec-out", "screencap", "-p"))

def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/u.xml")
    try:
        return list(ET.fromstring(adb("exec-out", "cat", "/sdcard/u.xml")).iter("node"))
    except ET.ParseError:
        return []

def find(pattern, wait=20):
    end = time.time() + wait
    while time.time() < end:
        for n in nodes():
            if re.search(pattern, n.get("text", "") + "|" + n.get("content-desc", "")):
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
                return (x1 + x2) // 2, (y1 + y2) // 2
        time.sleep(0.5)
    return None

def tap(pattern, wait=20):
    at = find(pattern, wait)
    if at:
        adb("shell", "input", "tap", *map(str, at))
        time.sleep(0.8)
    return at

def check(name, ok):
    print(("ok    " if ok else "FAIL  ") + name, flush=True)
    if not ok:
        failed.append(name)

hits = []

class Addon(http.server.SimpleHTTPRequestHandler):
    """A small addon with one film. SimpleHTTPRequestHandler knows no ranges, so they are done here."""
    def do_GET(self):
        hits.append(self.path)
        film = {"id": "yolotest1", "type": "movie", "name": "Test film", "genres": ["Drama"], "runtime": "80 min"}
        stream = {"name": "Test 1080p", "description": "1080p 0.1 GB rus", "url": "http://10.0.2.2:7000/film.mp4"}
        dead = {"name": "Dead 1080p", "description": "1080p 5 GB rus", "url": "http://10.0.2.2:7000/none.mp4", "behaviorHints": {"bingeGroup": "x"}}
        answers = {
            "/manifest.json": {"id": "org.pyfold.test", "version": "1.0.0", "name": "Walk addon", "description": "For the walk", "types": ["movie"], "resources": ["catalog", "meta", "stream", "subtitles"],
                               "catalogs": [{"type": "movie", "id": "walk", "name": "Walk"}], "idPrefixes": ["yolotest"]},
            "/catalog/movie/walk.json": {"metas": [film]}, "/meta/movie/yolotest1.json": {"meta": film},
            "/stream/movie/yolotest1.json": {"streams": [dead, stream]},
            "/subtitles/movie/yolotest1.json": {"subtitles": [{"id": "1", "lang": "rus", "url": "http://10.0.2.2:7000/s.srt"}]},
        }
        if self.path in answers:
            return self.give(200, json.dumps(answers[self.path]).encode(), "application/json")
        if self.path == "/s.srt":
            return self.give(200, "1\n00:00:00,100 --> 00:01:00,000\nСубтитр\n".encode(), "text/plain")
        if self.path == "/film.mp4":
            data = open("walk/site/film.mp4", "rb").read()
            m = re.match(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
            if not m:
                return self.give(200, data, "video/mp4")
            a, b = int(m[1]), int(m[2] or len(data) - 1)
            return self.give(206, data[a:b + 1], "video/mp4", f"bytes {a}-{b}/{len(data)}")
        self.give(404, b"", "text/plain")

    def give(self, code, body, kind, span=None):
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Accept-Ranges", "bytes")
        if span:
            self.send_header("Content-Range", span)
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, *a):
        pass

subprocess.run("ffmpeg -v error -y -f lavfi -i testsrc2=s=1280x720:r=30 -f lavfi -i sine=440 -t 60 -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a ac3 -movflags +faststart walk/site/film.mp4", shell=True, check=True)
threading.Thread(target=http.server.ThreadingHTTPServer(("0.0.0.0", 7000), Addon).serve_forever, daemon=True).start()

print(adb("install", "-r", "YoloStream-x86_64.apk").decode().strip())
adb("shell", "cmd", "locale", "set-app-locales", PKG, "--locales", "ru-RU")
adb("logcat", "-c")
print(adb("shell", "am", "start", "-W", "-n", f"{PKG}/.IconViolet").decode())
check("shelves from Cinemeta", find("Популярное", 45))
time.sleep(4)
shot("1-home")

adb("shell", "am", "start", "-a", "android.intent.action.VIEW", "-d", "stremio://10.0.2.2:7000/manifest.json", PKG)
check("addon is offered", find("Walk addon", 20))
shot("2-offer")
tap("^Установить", 5)
check("addon is asked for its catalogue", any(time.sleep(0.5) or "/catalog/movie/walk.json" in hits for _ in range(30)))
time.sleep(4)
check("addons tab", tap("Дополнения", 10) and find("10.0.2.2", 10))
shot("3-addons")

tap("Поиск", 10)
time.sleep(5)
shot("4-find")
tap("^Главная", 10)
film = None
for _ in range(14):
    film = find("Test film", 1)
    if film:
        break
    adb("shell", "input", "swipe", "500", "1700", "500", "700", "250")
check("the shelf of the addon", film)
if film:
    # the bar floats over the last shelf
    if film[1] > 1900:
        adb("shell", "input", "swipe", "500", "1500", "500", "1000", "300")
        time.sleep(1)
    tap("Test film", 5)
    check("title page", find("^Смотреть", 15))
    time.sleep(2)
    shot("5-title")
    tap("^Смотреть", 5)
    time.sleep(9)
    shot("6-player")
    check("the dead source was tried first", "/none.mp4" in hits)
    check("the living one took over", "/film.mp4" in hits)
    state = adb("shell", "dumpsys", "media_session").decode()
    check("the film plays", re.search(r"state=(PLAYING|3)", state))
    adb("shell", "input", "tap", "1200", "300")
    time.sleep(0.6)
    shot("7-panel")
    adb("shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(3)
    shot("8-back")

log = adb("logcat", "-d").decode(errors="replace")
open("walk/log.txt", "w").write("\n".join(l for l in log.splitlines() if re.search(r"AndroidRuntime|core_panic|libc  |DEBUG|Engine|yolostream", l)))
check("no crash", not re.search(r"FATAL EXCEPTION|core_panic|Fatal signal", log) and adb("shell", "pidof", PKG).strip())
sys.exit(1 if failed else 0)

#!/usr/bin/env python3
"""Rooms for watching together. Everything lives in memory and nothing is logged.

A room is made only by the owner of the server (with the token of Lampac); whoever has its code may join,
pause, seek and talk. What is played is set by the one who made it.
"""
import hmac, html, json, os, re, secrets, threading, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

ROOMS, PEOPLE, IDLE, MOST = 50, 8, 3 * 3600, 16384
rooms, change = {}, threading.Condition()


def ms():
    return int(time.time() * 1000)


def token():
    path = os.environ.get('TOKEN_FILE')
    return open(path).read().strip() if path else os.environ.get('TOKEN', '')


def media_ok(m):
    return isinstance(m, dict) and str(m.get('url', '')).startswith(('https://', 'http://'))


def position(r, now):
    moving = r['playing'] and not r['waiting']
    return r['at'] + (now - r['stamp'] if moving else 0)


def settle(r, now):
    """Freezes the clock while somebody is still loading, and lets it go afterwards."""
    for k in [k for k, p in r['people'].items() if now - p['seen'] > 8000]:
        del r['people'][k]
        r['v'] += 1
    waiting = any(p['since'] and now - p['since'] < 20000 for p in r['people'].values())
    if waiting != r['waiting']:
        r['at'], r['stamp'] = position(r, now), now
        r['waiting'] = waiting
        r['v'] += 1


def view(r, now):
    return {k: r[k] for k in ('v', 'media', 'n', 'playing', 'at', 'stamp', 'by', 'waiting', 'said')} | {'now': now, 'people': len(r['people'])}


def person(r, me, now):
    if me not in r['people']:
        if len(r['people']) >= PEOPLE:
            return None
        r['people'][me] = {'seen': now, 'since': 0}
        r['v'] += 1
    p = r['people'][me]
    p['seen'] = now
    return p


def sweep(now):
    for code in [c for c, r in rooms.items() if now - r['used'] > IDLE * 1000]:
        del rooms[code]


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    timeout = 40

    def log_message(self, *a):
        pass

    def answer(self, code, body, kind='application/json'):
        raw = body.encode() if isinstance(body, str) else json.dumps(body, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header('Content-Type', kind + '; charset=utf-8')
        self.send_header('Content-Length', str(len(raw)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Referrer-Policy', 'no-referrer')
        self.end_headers()
        self.wfile.write(raw)

    def body(self):
        n = int(self.headers.get('Content-Length') or 0)
        if not 0 < n <= MOST:
            self.close_connection = True
            return None
        try:
            x = json.loads(self.rfile.read(n))
            return x if isinstance(x, dict) else None
        except ValueError:
            return None

    def do_GET(self):
        u = urlparse(self.path)
        page = re.fullmatch(r'/r/([\w-]{8,32})', u.path)
        if page:
            return self.answer(200, PAGE.replace('CODE', html.escape(page[1])), 'text/html')
        m = re.fullmatch(r'/rooms/([\w-]{8,32})', u.path)
        if not m:
            return self.answer(404, {'error': 'нет такого'})
        q = parse_qs(u.query)
        me, seen = q.get('me', [''])[0][:32], int(q.get('v', ['-1'])[0] or -1)
        end = time.time() + 20
        with change:
            while True:
                r, now = rooms.get(m[1]), ms()
                if not r:
                    return self.answer(404, {'error': 'Комната закрыта'})
                settle(r, now)
                if r['v'] != seen or time.time() >= end:
                    break
                change.wait(1)
            r['used'] = now
            if me and not person(r, me, now):
                return self.answer(403, {'error': 'В комнате нет мест'})
            out = view(r, now)
        self.answer(200, out)

    def do_POST(self):
        path = urlparse(self.path).path
        x = self.body()
        if x is None:
            return self.answer(400, {'error': 'не то'})
        now = ms()
        if path == '/rooms':
            t = token()
            if not t or not hmac.compare_digest(self.headers.get('X-Token', '').encode(), t.encode()):
                return self.answer(403, {'error': 'Комнаты создаёт только хозяин сервера'})
            if not media_ok(x.get('media')):
                return self.answer(400, {'error': 'нечего смотреть'})
            with change:
                sweep(now)
                if len(rooms) >= ROOMS:
                    return self.answer(503, {'error': 'Слишком много комнат'})
                code, key = secrets.token_urlsafe(9), secrets.token_urlsafe(18)
                rooms[code] = {'v': 1, 'media': x['media'], 'n': 1, 'playing': bool(x.get('playing')), 'at': int(x.get('at') or 0),
                               'stamp': now, 'by': '', 'waiting': False, 'said': [], 'people': {}, 'key': key, 'used': now}
            return self.answer(200, {'room': code, 'key': key})
        m = re.fullmatch(r'/rooms/([\w-]{8,32})', path)
        with change:
            r = rooms.get(m[1]) if m else None
            if not r:
                return self.answer(404, {'error': 'Комната закрыта'})
            me = str(x.get('me', ''))[:32]
            p = person(r, me, now) if me else None
            if not p:
                return self.answer(403, {'error': 'В комнате нет мест'})
            r['used'] = now
            owner = hmac.compare_digest(str(x.get('key', '')).encode(), r['key'].encode())
            if 'loading' in x:
                p['since'] = (p['since'] or now) if x['loading'] else 0
            if owner and x.get('close'):
                del rooms[m[1]]
                change.notify_all()
                return self.answer(200, {})
            if owner and media_ok(x.get('media')):
                r['media'], r['n'] = x['media'], r['n'] + 1
                r['v'] += 1
            if isinstance(x.get('at'), int) and isinstance(x.get('playing'), bool):
                r['at'], r['playing'], r['stamp'], r['by'] = max(0, x['at']), x['playing'], now, me
                r['v'] += 1
            text = str(x.get('say', '')).strip()[:120]
            if text:
                last = r['said'][-1]['id'] if r['said'] else 0
                r['said'] = (r['said'] + [{'id': last + 1, 'me': me, 'text': text}])[-10:]
                r['v'] += 1
            settle(r, now)
            out = view(r, now)
            change.notify_all()
        self.answer(200, out)


PAGE = '''<!doctype html><html lang="ru"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Смотреть вместе</title><style>body{font:18px system-ui;background:#141218;color:#e6e0e9;display:grid;place-items:center;min-height:90vh;margin:0;padding:24px;text-align:center}
a{display:block;background:#d0bcff;color:#381e72;padding:20px 32px;border-radius:28px;text-decoration:none;font-weight:600;margin:24px 0}code{font-size:22px}</style>
<main><h1>Тебя зовут смотреть вместе</h1><a href="yolostream://room/CODE">Открыть в YoloStream</a><p>Приложения нет? Поставь YoloStream и нажми кнопку снова.</p><p>Код комнаты: <code>CODE</code></p></main></html>'''

if __name__ == '__main__':
    ThreadingHTTPServer.daemon_threads = True
    ThreadingHTTPServer((os.environ.get('HOST', '127.0.0.1'), int(os.environ.get('PORT', 9119))), Handler).serve_forever()

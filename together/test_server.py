import json, os, sys, threading, time, urllib.request as u, urllib.error
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import server
os.environ['TOKEN'] = 'secret'
s = server.ThreadingHTTPServer(('127.0.0.1', 0), server.Handler)
threading.Thread(target=s.serve_forever, daemon=True).start()
B = 'http://127.0.0.1:%d' % s.server_port


def ask(path, body=None, h={}):
    try:
        r = u.urlopen(u.Request(B + path, json.dumps(body).encode() if body is not None else None, h), timeout=30)
        return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def j(*a):
    c, b = ask(*a)
    return c, json.loads(b)


media = {'url': 'https://x/a.m3u8', 'title': 'Дюна'}
assert j('/rooms', {'media': media}, {'X-Token': 'no'})[0] == 403
assert j('/rooms', {'media': {'url': 'file:///etc'}}, {'X-Token': 'secret'})[0] == 400
c, room = j('/rooms', {'media': media, 'at': 1000, 'playing': True}, {'X-Token': 'secret'})
assert c == 200
p = '/rooms/' + room['room']
c, a = j(p + '?me=host&v=-1')
assert a['people'] == 1 and a['playing'] and a['media']['title'] == 'Дюна'
c, b = j(p, {'me': 'guest', 'playing': False, 'at': 5000})
assert b['at'] == 5000 and not b['playing'] and b['by'] == 'guest' and b['people'] == 2
assert j(p, {'me': 'guest', 'media': {'url': 'https://evil/'}})[1]['media'] == media, 'a guest cannot change the film'
assert j(p, {'me': 'host', 'key': room['key'], 'media': {'url': 'https://x/b'}})[1]['n'] == 2
j(p, {'me': 'guest', 'playing': True, 'at': 5000})
w = j(p, {'me': 'guest', 'loading': True})[1]
assert w['waiting']
time.sleep(0.3)
g = j(p, {'me': 'guest', 'loading': False})[1]
assert not g['waiting'] and g['at'] - w['at'] < 100, 'the clock stands while somebody loads'
assert j(p, {'me': 'host', 'say': 'ого'})[1]['said'][-1]['text'] == 'ого'
v = j(p, {'me': 'host'})[1]['v']
threading.Timer(0.5, lambda: j(p, {'me': 'guest', 'say': 'да'})).start()
t = time.time()
assert j(p + '?me=host&v=%d' % v)[1]['said'][-1]['text'] == 'да' and time.time() - t < 3, 'long poll wakes at once'
for i in range(10):
    last = j(p, {'me': 'n%d' % i})[0]
assert last == 403
assert ask('/r/' + room['room'])[1].decode().count(room['room']) == 2
assert ask('/r/<script>x')[0] == 404
assert j(p, {'me': 'host', 'key': room['key'], 'close': True})[0] == 200 and j(p + '?me=host')[0] == 404
print('server ok')

#!/usr/bin/env python3
"""LibreTemp server: stores the readings synced by the LibreTemp app and serves the web UI.

Its API is compatible with the defunct backend of the original BeUno implant app
(api.beuno.es), so that app works with it too.

Python standard library only. Storage: one SQLite file. Put it behind a TLS
reverse proxy (Nginx Proxy Manager, Caddy, Traefik...): passwords and tokens
travel in clear text over plain HTTP.

Usage:
  python libretemp_server.py serve                     # HTTP on $LIBRETEMP_PORT (default 8080)
  python libretemp_server.py adduser EMAIL PASSWORD    # create a confirmed account
  python libretemp_server.py passwd EMAIL PASSWORD     # change a password
  python libretemp_server.py export EMAIL > temps.csv  # dump all readings as CSV

API reference: docs/BACKEND_API.md
"""
import csv
import hashlib
import hmac
import json
import mimetypes
import os
import re
import secrets
import sqlite3
import statistics
import sys
import time
import threading
import uuid
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

try:
    from zoneinfo import ZoneInfo
except ImportError:  # pragma: no cover
    ZoneInfo = None


def env(name, default):
    return os.environ.get('LIBRETEMP_' + name, default)


def env_bool(name, default):
    return str(env(name, default)).strip().lower() in ('1', 'true', 'yes', 'on')


DB_PATH = env('DB', '/data/libretemp.db')
PORT = int(env('PORT', '8080'))
# Value hard-coded in the original app (Config.ApiKey), also sent by LibreTemp. Empty = do not check.
API_KEY = env('API_KEY', '86c995e5e0f54e72a0b35562d231e327')
ALLOW_REGISTRATION = env_bool('ALLOW_REGISTRATION', True)
AUTO_VERIFY = env_bool('AUTO_VERIFY', True)
WEB_UI = env_bool('WEB', True)
for _ext, _type in (('.js', 'text/javascript'), ('.css', 'text/css'), ('.svg', 'image/svg+xml'), ('.ttf', 'font/ttf')):
    mimetypes.add_type(_type, _ext)
WEB_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'web')
# The original server computed EstimatedValue from RawValue with an unknown algorithm.
ESTIMATE_OFFSET = float(env('ESTIMATE_OFFSET', '0'))
ACCESS_TTL = timedelta(hours=float(env('ACCESS_TOKEN_HOURS', '24')))
REFRESH_TTL = timedelta(days=float(env('REFRESH_TOKEN_DAYS', '365')))
MIN_RECORDS = 3  # the app itself uses 3 as MinRecords for its offline baseline
MAX_BODY = 5 * 1024 * 1024  # bytes; the app syncs 200 readings (well under 100 kB) at a time
SENTINEL = -2147483648.0  # EstimatedValue sent by the app = "please compute"

# DayPeriods flags and the hour ranges of TemperatureReadingViewModel.GetTemperaturePeriod.
PERIODS = {'Morning': 1, 'Day': 2, 'Afternoon': 4, 'Evening': 8, 'Night': 16}


def period_of(local_hour):
    if 6 <= local_hour < 9: return 1
    if 9 <= local_hour < 12: return 2
    if 12 <= local_hour < 18: return 4
    if 18 <= local_hour < 22: return 8
    return 16


def parse_period(s):
    """Accepts the enum as the app formats it: 'Morning', 'Morning, Day', 'All' or a number."""
    if s.isdigit(): return int(s)
    if s.lower() == 'all': return 31
    v = 0
    for part in s.split(','):
        v |= {k.lower(): f for k, f in PERIODS.items()}.get(part.strip().lower(), 0)
    return v


# ----------------------------------------------------------------- time helpers
def now():
    return datetime.now(timezone.utc)


def iso(dt):
    return dt.astimezone(timezone.utc).strftime('%Y-%m-%dT%H:%M:%S.%f')[:-3] + 'Z'


def parse_dt(s):
    if not s: return now()
    s = s.strip().replace('Z', '+00:00')
    s = re.sub(r'(\.\d{6})\d+', r'\1', s)  # .NET sends 7 fractional digits
    dt = datetime.fromisoformat(s)
    return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)


def local_hour(t):
    dt = parse_dt(t.get('Date'))
    tz = t.get('TimeZoneId')
    if ZoneInfo and tz:
        try: dt = dt.astimezone(ZoneInfo(tz))
        except Exception: pass
    return dt.hour


# ----------------------------------------------------------------- storage
_local = threading.local()


def db():
    if not hasattr(_local, 'conn'):
        os.makedirs(os.path.dirname(os.path.abspath(DB_PATH)), exist_ok=True)
        c = sqlite3.connect(DB_PATH, timeout=30)
        c.row_factory = sqlite3.Row
        c.execute('PRAGMA journal_mode=WAL')
        c.executescript('''
            CREATE TABLE IF NOT EXISTS users(id TEXT PRIMARY KEY, email TEXT UNIQUE COLLATE NOCASE, pw TEXT,
                confirmed INTEGER, created TEXT, code INTEGER);
            CREATE TABLE IF NOT EXISTS tokens(token TEXT PRIMARY KEY, user_id TEXT, kind TEXT, expires TEXT);
            CREATE TABLE IF NOT EXISTS devices(id TEXT PRIMARY KEY, user_id TEXT, data TEXT);
            CREATE TABLE IF NOT EXISTS temperatures(id TEXT, user_id TEXT, device_id TEXT,
                date TEXT, data TEXT, PRIMARY KEY(user_id, id));
            CREATE TABLE IF NOT EXISTS errors(id TEXT PRIMARY KEY, user_id TEXT, data TEXT);
            CREATE TABLE IF NOT EXISTS resets(email TEXT PRIMARY KEY COLLATE NOCASE, code INTEGER, token TEXT,
                expires TEXT);
            CREATE TABLE IF NOT EXISTS installations(id TEXT PRIMARY KEY, data TEXT);
        ''')
        migrate(c)
        c.execute('CREATE INDEX IF NOT EXISTS t_dev ON temperatures(user_id, device_id, date)')
        _local.conn = c
    return _local.conn


def migrate(c):
    """Up to 1.1 the key of temperatures was id alone: a user could overwrite the reading of another one.
    The key is now (user_id, id). LibreTemp derives the id from the reading, so the same phone synced to
    two accounts legitimately sends the same ids twice: each account keeps its own copy."""
    def old_key():
        return [r['name'] for r in c.execute('PRAGMA table_info(temperatures)') if r['pk']] == ['id']
    if not old_key(): return
    with c:  # one transaction: all or nothing
        c.execute('BEGIN IMMEDIATE')
        if not old_key(): return  # another thread did it while this one waited for the lock
        c.execute('CREATE TABLE temperatures_new(id TEXT, user_id TEXT, device_id TEXT, date TEXT, data TEXT, '
                  'PRIMARY KEY(user_id, id))')
        c.execute('INSERT INTO temperatures_new SELECT id, user_id, device_id, date, data FROM temperatures ORDER BY rowid')
        c.execute('DROP TABLE temperatures')
        c.execute('ALTER TABLE temperatures_new RENAME TO temperatures')


def hash_pw(pw, salt=None):
    salt = salt or secrets.token_hex(16)
    return salt + '$' + hashlib.pbkdf2_hmac('sha256', pw.encode(), salt.encode(), 200_000).hex()


def check_pw(pw, stored):
    salt = stored.split('$', 1)[0]
    return hmac.compare_digest(hash_pw(pw, salt), stored)


def new_code():
    return secrets.randbelow(900000) + 100000


def user_info(u):
    return {'UserId': u['id'], 'UserName': u['email'], 'Email': u['email'], 'EmailConfirmed': bool(u['confirmed']),
            'RegistrationDate': u['created'], 'UserRoles': ['User']}


def issue_tokens(user_id):
    c = db()
    access, refresh = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
    a_exp, r_exp = now() + ACCESS_TTL, now() + REFRESH_TTL
    c.execute('INSERT INTO tokens VALUES(?,?,?,?)', (access, user_id, 'access', iso(a_exp)))
    c.execute('INSERT INTO tokens VALUES(?,?,?,?)', (refresh, user_id, 'refresh', iso(r_exp)))
    c.execute('DELETE FROM tokens WHERE expires < ?', (iso(now()),))
    c.commit()
    return access, a_exp, refresh, r_exp


def login_response(u):
    access, a_exp, refresh, r_exp = issue_tokens(u['id'])
    return {'UserInfo': user_info(u), 'ConsentRevoked': False, 'Token': access, 'ExpirationDate': iso(a_exp),
            'RefreshToken': refresh, 'RefreshTokenExpirationDate': iso(r_exp)}


def create_user(email, password, confirmed):
    u = {'id': str(uuid.uuid4()), 'email': email.strip(), 'pw': hash_pw(password), 'confirmed': int(confirmed),
         'created': iso(now()), 'code': new_code()}
    db().execute('INSERT INTO users VALUES(:id,:email,:pw,:confirmed,:created,:code)', u)
    db().commit()
    return db().execute('SELECT * FROM users WHERE id=?', (u['id'],)).fetchone()


# ----------------------------------------------------------------- temperatures
def estimate(t):
    if t.get('EstimatedValue') in (None, SENTINEL) or t.get('EstimatedValue', 0) < -1000:
        t['EstimatedValue'] = round(float(t.get('RawValue') or 0) + ESTIMATE_OFFSET, 4)
    return t


def save_temperature(uid, t):
    check_body(t, 'Id', 'DeviceId', 'Date')
    t = mark_simulated(estimate(dict(t)))
    t['Id'] = t.get('Id') or str(uuid.uuid4())
    t['Date'] = iso(parse_dt(t.get('Date')))
    db().execute('INSERT OR REPLACE INTO temperatures VALUES(?,?,?,?,?)',
                 (t['Id'], uid, t.get('DeviceId'), t['Date'], json.dumps(t)))
    return t


SIMULATED_PREFIX = 'E004015053494D'  # LibreTemp's virtual implants ('SIMU' BeUno, 'SIMT' Thermo) and simulate_implant.py


def mark_simulated(t):
    """Readings of the virtual implants carry Simulated=true (older ones are recognised by their DeviceId)."""
    t['Simulated'] = bool(t.get('Simulated')) or str(t.get('DeviceId') or '').upper().startswith(SIMULATED_PREFIX)
    return t


def temperatures(uid, device_id=None):
    if device_id:
        rows = db().execute('SELECT data FROM temperatures WHERE user_id=? AND device_id=? COLLATE NOCASE '
                            'ORDER BY date, rowid', (uid, device_id))
    else:
        rows = db().execute('SELECT data FROM temperatures WHERE user_id=? ORDER BY date, rowid', (uid,))
    return [mark_simulated(json.loads(r['data'])) for r in rows]


def period_info(temps, flag):
    vals = [t['EstimatedValue'] for t in temps if period_of(local_hour(t)) == flag]
    vals = vals[-60:]  # rolling baseline
    avg = statistics.fmean(vals) if vals else 0.0
    spread = max(0.3, 2 * statistics.pstdev(vals)) if len(vals) >= 2 else 0.5
    return {'DayPeriod': flag, 'CurrentRecords': len(vals), 'MinRecords': MIN_RECORDS,
            'Progress': min(1.0, len(vals) / MIN_RECORDS), 'AverageTemperature': round(avg, 3),
            'LowerBound': round(avg - spread, 3) if vals else 0.0, 'UpperBound': round(avg + spread, 3) if vals else 0.0}


def baseline(uid, device_id, mask=31):
    temps = temperatures(uid, device_id)
    return [period_info(temps, f) for f in PERIODS.values() if f & mask]


def by_period(temps, mask):
    out = {}
    for name, f in PERIODS.items():
        if f & mask:
            out[name] = [t for t in temps if period_of(local_hour(t)) == f]
    return out


# ----------------------------------------------------------------- HTTP
class HttpError(Exception):
    def __init__(self, status, message=''):
        super().__init__(message)
        self.status, self.message = status, message


def check_body(b, *text_keys):
    """400 unless b is a JSON object whose text_keys are strings, null or absent."""
    if not isinstance(b, dict): raise HttpError(400, 'JSON object expected')
    for k in text_keys:
        if not isinstance(b.get(k), (str, type(None))): raise HttpError(400, k + ' must be a string')


def check_list(b):
    if not isinstance(b, (list, type(None))): raise HttpError(400, 'JSON array expected')


ROUTES = []


def route(method, pattern, auth=True):
    def deco(fn):
        ROUTES.append((method, re.compile('^' + pattern + '$', re.I), auth, fn))
        return fn
    return deco


class Handler(BaseHTTPRequestHandler):
    server_version = 'LibreTempServer/1.2'
    protocol_version = 'HTTP/1.1'

    def log_message(self, fmt, *args):
        sys.stderr.write('%s %s\n' % (self.log_date_time_string(), fmt % args))

    def _send(self, status, body=None):
        data = b'' if body is None else json.dumps(body).encode()
        self.send_response(status)
        if body is not None: self.send_header('Content-Type', 'application/json; charset=utf-8')
        self.send_header('Content-Length', str(len(data)))
        self.send_header('X-Content-Type-Options', 'nosniff')
        if self.close_connection: self.send_header('Connection', 'close')
        self.end_headers()
        self.wfile.write(data)

    def _handle(self, method):
        path = self.path.split('?', 1)[0].strip('/')
        try:
            if path == 'health' or (path == '' and not WEB_UI):
                return self._send(200, {'status': 'ok', 'service': 'libretemp-server'})
            if WEB_UI and method == 'GET' and (path == '' or path.startswith('web/')):
                return self._static(path)
            if API_KEY and not hmac.compare_digest((self.headers.get('BeUno-Api-Key') or '').encode(), API_KEY.encode()):
                raise HttpError(401, 'bad api key')
            length = int(self.headers.get('Content-Length') or 0)
            if not 0 <= length <= MAX_BODY:
                self.close_connection = True  # the body is left unread: the connection cannot be reused
                raise HttpError(413, 'body too large') if length > 0 else HttpError(400, 'bad Content-Length')
            raw = self.rfile.read(length) if length else b''
            body = json.loads(raw) if raw.strip() else None
            for m, rx, auth, fn in ROUTES:
                if m != method: continue
                mt = rx.match(path)
                if not mt: continue
                uid = self._auth() if auth else None
                status, out = fn(self, uid, body, *mt.groups())
                return self._send(status, out)
            raise HttpError(404, 'no route')
        except HttpError as e:
            self._send(e.status, {'message': e.message} if e.message else None)
        except (ValueError, KeyError, TypeError) as e:
            self._send(400, {'message': str(e)})
        except Exception as e:  # keep the server alive
            self.log_message('ERROR %r', e)
            self._send(500, {'message': 'internal error'})

    def _static(self, path):
        """Web UI files from ./web. The page gets the API key injected: it is public anyway
        (hard-coded in the app), it only keeps random scanners off the API."""
        rel = 'index.html' if path == '' else path[4:]
        full = os.path.realpath(os.path.join(WEB_DIR, rel))
        if not full.startswith(os.path.realpath(WEB_DIR) + os.sep) or not os.path.isfile(full):
            raise HttpError(404)
        with open(full, 'rb') as f: data = f.read()
        if rel == 'index.html': data = data.replace(b'__API_KEY__', API_KEY.encode())
        ctype = mimetypes.guess_type(full)[0] or 'application/octet-stream'
        self.send_response(200)
        self.send_header('Content-Type', ctype + ('; charset=utf-8' if ctype.startswith('text/') or ctype.endswith('javascript') else ''))
        self.send_header('Content-Length', str(len(data)))
        self.send_header('Cache-Control', 'no-cache')  # small files: always revalidate after an update
        self.send_header('X-Content-Type-Options', 'nosniff')
        self.send_header('X-Frame-Options', 'DENY')
        self.send_header('Referrer-Policy', 'no-referrer')
        self.send_header('Content-Security-Policy', "default-src 'self'; img-src 'self' data:; frame-ancestors 'none'")
        self.end_headers()
        self.wfile.write(data)

    def _auth(self):
        h = self.headers.get('Authorization', '')
        if not h.startswith('Bearer '): raise HttpError(401)
        row = db().execute("SELECT user_id FROM tokens WHERE token=? AND kind='access' AND expires>?",
                           (h[7:].strip(), iso(now()))).fetchone()
        if not row: raise HttpError(401)
        return row['user_id']

    def do_GET(self): self._handle('GET')
    def do_POST(self): self._handle('POST')
    def do_PUT(self): self._handle('PUT')
    def do_DELETE(self): self._handle('DELETE')


A = 'core/authentication/'


# ---- authentication
@route('POST', A + 'register', auth=False)
def register(h, _, b):
    if not ALLOW_REGISTRATION: raise HttpError(403, 'registration disabled')
    check_body(b, 'Email', 'Password')
    if not b.get('Email') or not b.get('Password'): raise HttpError(400, 'email and password required')
    if b.get('ConfirmPassword') not in (None, b['Password']): raise HttpError(400, 'passwords differ')
    if db().execute('SELECT 1 FROM users WHERE email=?', (b['Email'].strip(),)).fetchone():
        raise HttpError(409, 'email already registered')
    u = create_user(b['Email'], b['Password'], AUTO_VERIFY)
    if AUTO_VERIFY: h.log_message('new user %s', u['email'])
    else: h.log_message('new user %s, verification code %s', u['email'], u['code'])
    return 200, user_info(u)


@route('POST', A + 'login', auth=False)
def login(h, _, b):
    check_body(b, 'Email', 'Password')
    u = db().execute('SELECT * FROM users WHERE email=?', ((b.get('Email') or '').strip(),)).fetchone()
    if not u or not check_pw(b.get('Password') or '', u['pw']):
        time.sleep(1)  # slows down password guessing
        raise HttpError(401, 'invalid credentials')
    return 200, login_response(u)


@route('POST', A + 'verify', auth=False)
def verify(h, _, b):
    check_body(b, 'UserId')
    u = db().execute('SELECT * FROM users WHERE id=?', (b.get('UserId'),)).fetchone()
    if not u: raise HttpError(404)
    if not AUTO_VERIFY and int(b.get('Code') or 0) != u['code']:
        time.sleep(1)  # slows down code guessing
        raise HttpError(400, 'wrong code')
    db().execute('UPDATE users SET confirmed=1 WHERE id=?', (u['id'],)); db().commit()
    return 200, login_response(db().execute('SELECT * FROM users WHERE id=?', (u['id'],)).fetchone())


@route('GET', A + r'verify/regenerate/([^/]+)', auth=False)
def regenerate(h, _, b, user_id):
    code = new_code()
    db().execute('UPDATE users SET code=? WHERE id=?', (code, user_id)); db().commit()
    h.log_message('verification code for %s: %s', user_id, code)
    return 200, True


@route('GET', A + r'refresh(?:/([^/]*))?', auth=False)
def refresh(h, _, b, _arg=None):
    tok = h.headers.get('RefreshToken', '')
    row = db().execute("SELECT user_id FROM tokens WHERE token=? AND kind='refresh' AND expires>?",
                       (tok, iso(now()))).fetchone()
    if not row: raise HttpError(401)
    db().execute('DELETE FROM tokens WHERE token=?', (tok,))
    access, a_exp, refresh_tok, r_exp = issue_tokens(row['user_id'])
    return 200, {'AccessToken': access, 'AccessTokenExpiration': iso(a_exp),
                 'RefreshToken': refresh_tok, 'RefreshTokenExpiration': iso(r_exp)}


@route('POST', A + 'request-password-reset', auth=False)
def request_reset(h, _, b):
    check_body(b, 'Email')
    email = (b.get('Email') or '').strip()
    if db().execute('SELECT 1 FROM users WHERE email=?', (email,)).fetchone():
        code = new_code()
        db().execute('INSERT OR REPLACE INTO resets VALUES(?,?,?,?)',
                     (email, code, None, iso(now() + timedelta(hours=1))))
        db().commit()
        h.log_message('password reset code for %s: %s', email, code)
    return 200, True


@route('POST', A + 'reset-password/verify', auth=False)
def verify_reset(h, _, b):
    check_body(b, 'Email')
    r = db().execute('SELECT * FROM resets WHERE email=? AND expires>?', ((b.get('Email') or '').strip(),
                                                                            iso(now()))).fetchone()
    if not r or int(b.get('VerificationCode') or 0) != r['code']:
        time.sleep(1)  # slows down code guessing
        raise HttpError(400, 'wrong code')
    token = secrets.token_urlsafe(24)
    db().execute('UPDATE resets SET token=? WHERE email=?', (token, r['email'])); db().commit()
    return 200, {'ResetToken': token}


@route('POST', A + 'reset-password', auth=False)
def reset_password(h, _, b):
    check_body(b, 'Email', 'ResetToken', 'NewPassword')
    r = db().execute('SELECT * FROM resets WHERE email=? AND expires>?', ((b.get('Email') or '').strip(),
                                                                            iso(now()))).fetchone()
    if not r or not r['token'] or not hmac.compare_digest(r['token'], b.get('ResetToken') or ''):
        raise HttpError(400, 'invalid token')
    if not b.get('NewPassword'): raise HttpError(400, 'password required')
    if b.get('NewPassword') != b.get('ConfirmPassword', b.get('NewPassword')): raise HttpError(400, 'passwords differ')
    db().execute('UPDATE users SET pw=? WHERE email=?', (hash_pw(b['NewPassword']), r['email']))
    db().execute('DELETE FROM resets WHERE email=?', (r['email'],)); db().commit()
    return 200, True


@route('POST', A + r'external-auth(?:/.*)?', auth=False)
def external(h, _, b):
    raise HttpError(400, 'Google/Apple sign-in is not available on this server; use e-mail and password')


# ---- users
@route('GET', 'core/users')
def get_user(h, uid, b):
    return 200, user_info(db().execute('SELECT * FROM users WHERE id=?', (uid,)).fetchone())


@route('DELETE', 'core/users')
def delete_user(h, uid, b):
    db().execute('DELETE FROM resets WHERE email=(SELECT email FROM users WHERE id=?)', (uid,))
    for t in ('temperatures', 'devices', 'errors', 'tokens'):
        db().execute('DELETE FROM %s WHERE user_id=?' % t, (uid,))
    db().execute('DELETE FROM users WHERE id=?', (uid,)); db().commit()
    return 200, True


@route('GET', r'core/apps/([^/]+)', auth=False)
def check_license(h, _, b, app_id):
    return 200, {'Id': app_id, 'Active': True}


# ---- devices
# The app does System.Version.Parse(Device.ConfigVersion) on its settings page and crashes on
# null or "1"; "1.0.1" is the sensor configuration version hard-coded in the app.
LATEST_CONFIG_VERSION = '1.0.1'


def device_out(d):
    if not re.fullmatch(r'\d+(\.\d+){1,3}', str(d.get('ConfigVersion') or '')):
        d['ConfigVersion'] = LATEST_CONFIG_VERSION
    return d


def get_device_row(uid, dev_id):
    r = db().execute('SELECT * FROM devices WHERE id=? COLLATE NOCASE', (dev_id,)).fetchone()
    if not r or r['user_id'] != uid: raise HttpError(404)
    return r


@route('GET', 'core/devices')
def list_devices(h, uid, b):
    return 200, [device_out(json.loads(r['data'])) for r in db().execute('SELECT data FROM devices WHERE user_id=?', (uid,))]


@route('GET', r'core/devices/([^/]+)')
def get_device(h, uid, b, dev_id):
    return 200, device_out(json.loads(get_device_row(uid, dev_id)['data']))


@route('POST', 'core/devices')
def add_device(h, uid, b):
    check_body(b, 'Id')
    b['Id'] = (b.get('Id') or '').strip()
    if not b['Id']: raise HttpError(400, 'Id required')
    if db().execute('SELECT 1 FROM devices WHERE id=? COLLATE NOCASE', (b['Id'],)).fetchone():
        raise HttpError(409, 'device already registered')
    b['UserId'] = uid
    b.setdefault('StartDate', iso(now()))
    device_out(b)
    db().execute('INSERT INTO devices VALUES(?,?,?)', (b['Id'], uid, json.dumps(b))); db().commit()
    return 200, b


@route('PUT', r'core/devices/([^/]+)')
def put_device(h, uid, b, dev_id):
    if b is not None: check_body(b)
    r = get_device_row(uid, dev_id)
    d = json.loads(r['data'])
    if b: d.update(b)
    else: d['EndDate'] = iso(now())  # BeUno.Core DeleteDeviceAsync = PUT without body
    d['Id'], d['UserId'] = r['id'], uid
    device_out(d)
    db().execute('UPDATE devices SET data=? WHERE id=?', (json.dumps(d), r['id'])); db().commit()
    return 200, d


@route('DELETE', r'core/devices/([^/]+)')
def delete_device(h, uid, b, dev_id):
    r = get_device_row(uid, dev_id)
    db().execute('DELETE FROM devices WHERE id=?', (r['id'],)); db().commit()
    return 200, True


# ---- temperatures
T = 'core/temperatures'


@route('GET', T)
def list_temps(h, uid, b):
    return 200, temperatures(uid)


@route('GET', T + '/last')
def last_temp(h, uid, b):
    t = temperatures(uid)
    if not t: raise HttpError(404)
    return 200, t[-1]


@route('GET', T + r'/device/([^/]+)')
def device_temps(h, uid, b, dev_id):
    return 200, temperatures(uid, dev_id)


@route('GET', T + r'/device/([^/]+)/last')
def device_last(h, uid, b, dev_id):
    t = temperatures(uid, dev_id)
    if not t: raise HttpError(404)
    return 200, t[-1]


@route('GET', T + r'/device/([^/]+)/([^/]+)')
def device_period(h, uid, b, dev_id, period):
    return 200, by_period(temperatures(uid, dev_id), parse_period(period))


@route('GET', T + r'/periods/([^/]+)')
def periods(h, uid, b, period):
    return 200, by_period(temperatures(uid), parse_period(period))


@route('GET', T + r'/baseline/([^/]+)')
def get_baseline(h, uid, b, dev_id):
    return 200, baseline(uid, dev_id)


@route('GET', T + r'/baseline/([^/]+)/([^/]+)')
def get_baseline_period(h, uid, b, dev_id, period):
    return 200, baseline(uid, dev_id, parse_period(period))


@route('GET', T + r'/([^/]+)')
def get_temp(h, uid, b, tid):
    r = db().execute('SELECT data FROM temperatures WHERE id=? AND user_id=?', (tid, uid)).fetchone()
    if not r: raise HttpError(404)
    return 200, mark_simulated(json.loads(r['data']))


@route('POST', T)
def post_temp(h, uid, b):
    t = save_temperature(uid, b); db().commit()
    flag = period_of(local_hour(t))
    return 200, {'Temperature': t, 'PeriodInfo': period_info(temperatures(uid, t.get('DeviceId')), flag)}


@route('POST', T + '/sync')
def sync_temps(h, uid, b):
    check_list(b)
    synced, errors = [], {}
    for i, t in enumerate(b or []):
        try: synced.append(save_temperature(uid, t))
        except Exception as e: errors[i] = str(e)
    db().commit()
    return 200, {'TemperaturesSynced': synced, 'Errors': errors}


@route('PUT', T + r'/([^/]+)')
def put_temp(h, uid, b, tid):
    if b is not None: check_body(b)
    r = db().execute('SELECT data FROM temperatures WHERE id=? AND user_id=?', (tid, uid)).fetchone()
    if not r: raise HttpError(404)
    t = json.loads(r['data']); t.update(b or {}); t['Id'] = tid
    t = save_temperature(uid, t); db().commit()
    return 200, t


@route('DELETE', r'(?:core/)?temperatures/([^/]+)')  # the app also calls DELETE Temperatures/{id}
def delete_temp(h, uid, b, tid):
    db().execute('DELETE FROM temperatures WHERE id=? AND user_id=?', (tid, uid)); db().commit()
    return 200, True


# ---- reading errors (diagnostics sent by the app)
@route('POST', 'core/errors')
def post_error(h, uid, b):
    check_body(b, 'Id')
    b['Id'] = b.get('Id') or str(uuid.uuid4())
    db().execute('INSERT OR REPLACE INTO errors VALUES(?,?,?)', (b['Id'], uid, json.dumps(b))); db().commit()
    return 200, b


@route('POST', 'core/errors/sync')
def sync_errors(h, uid, b):
    check_list(b)
    for e in b or []: check_body(e, 'Id')  # all of them before writing anything
    out = []
    for e in b or []:
        e['Id'] = e.get('Id') or str(uuid.uuid4())
        db().execute('INSERT OR REPLACE INTO errors VALUES(?,?,?)', (e['Id'], uid, json.dumps(e)))
        out.append(e)
    db().commit()
    return 200, {'ErrorsSynced': out, 'Errors': {}}


# ---- app-level endpoints (BeUno.dll)
@route('GET', 'versiontracking/checkforclientupdates', auth=False)
def updates(h, _, b):
    return 200, {'LatestVersion': '', 'UpdateAvailable': False, 'IsDeprecated': False}


@route('GET', r'news-and-tips/(?:posts|categories|posts/with-categories|categories/[^/]+/posts|posts/[^/]+/categories)',
       auth=False)
def news_list(h, _, b):
    return 200, []


@route('GET', r'news-and-tips/posts/([^/]+)', auth=False)
def news_post(h, _, b, pid):
    raise HttpError(404)


@route('PUT', 'notifications/installations', auth=False)
def put_installation(h, _, b):
    if b is not None: check_body(b, 'InstallationId')
    if b and b.get('InstallationId'):
        db().execute('INSERT OR REPLACE INTO installations VALUES(?,?)', (b['InstallationId'], json.dumps(b)))
        db().commit()
    return 200, None


@route('GET', r'notifications/installations/([^/]+)', auth=False)
def get_installation(h, _, b, iid):
    return 200, bool(db().execute('SELECT 1 FROM installations WHERE id=?', (iid,)).fetchone())


@route('DELETE', r'notifications/installations/([^/]+)', auth=False)
def del_installation(h, _, b, iid):
    db().execute('DELETE FROM installations WHERE id=?', (iid,)); db().commit()
    return 200, None


# ----------------------------------------------------------------- CLI
def main(argv):
    cmd = argv[1] if len(argv) > 1 else 'serve'
    if cmd in ('adduser', 'passwd') and len(argv) == 4 and not argv[3].strip():
        sys.exit('the password must not be empty')
    if cmd == 'serve':
        db()
        print('LibreTemp server on :%d (db %s, registration %s)' %
              (PORT, DB_PATH, 'open' if ALLOW_REGISTRATION else 'closed'), flush=True)
        ThreadingHTTPServer(('0.0.0.0', PORT), Handler).serve_forever()
    elif cmd == 'adduser' and len(argv) == 4:
        try: print(create_user(argv[2], argv[3], True)['id'])
        except sqlite3.IntegrityError: sys.exit('email already registered')
    elif cmd == 'passwd' and len(argv) == 4:
        n = db().execute('UPDATE users SET pw=? WHERE email=?', (hash_pw(argv[3]), argv[2])).rowcount
        db().commit()
        print('updated' if n else 'no such user')
    elif cmd == 'export' and len(argv) == 3:
        u = db().execute('SELECT id FROM users WHERE email=?', (argv[2],)).fetchone()
        if not u: sys.exit('no such user')
        w = csv.writer(sys.stdout, delimiter=';')
        w.writerow(['date_utc', 'device_id', 'raw_c', 'estimated_c', 'timezone', 'mood', 'activity', 'location',
                    'notes', 'simulated'])
        for t in temperatures(u['id']):
            w.writerow([t.get('Date'), t.get('DeviceId'), t.get('RawValue'), t.get('EstimatedValue'),
                        t.get('TimeZoneId'), t.get('MoodTags'), t.get('ActivityTags'), t.get('LocationTags'),
                        t.get('Notes'), t['Simulated']])
    else:
        sys.exit(__doc__)


if __name__ == '__main__':
    main(sys.argv)

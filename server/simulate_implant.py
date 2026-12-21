"""Fills a LibreTemp server with a simulated implant's readings, to try the web UI without an implant.

Registers a virtual device (the same DeviceId as the app's simulated BeUno implant) on an account
and uploads a history of readings exactly as the app's sync would (core/Devices +
core/Temperatures/sync). The readings are flagged as simulated.

usage: python simulate_implant.py URL EMAIL PASSWORD [--days 14] [--per-day 4] [--now]
  --now   only add one reading for the current time (run it again to "scan" again)
"""
import argparse
import datetime as dt
import json
import math
import random
import urllib.error
import urllib.request
import uuid

API_KEY = '86c995e5e0f54e72a0b35562d231e327'
DEVICE_ID = 'E004015053494D55'  # E0 04 = ISO 15693 / NXP, then "PSIMU"


def body_temperature(t):
    """Circadian curve: ~36.3 °C at 04:00, ~37.0 °C at 16:00, plus sensor noise, 1/128 °C steps."""
    h = t.hour + t.minute / 60
    c = 36.65 - 0.35 * math.cos(2 * math.pi * (h - 4) / 24) + random.gauss(0, 0.08)
    return round(c * 128) / 128


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument('url')
    ap.add_argument('email')
    ap.add_argument('password')
    ap.add_argument('--days', type=int, default=14)
    ap.add_argument('--per-day', type=int, default=4)
    ap.add_argument('--now', action='store_true')
    a = ap.parse_args()
    base = a.url.rstrip('/') + '/'

    def call(method, path, body=None, token=None):
        h = {'BeUno-Api-Key': API_KEY, 'Client': 'Android', 'Content-Type': 'application/json',
             'Accept': 'application/json'}
        if token: h['Authorization'] = 'Bearer ' + token
        req = urllib.request.Request(base + path, method=method, headers=h,
                                     data=None if body is None else json.dumps(body).encode())
        try:
            with urllib.request.urlopen(req) as r:
                data = r.read()
                return r.status, json.loads(data) if data else None
        except urllib.error.HTTPError as e:
            return e.code, None

    status, login = call('POST', 'core/Authentication/Login', {'Email': a.email, 'Password': a.password})
    if status != 200: raise SystemExit(f'login failed: HTTP {status}')
    token = login['Token']

    now = dt.datetime.now().astimezone()
    status, _ = call('POST', 'core/Devices/', {
        'Id': DEVICE_ID, 'TagType': 0, 'Location': 1, 'Name': 'Simulated implant', 'ConfigVersion': '1.0.1',
        'MaxCapacity': 0, 'StartDate': (now - dt.timedelta(days=a.days)).isoformat(), 'EndDate': None,
        'UserId': login['UserInfo']['UserId'], 'AnimalId': None}, token)
    print('device', DEVICE_ID, 'registered' if status == 200 else 'already registered' if status == 409 else status)

    if a.now:
        times = [now]
    else:
        times = []
        for d in range(a.days, -1, -1):
            for _ in range(a.per_day):
                t = (now - dt.timedelta(days=d)).replace(hour=random.randint(7, 22), minute=random.randint(0, 59))
                if t <= now: times.append(t)
        times.sort()

    readings = [{
        'Id': str(uuid.uuid4()), 'RawValue': body_temperature(t), 'EstimatedValue': -2147483648.0,
        'Latitude': None, 'Longitude': None, 'OutdoorTemperature': None,
        'Date': t.astimezone(dt.timezone.utc).isoformat().replace('+00:00', 'Z'), 'TimeZoneId': 'Europe/Brussels',
        'MoodTags': 0, 'ActivityTags': 0, 'LocationTags': 0, 'Notes': 'simulation', 'Simulated': True, 'DeviceId': DEVICE_ID,
    } for t in times]
    status, res = call('POST', 'core/Temperatures/sync', readings, token)
    if status != 200: raise SystemExit(f'sync failed: HTTP {status}')
    print(f'{len(res["TemperaturesSynced"])} readings uploaded, last {readings[-1]["RawValue"]:.2f} °C')


if __name__ == '__main__':
    main()

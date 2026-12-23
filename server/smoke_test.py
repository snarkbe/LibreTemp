"""End-to-end check of libretemp_server.py, replaying the API calls of the apps.
usage: python smoke_test.py [base_url]   (default http://127.0.0.1:8080/)
"""
import http.client
import json
import sys
import urllib.error
import urllib.parse
import urllib.request
import uuid

BASE = (sys.argv[1] if len(sys.argv) > 1 else 'http://127.0.0.1:8080/').rstrip('/') + '/'
HEADERS = {'BeUno-Api-Key': '86c995e5e0f54e72a0b35562d231e327', 'AppId': 'dc0ca7f5-7ce9-4b8e-8cd5-895155d5c472',
           'Client': 'Android', 'Content-Type': 'application/json'}


def call(method, path, body=None, expect=200, **extra):
    req = urllib.request.Request(BASE + path, method=method, headers={**HEADERS, **extra},
                                 data=None if body is None else json.dumps(body).encode())
    try:
        with urllib.request.urlopen(req) as r:
            status, data = r.status, r.read()
            assert r.headers['X-Content-Type-Options'] == 'nosniff', path
    except urllib.error.HTTPError as e:
        status, data = e.code, e.read()
    assert status == expect, f'{method} {path}: {status} != {expect} {data[:200]}'
    print(f'ok  {method:6} {path} -> {status}')
    return json.loads(data) if data else None


email = f'test-{uuid.uuid4().hex[:6]}@example.org'
call('GET', 'VersionTracking/CheckForClientUpdates')
call('POST', 'core/Authentication/Login', {'Email': email, 'Password': 'x'}, expect=401)
u = call('POST', 'core/Authentication/Register', {'Email': email, 'Password': 'Secret123!', 'ConfirmPassword': 'Secret123!'})
call('POST', 'core/Authentication/Register', {'Email': email, 'Password': 'a', 'ConfirmPassword': 'a'}, expect=409)
login = call('POST', 'core/Authentication/Login', {'Email': email, 'Password': 'Secret123!'})
assert login['UserInfo']['EmailConfirmed'] and login['Token']
auth = {'Authorization': 'Bearer ' + login['Token']}
call('GET', 'core/Devices', expect=401)
assert call('GET', 'core/Devices', **auth) == []
call('GET', 'core/apps/dc0ca7f5-7ce9-4b8e-8cd5-895155d5c472')

dev = 'E0040350' + uuid.uuid4().hex[:8].upper()
call('POST', 'core/Devices/', {'Id': dev, 'TagType': 0, 'Location': 1, 'Name': 'Bras', 'ConfigVersion': None,
                                'MaxCapacity': 0, 'StartDate': '2026-12-19T09:00:00.0000000Z'}, **auth)
call('POST', 'core/Devices/', {'Id': dev}, expect=409, **auth)
assert call('GET', 'core/devices/' + dev, **auth)['Name'] == 'Bras'

t = {'Id': str(uuid.uuid4()), 'RawValue': 36.4296875, 'EstimatedValue': -2147483648.0, 'Latitude': None,
     'Longitude': None, 'OutdoorTemperature': None, 'Date': '2026-12-19T10:15:30.1234567Z',
     'TimeZoneId': 'Europe/Brussels', 'MoodTags': 1, 'ActivityTags': 1, 'LocationTags': 1, 'Notes': '', 'DeviceId': dev}
res = call('POST', 'core/Temperatures', t, **auth)
assert res['Temperature']['EstimatedValue'] == 36.4297 and res['PeriodInfo']['DayPeriod'] == 2, res
sync = call('POST', 'core/Temperatures/sync', [dict(t, Id=str(uuid.uuid4()), RawValue=36.6),
                                               dict(t, Id=str(uuid.uuid4()), RawValue=36.8)], **auth)
assert len(sync['TemperaturesSynced']) == 2
assert len(call('GET', 'core/Temperatures/device/' + dev, **auth)) == 3
assert call('GET', f'core/Temperatures/device/{dev}/last', **auth)['RawValue'] == 36.8
base = call('GET', 'core/Temperatures/baseline/' + dev, **auth)
assert len(base) == 5 and base[1]['CurrentRecords'] == 3 and base[1]['Progress'] == 1.0, base
assert list(call('GET', f'core/Temperatures/device/{dev}/Day', **auth)) == ['Day']
call('PUT', 'core/Temperatures/' + t['Id'], dict(t, Notes='edit'), **auth)
one = call('GET', 'core/Temperatures/' + t['Id'], **auth)
assert one['Notes'] == 'edit' and one['Simulated'] is False, one

# A second account sending the same reading id gets its own copy and leaves the first one alone.
call('POST', 'core/Authentication/Register', {'Email': 'b-' + email, 'Password': 'Secret123!'})
login2 = call('POST', 'core/Authentication/Login', {'Email': 'b-' + email, 'Password': 'Secret123!'})
auth2 = {'Authorization': 'Bearer ' + login2['Token']}
call('GET', 'core/Temperatures/' + t['Id'], expect=404, **auth2)
call('POST', 'core/Temperatures', dict(t, RawValue=40.0), **auth2)
assert len(call('POST', 'core/Temperatures/sync', [dict(t, RawValue=41.0)], **auth2)['TemperaturesSynced']) == 1
assert [x['RawValue'] for x in call('GET', 'core/Temperatures', **auth2)] == [41.0]
assert call('GET', 'core/Temperatures/' + t['Id'], **auth) == one
call('DELETE', 'core/Temperatures/' + t['Id'], **auth2)
assert call('GET', 'core/Temperatures/' + t['Id'], **auth) == one
call('DELETE', 'core/Users', **auth2)
call('GET', 'core/Users', expect=401, **auth2)

# Unexpected bodies: 400, never 500. An empty PUT on a device stays valid (it is the original app's "delete").
A = 'core/Authentication/'
for bad in (None, [], 'x', 1):
    for path in ('Register', 'Login', 'verify', 'request-password-reset', 'reset-password/verify', 'reset-password'):
        call('POST', A + path, bad, expect=400)
    for path in ('core/Devices', 'core/Temperatures', 'core/Errors'):
        call('POST', path, bad, expect=400, **auth)
call('POST', A + 'Login', {'Email': 1, 'Password': 'x'}, expect=400)
call('POST', A + 'reset-password/verify', {'Email': email, 'VerificationCode': 1}, expect=400)
for path in ('core/Temperatures/sync', 'core/Errors/sync'):
    call('POST', path, {}, expect=400, **auth)
    call('POST', path, None, **auth)
call('POST', 'core/Errors/sync', ['x'], expect=400, **auth)
assert call('POST', 'core/Temperatures/sync', ['x'], **auth)['Errors'].keys() == {'0'}
for bad_id in ('', '   ', 5, None):
    call('POST', 'core/Devices', {'Id': bad_id}, expect=400, **auth)
call('PUT', 'core/Devices/' + dev, [1], expect=400, **auth)
assert call('PUT', 'core/Devices/' + dev, **auth)['EndDate']

# Announced body too large: refused from the headers alone, without waiting for the body.
url = urllib.parse.urlsplit(BASE)
conn = (http.client.HTTPSConnection if url.scheme == 'https' else http.client.HTTPConnection)(url.netloc, timeout=10)
conn.putrequest('POST', url.path + 'core/Temperatures/sync')
for k, v in {**HEADERS, **auth, 'Content-Length': str(5 * 1024 * 1024 + 1)}.items(): conn.putheader(k, v)
conn.endheaders()
assert conn.getresponse().status == 413
conn.close()
print('ok  body over 5 MB -> 413')

call('DELETE', 'Temperatures/' + t['Id'], **auth)
call('POST', 'core/Errors/sync', [{'Code': 404, 'Message': 'tag lost', 'Date': t['Date'], 'SensorType': 1,
                                   'DeviceId': dev}], **auth)

tok = call('GET', 'core/Authentication/refresh/' + u['UserId'], RefreshToken=login['RefreshToken'])
assert tok['AccessToken']
call('GET', 'core/Users', Authorization='Bearer ' + tok['AccessToken'])
call('PUT', 'notifications/installations', {'InstallationId': 'abc', 'Platform': 'fcm', 'PushChannel': 'x', 'Tags': []})
assert call('GET', 'notifications/installations/abc') is True
assert call('GET', 'news-and-tips/Posts') == []
call('GET', 'core/Devices', expect=401, **{'BeUno-Api-Key': 'wrong'})
call('DELETE', 'core/Users', Authorization='Bearer ' + tok['AccessToken'])
print('ALL OK')

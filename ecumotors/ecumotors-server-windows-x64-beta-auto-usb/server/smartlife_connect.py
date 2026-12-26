"""Подключение аккаунта Smart Life через QR и управление выбранными выключателями."""
import base64
import json
import re
import time
from pathlib import Path
from urllib.parse import urlsplit

from server.secret_store import _crypt
from server.tuya import TuyaError, normalized

PROFILE = Path(__file__).with_name('smartlife.profile.local.json')
STORE = Path(__file__).with_name('smartlife.credentials.local.json')


def profile():
    try:
        value = json.loads(PROFILE.read_text(encoding='utf-8'))
        if all(re.fullmatch(r'[A-Za-z0-9_-]{1,128}', value[k]) for k in ('client_id', 'schema')):
            return value
    except (OSError, ValueError, KeyError, TypeError):
        pass
    raise TuyaError('Подключение Smart Life ожидает активации ECUMOTORS AI в Tuya.')


def sdk():
    from tuya_sharing import LoginControl, Manager
    from tuya_sharing.customerlogging import logger
    logger.disabled = True
    return LoginControl, Manager


def start(code):
    app = profile()
    code = code.strip()
    if not re.fullmatch(r'[A-Za-z0-9_-]{4,64}', code):
        raise TuyaError('Введите код пользователя из приложения Smart Life.')
    login = sdk()[0]()
    result = login.qr_code(app['client_id'], app['schema'], code)
    token = result.get('result', {}).get('qrcode') if result.get('success') else None
    if not isinstance(token, str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,512}', token):
        raise TuyaError('Smart Life не выдал QR-код. Проверьте код пользователя.')
    return app, code, token


def complete(pending):
    app, code, token = pending
    ok, result = sdk()[0]().login_result(token, app['client_id'], code)
    if not ok:
        return None
    endpoint = urlsplit(result.get('endpoint', ''))
    if (endpoint.scheme != 'https' or endpoint.username or endpoint.password or endpoint.port
            or endpoint.path not in ('', '/') or endpoint.query or endpoint.fragment
            or not any((endpoint.hostname or '').endswith('.'+suffix) for suffix in
                       ('iotbing.com', 'tuyaeu.com', 'tuyaus.com', 'tuyacn.com', 'tuyain.com', 'tuya.com'))):
        raise TuyaError('Smart Life вернул неизвестный адрес подключения.')
    fields = ('uid', 'access_token', 'refresh_token', 'terminal_id', 't', 'expire_time')
    if any(not result.get(k) for k in fields):
        raise TuyaError('Smart Life не подтвердил подключение.')
    return {'client_id': app['client_id'], 'user_code': code,
            'endpoint': endpoint.geturl().rstrip('/'), 'session': {k: result[k] for k in fields}, 'devices': []}


def load(path=STORE):
    if not path.exists():
        return None
    try:
        record = json.loads(path.read_text(encoding='utf-8'))
        if record['format'] != 'windows-dpapi-user-v1':
            raise ValueError
        return json.loads(_crypt(base64.b64decode(record['encrypted'], validate=True), decrypt=True))
    except Exception:
        raise TuyaError('Не удалось прочитать подключение Smart Life.') from None


def save(data, path=STORE):
    aliases = [alias for device in data['devices'] for alias in device['aliases']]
    if not aliases or len(aliases) != len(set(aliases)):
        raise TuyaError('Выберите устройства с различимыми названиями.')
    encrypted = base64.b64encode(_crypt(json.dumps(data, ensure_ascii=False).encode())).decode()
    temp = path.with_suffix('.tmp.local.json')
    temp.write_text(json.dumps({'format': 'windows-dpapi-user-v1', 'encrypted': encrypted}), encoding='utf-8')
    temp.replace(path)


class TokenListener:
    def __init__(self, data, persist):
        self.data = data
        self.persist = persist

    def update_token(self, result):
        if result.get('uid') != self.data['session']['uid']:
            raise TuyaError('Smart Life изменил аккаунт.')
        self.data['session'].update(result)
        if self.persist:
            save(self.data)


def manager(data, persist=False):
    return sdk()[1](data['client_id'], data['user_code'], data['session']['terminal_id'],
                    data['endpoint'], data['session'], TokenListener(data, persist))


def power_codes(device):
    return [code for code, fn in device.function.items()
            if fn.type == 'Boolean' and type(device.status.get(code)) is bool
            and re.fullmatch(r'switch(?:_led|_\d+)?', code)]


def discover(data):
    client = manager(data)
    client.update_device_cache()
    old = {device['id']: device for device in data['devices']}
    devices = []
    for device in client.device_map.values():
        codes = power_codes(device)
        alias = normalized(device.name)
        if len(codes) != 1 or not alias or len(alias) > 60:
            continue
        names = old.get(device.id, {}).get('aliases', [alias])
        if alias == 'floor heating':
            names = ['теплый пол', 'теплые полы', alias]
        devices.append({'id': device.id, 'name': device.name, 'code': codes[0], 'aliases': names})
    return devices


def execute(data, command):
    matches = [d for d in data['devices'] if command.alias in d['aliases']]
    if len(matches) != 1:
        raise TuyaError('Выберите устройство в настройке Smart Life.')
    device = matches[0]
    client = manager(data, persist=True)

    def read():
        rows = client.device_repository.query_devices_by_ids([device['id']])
        if len(rows) != 1 or rows[0].id != device['id'] or not rows[0].online or device['code'] not in power_codes(rows[0]):
            raise TuyaError('Smart Life не подтвердил доступность выключателя.')
        return rows[0].status[device['code']]

    current = read()
    if command.value is None:
        return 'Устройство '+('включено.' if current else 'выключено.')
    if current is not command.value:
        client.send_commands(device['id'], [{'code': device['code'], 'value': command.value}])
        for _ in range(3):
            time.sleep(.3)
            if read() is command.value:
                return 'Готово.'
        raise TuyaError('Smart Life не подтвердил изменение состояния.')
    return 'Готово.'

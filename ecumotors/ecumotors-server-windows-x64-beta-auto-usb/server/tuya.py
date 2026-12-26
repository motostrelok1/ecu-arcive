"""Tuya Cloud: выбранные пользователем устройства, явные команды, без LLM."""
import base64
from dataclasses import dataclass
import hashlib
import hmac
import json
import os
from pathlib import Path
import re
import threading
import time
from urllib.parse import urlencode

import httpx
from server.secret_store import _crypt

STORE = Path(__file__).with_name('tuya.credentials.local.json')
ENDPOINTS = {
    'Центральная Европа': 'https://openapi.tuyaeu.com',
    'Западная Европа': 'https://openapi-weaz.tuyaeu.com',
    'Западная Америка': 'https://openapi.tuyaus.com',
    'Восточная Америка': 'https://openapi-ueaz.tuyaus.com',
    'Китай': 'https://openapi.tuyacn.com',
    'Индия': 'https://openapi.tuyain.com',
    'Сингапур': 'https://openapi-sg.iotbing.com',
}


class TuyaError(RuntimeError):
    pass


def normalized(text):
    return ' '.join(re.findall(r'[а-яa-z0-9]+', text.casefold().replace('ё', 'е')))


@dataclass(frozen=True)
class HomeCommand:
    alias: str
    value: bool | None  # None: только прочитать состояние.


def requested_home(text, assistant_name=''):
    text = normalized(text)
    name = normalized(assistant_name)
    if name and text.startswith(name+' '):
        text = text[len(name)+1:]
    text = re.sub(r'^пожалуйста | пожалуйста$', '', text)
    m = re.fullmatch(r'(включи|выключи|отключи) (?:мне )?([а-яa-z0-9 ]{1,60})', text)
    if m:
        if re.match(r'^(?:радио|песню|трек|музыку|мою музыку|звук|громкость)(?: |$)', m[2]):
            return None
        return HomeCommand(m[2], m[1] == 'включи')
    m = re.fullmatch(r'(?:проверь состояние|какое состояние у) ([а-яa-z0-9 ]{1,60})', text)
    if m:
        return HomeCommand(m[1], None)
    m = re.fullmatch(r'включен[ао]? ли ([а-яa-z0-9 ]{1,60})', text)
    return HomeCommand(m[1], None) if m else None


def validate_config(data, *, allow_empty=False):
    if not isinstance(data, dict) or data.get('endpoint') not in ENDPOINTS.values():
        raise TuyaError('Выберите центр обработки данных проекта Tuya')
    for key in ('client_id', 'client_secret'):
        if not isinstance(data.get(key), str) or not re.fullmatch(r'[A-Za-z0-9_-]{8,128}', data[key]):
            raise TuyaError('Проверьте Access ID и Access Secret проекта Tuya')
    devices = data.get('devices')
    if not isinstance(devices, list) or not (0 if allow_empty else 1) <= len(devices) <= 16:
        raise TuyaError('Нужно явно выбрать от одного до шестнадцати устройств')
    aliases = set()
    for device in devices:
        if not isinstance(device, dict) or not re.fullmatch(r'[A-Za-z0-9_-]{6,80}', str(device.get('id', ''))):
            raise TuyaError('Проверьте ID выбранного устройства')
        if not re.fullmatch(r'[a-z][a-z0-9_]{0,63}', str(device.get('code', ''))):
            raise TuyaError('Выберите поддерживаемый код выключателя')
        names = device.get('aliases')
        if not isinstance(names, list) or not 1 <= len(names) <= 8:
            raise TuyaError('Задайте голосовое название устройства')
        for alias in names:
            if not isinstance(alias, str) or alias != normalized(alias) or not 1 <= len(alias) <= 60 or alias in aliases:
                raise TuyaError('Названия устройств должны быть различимыми и уникальными')
            if re.match(r'^(?:радио|песню|трек|музыку|мою музыку|звук|громкость)(?: |$)', alias):
                raise TuyaError('Это название занято управлением музыкой или звуком')
            aliases.add(alias)
    return data


def load_config(path=STORE):
    if not Path(path).exists():
        return None
    try:
        record = json.loads(Path(path).read_text(encoding='utf-8'))
        if record.get('format') != 'windows-dpapi-user-v1':
            raise ValueError
        return validate_config(json.loads(_crypt(base64.b64decode(record['encrypted'], validate=True), decrypt=True)))
    except Exception:
        raise TuyaError('Не удалось прочитать подключение Tuya. Откройте настройку Tuya') from None


def save_config(data, path=STORE):
    validate_config(data)
    encoded = base64.b64encode(_crypt(json.dumps(data, ensure_ascii=False).encode())).decode()
    path = Path(path)
    temp = path.with_name(path.name+'.tmp')
    temp.write_text(json.dumps({'format': 'windows-dpapi-user-v1', 'encrypted': encoded}), encoding='utf-8')
    os.replace(temp, path)


def signed_headers(client_id, secret, token, method, path, body=b'', timestamp=None):
    stamp = str(int(time.time()*1000) if timestamp is None else timestamp)
    to_sign = method+'\n'+hashlib.sha256(body).hexdigest()+'\n\n'+path
    signature = hmac.new(secret.encode(), (client_id+token+stamp+to_sign).encode(), hashlib.sha256).hexdigest().upper()
    result = {'client_id': client_id, 't': stamp, 'sign_method': 'HMAC-SHA256', 'sign': signature,
              'Content-Type': 'application/json'}
    if token:
        result['access_token'] = token
    return result


class TuyaClient:
    def __init__(self, config, transport=None, *, discovery=False):
        self.config = validate_config(config, allow_empty=discovery)
        self.discovery = discovery
        self.transport = transport
        self.token = ''
        self.expires = 0
        self.lock = threading.Lock()

    def _request(self, method, path, payload=None, token=''):
        body = json.dumps(payload, separators=(',', ':'), ensure_ascii=False).encode() if payload is not None else b''
        headers = signed_headers(self.config['client_id'], self.config['client_secret'], token, method, path, body)
        try:
            with httpx.Client(timeout=8, trust_env=False, follow_redirects=False, transport=self.transport) as client:
                with client.stream(method, self.config['endpoint']+path, headers=headers, content=body) as response:
                    response.raise_for_status()
                    raw = bytearray()
                    for block in response.iter_bytes():
                        raw.extend(block)
                        if len(raw) > 256000:
                            raise ValueError
            data = json.loads(raw)
            if not isinstance(data, dict) or data.get('success') is not True:
                code = data.get('code') if isinstance(data, dict) else None
                safe = str(code) if re.fullmatch(r'[0-9]{1,8}', str(code)) else 'unknown'
                raise TuyaError('Tuya отклонила запрос, код '+safe)
            return data.get('result')
        except TuyaError:
            raise
        except Exception:
            # Не выводить HTTP URL, заголовки, тело ответа или ключи.
            raise TuyaError('Нет подтверждённого ответа Tuya. Команда не повторялась') from None

    def call(self, method, path, payload=None):
        if self.discovery and method != 'GET':
            raise TuyaError('При подключении Smart Life разрешено только чтение')
        with self.lock:
            if time.monotonic() >= self.expires:
                result = self._request('GET', '/v1.0/token?grant_type=1')
                if (not isinstance(result, dict) or not isinstance(result.get('access_token'), str)
                        or not result['access_token'] or type(result.get('expire_time')) is not int or result['expire_time'] <= 60):
                    raise TuyaError('Tuya не выдала действующий токен')
                self.token = result['access_token']
                self.expires = time.monotonic()+result['expire_time']-60
            # POST намеренно не повторяется автоматически при сбое.
            return self._request(method, path, payload, self.token)

    def device(self, device_id):
        for device in self.config['devices']:
            if device['id'] == device_id:
                return device
        raise TuyaError('Устройство не разрешено в настройке колонки')

    def project_devices(self):
        """Только минимальные метаданные: без localKey/IP/геолокации."""
        result=[];seen=set();last=None
        for _ in range(20):
            query={'page_size':20}
            if last:query['last_id']=last
            rows=self.call('GET','/v2.0/cloud/thing/device?'+urlencode(sorted(query.items())))
            if not isinstance(rows,list):raise TuyaError('Некорректный список устройств Tuya')
            if not rows:return result
            for row in rows:
                if not isinstance(row,dict) or not re.fullmatch(r'[A-Za-z0-9_-]{6,80}',str(row.get('id',''))):
                    raise TuyaError('Некорректное устройство в списке Tuya')
                if row['id'] in seen:raise TuyaError('Tuya повторила страницу устройств')
                seen.add(row['id'])
                result.append({'id':row['id'],'name':str(row.get('customName') or row.get('name') or '')[:100],
                               'category':row.get('category')})
            last=rows[-1]['id']
        raise TuyaError('Полный список Tuya не подтверждён: слишком много страниц')

    def functions(self, device_id):
        self.device(device_id)
        result = self.call('GET', '/v1.0/iot-03/devices/'+device_id+'/functions')
        if not isinstance(result, dict) or not isinstance(result.get('functions'), list):
            raise TuyaError('Не удалось прочитать команды устройства')
        return {r['code'] for r in result['functions'] if isinstance(r, dict)
                and r.get('type') == 'Boolean' and isinstance(r.get('code'), str)}

    def status(self, device_id):
        device = self.device(device_id)
        rows = self.call('GET', '/v1.0/iot-03/devices/'+device_id+'/status')
        if isinstance(rows, list):
            matches = [r['value'] for r in rows if isinstance(r, dict) and r.get('code') == device['code'] and type(r.get('value')) is bool]
            if len(matches) == 1:
                return matches[0]
        raise TuyaError('Tuya не подтвердила состояние выбранного выключателя')

    def execute(self, command):
        if command.value is not None and type(command.value) is not bool:
            raise TuyaError('Неподдерживаемое действие устройства')
        matches = [d for d in self.config['devices'] if command.alias in d['aliases']]
        if len(matches) != 1:
            raise TuyaError('Такое устройство не выбрано в настройке Tuya')
        device = matches[0]
        info = self.call('GET', '/v1.0/devices/'+device['id'])
        if not isinstance(info, dict) or info.get('online') is not True:
            raise TuyaError('Устройство не в сети Tuya. Команда не отправлена')
        if command.value is None:
            return 'Устройство '+('включено.' if self.status(device['id']) else 'выключено.')
        if device['code'] not in self.functions(device['id']):
            raise TuyaError('Этот выключатель не поддерживается устройством')
        result = self.call('POST', '/v1.0/iot-03/devices/'+device['id']+'/commands',
                           {'commands': [{'code': device['code'], 'value': command.value}]})
        if result is not True:
            raise TuyaError('Tuya не подтвердила приём команды')
        for attempt in range(3):
            if attempt:
                time.sleep(.3)
            if self.status(device['id']) is command.value:
                return 'Готово.'
        raise TuyaError('Команда отправлена, но изменение состояния не подтверждено')


class HomeController:
    def __init__(self, path=STORE):
        self.path = Path(path)
        self.client = None
        self.stamp = None

    def handle(self, command, addressed=True):
        if command is None:
            return None
        if self.path == STORE:
            from server import smartlife_connect
            smartlife = smartlife_connect.load()
            if smartlife and any(command.alias in d['aliases'] for d in smartlife['devices']):
                if not addressed and command.value is not None:
                    return 'Для управления устройством обратись ко мне по имени.'
                return smartlife_connect.execute(smartlife, command)
        data = load_config(self.path)
        known_default = bool(re.match(r'^(?:ламп[ауы]|свет|освещение|розетк[ауы]|отопление|теплый пол)(?: |$)',command.alias))
        if not data:
            return 'Сначала подключи устройство в окне настройки Tuya.' if known_default else None
        if not any(command.alias in d['aliases'] for d in data['devices']):
            return 'Это устройство не выбрано в настройке Tuya.' if known_default else None
        if not addressed and command.value is not None:
            return 'Для управления устройством обратись ко мне по имени.'
        stamp = self.path.stat().st_mtime_ns
        if self.client is None or self.stamp != stamp:
            self.client = TuyaClient(data)
            self.stamp = stamp
        return self.client.execute(command)


def synchronized_config(client, *, skip_unsupported=False):
    """Полная подготовка без команд управления; запись отдельно после всех проверок."""
    devices=[]
    previous={d['id']:d for d in client.config['devices']}
    for row in client.project_devices():
        path='/v1.0/iot-03/devices/'+row['id']
        response=client.call('GET',path+'/functions')
        if not isinstance(response,dict) or not isinstance(response.get('functions'),list):
            raise TuyaError('Не удалось прочитать функции одного из устройств')
        codes={r.get('code') for r in response['functions'] if isinstance(r,dict) and r.get('type')=='Boolean'}
        # Не путать питание с child_lock/eco/frost; не угадывать канал многоканального реле.
        power={code for code in codes if isinstance(code,str) and (code in {'switch','switch_led'} or re.fullmatch(r'switch_\d+',code))}
        if len(power)!=1:
            if skip_unsupported:
                continue
            raise TuyaError('У одного из устройств нет однозначного выключателя питания')
        code=next(iter(power))
        aliases=[normalized(row['name'])]
        if aliases==['floor heating']:aliases=['теплый пол','теплые полы','floor heating']
        if aliases==['спальня']:aliases+=['спальню','отопление в спальне']
        if aliases==['детская']:aliases+=['детскую','отопление в детской']
        aliases+=previous.get(row['id'],{}).get('aliases',[])
        device={'id':row['id'],'name':row['name'],'code':code,'aliases':list(dict.fromkeys(aliases))}
        rows=client.call('GET',path+'/status')
        if not isinstance(rows,list) or len([r for r in rows if isinstance(r,dict) and r.get('code')==code and type(r.get('value')) is bool])!=1:
            raise TuyaError('Не удалось прочитать состояние одного из устройств')
        devices.append(device)
    return validate_config({**client.config,'devices':devices})

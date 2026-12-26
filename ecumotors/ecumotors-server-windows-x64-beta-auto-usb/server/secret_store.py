"""Личные API-ключи: окружение или Windows DPAPI текущего пользователя."""
import base64
import ctypes
import json
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
STORE = ROOT/'server/credentials.local.json'
NAMES = {'GIGACHAT_CREDENTIALS', 'GIGACHAT_ACCESS_TOKEN', 'YANDEX_API_KEY',
         'OPENAI_API_KEY', 'MISTRAL_API_KEY'}


def _crypt(data, decrypt=False):
    if os.name != 'nt':
        raise RuntimeError('DPAPI доступен только в Windows; используйте переменные окружения')
    from ctypes import wintypes

    class Blob(ctypes.Structure):
        _fields_ = [('size', wintypes.DWORD), ('data', ctypes.POINTER(ctypes.c_ubyte))]

    crypt32 = ctypes.WinDLL('crypt32', use_last_error=True)
    kernel32 = ctypes.WinDLL('kernel32', use_last_error=True)
    kernel32.LocalFree.argtypes = [ctypes.c_void_p]
    kernel32.LocalFree.restype = ctypes.c_void_p
    source_buffer = ctypes.create_string_buffer(data)
    entropy_buffer = ctypes.create_string_buffer(b'ECUMOTORS-AI-credentials-v1')
    source = Blob(len(data), ctypes.cast(source_buffer, ctypes.POINTER(ctypes.c_ubyte)))
    entropy = Blob(len(entropy_buffer.raw)-1, ctypes.cast(entropy_buffer, ctypes.POINTER(ctypes.c_ubyte)))
    output = Blob()
    if decrypt:
        function = crypt32.CryptUnprotectData
        function.argtypes = [ctypes.POINTER(Blob), ctypes.c_void_p, ctypes.POINTER(Blob), ctypes.c_void_p,
                             ctypes.c_void_p, wintypes.DWORD, ctypes.POINTER(Blob)]
        result = function(ctypes.byref(source), None, ctypes.byref(entropy), None, None, 1, ctypes.byref(output))
    else:
        function = crypt32.CryptProtectData
        function.argtypes = [ctypes.POINTER(Blob), wintypes.LPCWSTR, ctypes.POINTER(Blob), ctypes.c_void_p,
                             ctypes.c_void_p, wintypes.DWORD, ctypes.POINTER(Blob)]
        result = function(ctypes.byref(source), 'ECUMOTORS AI', ctypes.byref(entropy), None, None, 1, ctypes.byref(output))
    if not result:
        raise RuntimeError('Не удалось обработать защищённое хранилище API-ключей')
    try:
        return ctypes.string_at(output.data, output.size)
    finally:
        kernel32.LocalFree(ctypes.cast(output.data, ctypes.c_void_p))


def _load(path):
    if not path.exists():
        return {}
    try:
        record = json.loads(path.read_text(encoding='utf-8'))
        if record['format'] != 'windows-dpapi-user-v1':
            raise ValueError
        plaintext = _crypt(base64.b64decode(record['encrypted'], validate=True), decrypt=True)
        values = json.loads(plaintext.decode('utf-8'))
        if not isinstance(values, dict) or any(k not in NAMES or not isinstance(v, str) for k, v in values.items()):
            raise ValueError
        return values
    except Exception:
        raise RuntimeError('Не удалось прочитать защищённое хранилище API-ключей') from None


def get_secret(name, path=None):
    if name not in NAMES:
        raise ValueError('Неизвестное имя API-ключа')
    external = os.environ.get(name)
    if external:
        return external
    secret_file=os.environ.get(name+'_FILE')
    if secret_file:
        with Path(secret_file).open('r',encoding='utf-8') as source:
            value=source.read(8193).strip()
        if not value or len(value)>8192 or '\0' in value:
            raise RuntimeError('Некорректный файл секрета')
        return value
    return _load(Path(path) if path else STORE).get(name)


def save_secret(name, value, path=None):
    if name not in NAMES or not isinstance(value, str) or not 1 <= len(value) <= 8192 or '\0' in value:
        raise ValueError('Недопустимые параметры API-ключа')
    target = Path(path) if path else STORE
    values = _load(target)
    values[name] = value
    encrypted = _crypt(json.dumps(values, ensure_ascii=False).encode('utf-8'))
    record = {'format': 'windows-dpapi-user-v1', 'encrypted': base64.b64encode(encrypted).decode('ascii')}
    temporary = target.with_name(target.stem+'.tmp.local.json')
    temporary.write_text(json.dumps(record, indent=2)+'\n', encoding='utf-8')
    temporary.replace(target)

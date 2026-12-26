"""Локальное подключение личной коллекции через официальный Mail.ru OAuth."""
import base64
import hmac
import json
import os
from pathlib import Path
import re
import secrets
import tempfile
import time
import threading
from http.server import BaseHTTPRequestHandler, HTTPServer
from queue import Queue
from urllib.parse import parse_qs, urlencode, urlsplit

import requests

from server.mailru_music import MailruMusic, STORE, _REFRESH_LOCK
from server.secret_store import _crypt

AUTHORIZE = 'https://connect.mail.ru/oauth/authorize'
TOKEN = 'https://connect.mail.ru/oauth/token'
REDIRECT = 'https://ai.ecumotors.ru/oauth/mailru'


def existing_profile(path=STORE):
    try:
        data = MailruMusic(path)._load()
    except Exception:
        return None
    names = ('client_id', 'client_secret', 'client_private_key', 'redirect_uri')
    return {name: data[name] for name in names} if all(data.get(name) for name in names) else None


def validate_profile(profile):
    if not re.fullmatch(r'[0-9]{1,20}', profile.get('client_id', '')):
        raise ValueError('Укажите ID приложения Mail.ru.')
    for key in ('client_secret', 'client_private_key'):
        value = profile.get(key, '')
        if not isinstance(value, str) or not 1 <= len(value) <= 256 or any(c.isspace() for c in value):
            raise ValueError('Укажите секретный и приватный ключи приложения Mail.ru.')
    if profile.get('redirect_uri') != REDIRECT:
        raise ValueError('Адрес возврата должен быть зарегистрирован для проекта ECUMOTORS AI.')
    return dict(profile)


def begin(profile, port=None):
    if isinstance(profile,str):
        if not re.fullmatch(r'[0-9]{1,20}',profile):
            raise ValueError('Некорректный ID приложения Mail.ru.')
        client_id=profile
    else:
        client_id=validate_profile(profile)['client_id']
    state = (f'ecumotors-{port}-' if port is not None else '') + secrets.token_urlsafe(32)
    url = AUTHORIZE + '?' + urlencode({'client_id': client_id,
                                      'response_type': 'code', 'redirect_uri': REDIRECT,
                                      'state': state})
    return url, state


class LocalCallback:
    """Одноразовый приём кода через браузер на локальном интерфейсе."""
    def __init__(self, profile):
        self.results = Queue(maxsize=1)
        owner = self

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *_):
                pass

            def do_GET(self):
                try:
                    if self.headers.get('Host') != f'127.0.0.1:{owner.port}':
                        raise ValueError
                    incoming = urlsplit(self.path)
                    if incoming.path != '/mailru/callback':
                        raise ValueError
                    code = callback_code(REDIRECT+'?'+incoming.query, owner.state)
                    owner.results.put_nowait(code)
                    status, message = 200, 'Возвращайтесь в ECUMOTORS AI. Проверяем подключение.'
                except Exception:
                    status, message = 400, 'Не удалось подтвердить вход. Повторите подключение в ECUMOTORS AI.'
                payload = ('<!doctype html><meta charset="utf-8"><p>'+message+'</p>').encode()
                self.send_response(status)
                self.send_header('Content-Type','text/html; charset=utf-8')
                self.send_header('Cache-Control','no-store')
                self.send_header('Referrer-Policy','no-referrer')
                self.send_header('Content-Length',str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

        self.server = HTTPServer(('127.0.0.1', 0), Handler)
        self.port = self.server.server_port
        try:
            self.url, self.state = begin(profile, self.port)
        except Exception:
            self.server.server_close()
            raise
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


def callback_code(url, state):
    parsed = urlsplit(url.strip())
    if (parsed.scheme, parsed.netloc) != ('https', 'ai.ecumotors.ru') or parsed.path not in ('/oauth/mailru','/oauth/mailru/'):
        raise ValueError('Скопируйте полный адрес возврата после входа Mail.ru.')
    params = parse_qs(parsed.query, max_num_fields=16)
    if 'error' in params:
        raise ValueError('Mail.ru отклонил авторизацию или вход был отменён.')
    if len(params.get('state', [])) != 1 or not hmac.compare_digest(params['state'][0], state):
        raise ValueError('Не удалось подтвердить текущий вход. Начните подключение заново.')
    codes = params.get('code', [])
    if len(codes) != 1 or not re.fullmatch(r'[A-Za-z0-9_-]{1,512}', codes[0]):
        raise ValueError('Mail.ru не вернул код подключения.')
    return codes[0]


def complete(profile, code, path=STORE):
    profile = validate_profile(profile)
    try:
        response = requests.post(TOKEN, data={'client_id': profile['client_id'],
            'client_secret': profile['client_secret'], 'redirect_uri': REDIRECT,
            'grant_type': 'authorization_code', 'code': code},
            timeout=20, allow_redirects=False)
        response.raise_for_status()
        if len(response.content) > 65536:
            raise ValueError
        token = response.json()
        if token.get('error') or not all(token.get(k) for k in ('access_token', 'x_mailru_vid')):
            raise ValueError
        data = {**profile, 'obtained_at': int(time.time())}
        for key in ('access_token', 'refresh_token', 'expires_in', 'token_type', 'x_mailru_vid'):
            if key in token:
                data[key] = token[key]
    except Exception:
        raise RuntimeError('Mail.ru не подтвердил подключение. Повторите вход.') from None
    return verify_and_store(data,path)


def complete_broker(code, path=STORE):
    from server.mailru_broker import request, session_fields
    return verify_and_store(session_fields(request('exchange',code=code)),path)


def verify_and_store(data,path=STORE):
    path = Path(path)
    with tempfile.TemporaryDirectory(prefix='mailru-', dir=path.parent) as temp:
        candidate = Path(temp)/'session.local.json'
        encrypted = base64.b64encode(_crypt(json.dumps(data).encode())).decode()
        candidate.write_text(json.dumps({'format':'windows-dpapi-user-v1','encrypted':encrypted}), encoding='utf-8')
        # Предыдущий аккаунт остаётся подключённым, пока доступ нового не проверен.
        catalog = MailruMusic(candidate,cache_ttl=300)
        count = len(catalog.collection())
        with _REFRESH_LOCK:
            if catalog.catalog_path.exists():
                os.replace(catalog.catalog_path,MailruMusic(path).catalog_path)
            os.replace(candidate, path)
    return count

"""Официальный OAuth GigaChat; access token хранится только в памяти."""
import hashlib
import os
import time
import uuid

from server.secret_store import get_secret

AUTH_URL = 'https://ngw.devices.sberbank.ru:9443/api/v2/oauth'


class GigaChatAuth:
    def __init__(self, scope=None):
        self.scope = scope or os.environ.get('GIGACHAT_SCOPE', 'GIGACHAT_API_PERS')
        self._cache = None

    def get_token(self, client):
        credentials = get_secret('GIGACHAT_CREDENTIALS')
        if not credentials:
            token = get_secret('GIGACHAT_ACCESS_TOKEN')
            if not token:
                raise RuntimeError('Не настроен личный ключ GigaChat API')
            return token
        if self.scope not in {'GIGACHAT_API_PERS', 'GIGACHAT_API_B2B', 'GIGACHAT_API_CORP'}:
            raise ValueError('Недопустимый scope GigaChat')
        identity = hashlib.sha256((credentials+'\0'+self.scope).encode()).digest()
        if self._cache and self._cache['identity'] == identity and self._cache['expires'] > time.time()+60:
            return self._cache['token']
        response = client.post(AUTH_URL, headers={
            'Authorization': 'Basic '+credentials, 'RqUID': str(uuid.uuid4()), 'Accept': 'application/json'},
            data={'scope': self.scope})
        response.raise_for_status()
        payload = response.json()
        token = payload.get('access_token')
        expires = payload.get('expires_at')
        # Official OpenAPI defines expires_at as an integer Unix timestamp in milliseconds.
        if not isinstance(token, str) or not token or type(expires) is not int or expires/1000 <= time.time()+60:
            raise RuntimeError('Некорректный ответ авторизации GigaChat')
        self._cache = {'token': token, 'expires': expires/1000, 'identity': identity}
        return token

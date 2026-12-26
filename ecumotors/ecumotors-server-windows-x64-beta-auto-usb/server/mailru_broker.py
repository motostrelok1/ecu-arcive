"""HTTPS-клиент посредника авторизации. Ключей разработчика в программе нет."""
import re
import requests

URL = 'https://ai.ecumotors.ru/oauth/mailru/api.php'


class BrokerError(RuntimeError):
    pass


class BrokerAuthorizationError(BrokerError):
    pass


def request(action, **parameters):
    try:
        with requests.post(URL, json={'action': action, **parameters},
                           timeout=25, stream=True, allow_redirects=False) as response:
            response.raise_for_status()
            raw = bytearray()
            for block in response.iter_content(16384):
                raw.extend(block)
                if len(raw) > 2_500_000:
                    raise ValueError
        import json
        data = json.loads(raw)
        if not isinstance(data, dict):
            raise ValueError
        if data.get('error') == 'reauth':
            raise BrokerAuthorizationError('Подключите аккаунт Mail.ru повторно.')
        if data.get('ok') is not True:
            raise ValueError
        return data
    except BrokerError:
        raise
    except Exception:
        raise BrokerError('Подключение Mail.ru сейчас недоступно. Попробуйте позже.') from None


def client_id():
    value = request('start').get('client_id', '')
    if not isinstance(value, str) or not re.fullmatch(r'[0-9]{1,20}',value):
        raise BrokerError('Mail.ru пока не подключён к сервису ECUMOTORS AI.')
    return value


def session_fields(data):
    ticket, uid = data.get('ticket'), data.get('uid')
    if (not isinstance(ticket,str) or not re.fullmatch(r'[A-Za-z0-9_-]{20,16384}',ticket)
            or not isinstance(uid,str) or not re.fullmatch(r'[0-9]{1,32}',uid)):
        raise BrokerError('Не удалось подтвердить сессию Mail.ru.')
    return {'broker':True,'ticket':ticket,'x_mailru_vid':uid}

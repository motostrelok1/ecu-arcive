"""Страница выбора населённого пункта для браузера на компьютере с сервером."""

from dataclasses import asdict
from html import escape
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import secrets
from threading import Thread
from urllib.parse import parse_qs

import httpx

from server.weather import Place, find_places, load_place, save_place


def page(token, place=None, query='', choices=(), message=''):
    current = f'<p>Сохранённое место — <strong>{escape(place.label)}</strong></p>' if place else ''
    status = f'<p role="status">{escape(message)}</p>' if message else ''
    options = ''.join(
        '<label class="choice"><input required type="radio" name="place" value="'
        + escape(json.dumps(asdict(option), ensure_ascii=False)) + '"> '
        + escape(option.label) + '</label>' for option in choices
    )
    form = (
        f'<form method="post"><input type="hidden" name="csrf" value="{token}">'
        f'<fieldset><legend>Выберите населённый пункт</legend>{options}</fieldset>'
        '<button>Сохранить</button></form>'
    ) if choices else ''
    return f'''<!doctype html>
<html lang="ru"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Погода · Малина</title>
<style>
body{{font:1rem/1.5 system-ui,sans-serif;background:#f6f7f9;color:#20242a;margin:0}}
main{{max-width:38rem;margin:clamp(1rem,8vw,5rem) auto;padding:clamp(1.25rem,5vw,2.5rem);background:white;border-radius:1rem}}
h1{{margin-top:0}} label{{display:block;font-weight:600}} .choice{{font-weight:400;padding:.5rem 0}}
input,button{{font:inherit}} input[type=search]{{box-sizing:border-box;width:100%;padding:.65rem;margin:.5rem 0;border:1px solid #747b87;border-radius:.4rem}}
button{{background:#92264d;color:white;border:0;border-radius:.4rem;padding:.65rem 1rem;margin-top:.5rem;cursor:pointer}}
fieldset{{margin:1rem 0 .4rem;border:1px solid #747b87;border-radius:.4rem}} footer{{margin-top:1.75rem}}
</style></head>
<body><main><h1>Погода в «Малине»</h1>{current}{status}
<form method="post">
<input type="hidden" name="csrf" value="{token}">
<label for="query">Город или населённый пункт</label>
<input id="query" name="query" type="search" value="{escape(query)}" minlength="2" maxlength="100" placeholder="Например, Тверь" required>
<button>Найти</button></form>{form}
<footer><small>Данные <a href="https://open-meteo.com/en/license">Open-Meteo</a> и
<a href="https://www.geonames.org/">GeoNames</a>. Прогноз озвучивается по-русски.</small></footer>
</main></body></html>'''


def start_settings():
    token = secrets.token_urlsafe(24)

    class Settings(BaseHTTPRequestHandler):
        def log_message(self, *_):
            pass

        def respond(self, status=200, **details):
            try:
                place = load_place()
            except (OSError, ValueError, TypeError):
                place = None
            body = page(token, place, **details).encode()
            self.send_response(status)
            self.send_header('Content-Type', 'text/html; charset=utf-8')
            self.send_header('Content-Length', str(len(body)))
            self.send_header('Cache-Control', 'no-store')
            self.send_header('X-Content-Type-Options', 'nosniff')
            self.send_header('Content-Security-Policy', "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'")
            self.end_headers()
            self.wfile.write(body)

        def local_page(self):
            if self.path != '/' or self.headers.get('Host') != host:
                self.send_error(404)
                return False
            return True

        def do_GET(self):
            if self.local_page():
                self.respond()

        def do_POST(self):
            if not self.local_page():
                return
            if self.headers.get('Origin') not in (None, url.rstrip('/')):
                self.send_error(403)
                return
            try:
                length = int(self.headers.get('Content-Length', '0'))
                if not 0 < length <= 4096 or self.headers.get_content_type() != 'application/x-www-form-urlencoded':
                    raise ValueError
                self.connection.settimeout(3)
                fields = parse_qs(self.rfile.read(length).decode(), max_num_fields=4)
            except (ValueError, OSError):
                self.send_error(400)
                return
            supplied = fields.get('csrf', [''])[0]
            if not secrets.compare_digest(supplied.encode(), token.encode()):
                self.send_error(403)
                return
            if 'place' in fields:
                try:
                    save_place(Place(**json.loads(fields['place'][0])))
                except (ValueError, TypeError, OSError):
                    self.respond(400, message='Не удалось сохранить населённый пункт.')
                else:
                    self.respond(message='Сохранено. Скажите «Малина, какая погода?»')
                return
            query = fields.get('query', [''])[0]
            try:
                choices = find_places(query)
            except (httpx.HTTPError, ValueError, TypeError, KeyError):
                self.respond(502, query=query, message='Поиск пока недоступен. Проверьте название и попробуйте ещё раз.')
            else:
                message = '' if choices else 'Ничего не найдено. Попробуйте другое написание или добавьте регион через запятую.'
                self.respond(query=query, choices=choices, message=message)

    server = ThreadingHTTPServer(('127.0.0.1', 0), Settings)
    host = f'127.0.0.1:{server.server_port}'
    url = f'http://{host}/'
    Thread(target=server.serve_forever, daemon=True).start()
    return server, url

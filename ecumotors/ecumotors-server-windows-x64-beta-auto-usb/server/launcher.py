"""Visible local server launcher, with temporary mode and no saved mode changes."""
import argparse
import json
import os
import sys

import uvicorn

from server.app import create_app
from server.pipeline import ROOT, Pipeline

LABELS = {'voice': 'Голосовой диалог с ИИ', 'tone': 'Проверка динамика: тон 440 Гц',
          'echo': 'Проверка микрофона: повтор вашей записи'}


def main():
    parser = argparse.ArgumentParser(description='ECUMOTORS AI — локальный сервер')
    parser.add_argument('--mode', choices=tuple(LABELS), default='voice')
    parser.add_argument('--host', default='0.0.0.0')
    parser.add_argument('--port', type=int, default=8765)
    parser.add_argument('--server-wake-name', nargs='?', const='__settings__', help='Имя распознаётся на ПК; без значения берётся из настроек')
    args = parser.parse_args()
    os.chdir(ROOT)
    print('ECUMOTORS AI — ' + LABELS[args.mode], flush=True)
    print('После запуска HTTPS на ESP32 удерживайте кнопку, затем отпустите. Закройте окно для остановки.', flush=True)
    if args.mode != 'voice':
        print('ИИ, распознавание и синтез речи в этом режиме не запускаются.', flush=True)
    print('Перед сменой режима остановите прежний сервер. HTTPS, порт: ' + str(args.port), flush=True)
    try:
        config = json.loads((ROOT/'server/config.local.json').read_text(encoding='utf-8'))
        if args.server_wake_name:
            if args.mode != 'voice': raise ValueError('Server wake requires voice mode')
            name=config.get('assistant_name','София') if args.server_wake_name=='__settings__' else args.server_wake_name
            config=dict(config,server_wake_name=name)
            print('Включена серверная активация: звук ожидания идёт на этот ПК, без записи и отправки в облако.',flush=True)
        pipeline = Pipeline(dict(config, audio_mode=args.mode), settings_path=ROOT/'server/config.local.json')
        def stop_server():
            server.should_exit = True

        app = create_app(config, pipeline=pipeline, audio_mode=args.mode, local_shutdown=stop_server)
        if args.mode == 'voice':
            print('Подготовка локального распознавания русской речи.', flush=True)
            pipeline.load_stt_model()
            if config.get('followup_strategy')=='semantic-local':
                print('Подготовка локального смыслового отбора реплик.',flush=True)
                pipeline.prepare_recipient()
            print('Подготовка локального русского голоса.', flush=True)
            if config.get('music_multilingual_stt',False):
                print('Подготовка локального распознавания музыкальных названий.',flush=True)
                try:pipeline.prepare_music_stt()
                except Exception:print('Многоязычное распознавание недоступно; сохранён русский резерв.',flush=True)
            pipeline.tts('Готово.')  # Warm local synthesis in memory; never sent to a speaker or cloud.
            if config.get('mailru_music_enabled',False):
                print('Подготовка личного списка Mail.ru.',flush=True)
                try:
                    from server.mailru_music import MailruMusic
                    catalog=MailruMusic(cache_ttl=300)
                    saved=catalog._catalog(catalog._load())
                    rows=saved['rows'] if saved is not None else catalog.collection()
                    print('Личный список подготовлен, записей: '+str(len(rows)),flush=True)
                except Exception:print('Предзагрузка музыки не завершена; сервер запустится с повтором при запросе.',flush=True)
        if args.mode == 'voice' and config.get('provider', 'ollama') == 'ollama':
            print('Подготовка локальных моделей. Дождитесь сообщения о запуске HTTPS.', flush=True)
            try:
                pipeline.warmup()
                print('Модели подготовлены; Ollama удерживается в памяти до 30 минут после запроса.', flush=True)
            except Exception as exc:
                print('Предзагрузка не завершилась: ' + type(exc).__name__ + '. Сервер запускается; проверьте локальную Ollama и Vosk.', flush=True)
        server = uvicorn.Server(uvicorn.Config(
            app, host=args.host, port=args.port, proxy_headers=False,
            ssl_keyfile=str(ROOT/'server/tls/server.key'),
            ssl_certfile=str(ROOT/'server/tls/server.crt'), access_log=False, timeout_graceful_shutdown=5,
        ))
        server.run()
    except (FileNotFoundError, ValueError, OSError) as exc:
        print('Не удалось запустить сервер: ' + type(exc).__name__, file=sys.stderr)
        print('Проверьте наличие локальной конфигурации/TLS и свободен ли порт.', file=sys.stderr)
        raise SystemExit(1)


if __name__ == '__main__':
    main()

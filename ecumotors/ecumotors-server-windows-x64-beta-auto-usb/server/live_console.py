"""Локальное окно журнала и распознавания Малины."""

import time
from urllib.error import HTTPError

from server.start_at_logon import LOG_DIR, local_request


def main():
    print('Малина — журнал в реальном времени')
    print('В этой консоли появляется текст обращений после имени или кнопки.')
    print('Текст из окна не записывается сервером в журнал. Закрытие окна не останавливает сервер.')
    path = None
    log = None
    initial = True
    last_health = None
    last_voice = None
    wake_unavailable = False
    next_health = 0
    status = None
    last_attempt = None
    try:
        while True:
            latest = max(LOG_DIR.glob('server-autostart-*.log'), default=None)
            if latest != path:
                if log:
                    log.close()
                path = latest
                log = path.open(encoding='utf-8', errors='replace') if path else None
                if initial and log:
                    log.seek(0, 2)
            initial = False
            if log:
                while True:
                    position = log.tell()
                    line = log.readline()
                    if not line.endswith('\n'):
                        log.seek(position)
                        break
                    print(line.rstrip('\n'))

            now = time.monotonic()
            try:
                event = local_request('/local/intent-diagnostic', authenticated=True, method='POST')
                new_status = 'Подключено к серверу.'
                if event:
                    attempt = event.get('attempt')
                    if attempt != last_attempt:
                        text = event.get('text')
                        if text:
                            print('Распознано:', ' '.join(text.split()))
                        else:
                            print('Запись получена, речь не распознана.')
                        last_attempt = attempt
                    if event.get('route') == 'followup_ignored':
                        print('Реплика пропущена: сервер не принял её за обращение.')
            except HTTPError as error:
                new_status = 'Сервер доступен, но режим просмотра распознавания не включился.' if error.code == 404 else 'Проверка сервера не прошла.'
            except (OSError, ValueError, KeyError):
                new_status = 'Жду запуска сервера…'
            if new_status != status:
                print(new_status)
                status = new_status

            if now >= next_health:
                next_health = now + 5
                try:
                    health = local_request('/health')
                    wake = health.get('server_wake', {})
                    voice = (health.get('voice_requests', 0), health.get('voice_busy', False))
                    if wake.get('enabled'):
                        counters = (wake['chunks'], wake['detections'])
                        handling_voice = voice[1] or (last_voice is not None and (last_voice[1] or last_voice[0] != voice[0]))
                        if last_health and counters[0] >= last_health[0]:
                            received = counters[0] - last_health[0]
                            detected = counters[1] - last_health[1]
                            if received:
                                if wake_unavailable:
                                    print('Звук ожидания снова поступает.')
                                wake_unavailable = False
                                print(f'Звук ожидания: {received} блоков, новых распознаваний имени: {detected}.')
                            elif not handling_voice and not wake_unavailable:
                                wake_unavailable = True
                                print('В режиме ожидания звук с колонки не поступает.')
                        last_health = counters
                    last_voice = voice
                except (OSError, ValueError, KeyError):
                    last_health = None
                    last_voice = None
            time.sleep(.65)
    except KeyboardInterrupt:
        pass
    finally:
        if log:
            log.close()


if __name__ == '__main__':
    main()

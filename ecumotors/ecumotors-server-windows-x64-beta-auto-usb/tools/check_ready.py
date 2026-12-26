"""Локальная проверка готовности ПК. Без ESP32, облачных вызовов и вывода секретов."""
import argparse
import datetime as dt
import ipaddress
import json
from pathlib import Path
import socket
import sys
import ssl

import httpx
from cryptography import x509
from cryptography.hazmat.primitives import serialization

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))


def check_tls(cert_path, key_path, now=None):
    cert = x509.load_pem_x509_certificate(cert_path.read_bytes())
    key = serialization.load_pem_private_key(key_path.read_bytes(), password=None)
    encode = lambda k: k.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
    if encode(cert.public_key()) != encode(key.public_key()):
        raise ValueError('Сертификат не соответствует приватному ключу')
    now = now or dt.datetime.now(dt.timezone.utc)
    if not cert.not_valid_before_utc <= now < cert.not_valid_after_utc:
        raise ValueError('Сертификат ещё не действует или истёк')
    addresses = cert.extensions.get_extension_for_class(x509.SubjectAlternativeName).value.get_values_for_type(x509.IPAddress)
    if ipaddress.ip_address('127.0.0.1') not in addresses:
        raise ValueError('В сертификате отсутствует 127.0.0.1 для локальной диагностики')
    return {'expires': cert.not_valid_after_utc.isoformat(), 'addresses': [str(a) for a in addresses]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--installation-only', action='store_true')
    args = parser.parse_args()
    checks = []
    def run(name, fn):
        try:
            details = fn()
            checks.append({'name': name, 'ok': True, 'details': details})
            print('ГОТОВО: ' + name, flush=True)
            return details
        except Exception as exc:
            # Do not print exception messages: HTTP/config errors can contain credentials.
            checks.append({'name': name, 'ok': False, 'error_type': type(exc).__name__})
            print('ПРОБЛЕМА: ' + name + ' (' + type(exc).__name__ + ')', flush=True)
            return None

    def config_check():
        cfg = json.loads((ROOT/'server/config.local.json').read_text(encoding='utf-8-sig'))
        if len(cfg.get('device_token', '')) < 32:
            raise ValueError('Invalid token')
        provider = cfg.get('provider', 'ollama')
        if provider not in {'ollama', 'gigachat', 'yandex'}:
            raise ValueError('Unknown provider')
        # Only a fixed loopback endpoint is contacted, never a configured remote URL.
        if provider == 'ollama' and cfg.get('ollama_url', 'http://127.0.0.1:11434').rstrip('/') not in {'http://127.0.0.1:11434', 'http://localhost:11434'}:
            raise ValueError('Ollama endpoint must be local for this diagnostic')
        return {'provider': provider, 'model': cfg['model'], 'allow_cloud': cfg.get('allow_cloud', False)}

    cfg = run('Локальная конфигурация и токен', config_check)
    run('Сертификат TLS и соответствие ключа', lambda: check_tls(ROOT/'server/tls/server.crt', ROOT/'server/tls/server.key'))

    def vosk_check():
        from vosk import Model, SetLogLevel
        SetLogLevel(-1)
        model = Model(str(ROOT/'server/models/vosk-model-small-ru-0.22'))
        del model
        return 'Русская модель загружается'
    run('Модель распознавания Vosk', vosk_check)

    def ollama_check():
        if not cfg:
            raise ValueError('Local config unavailable')
        if cfg['provider'] != 'ollama':
            from server.secret_store import get_secret
            if cfg.get('allow_cloud') is not True:
                raise ValueError('Cloud text transmission is not enabled')
            if cfg['provider'] == 'gigachat':
                import os
                if not (get_secret('GIGACHAT_CREDENTIALS') or get_secret('GIGACHAT_ACCESS_TOKEN')):
                    raise ValueError('GigaChat credential is not configured')
                context = ssl.create_default_context()
                context.load_verify_locations(cafile=os.environ.get('GIGACHAT_CA_FILE', str(ROOT/'server/certificates/russian_trusted_root_ca.pem')))
            else:
                import os
                if not get_secret('YANDEX_API_KEY') or not os.environ.get('YANDEX_FOLDER_ID'):
                    raise ValueError('Yandex credentials are not configured')
            return {'provider': cfg['provider'], 'model': cfg['model'], 'local_settings_verified': True,
                    'note': 'Проверены только локальные настройки; сетевой/платный запрос не выполнялся'}
        with httpx.Client(trust_env=False, timeout=5) as client:
            response = client.get('http://127.0.0.1:11434/api/tags')
            response.raise_for_status()
        names = {m['name'] for m in response.json()['models']}
        wanted = cfg['model']
        if wanted not in names and wanted + ':latest' not in names:
            raise ValueError('Configured model not installed')
        return {'model': wanted, 'installed': True}
    if not args.installation_only:
        run('Выбранная модель и локальные настройки доступа', ollama_check)

    def voice_check():
        from server.tts_worker import WindowsTTS
        worker = WindowsTTS(timeout=20)
        try:
            pcm = worker.synthesize('Проверка готовности.')
            return {'voice': 'Microsoft Irina Desktop', 'pcm_bytes': len(pcm), 'format': 'PCM16 mono 16000 Hz'}
        finally:
            worker.close()
    if args.installation_only:
        def installed_voice_check():
            import subprocess
            sample = ROOT/'.local-tmp/installation-voice.wav'
            try:
                subprocess.run([sys.executable, '-X', 'utf8',
                                '-m', 'tools.preview_voice', '--voice', 'silero_xenia',
                                '--output', str(sample)], cwd=ROOT, check=True, timeout=90)
                if sample.stat().st_size <= 44:
                    raise ValueError('Empty voice sample')
                return 'Локальный нейроголос синтезирует речь; воспроизведение не включалось'
            finally:
                sample.unlink(missing_ok=True)
        run('Нейроголос Silero', installed_voice_check)
        def radio_check():
            import subprocess
            decoder = ROOT/'.tools/ffmpeg/ffmpeg.exe'
            subprocess.run([str(decoder), '-version'], check=True, timeout=15,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            return 'Локальный декодер радио и музыки запускается'
        run('Радио и музыка', radio_check)
    else:
        run('Русский голос Windows', voice_check)

    def port_check():
        try:
            with socket.socket() as probe:
                if hasattr(socket, 'SO_EXCLUSIVEADDRUSE'):
                    probe.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
                probe.bind(('0.0.0.0', 8765))
        except OSError:
            context = ssl.create_default_context(cafile=str(ROOT/'server/tls/server.crt'))
            with httpx.Client(verify=context, trust_env=False, timeout=3) as client:
                health = client.get('https://127.0.0.1:8765/health')
                health.raise_for_status()
            if health.json().get('service') != 'ECUMOTORS AI':
                raise ValueError('Port is occupied by another service')
            return 'Наш HTTPS-сервер уже работает. Второй экземпляр запускать не нужно.'
        return 'Порт 8765 свободен; сервер этим тестом не запускается'
    run('Порт локального сервера', port_check)
    ok = all(c['ok'] for c in checks)
    report = {'date': dt.datetime.now(dt.timezone.utc).isoformat(), 'ready': ok,
              'hardware_tested': False, 'cloud_called': False, 'checks': checks}
    (ROOT/'tests').mkdir(exist_ok=True)
    report['installation_only'] = args.installation_only
    (ROOT/'tests/readiness.json').write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf-8')
    print('\n' + ('Компоненты готовы. Личные аккаунты подключаются в окне сервера.' if ok and args.installation_only else 'ПК готов к следующему аппаратному испытанию.' if ok else 'Есть проблемы. Отчёт: tests/readiness.json'))
    return 0 if ok else 1


if __name__ == '__main__':
    raise SystemExit(main())

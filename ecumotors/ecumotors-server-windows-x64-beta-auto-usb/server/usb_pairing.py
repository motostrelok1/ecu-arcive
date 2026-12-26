"""Первичная привязка колонки по физическому USB, без передачи ключей в сеть."""
import hashlib
import ipaddress
import json
from pathlib import Path
import socket
import threading
import time
from urllib.parse import urlsplit

PREFIX = b'ECUMOTORS_PAIR '
ROOT = Path(__file__).resolve().parents[1]


def fingerprint(settings):
    value = '\n'.join(settings[key] for key in ('url', 'token', 'cert'))
    return hashlib.sha256(value.encode('utf-8')).hexdigest()


def local_settings(root=ROOT, address=None):
    pairing = json.loads((root/'server/pairing.local.json').read_text(encoding='utf-8-sig'))
    if address is None:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as probe:
            # Выбор локального интерфейса по маршруту; UDP-пакеты не отправляются.
            probe.connect(('192.0.2.1', 9))
            address = probe.getsockname()[0]
    wanted = f'https://{address}:8765'
    if wanted not in pairing['server_urls']:
        raise ValueError('Active LAN address is not present in pairing settings')
    parsed = urlsplit(wanted)
    ip = ipaddress.ip_address(parsed.hostname)
    if not ip.is_private or ip.is_loopback or ip.is_link_local:
        raise ValueError('A private LAN address is required')
    cert = pairing['certificate']
    token = pairing['device_token']
    current = json.loads((root/'server/config.local.json').read_text(encoding='utf-8-sig'))
    if current.get('device_token') != token:
        raise ValueError('Pairing settings do not match the current server token')
    if len(token) < 32 or '-----BEGIN CERTIFICATE-----' not in cert or 'PRIVATE KEY' in cert:
        raise ValueError('Invalid local pairing settings')
    # Не записывать сертификат, не соответствующий выбранному LAN-адресу.
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes
    certificate = x509.load_pem_x509_certificate(cert.encode('ascii'))
    active_certificate = x509.load_pem_x509_certificate((root/'server/tls/server.crt').read_bytes())
    if certificate.fingerprint(hashes.SHA256()) != active_certificate.fingerprint(hashes.SHA256()):
        raise ValueError('Pairing certificate does not match the current server')
    addresses = certificate.extensions.get_extension_for_class(x509.SubjectAlternativeName).value
    if ip not in addresses.get_values_for_type(x509.IPAddress):
        raise ValueError('Certificate does not cover the active LAN address')
    return {'url': wanted, 'token': token, 'cert': cert}


def send(port, message):
    packet = PREFIX + json.dumps(message, separators=(',', ':')).encode('utf-8') + b'\n'
    if len(packet) > 7000:
        raise ValueError('USB message is too long')
    # Небольшие порции для штатной FIFO USB Serial/JTAG C3.
    for offset in range(0, len(packet), 16):
        part = packet[offset:offset+16]
        if port.write(part) != len(part):
            raise OSError('Incomplete USB write')
        time.sleep(.004)
    port.flush()


def receive(port, operation, timeout=1.5):
    deadline = time.monotonic()+timeout
    pending = bytearray()
    while time.monotonic() < deadline:
        pending.extend(port.read(max(1, min(port.in_waiting, 2048))))
        if len(pending) > 16384:
            raise ValueError('USB response is too long')
        while b'\n' in pending:
            raw, _, remainder = pending.partition(b'\n')
            pending = bytearray(remainder)
            if not raw.startswith(PREFIX):
                continue
            data = json.loads(raw[len(PREFIX):])
            if data.get('op') == operation:
                return data
    raise TimeoutError('No ECUMOTORS pairing response')


def pair_port(port, settings, expected_device_id=None):
    send(port, {'op': 'hello'})
    hello = receive(port, 'hello', timeout=.5)
    if (hello.get('service') != 'ECUMOTORS AI' or hello.get('protocol') != 1
            or hello.get('chip') != 'esp32c3' or not hello.get('device_id')):
        raise ValueError('Unexpected USB firmware')
    if expected_device_id and hello['device_id'].lower() != expected_device_id.replace(':', '').lower():
        raise ValueError('USB identity does not match firmware identity')
    expected = fingerprint(settings)
    if hello.get('fingerprint') == expected:
        return hello['device_id']
    if hello.get('pairing_allowed') is not True:
        raise PermissionError('Physical setup mode is required')
    nonce = hello.get('nonce')
    if not isinstance(nonce, str) or len(nonce) != 32:
        raise ValueError('Invalid USB pairing nonce')
    send(port, dict(settings, op='pair', nonce=nonce))
    result = receive(port, 'paired', timeout=2)
    if result.get('ok') is not True or result.get('fingerprint') != expected:
        raise ValueError('USB pairing was not confirmed')
    return hello['device_id']


def start(on_status=lambda message: None, root=ROOT):
    """Работает только пока открыто приложение. COM-порт закрывается после обмена."""
    stop = threading.Event()
    cache_path = root/'server/usb-pairing.local.json'

    def run():
        try:
            import serial
            from serial.tools import list_ports
        except ImportError:
            on_status('Для подключения колонки требуется обновление программы.')
            return
        while not stop.is_set():
            try:
                settings = local_settings(root)
                signature = fingerprint(settings)
                try:
                    cache = json.loads(cache_path.read_text(encoding='utf-8'))
                except (OSError, ValueError):
                    cache = {}
                for device in list_ports.comports():
                    if stop.is_set():
                        break
                    if (device.vid, device.pid) != (0x303a, 0x1001) or not device.serial_number:
                        continue
                    port = serial.Serial(port=None, baudrate=115200, timeout=.05, write_timeout=1)
                    port.port = device.device
                    port.dtr = False
                    port.rts = False
                    try:
                        port.open()
                        pair_port(port, settings, device.serial_number)
                        cache[device.serial_number] = signature
                        cache_path.write_text(json.dumps(cache, indent=2), encoding='utf-8')
                        on_status('Колонка подключена. В её настройках укажите Wi-Fi и пароль.')
                    except (OSError, ValueError, TimeoutError, serial.SerialException):
                        # Никаких содержимого пакетов, токенов или сертификатов в журнале.
                        pass
                    finally:
                        port.close()
            except (OSError, ValueError, KeyError):
                on_status('Подключение колонки ожидает готовности локальных настроек.')
            stop.wait(10)

    threading.Thread(target=run, name='ecumotors-usb-pairing', daemon=True).start()
    return stop

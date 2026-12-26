"""Download free Russian STT model, create device token and private LAN TLS cert."""
import datetime
import hashlib
import ipaddress
import json
from pathlib import Path
import secrets
import socket
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parent.parent


def main():
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.x509.oid import NameOID
    models = ROOT/'server/models'
    models.mkdir(exist_ok=True)
    model = models/'vosk-model-small-ru-0.22'
    if not model.is_dir():
        archive = models/'vosk-model-small-ru-0.22.zip'
        if not archive.is_file():
            urllib.request.urlretrieve('https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip', archive)
        digest = hashlib.sha256(archive.read_bytes()).hexdigest()
        if digest != '961d5ff98a17f4aa6de69864d0aa71fa5bac682301d2b5d17a3f24c5c99a46d4':
            raise RuntimeError('Контрольная сумма модели Vosk не совпадает. Скачайте архив сервера заново.')
        (models/'download-sha256.txt').write_text(digest + '  ' + archive.name + '\n', encoding='utf-8')
        # Extract known directory only; reject paths outside models.
        with zipfile.ZipFile(archive) as z:
            for info in z.infolist():
                target = (models/info.filename).resolve()
                if not target.is_relative_to(models.resolve()):
                    raise ValueError('Unsafe archive path')
            z.extractall(models)
    addresses = sorted({a for a in socket.gethostbyname_ex(socket.gethostname())[2] if ':' not in a})
    ips = sorted(set(addresses + ['127.0.0.1']))
    config_path = ROOT/'server/config.local.json'
    config = json.loads(config_path.read_text(encoding='utf-8')) if config_path.exists() else {
        'device_token': secrets.token_urlsafe(32), 'provider': 'gigachat', 'model': 'GigaChat-2',
        'allow_cloud': False, 'voice': 'silero_xenia', 'assistant_name': 'Малина',
        'foreign_pronunciation': 'russian', 'legacy_local_answers': False,
        'ollama_url': 'http://127.0.0.1:11434'}
    config.setdefault('music_autoplay_enabled',True)
    config_path.write_text(json.dumps(config, indent=2), encoding='utf-8')
    tls = ROOT/'server/tls'
    tls.mkdir(exist_ok=True)
    if not (tls/'server.key').exists():
        key = rsa.generate_private_key(public_exponent=65537, key_size=2048)
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, 'ECUMOTORS local development')])
        now = datetime.datetime.now(datetime.timezone.utc)
        certificate = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
            .serial_number(x509.random_serial_number()).not_valid_before(now-datetime.timedelta(days=1))
            .not_valid_after(now+datetime.timedelta(days=365))
            .add_extension(x509.BasicConstraints(ca=True, path_length=0), critical=True)
            .add_extension(x509.SubjectAlternativeName([x509.DNSName('localhost')] + [x509.IPAddress(ipaddress.ip_address(ip)) for ip in ips]), critical=False)
            .sign(key, hashes.SHA256()))
        (tls/'server.key').write_bytes(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()))
        (tls/'server.crt').write_bytes(certificate.public_bytes(serialization.Encoding.PEM))
    # Local pairing file contains private token: excluded from Git, never publish.
    pairing = {'server_urls': ['https://' + ip + ':8765' for ip in addresses],
               'device_token': config['device_token'], 'certificate': (tls/'server.crt').read_text()}
    (ROOT/'server/pairing.local.json').write_text(json.dumps(pairing, ensure_ascii=False, indent=2), encoding='utf-8')
    print('Russian model installed; private pairing configuration ready. LAN addresses:', ', '.join(addresses))


if __name__ == '__main__':
    main()

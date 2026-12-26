"""Тот же голосовой сервер за собственным TLS reverse proxy; без Windows API."""
import argparse
import ipaddress
import json
import os
from pathlib import Path
import sys

import uvicorn
from server.app import create_app
from server.pipeline import ROOT,Pipeline
from server.assistant_settings import preferences

def validate_binding(host,behind_proxy):
    loopback=host=='localhost'
    try:loopback=loopback or ipaddress.ip_address(host).is_loopback
    except ValueError:pass
    if not loopback and not behind_proxy:
        raise ValueError('Для внешнего bind требуется явный --behind-proxy и закрытая сеть reverse proxy')


def validate_runtime_config(config, platform=None):
    platform = platform or os.name
    token = config.get('device_token')
    if not isinstance(token,str) or not 32<=len(token)<=128 or token.startswith('REPLACE_'):
        raise ValueError('Сначала создайте уникальный токен устройства')
    settings = preferences(config)
    if platform!='nt' and settings['voice']=='windows_irina':
        raise ValueError('На Linux выберите установленный локальный нейроголос')
    if platform!='nt' and config.get('foreign_pronunciation','russian')!='russian':
        raise ValueError('На Linux пока поддерживается русское произношение названий')
    if config.get('server_wake_name') and config.get('background_audio_consent') is not True:
        raise ValueError('Для серверной активации нужно явное согласие на передачу звука ожидания')
    if config.get('legacy_local_answers',False):
        raise ValueError('В облачном прототипе обычные ответы должны идти выбранной модели')

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--config',type=Path,default=ROOT/'server/config.local.json')
    parser.add_argument('--host',default='127.0.0.1')
    parser.add_argument('--port',type=int,default=8765)
    parser.add_argument('--behind-proxy',action='store_true')
    args=parser.parse_args();validate_binding(args.host,args.behind_proxy)
    config=json.loads(args.config.read_text(encoding='utf-8'))
    validate_runtime_config(config)
    # Публичная проверка жизни не должна показывать активность микрофона владельца.
    config=dict(config,public_health_only=True)
    pipeline=Pipeline(config,settings_path=args.config)
    pipeline.prepare_recipient()
    pipeline.load_stt_model();pipeline.tts('Готово.')
    app=create_app(config,pipeline)
    # Не принимать поддельные forwarded headers от произвольных клиентов.
    uvicorn.run(app,host=args.host,port=args.port,access_log=False,proxy_headers=False)

if __name__=='__main__':main()

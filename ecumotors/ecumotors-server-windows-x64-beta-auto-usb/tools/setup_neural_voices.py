"""Явная установка локальных голосов на E; не покупает услуги и не включает звук."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys

ROOT=Path(__file__).resolve().parent.parent
MODEL_URL='https://models.silero.ai/models/tts/ru/v5_6_ru.pt'
MODEL_SHA='04cc9b1d08ce38bcaa9d02c488d80d3e6806d17f7eaa7c95982f36a3cbf50b2e'

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--install',action='store_true')
    args=parser.parse_args()
    if not args.install:parser.error('Для загрузки окружения и весов требуется --install')
    temporary=ROOT/'.local-tmp';temporary.mkdir(exist_ok=True)
    env=dict(os.environ,TEMP=str(temporary),TMP=str(temporary),PIP_CACHE_DIR=str(ROOT/'.cache/pip'),
             PIP_DISABLE_PIP_VERSION_CHECK='1',PIP_NO_INPUT='1')
    target=ROOT/'.tts-venv'
    executable=target/('Scripts/python.exe' if os.name=='nt' else 'bin/python')
    if not executable.is_file():subprocess.run([sys.executable,'-m','venv',str(target)],check=True,env=env)
    wheels=ROOT/'wheelhouse'
    if wheels.is_dir():
        env['PIP_NO_INDEX']='1'
        print('Установка нейроголосов из локальных библиотек…',flush=True)
        subprocess.run([str(executable),'-m','pip','install','--no-index','--find-links',str(wheels),
                        'torch==2.7.1+cpu','numpy==2.2.6','scipy==1.15.3'],check=True,env=env)
    else:
        subprocess.run([str(executable),'-m','pip','install','--timeout','20','--retries','2','torch==2.7.1',
                        '--index-url','https://download.pytorch.org/whl/cpu'],check=True,env=env)
        subprocess.run([str(executable),'-m','pip','install','--timeout','20','--retries','2',
                        'numpy==2.2.6','scipy==1.15.3'],check=True,env=env)
    import httpx
    destination=ROOT/'server/models/silero-ru';destination.mkdir(parents=True,exist_ok=True)
    model=destination/'v5_6_ru.pt'
    if not model.exists() or hashlib.sha256(model.read_bytes()).hexdigest()!=MODEL_SHA:
        if wheels.is_dir():
            raise RuntimeError('Модель Silero отсутствует или повреждена. Скачайте полный архив сервера заново.')
        temporary=model.with_suffix('.download')
        try:
            with httpx.Client(timeout=90,follow_redirects=True,trust_env=False) as client:
                with client.stream('GET',MODEL_URL) as response:
                    response.raise_for_status()
                    with temporary.open('wb') as output:
                        for block in response.iter_bytes(1024*1024):output.write(block)
            if hashlib.sha256(temporary.read_bytes()).hexdigest()!=MODEL_SHA:raise RuntimeError('Контрольная сумма модели изменилась; требуется проверка новой версии')
            temporary.replace(model)
        finally:temporary.unlink(missing_ok=True)
    for source,name in [('silero-ru-LICENSE','LICENSE'),('silero-ru-provenance.json','provenance.json')]:
        (destination/name).write_bytes((ROOT/'research/tts'/source).read_bytes())
    print('Пять локальных голосов установлены. Лицензия модели: CC-BY-NC-SA-4.0, для личного прототипа.')

if __name__=='__main__':main()

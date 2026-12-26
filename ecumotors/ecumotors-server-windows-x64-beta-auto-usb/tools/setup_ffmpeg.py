"""Локальный FFmpeg с проверенной контрольной суммой; Windows PATH не меняется."""
import argparse,hashlib,json,zipfile,subprocess
from pathlib import Path
import httpx

URL='https://github.com/GyanD/codexffmpeg/releases/download/9.1/ffmpeg-9.1-essentials_build.zip'
SHA='b9bbbb3acece000cbeec994f856649354e52c773807841e78908374b24d658fd'

def main():
    parser=argparse.ArgumentParser(description=__doc__);parser.add_argument('--install',action='store_true');args=parser.parse_args()
    if not args.install:parser.error('Требуется явное --install')
    root=Path(__file__).resolve().parent.parent
    temporary=root/'.local-tmp';temporary.mkdir(exist_ok=True)
    archive=temporary/'ffmpeg-9.1-mirror.zip'
    dest=root/'.tools/ffmpeg';dest.mkdir(parents=True,exist_ok=True)
    manifest=dest/'bundled-sha256.json'
    if manifest.is_file():
        expected=json.loads(manifest.read_text(encoding='utf-8'))
        for name in ('ffmpeg.exe','ffprobe.exe','LICENSE','provenance.json'):
            if hashlib.sha256((dest/name).read_bytes()).hexdigest()!=expected[name]:
                raise RuntimeError('Повреждён комплект FFmpeg. Скачайте архив сервера заново.')
        subprocess.run([str(dest/'ffmpeg.exe'),'-version'],check=True,stdout=subprocess.DEVNULL)
        print('Радио и музыка подготовлены из комплекта установки.',flush=True)
        return
    if not archive.exists() or hashlib.sha256(archive.read_bytes()).hexdigest()!=SHA:
        with httpx.Client(timeout=90,follow_redirects=True,trust_env=False) as client:
            with client.stream('GET',URL) as response:
                response.raise_for_status()
                with archive.open('wb') as out:
                    for block in response.iter_bytes(1024*1024):out.write(block)
    if hashlib.sha256(archive.read_bytes()).hexdigest()!=SHA:raise RuntimeError('FFmpeg checksum mismatch')
    with zipfile.ZipFile(archive) as z:
        for item in z.infolist():
            name=Path(item.filename).name
            if name in ('ffmpeg.exe','ffprobe.exe','LICENSE','LICENSE.txt','LICENSE.md'):(dest/name).write_bytes(z.read(item))
    (dest/'provenance.json').write_text(json.dumps({'version':'9.1','source':URL,'sha256':SHA,'publisher_sha256_verified':True},indent=2)+'\n',encoding='utf-8')
    print('FFmpeg установлен только в каталог проекта; Windows PATH не менялся.')

if __name__=='__main__':main()

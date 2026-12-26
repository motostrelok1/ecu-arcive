"""Пример выбранного голоса: синтетическая фраза, без API и личной речи."""
import argparse
from pathlib import Path
import sys
import tempfile
import wave

ROOT=Path(__file__).resolve().parent.parent
sys.path.insert(0,str(ROOT))
from server.pipeline import Pipeline
from server.voice_catalog import VOICES

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--voice',choices=tuple(VOICES),required=True)
    parser.add_argument('--rate',choices=('slow','medium','fast'),default='medium')
    parser.add_argument('--output',type=Path)
    parser.add_argument('--play',action='store_true')
    args=parser.parse_args()
    pipeline=Pipeline({'voice':args.voice,'voice_rate':args.rate})
    try:
        pcm=pipeline.tts('Привет! Давай познакомимся. Я помогу найти ответ. Тебе на К. После Твери нужна буква Р.')
        temporary=False
        path=args.output
        if path is None:
            directory=ROOT/'.local-tmp';directory.mkdir(parents=True,exist_ok=True)
            handle=tempfile.NamedTemporaryFile(dir=directory,suffix='.wav',prefix='ecumotors-voice-',delete=False)
            path=Path(handle.name);handle.close();temporary=True
        with wave.open(str(path),'wb') as f:
            f.setnchannels(1);f.setsampwidth(2);f.setframerate(16000);f.writeframes(pcm)
        try:
            if args.play:
                import winsound
                winsound.PlaySound(str(path),winsound.SND_FILENAME)
            elif not temporary:print(str(path))
        finally:
            if temporary:path.unlink(missing_ok=True)
    finally:
        pipeline.tts_worker.close()
        if pipeline.neural_worker:pipeline.neural_worker.close()

if __name__=='__main__':main()

"""Обновить голосовые названия всех уже привязанных владельцем устройств Tuya."""
from pathlib import Path
import sys

ROOT=Path(__file__).resolve().parent.parent
sys.path.insert(0,str(ROOT))
from server.tuya import load_config,save_config,TuyaClient,TuyaError,synchronized_config


def main():
    try:
        config=load_config()
        if not config:raise TuyaError('Сначала сохраните подключение в «Подключить Tuya.cmd»')
        updated=synchronized_config(TuyaClient(config))
        save_config(updated)
        print('Устройств в голосовом управлении:',len(updated['devices']))
        print('Включение и выключение по названиям Smart Life. Физических команд не отправлялось.')
        return 0
    except TuyaError as exc:
        print(str(exc));print('Прежняя конфигурация сохранена.');return 1


if __name__=='__main__':raise SystemExit(main())

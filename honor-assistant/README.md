# Honor Assistant — гибридный голосовой помощник на Android

Самостоятельный проект в отдельном каталоге репозитория ECU. Цель — превратить Honor 50 в голосовую базу, которая локально распознаёт речь и управляет устройствами, обращаясь к GigaChat только когда это действительно нужно. Root не требуется для текущего прототипа.

> Срез по состоянию на 28.12.2026. Рабочая сборка находится на телефоне. Этот каталог содержит документацию, исходники ASR, восстановительную редакцию приложения и скрипты. Это не побайтовая копия файлов с телефона: оригинальный C++ исходник `edge_probe` и Python-файлы уже сохранены локально в WSL, но ещё не проверены целиком и не внесены в репозиторий. Не заменяйте рабочую сборку без проверки.

## Что уже работает на телефоне

- Honor 50 (NTH-NX9), Android 13/API 33, ARM64, 8 ГБ номинальной RAM.
- Termux, SSH с компьютера; Ubuntu WSL2 на диске D: используется для кросс-компиляции.
- GigaAM v4: ASR int8 ONNX, модель локальна, сервер держит её в памяти.
- GigaEdge: локальный function calling в GGUF, демонстрационные чайник и люстра.
- GigaChat-2: диалог и встроенный интернет-поиск API V2 с источниками.
- Время ряда городов локально; озвучивание Android TTS.
- Вариант v4: цикл «Enter — сказать — ответ», экономный v4_lite проверен текстовыми запросами.
- Audio Lab 0.2 на Honor: пять речевых сценариев дали ожидаемые результаты; при двойной речи на 8/10 GigaAM распознал фразу пользователя без слов динамика. ASR на 10-секундных WAV 440–499 мс, не end-to-end latency. [Наблюдения и ограничения](docs/STATUS.md#аппаратные-испытания-audio-lab-020--28122026).
- Audio Lab 0.3.1: Supertonic 3 INT8 (SID 7) предварительно прошёл gate TTS, ручной stop и AEC echo-only/double-talk. Audio Lab 0.4.1: предварительные пять аппаратных сценариев VAD/EOU пройдены, профиль 1200 мс выбран для дальнейших испытаний, расширенные регрессии ещё нужны. Следующий этап: KWS + GigaAM, затем память/поиск бесед и локальный barge-in. WebRTC AEC3 — резерв при недостаточности системного AEC.

## Навигация

| Документ | Содержание |
|---|---|
| [DEVICE_CONTROL.md](docs/DEVICE_CONTROL.md) | Голосовое управление громкостью и яркостью Honor |
| [SCHEDULER.md](docs/SCHEDULER.md) | Будильники, таймеры и напоминания, CRUD/повторы |
| [IOS_SYNC.md](docs/IOS_SYNC.md) | iPhone, Calendar, Apple Reminders, двусторонняя синхронизация |
| [MORNING_BRIEFING.md](docs/MORNING_BRIEFING.md) | Утренняя сводка, курсы, акции, почта, планы |
| [Audio Lab 0.5.3](audio-lab-v53/README.md) | 5 фраз «Хэй …» без запятых, «Алиса», проверка слитных форм (не найдены), явная диагностика произношения; CI успешен, аппаратный тест ожидается |
| [Audio Lab 0.5.2](audio-lab-v52/README.md) | «Хэй, Атлас», полный словарь Vosk, регулировка cue; CI успешен (обе формы хэй/хей есть в лексиконе), аппаратная проверка ожидается |
| [Audio Lab 0.5.1](audio-lab-v51/README.md) | Оригинальные сигналы; CI успешен, предварительно 4/5 аппаратных сценариев, ложные hit «Ион»/«Илья», KWS gate не закрыт |
| [Audio Lab 0.5.0](audio-lab-v5/README.md) | Эксперимент локального wake-word; CI успешен, 5 имён в лексиконе; аппаратная проверка ожидается |
| [KWS research](docs/KWS_RESEARCH.md) | Выбор кандидатов и критерии испытаний русского wake-word |
| [Audio Lab 0.4.1](audio-lab-v41/README.md) | Настраиваемые EOU, чувствительность, отклонение коротких звуков, pre-roll |
| [Audio Lab 0.4.0](audio-lab-v4/README.md) | Эксперимент ручного VAD/EOU, экспорт фразы и локальный ASR-тест |
| [ORGANIZER.md](docs/ORGANIZER.md) | Календарь, задачи, напоминания, CRM и протоколы совещаний |
| [MULTI_DEVICE.md](docs/MULTI_DEVICE.md) | Web Dashboard, телевизоры, проекторы, наушники, клиенты-спутники и маршрутизация |
| [RECORDING_AND_DELIVERY.md](docs/RECORDING_AND_DELIVERY.md) | Режим диктофона, транскрибация, модуль почты и мессенджеры |
| [APP_CONTROL.md](docs/APP_CONTROL.md) | Управление Android-приложениями: Intent, карты, медиасессии и резервная UI-автоматизация |
| [DIALOG_MEMORY_RESEARCH.md](docs/DIALOG_MEMORY_RESEARCH.md) | Open-source аналоги: Android/Room/FTS5, изоляция, поиск и резюмирование бесед |
| [DIALOG_MEMORY.md](docs/DIALOG_MEMORY.md) | Требования к памяти диалога, именованным беседам, поиску, краткому пересказу и возобновлению прерванных ответов |
| [Архитектура](docs/ARCHITECTURE.md) | Контур, маршрутизация и границы автономности |
| [Android Audio Lab 0.1](audio-lab/README.md) | Отдельный тестовый прототип PCM/AEC с шумом, сборка APK и инструкция испытаний |
| [Android Audio Lab 0.2](audio-lab-v2/README.md) | Речевой тест, явная запись WAV, локальная проверка GigaAM; отдельная установка |
| [Аудиотракт: исследование TAKT Speaker и Honor Audio Engine](docs/AUDIO_ENGINE.md) | Full-duplex, AEC3, VAD/EOU, KWS, минимальная задержка и план аппаратных тестов |
| [Установка](docs/SETUP.md) | WSL, NDK, Termux, SSH, модели и запуск |
| [Выбор локального TTS](docs/TTS_RESEARCH.md) | Supertonic 3, Piper, Silero, выбор голоса и протокол тестов |
| [Текущее состояние и замеры](docs/STATUS.md) | Реальные испытания, версии, ограничения |
| [План действий](docs/ROADMAP.md) | Этапы, результаты и критерии готовности |
| [Перспективные доработки](docs/FUTURE_IMPROVEMENTS.md) | Исследовательский резерв, вне действующего плана: Jev / Laya и будущие идеи |
| [Диагностика](docs/TROUBLESHOOTING.md) | Ошибки, которые уже встречались |
| [Восстановление и экспорт оригиналов](docs/RECOVERY.md) | Как сохранить точные локальные исходники без секретов |

## Структура

- `app/` — восстановленная Python-редакция, облачный API, локальные часы, адаптер GigaEdge и клиент постоянного сервера ASR.
- `native/` — исходники двух проверенных вариантов ASR C++ (одноразовый и постоянный).
- `scripts/` — загрузка моделей, сборка, перенос ASR и экспорт исходников.
- `tests/` — автономные unit-тесты маршрутизации/парсинга (без микрофона и облака).
- `requirements.txt` — зависимости Python.

## Быстрый запуск для существующего телефона

Существующие бинарники и модели остаются в `~/assistant`. Новое приложение размещайте отдельно, например `~/honor-assistant`, чтобы не перезаписывать `assistant_v4.py`:
 
```bash
cd ~/honor-assistant
python -m pip install -r requirements.txt
python app/assistant.py --text --mute
python app/assistant.py
```

Для локальных часов и команд не нужен ключ GigaChat. Для облачных запросов нужен локальный файл ключа и корректный CA bundle (см. установку). Приложение ожидает Enter перед каждой записью. Непрерывный захват микрофона ещё не реализован.

## Внешние компоненты

- [GigaEdge SDK](https://github.com/salute-developers/giga-edge-sdk) — граф, llama.cpp, ONNX Runtime.
- [GigaEdge-LLM](https://huggingface.co/ai-sage/GigaEdge-LLM) — компактная функция управления.
- [GigaEdge-Models](https://huggingface.co/ai-sage/GigaEdge-Models) — ASR и другие модели.
- [GigaAM v4](https://huggingface.co/ai-sage/GigaAM-v4).
- [GigaChat REST V2](https://developers.sber.ru/docs/ru/gigachat/api/reference/rest/post-chat-v-2).
- [Termux](https://termux.dev/) и [Termux:API](https://github.com/termux/termux-api).
- [TAKT Speaker](https://github.com/Pavel-Danilin/takt-speaker), [HackAlice](http://hackalice.me/) и соседний каталог `ecumotors/` — источники изучения подходов, не зависимости этого проекта.

Не коммитим API-ключи, пароли, записи речи, IP телефона, бинарники, CA-файлы и веса моделей. Лицензии моделей и сторонних библиотек сохранять при установке. Реальных приборов пока нет: виртуальный state не подтверждает физическое включение чайника.

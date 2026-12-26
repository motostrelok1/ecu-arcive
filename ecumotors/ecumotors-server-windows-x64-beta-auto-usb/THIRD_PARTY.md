# Источники и предварительный лицензионный учёт — 2026-11-26

Изучены [сайт XiaoZhi](https://xiaozhi.me/), [прошивка 78/xiaozhi-esp32](https://github.com/78/xiaozhi-esp32) и [независимый сервер xinnan-tech](https://github.com/xinnan-tech/xiaozhi-esp32-server). У обоих репозиториев на дату проверки MIT: [лицензия прошивки](https://raw.githubusercontent.com/78/xiaozhi-esp32/main/LICENSE), [лицензия сервера](https://raw.githubusercontent.com/xinnan-tech/xiaozhi-esp32-server/main/LICENSE). Их исходники в наш проект не скопированы. Это чужие открытые проекты, не наша разработка.

Полезные подходы XiaoZhi: отделение устройства от серверных поставщиков STT/LLM/TTS, профили разных плат, I2S, сжатие Opus и сетевой транспорт. Для одного первого образца оставлены штатные драйверы ESP-IDF и штатный HTTP/TLS; Opus и постоянный WebSocket потребуют дополнительной интеграции и пока не нужны для проверки звука по кнопке.

| Компонент | Лицензия / ограничение |
| --- | --- |
| Наш исходный код | MIT, LICENSE в корне |
| ESP-IDF | Apache-2.0 для основного кода, отдельные компоненты имеют собственные лицензии; SDK включает LICENSE/NOTICE. Перед публикацией бинарников собрать полный перечень реально связанного кода |
| PlatformIO Core | Apache-2.0, инструмент сборки, не прошивка |
| FastAPI | MIT |
| Uvicorn | BSD-3-Clause |
| HTTPX | BSD-3-Clause |
| Vosk API | Apache-2.0 |
| vosk-model-small-ru-0.22 | Apache-2.0 по официальному каталогу моделей; скачанная модель хранится локально, не добавлена в Git |
| cryptography | Apache-2.0 OR BSD-3-Clause; используется для генерации сертификатов |
| Ollama | MIT для программы; лицензия модели отдельная |
| Qwen2.5 1.5B | Apache-2.0, не переносить это утверждение на все размеры Qwen |
| Изначально установленная Llama3.2 | Отдельная Llama Community License; не включать её веса в наш релиз |
| Голос Microsoft Ирина / System.Speech | Компоненты Windows, не наши свободные распространяемые модели; не включать движок/голос в релизы |

Транзитивные Python-зависимости фиксируются в `server/requirements-lock.txt`; их обнаруженные метаданные и копии лицензий — `research/python-licenses`. Это учёт локального окружения, не завершённый юридический аудит будущего коммерческого продукта.

Официальные основания: [ESP-IDF](https://github.com/espressif/esp-idf/blob/master/LICENSE), [Vosk models](https://alphacephei.com/vosk/models), [Vosk API](https://github.com/alphacep/vosk-api/blob/master/COPYING), [Ollama API](https://docs.ollama.com/api/chat), [Qwen 1.5B](https://ollama.com/library/qwen2.5:1.5b).


## 2026-11-28 — настройка C3 через USB и диагностика Wi-Fi

Официальный esp-idf-nvs-partition-gen0.4.0 (Apache-2.0; лицензия сохранена в python-licenses) используется только на ПК. Версия закреплена в tools/requirements-usb.txt. Временные CSV/BIN с настройками создаются под E:/AI/CodexData/Temp и удаляются при выходе; исходная NVS — в исключённой из Git tests/private. В прошивку и архивы параметры Wi-Fi не встраиваются.

Причины отключения сверяются с официальным ESP-IDF5.5: https://docs.espressif.com/projects/esp-idf/en/v5.5/esp32c3/api-guides/wifi.html . Код2 во время auth означает истечение ожидания ответа, а не доказанную ошибку пароля. API управления мощностью и единицы0,25dBm сверены с установленным SDK esp_wifi.h и https://docs.espressif.com/projects/esp-idf/en/release-v5.5/esp32c3/api-reference/network/esp_wifi.html . Ограничение34quarter-dBm для C3 — контролируемый эксперимент, не доказательство аппаратного дефекта и не универсальная настройка для всех ESP32.


## 2026-11-28 — отдельный эксперимент голосовой активации

Официальный ESP-SR2.6.2 (реестр Espressif, точные зависимости research/wakenet-c3/dependencies.lock) используется только в отдельном эксперименте. Его ESPRESSIF MIT License разрешает использование на продуктах Espressif; это не обычная неограниченная MIT. Копия сохранена рядом с экспериментом. Пример API esp-skainet wake_word_detection/wakenet имеет CC0/Public Domain; наша проверочная программа ссылается на него. Модели и бинарные алгоритмы Espressif не являются нашим авторством. До распространения экспериментальных бинарников отдельно проверить уведомления всех связанных компонентов.

Источники: https://github.com/espressif/esp-sr/blob/master/Kconfig.projbuild , https://github.com/espressif/esp-sr/blob/master/wakeword_list.md , https://github.com/espressif/esp-skainet/tree/master/examples/wake_word_detection/wakenet . Готовая Sophia принадлежит группе WakeNet9/10 для S3/P4/S31, для C3 проверяется wn9s_hiesp. Работоспособность русской активации «София» на C3 не установлена.


## Словарь звучания CMUdict (29 ноября 2026)
Используются только данные из cmusphinx/cmudict, не Python-пакетcmudict. Исходная BSD-подобная лицензия и copyright сохранены в server/pronunciation/LICENSE, revision/SHA256 — provenance.json. Данные помогают передать звучание русскими буквами; синтез остаётся русскимSilero. Источники: https://github.com/cmusphinx/cmudict ; https://raw.githubusercontent.com/cmusphinx/cmudict/master/LICENSE .


## Локальный музыкальный STT, 10 декабря 2026
Faster Whisper1.2.1 (SYSTRAN, MIT) и CTranslate2 4.9.2 (MIT) установлены в отдельном .venv-music-stt на E:. Открытая многоязычная Whisper base из https://huggingface.co/Systran/faster-whisper-base (карточка MIT); размер/SHA256 tests/music-stt-model-20261210.json. Документация https://github.com/SYSTRAN/faster-whisper . Это локальный сторонний распознаватель, не наша обученная модель и не облачный API OpenAI. Реальные записи пользователя не отправляются поставщику и не сохраняются. Модель/окружение в Git и публичный сайт не включаются; при будущем распространении сохранить уведомления лицензий всех зависимостей.

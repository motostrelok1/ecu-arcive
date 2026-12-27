# Экспорт оригинальных исходников и восстановление

Репозиторий публичный. Здесь нельзя хранить Authorization Key, токен, CA bundle с локальной конфигурацией, пользовательский IP/пароль, записанные голосовые команды, файлы состояния устройств, бинарники и веса. Не коммитить весь ~/assistant или весь ~/gigaedge-work целиком.

## Что нужно сохранить для точной копии рабочего прототипа

На Honor: assistant.py, assistant_v2.py, assistant_v3.py, assistant_v4.py, assistant_v4_lite.py, local_asr.py, local_asr_live.py, gigaedge_tools.py, clock_tools.py. На WSL: ~/gigaedge-work/probe/main.cpp и CMakeLists.txt (это проверенный edge_probe), точный commit SDK. Код ASR восстановлен из переписки и добавлен в native/. Скрипт app/gigaedge_tools.py восстановлен по известному интерфейсу и правилам вывода; clock_tools.py — редакция ограниченного словаря, не исходная копия.

Для локального экспорта (без публикации):
```bash
# Termux, предварительно скопировать export_existing.sh в домашний каталог:
bash ~/export_existing.sh phone
# Ubuntu WSL, из каталога honor-assistant:
bash scripts/export_existing.sh wsl
```
Оба режима складывают только разрешённые текстовые файлы в ~/honor-source-export. Проверить вручную содержимое и удалить упоминания секретов/личных путей; скрытые токены не гарантированно обнаруживаются gitignore. Из WSL можно забрать уже проверенный набор с телефона командой scp -P 8022 -r USER@PHONE_IP:~/honor-source-export ~/phone-source-review (рабочая локальная копия, не GitHub). Только после проверки передать исходники на ревью.

### Фактический локальный экспорт — 27.12.2026

- В WSL сохранены оригинальные main.cpp, CMakeLists.txt и sdk-commit.txt; SDK commit: `2b6ffad3c4f07be7a1447f267c1e12009698c6eb`.
- Через SCP непосредственно из рабочей папки Honor в локальный закрытый каталог WSL сохранены 14 Python-файлов: 5 основных версий assistant.py/assistant_v2.py/assistant_v3.py/assistant_v4.py/assistant_v4_lite.py, assistant_before_edge.py и assistant_v2.backup.py, 4 модуля clock_tools.py/gigaedge_tools.py/local_asr.py/local_asr_live.py и 3 диагностики list_models.py/test_giga.py/test_search.py.
- Первичная проверка по маркерам ключей/токенов выполнена; в переданных выборочных совпадениях видны переменные, чтение ключа отдельно и служебные токены, явных значений ключей не выявлено. Это не полный аудит. Перед передачей и публикацией просмотреть полные файлы вручную, оставить оригиналы локально, при необходимости очищать только копию. Не публиковать вывод сканирования/личные пути или диагностические скрипты без проверки.
- Исходники ещё не внесены в GitHub; восстановительная редакция не заменена. Модельные ревизии, хэши бинарников/config/weights и проверка воспроизводимости остаются открытыми.

### Инварианты GigaEdge, восстановленные из реальных тестов

Исполняемый файл edge_probe принимает: `edge_probe /path/function_calling.gguf "Включи чайник"`. Для разрешённых устройств:
```text
<start_function_call><f_set_device_parameter><d_kettle>0<arg_sep><p_rw_on_off><arg_sep>true
<start_function_call><f_set_device_parameter><d_light>1<arg_sep><p_rw_on_off><arg_sep>false
```
Модельная сцена и шаблон prompt находятся в оригинальном main.cpp; точного содержимого в текущем контексте нет. Не утверждаем, что самостоятельная свежая сборка функции управления воспроизводима без него. Скрипт build_edge.sh работает только с известным оригинальным проектом. После ревью полного экспортированного кода добавить проверенный source в native/edge_probe/ и зафиксировать SDK commit и модель revision. На существующем Honor уже имеется рабочий edge_probe.

### Повторяемый протокол

SDK commit уже записан; дополнительно зафиксировать версии NDK/CMake/Termux, SHA256 обоих бинарников, config.yaml и моделей, не публикуя локальные ключи. Скачать модели позже с указанной revision; сейчас точная revision не зафиксирована. Не коммитить внешние веса — лицензии и первоисточники в README.

### Безопасное восстановление
Не удалять рабочую папку ~/assistant. Новую редакцию запускать отдельно из ~/honor-assistant с HONOR_RUNTIME_DIR указывающим на тестовую/существующую папку runtime. Для rollback остановить процесс и запустить сохранённый assistant_v4.py или assistant_v3.py. Установка приложения Termux из другого источника может потребовать полной переустановки и уничтожить локальные данные — сначала безопасная резервная копия.

### Проверки репозитория

```bash
python -m compileall -q app tests
python -m unittest discover -s tests -v
for f in scripts/*.sh; do bash -n "$f"; done
```
В изолированной среде тесты проверяют парсинг результатов, маршруты и payload без подключения к GigaChat/Android. Не заменяют аппаратные тесты: ARM64 сборка новых файлов, API max_tokens и стабильный микрофон на Honor проверяются отдельно.

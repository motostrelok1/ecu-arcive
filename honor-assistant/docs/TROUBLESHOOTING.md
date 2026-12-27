# Диагностика

| Симптом | Решение |
|---|---|
| SSH timeout | ПК и телефон должны быть в одной сети; сверить фактические адреса. Windows Test-NetConnection PHONE_IP -Port 8022. Не путать подсети 192.168.0.x и 192.168.1.x. |
| SSH refused/reset | Открыть Termux, запустить sshd; после сна проверить батарею/фон. Не отключать защиту сети. |
| termux-* молчит / timeout=124 | Разблокировать Honor, открыть Termux:API: am start -n com.termux.api/.activities.TermuxAPIMainActivity. Затем timeout 10s termux-battery-status. |
| Recording started, сразу появился prompt | Запись фонова; ждать limit+1 секунд перед FFmpeg. |
| Java FileNotFoundException на tmp... после тайм-аута | Android запоздал с открытием, Python успел удалить временную папку. LiveASR использует устойчивую папку ~/assistant, уникальные файлы, удаляет при успехе. |
| Голос очень тихий / AAC 8 кГц | Записывать -r 16000 -c 1 -e aac -b 64 (-b = кбит/с); ffmpeg -af volumedetect. |
| FFmpeg cannot locate symbol libplacebo / libc++ | В проекте исправилось полным pkg update, pkg upgrade, dpkg --configure -a, ffmpeg -version. Не смешивать несовместимые пакеты. |
| GigaChat OAuth 400 | Проверить формат Authorization Key (не Client ID, не access_token); не выводить ключ. Правильный scope, RqUID, data. |
| GigaChat 404 No such model | Запросить актуальные доступные модели, проверено GigaChat-2, старое GigaChat не найдено. |
| Ошибка TLS | Проверить CA bundle и срок действия CA; не отключать проверку TLS. |
| Поиск не возвращает источники | Показать предупреждение, не придумывать текущие факты. Search V2; старые сторонние keyless попытки вернули 403. |
| CMake Configure done, но ELF отсутствует | Выполнить cmake --build ... --target asr_server --parallel 4. |
| ELF 539 MiB | Скопировать в deploy и llvm-strip --strip-unneeded копию, проверить ls перед scp. |
| cd ~/assistant: no such file | Это путь телефона; подключиться SSH. |
| -h показал -b в kbps | Использовать -b 64, не 64000. |
| READY_MS и тишина | asr_server ждёт путь к файлу; Python помощник ждёт Enter; это штатно. |
| Вопрос про источники повторно расходует токены | Обрабатывать exact-команду локально через сохранённые last_sources. |
| Лимит генерации/usage расход выше max_tokens | Не обещать точного потолка; сравнить usage, finish_reason, контекст web_search, использовать специализированные инструменты. |

## Проверки
```bash
termux-info
apt-cache policy termux-api
timeout 10s termux-battery-status; echo "Код: $?"
free -h
ffprobe -v error -select_streams a:0 -show_entries stream=sample_rate,channels,codec_name -of default=noprint_wrappers=1 test16.wav
ffmpeg -hide_banner -i test16.wav -af volumedetect -f null - 2>&1 | grep -E 'mean_volume|max_volume'
```
Если Android приложение заморожено, открытие Termux:API восстановило его в реальном тесте. Не переустанавливать Termux без экспорта ключей/исходников в безопасное место. Не публиковать logcat, если он содержит авторизационные данные или личные записи.

Не оставлять WAV/M4A после неудачного теста: проверить, что запись закончилась, затем удалить только явно выбранные файлы live_* / тестовые файлы. Не удалять каталоги моделей и state при обычной диагностике.

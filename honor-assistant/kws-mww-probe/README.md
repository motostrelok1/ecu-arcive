# MicroWakeWord — независимый прототип для Honor Assistant (30.12.2026)

Пользователь выбрал microWakeWord. Это первый шаг этапа 0.7.6C: проверка готовых моделей и корректности входного/выходного формата, без изменения Vosk или рабочего APK. Локальный CPU inference на x86-64, не Android. Прототип не управляет микрофоном, ничего не отправляет, не записывает разговоры и не выполняет команды.

## Кандидаты

| Модель | Источник | Статус |
|---|---|---|
| Алиса | [olegchumakov/microwakeword-models/alisa](https://github.com/olegchumakov/microwakeword-models/tree/main/alisa) | 86 640 B, v2, INT8, русская, автор kelstar; runtime smoke выполнен. Лицензия весов не указана, не включаем их в Git, APK и distributable ZIP. |
| Скайнет | [тот же репозиторий](https://github.com/olegchumakov/microwakeword-models/tree/main/skynet) | Автор сообщает хорошие синтетические показатели; реальная проверка ожидается; весам нужна ясная лицензия. Имя не меняем. |
| Алиса (другая модель) | [microwakeword.com #301](https://microwakeword.com/library/301) | 59 KB, 1% recall в шуме по странице автора; для нашего случая слабый вариант. Условия личного некоммерческого использования, не переносить в публичный релиз без согласования. |
| Андромеда, Привет Алёша, Эй Кузя | [каталог](https://microwakeword.com/library) | Есть готовые модели на русском, но пользователь выбрал «Алиса». |
| Hey Jarvis, Alexa, Okay Nabu, Hey Mycroft | [ESPHome models/v2](https://github.com/esphome/micro-wake-word-models/tree/main/models/v2) | Готовые английские модели, Apache 2.0 включает веса и manifest. Hey Jarvis — проверочный baseline, не предлагаем менять имя. |

Автор Alisa сообщает 99,7% validation accuracy и 22/22 на реальных записях, из них отложенные 6/6; 15 использованы в обучении. Не считаем это независимой метрикой FAR/FRR или гарантийной точностью. Веса скачаны только во временное окружение для проверки, не распространяются и не включаются в наш репозиторий. До интеграции в APK необходимо явно уточнить разрешение/лицензию весов, либо использовать лицензированную или самостоятельно обученную модель.

Проверенный manifest: alisa/alisa_mww.json, git blob bbbeaccb471147862271b18bcca9d60205a64cfe; alisa_mww.tflite git blob 72bebc3679b40029b9f79cc93572bb52f44d9a1e, SHA256 481cf6c180d3b5cbebfa6af47b4f9544c631d05b73cecf51fb8363ab7d143f38. Cutoff 0.9, window 10, feature step 10ms. Указанная manifest tensor arena 32000 B относится к MCU, не к PSS Android.

Изучены [microWakeWord](https://github.com/OHF-Voice/micro-wake-word), [pymicro-features](https://github.com/rhasspy/pymicro-features), [ESPHome](https://github.com/esphome/esphome/tree/dev/esphome/components/micro_wake_word), [OpenVoiceOS inference](https://github.com/OpenVoiceOS/ovos-ww-plugin-microwakeword). Независимый код пробы использует MicroFrontend и LiteRT, а не полный OpenVoiceOS. На Android планируется native/Java LiteRT-compatible runtime и соответствующий frontend, без Python/Termux. Совпадение формы входа ещё не гарантирует качество; проверить frontend bytes, streaming state и quantization относительно эталона.

## Проверка в Linux/WSL x86-64 (Python 3.12)

В каталоге этого README:
```bash
python3 -m venv .venv
source .venv/bin/activate
python -m pip install -r requirements.txt
python -m unittest -v
```

Поместить **разрешённые к использованию** локальные .json и .tflite рядом в models/. Прототип не скачивает веса и не встраивает в APK. Например, официальная пара hey_jarvis.json / hey_jarvis.tflite из [ESPHome v2](https://github.com/esphome/micro-wake-word-models/tree/main/models/v2) — для проверки инфраструктуры. Для имеющейся на законных основаниях модели «Алиса»:

```bash
python probe.py --manifest models/alisa_mww.json --silence-seconds 60 --threads 1
python probe.py --manifest models/alisa_mww.json --wav /path/to/mono16k.wav --threads 1
```

WAV только 16 kHz PCM16 mono. Для каждого WAV новая модель и frontend. Поступают 160 samples/10ms; frontend формирует признаки, модель [1,3,40] принимает три фрейма за inference, внутреннее streaming state сохраняется; реальная квантизация из tensor metadata. Полное sliding window, порог manifest, дополнительный hysteresis/cooldown пробы (не бит-в-бит полная реализация ESPHome). Отчёт: timestamps относительно начала файла, hit count, peak scores, init/CPU/wall/RTF, p50/p95 per 10ms step. Нет произвольного восстановления потерянных кадров и нет попытки угадать границу начала/конца имени: точный handoff — следующий этап.

Опциональная воспроизводимая синтетическая проверка (eSpeak NG, не реальный микрофон):
```bash
python -m pip install espeakng-loader==0.2.4
python synthetic_samples.py /tmp/honor-mww-test-samples
for f in /tmp/honor-mww-test-samples/*.wav; do python probe.py --manifest models/alisa_mww.json --wav "$f"; done
```
Требуется ffmpeg в PATH. Генератор создаёт только шесть указанных фраз, с 1 с тишины в начале и конце, не перезаписывает существующие WAV. TTS отличается от голосов, сообщённых автором модели, и не заменяет пользовательскую проверку.

## Результат первого запуска

Python 3.12.16, LiteRT 2.5.0, pymicro-features 2.0.2, numpy 2.6.0, x86-64; 1 поток CPU, XNNPACK. 5 unit tests OK. Синтетическая цифровая тишина, не real-time microphone.

| Модель | PCM | Wall | RTF | Inferences | Hits | Размер |
|---|---:|---:|---:|---:|---:|---:|
| Алиса | 60 s | 153.59 ms | 0.00256 | 1999 | 0 | 86640 B |
| Hey Jarvis | 60 s | 177.71 ms | 0.00296 | 1999 | 0 | 52272 B |

Alisa init 494.06 ms, p95 per 10ms step 0.02918 ms; Jarvis init 244.69 ms; разница wall не доказывает превосходство моделей. Обе реально загрузились и выполнили inference. Около 390x быстрее real-time на **этой тишине на x86-64** для Alisa (не задержка активации и не Android/ARM benchmark). Масштаб предупреждения: вес файла — не RAM всего приложения; время и батарея на телефоне неизвестны.

| eSpeak NG ru, файл | Скорость | Peak sliding mean | Hits |
|---|---:|---:|---:|
| Алиса | 145 | 0.919922 | 1 |
| Алиса, сколько будет семь умножить на восемь (без намеренной паузы) | 175 | 0.164844 | 0 |
| Алиса | 210 | 0.965234 | 1 |
| Лиса | 145 | 0.164844 | 0 |
| Алина | 145 | 0.164844 | 0 |
| Короткая посторонняя речь | 160 | 0.164844 | 0 |

**Блокер:** непрерывная команда пропущена, а отдельное имя обнаружено в конце тестового WAV (2,300 с при общей длительности 2,32 с; не измеренное время от окончания слова). Не снижать порог вслепую. Не считать synthetic 2/3 реальным recall. Нужна проверка реальной русской речи, паузы/слитных команд, TV и своего TTS; может потребоваться дообучение. Пользователь не должен менять согласованное имя для удобства модели.

## Далее

1. Выяснить лицензию готовой Alisa; при отсутствии разрешения — собственная модель на данных с подходящими лицензиями. 
2. Протестировать PCM с Honor Audio Lab (10 ms slicing из кадров 20 ms), сравнить candidate/текущий Vosk на человеческих фразах, ложных словах, шуме и TV.
3. Отдельный Android прототип, native frontend compatible с моделью + LiteRT, без Termux; сравнить согласованные входы, время, RAM, CPU и состояние. Проверка строгая: положительный результат на имени и на слитной команде, нет старых/hits при сбросе, точный handoff; учесть AEC и wake-only barge. Только после успешной аппаратной регрессии сделать новый backend основным.
4. Пока рабочий 0.7.5 не заменяется; A/B/D/E оптимизации из [этапа 0.7.6](../docs/VOICE_CORE_OPTIMIZATION_076.md) не отменены. Никаких заявлений о готовности SCREEN_OFF до проверки.


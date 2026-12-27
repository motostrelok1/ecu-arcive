# Установка и воспроизводимая сборка

## 1. Среды

| Где | Пример приглашения | Команды |
|---|---|---|
| Windows PowerShell | PS C:\Users\…> | wsl, ssh |
| Ubuntu WSL | user@computer:~/gigaedge-work$ | apt, cmake, scp, NDK |
| Termux/SSH на Honor | ~/assistant $ | pkg, termux-*, python, ARM64 ELF |

Не копируйте само приглашение. PowerShell не поддерживает bash-перенос строки с обратной косой чертой. Не запускайте Android ELF в WSL x86_64.

## 2. Honor

Установить Termux и Termux:API из одного источника (F-Droid в проверенном варианте). Разрешить микрофон. В настройках Honor для обоих приложений отключить ограничения фоновой активности, разрешить автозапуск/работу в фоне (названия зависят от MagicOS). Удержание CPU не гарантирует, что система не заморозит отдельное приложение.

В Termux:
```bash
pkg update
pkg upgrade
pkg install python openssh termux-api ffmpeg git
python -m pip install requests certifi tzdata
passwd
sshd
termux-wake-lock
whoami
termux-tts-speak -l ru -s MUSIC "Проверка звука"
timeout 10s termux-battery-status
```
Для SSH использовать тот же Wi-Fi, фактические IP и имя пользователя:
```powershell
ssh -p 8022 USER@PHONE_IP
```
Не открывать SSH в публичный интернет, использовать локальную сеть и сильный пароль либо ключ. После перезагрузки запустить sshd снова. Телефон не обязан постоянно держать экран включённым на финальном этапе; текущая отладка может требовать открытого Termux:API.

## 3. WSL на диске D:

Если уже есть дистрибутив GigaEdge на D:, не переимпортировать. Пример первоначального переноса (PowerShell; создать каталог, оценить требуемое свободное место):
```powershell
wsl --shutdown
New-Item -ItemType Directory -Force D:\WSL\GigaEdge
wsl --export Ubuntu D:\WSL\ubuntu-backup.tar
wsl --import GigaEdge D:\WSL\GigaEdge D:\WSL\ubuntu-backup.tar --version 2
wsl -d GigaEdge
```
Оригинальный Ubuntu не удалять. Если sudo-пароль потерян, открыть только свой импортированный WSL с `wsl -d GigaEdge -u root` и восстановить пароль пользователя штатной командой passwd. Не держать проект в /mnt/c: рабочие файлы в домашнем каталоге WSL, физически на D:.

В Ubuntu:
```bash
sudo apt update
sudo apt install build-essential cmake ninja-build git curl unzip python3 python3-venv python3-pip perl ca-certificates binutils
mkdir -p ~/gigaedge-work
cd ~/gigaedge-work
git clone https://github.com/salute-developers/giga-edge-sdk.git
```
Скачать Android NDK r29 Linux x86_64 с [официальной страницы](https://developer.android.com/ndk/downloads) и проверить SHA-1/хэш по официальной странице нужного архива; распаковать в `~/gigaedge-work/android-ndk-r29`. Для уже проверенной сборки оригинальный локальный SDK/NDK сохранить. Установленные зависимые версии могут отличаться при свежем клонировании; сначала фиксируем commit оригинального SDK.

## 4. Модели и сборка

Клонировать только собственный каталог проекта из ECU-архива (репозиторий с исходным ECU содержит большие файлы; можно использовать sparse checkout):
```bash
git clone --filter=blob:none --sparse https://github.com/motostrelok1/ecu-arcive.git ~/honor-project
cd ~/honor-project
git sparse-checkout set honor-assistant
cd honor-assistant
bash scripts/download_models.sh
bash scripts/build_asr.sh
```

Сборка ASR в `~/gigaedge-work/giga-edge-sdk/build_asr_android_arm64`. На чистой машине компилируются зависимости ONNX Runtime; при существующем CMakeCache пересобираются только необходимые targets. Скрипт добавляет свои цели SDK и сохраняет резервную копию CMakeLists.txt. Размер ~539 MiB с отладочной информацией, stripped ~19 MiB. Не компилировать всё на самом Honor.

Подготовка GigaEdge: `bash scripts/build_edge.sh` на существующем WSL, только при наличии оригинальных `~/gigaedge-work/probe/main.cpp` и CMakeLists.txt. Для новой машины требуется их экспорт, см. RECOVERY. Не заменять prompt угадыванием.

## 5. Перенос ASR

```bash
bash scripts/deploy_asr.sh USER@PHONE_IP 8022
```
Ожидаемые файлы на Honor:
```text
~/assistant/
  asr/
    asr_probe
    asr_server
    libc++_shared.so
    model/
      config.yaml
      config_probe.yaml
      model.onnx
      model.weights
      vocab.txt
      LICENSE.txt
  gigaedge/
    edge_probe
    function_calling.gguf
    libc++_shared.so
    virtual_state.json        # генерируется локально
  ca_bundle.pem              # локальный доверенный CA bundle
```
config_probe.yaml = официальная config.yaml плюс num_threads: 0. Не удалять model.weights: ONNX хранит внешние веса. При необходимости перенести из edge-deploy edge_probe и lib, плюс function_calling.gguf из models/function_calling/model; не копировать обратно существующий state. 

Для ручного теста на Honor:
```bash
cd ~/assistant
termux-microphone-record -f "$PWD/test16.m4a" -l 6 -e aac -r 16000 -c 1 -b 64
sleep 7
ffmpeg -hide_banner -y -i test16.m4a -ar 16000 -ac 1 -c:a pcm_s16le test16.wav
cd asr
LD_LIBRARY_PATH="$PWD" ./asr_probe "$PWD/model" "$HOME/assistant/test16.wav"
LD_LIBRARY_PATH="$PWD" ./asr_server "$PWD/model"
```
Сервер ждёт READY_MS, затем ввести полный путь к WAV, повторить, QUIT. Удалите свои тестовые записи при завершении диагностики.

## 6. GigaChat и сертификаты

Authorization Key выдаётся на портале разработчика, отличается от временного access_token. Нужный scope подбирается по типу аккаунта. Создать локальное хранилище, не отправлять ключ в чат или Git:
```bash
mkdir -p ~/.config/honor-assistant
chmod 700 ~/.config/honor-assistant
umask 077
read -rsp "Authorization Key: " AUTH_KEY; echo
printf '%s\n' "$AUTH_KEY" > ~/.config/honor-assistant/gigachat.key
unset AUTH_KEY
chmod 600 ~/.config/honor-assistant/gigachat.key
```
Корневой российский сертификат получить через официальную ссылку из [документации GigaChat](https://developers.sber.ru/docs/ru/gigachat/api/reference/rest/post-token), проверить источник/отпечаток и объединить с certifi только для отдельной session GigaChat. В исходной попытке использовался файл `russian_ca.crt` с gu-st.ru; CA bundle уже находится в рабочей папке. Не использовать verify=False и не публиковать локальные trust store. Для новой установки:
```bash
cd ~/assistant
# russian_ca.crt — проверенный вручную официальный корневой сертификат.
{ cat "$(python -c 'import certifi; print(certifi.where())')"; printf '\n'; cat russian_ca.crt; } > ca_bundle.pem
chmod 600 ca_bundle.pem
```

## 7. Восстановительная редакция

На телефоне можно скачать sparse checkout или перенести только honor-assistant в ~/honor-assistant. Не перезаписывать проверенные assistant_v*.py. 
```bash
cd ~/honor-assistant
python -m pip install -r requirements.txt
python -m unittest discover -s tests -v
python app/assistant.py --text --mute
python app/assistant.py
```
При запуске текстового режима не требуется микрофон. Локальный режим не требует ключа. Для voice-мода нажать Enter, произнести фразу за 6 секунд, дождаться окончания TTS; q/ Ctrl+C — остановка. 
Настройки через переменные HONOR_RUNTIME_DIR, GIGACHAT_KEY_FILE, GIGACHAT_CA_BUNDLE, GIGACHAT_MODEL, GIGACHAT_SCOPE. Копия Python из репозитория не проверена на Honor; сначала тестировать отдельно, а рабочий v4_lite сохранить.

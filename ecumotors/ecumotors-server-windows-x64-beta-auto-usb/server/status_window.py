"""Управление локальным сервером в приложении ECUMOTORS AI."""

from concurrent.futures import ThreadPoolExecutor
import os
import subprocess
import sys
from tkinter import ttk
import webbrowser
from queue import SimpleQueue
from server.start_at_logon import LOG_DIR, ROOT, local_request, port_open
from server.weather import load_place
from server.weather_settings import start_settings


def server_status():
    if not port_open():
        return 'stopped'
    try:
        health = local_request('/health')
    except (OSError, ValueError):
        return 'unavailable'
    if not isinstance(health, dict) or health.get('service') != 'ECUMOTORS AI' or health.get('status') != 'alive':
        return 'unavailable'
    return 'voice' if health.get('server_wake', {}).get('enabled') else 'running'


def attach_server_controls(window, body):
    title = ttk.Label(body, text='Проверяю сервер…', font=('Segoe UI', 11, 'bold'))
    title.grid(columnspan=2, sticky='w')
    detail = ttk.Label(body, wraplength=560)
    detail.grid(columnspan=2, sticky='w', pady=(2, 8))
    pairing_messages = SimpleQueue()
    pairing_label = ttk.Label(body, wraplength=560)
    pairing_label.grid(row=4, column=0, columnspan=2, sticky='w', pady=(6, 0))
    from server.usb_pairing import start as start_usb_pairing
    pairing_stop = start_usb_pairing(pairing_messages.put)

    worker = ThreadPoolExecutor(max_workers=1)
    checking = worker.submit(server_status)
    process = None
    action = None
    previous_log = None
    action_error = None
    auto_start = '--auto-start' in sys.argv
    labels = {
        'voice': ('Сервер запущен', 'Активация по имени включена.'),
        'running': ('Сервер запущен', 'Активация по имени не включена.'),
        'stopped': ('Сервер остановлен', 'Нажмите «Запустить сервер».'),
        'unavailable': ('Сервер пока недоступен', 'Порт 8765 занят, но проверка сервера не прошла.'),
    }

    def start_server(restart=False):
        nonlocal process, action, previous_log, action_error
        previous_log = max(LOG_DIR.glob('server-autostart-*.log'), default=None)
        action = 'Перезапускаю сервер…' if restart else 'Сервер запускается…'
        action_error = None
        start.state(['disabled'])
        restart_button.state(['disabled'])
        try:
            args = [sys.executable, '-X', 'utf8', '-m', 'server.start_at_logon']
            if restart:
                args.append('--restart')
            process = subprocess.Popen(
                args, cwd=ROOT, creationflags=subprocess.CREATE_NO_WINDOW,
            )
        except OSError:
            action = None
            action_error = 'Не удалось открыть программу запуска сервера.'

    def refresh():
        nonlocal checking, action, action_error, auto_start
        while not pairing_messages.empty():
            pairing_label.configure(text=pairing_messages.get())
        if checking.done():
            state = checking.result()
            if auto_start:
                auto_start = False
                if state == 'stopped':
                    start_server()
            title_text, detail_text = labels[state]
            if action and process is not None:
                returncode = process.poll()
                if returncode is not None:
                    action = None
                    if returncode:
                        action_error = 'Не удалось выполнить команду. Откройте PowerShell, чтобы проверить журнал.'
                elif state in {'voice', 'running'} and max(LOG_DIR.glob('server-autostart-*.log'), default=None) != previous_log:
                    action = None
            if action:
                title_text, detail_text = action, 'Подождите, пока загрузятся распознавание и голос.'
            elif action_error:
                detail_text = action_error
            title.configure(text=title_text)
            detail.configure(text=detail_text)
            start.state(['!disabled' if state == 'stopped' and not action else 'disabled'])
            restart_button.state(['!disabled' if state in {'voice', 'running'} and not action else 'disabled'])
            checking = worker.submit(server_status)
        window.after(900, refresh)

    def open_log():
        nonlocal action_error
        try:
            LOG_DIR.mkdir(parents=True, exist_ok=True)
            os.startfile(LOG_DIR)
        except OSError:
            action_error = 'Не удалось открыть папку журналов.'

    def open_console():
        nonlocal action_error
        try:
            subprocess.Popen(
                ['powershell.exe', '-NoLogo', '-NoProfile', '-NoExit', '-Command',
                 r"$Host.UI.RawUI.WindowTitle='ECUMOTORS AI - live log'; & '.\.venv\Scripts\python.exe' -u -X utf8 -m server.live_console"],
                cwd=ROOT, creationflags=subprocess.CREATE_NEW_CONSOLE,
            )
        except OSError:
            action_error = 'Не удалось открыть PowerShell.'

    start = ttk.Button(body, text='Запустить сервер', command=start_server)
    start.grid(row=2, column=0, sticky='ew', padx=(0, 8))
    start.state(['disabled'])
    restart_button = ttk.Button(body, text='Перезапустить сервер', command=lambda: start_server(restart=True))
    restart_button.grid(row=2, column=1, sticky='ew')
    restart_button.state(['disabled'])
    ttk.Button(body, text='Открыть журнал в PowerShell', command=open_console).grid(row=3, column=0, sticky='ew', padx=(0, 8), pady=(6, 0))
    ttk.Button(body, text='Папка журналов', command=open_log).grid(row=3, column=1, sticky='ew', pady=(6, 0))
    window.after(100, refresh)

    def close(event):
        if event.widget != window:
            return
        pairing_stop.set()
        worker.shutdown(wait=False, cancel_futures=True)

    window.bind('<Destroy>', close, add='+')


def attach_weather_settings(window, row):
    settings = None
    location = ttk.Label(row, wraplength=420)

    def refresh_location():
        try:
            place = load_place()
            label = place.label if place else 'Населённый пункт не выбран'
        except (OSError, ValueError, TypeError):
            label = 'Не удалось прочитать сохранённое место'
        location.configure(text=label)
        window.after(1500, refresh_location)

    def open_settings():
        nonlocal settings
        try:
            if settings is None:
                settings = start_settings()
            if not webbrowser.open(settings[1]):
                location.configure(text='Откройте настройки по адресу ' + settings[1])
        except OSError:
            location.configure(text='Не удалось открыть настройки погоды.')

    def close(event):
        if event.widget != window:
            return
        if settings is not None:
            settings[0].shutdown()
            settings[0].server_close()

    ttk.Button(row, text='Настройки погоды в браузере', command=open_settings).pack(anchor='w')
    location.pack(anchor='w', pady=(3, 0))
    refresh_location()
    window.bind('<Destroy>', close, add='+')


def main():
    from tools.setup_gigachat import create_window

    create_window().mainloop()


if __name__ == '__main__':
    main()

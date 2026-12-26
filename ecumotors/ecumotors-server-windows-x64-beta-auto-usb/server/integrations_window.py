"""Подключение личной музыки и умного дома из общего окна настройки."""
import queue
import threading
import time
import tkinter as tk
from tkinter import ttk
import webbrowser
from pathlib import Path

from server.mailru_connect import LocalCallback, complete_broker
from server.mailru_broker import client_id
from server.mailru_music import MailruMusic
from server.tuya import load_config
from server.tuya import ENDPOINTS, TuyaClient, save_config, synchronized_config


def background(window, action, finish):
    results = queue.Queue(maxsize=1)

    def work():
        try:
            results.put((action(), None))
        except Exception as exc:
            # Не выводить адрес HTTP-запроса, токен или ключи из стороннего исключения.
            results.put((None, str(exc) if type(exc).__module__.startswith('server.') else
                         'Не удалось завершить подключение. Проверьте параметры и повторите.'))

    def poll():
        try:
            result, error = results.get_nowait()
        except queue.Empty:
            window.after(100, poll)
        else:
            finish(result, error)

    threading.Thread(target=work, daemon=True).start()
    window.after(100, poll)


def attach_mailru(window, frame, write_config):
    status = tk.StringVar()
    pending = None
    deadline = 0
    ttk.Label(frame, textvariable=status, wraplength=600).grid(row=0, column=0, sticky='w')
    controls = ttk.Frame(frame)
    controls.grid(row=1, column=0, sticky='w', pady=(5, 0))

    def close_pending():
        nonlocal pending
        if pending is not None:
            pending.close()
            pending = None

    def finish(count, error):
        connect.configure(state='normal')
        check.configure(state='normal')
        if error:
            status.set(error)
            return
        try:
            write_config({'mailru_music_enabled': True})
        except Exception:
            status.set('Аккаунт сохранён. Повторите проверку, чтобы включить музыку.')
            return
        status.set(f'Личная коллекция подключена. Записей: {count}.')

    def poll():
        if pending is None:
            return
        try:
            code = pending.results.get_nowait()
        except queue.Empty:
            if time.monotonic() < deadline:
                window.after(150, poll)
                return
            close_pending()
            finish(None, 'Вход не завершён. Откройте подключение ещё раз.')
        else:
            close_pending()
            status.set('Проверяем доступ к личной коллекции…')
            background(window, lambda: complete_broker(code), finish)

    def start():
        nonlocal pending, deadline
        close_pending()
        connect.configure(state='disabled')
        check.configure(state='disabled')
        status.set('Готовим официальный вход Mail.ru…')

        def open_login(identifier, error):
            nonlocal pending, deadline
            if error:
                finish(None, error)
                return
            try:
                pending = LocalCallback(identifier)
                if not webbrowser.open(pending.url):
                    raise OSError
            except Exception:
                close_pending()
                finish(None, 'Не удалось открыть официальный вход Mail.ru.')
                return
            deadline=time.monotonic()+180
            status.set('Войдите на сайте Mail.ru. Программа автоматически завершит подключение.')
            window.after(150,poll)

        background(window,client_id,open_login)

    def verify():
        connect.configure(state='disabled')
        check.configure(state='disabled')
        status.set('Проверяем доступ к личной коллекции…')
        background(window,lambda: len(MailruMusic(cache_ttl=300).refresh_collection()),finish)

    connect=ttk.Button(controls,text='Подключить аккаунт Mail.ru',command=start)
    connect.pack(side='left',padx=(0,6))
    check=ttk.Button(controls,text='Проверить подключение',command=verify)
    check.pack(side='left')
    window.bind('<Destroy>', lambda event: close_pending() if event.widget is window else None, add='+')
    try:
        MailruMusic()._load()
        status.set('Аккаунт сохранён.')
    except Exception:
        status.set('Аккаунт Mail.ru не подключён.')


def attach_smart_home(window, frame):
    status = tk.StringVar()
    controls = ttk.Frame(frame)
    controls.pack(anchor='w')
    ttk.Button(controls, text='Подключить Smart Life',
               command=lambda: smart_life_dialog(window, state)).pack(side='left', padx=(0, 6))
    refresh = ttk.Button(controls, text='Обновить устройства')
    refresh.pack(side='left')
    ttk.Label(frame, textvariable=status, wraplength=600).pack(anchor='w', pady=(6, 0))

    def state():
        try:
            config = load_config()
            status.set(f'Smart Life подключён. Устройств: {len(config["devices"])}.' if config
                       else 'Smart Life не подключён.')
        except Exception:
            status.set('Не удалось прочитать подключение Smart Life.')

    refresh.configure(command=lambda: smart_life_dialog(window,state,refresh=True))
    frame.bind('<FocusIn>', lambda _: state(), add='+')
    state()


def smart_life_dialog(parent, on_saved, *, refresh=False):
    window = tk.Toplevel(parent)
    window.title('Умный дом — Smart Life')
    window.transient(parent)
    frame = ttk.Frame(window, padding=16)
    frame.pack(fill='both', expand=True)
    frame.columnconfigure(1, weight=1)
    instructions = 'Если Smart Life уже подключён, вводить данные повторно не нужно. Для обновления списка нажмите «Обновить устройства» в разделе «Умный дом».\n\nЕсли проект Tuya уже есть: откройте его на компьютере → Overview (Обзор). Выберите такой же Data Center, скопируйте Access ID и Access Secret в поля ниже. Затем «Найти устройства» → выберите нужные → «Подключить выбранные».\n\nНет проекта или непонятно, где искать? Нажмите «Как подключиться»: там отдельно описаны действия на компьютере и на телефоне.'
    help_frame = ttk.Frame(frame)
    help_frame.grid(row=1, columnspan=2, sticky='ew', pady=8)
    ttk.Label(help_frame, text=instructions, wraplength=620, justify='left').pack(anchor='w')
    def show_help():
        help_window = tk.Toplevel(window)
        help_window.title('Smart Life — инструкция от начала до конца')
        help_window.geometry('800x680')
        from tkinter.scrolledtext import ScrolledText
        text = ScrolledText(help_window, wrap='word', font=('Segoe UI', 11), padx=16, pady=16)
        text.pack(fill='both', expand=True)
        text.insert('1.0', Path(__file__).with_name('smartlife-setup.txt').read_text(encoding='utf-8'))
        text.configure(state='disabled')

    ttk.Button(frame, text='Как подключиться', command=show_help).grid(row=0, column=0, sticky='w')
    ttk.Button(frame, text='Открыть кабинет Tuya', command=lambda: webbrowser.open(
        'https://platform.tuya.com/')).grid(row=0, column=1, sticky='w')
    region, identifier, secret = tk.StringVar(), tk.StringVar(), tk.StringVar()
    previous = load_config()
    if previous:
        region.set(next((name for name, url in ENDPOINTS.items() if url == previous['endpoint']), ''))
        identifier.set(previous['client_id'])
    for row, label in ((2, 'Центр данных Tuya'), (3, 'Access ID — идентификатор проекта'), (4, 'Access Secret — секретный ключ')):
        ttk.Label(frame, text=label).grid(row=row, column=0, sticky='w', pady=5)
    ttk.Combobox(frame, textvariable=region, state='readonly', values=list(ENDPOINTS)).grid(
        row=2, column=1, sticky='ew', pady=5)
    ttk.Entry(frame, textvariable=identifier, width=42).grid(row=3, column=1, sticky='ew', pady=5)
    ttk.Entry(frame, textvariable=secret, show='•', width=42).grid(row=4, column=1, sticky='ew', pady=5)
    status = tk.StringVar(value=('Подключение сохранено. Секретный ключ уже есть: оставьте его поле пустым. Для обновления списка нажмите «Найти устройства».' if previous else 'Скопируйте данные из своего проекта Tuya на вкладке Overview (Обзор), затем нажмите «Найти устройства».'))
    ttk.Label(frame, textvariable=status, wraplength=620).grid(row=5, columnspan=2, sticky='w', pady=8)
    devices = tk.Listbox(frame, height=7, selectmode='multiple', exportselection=False)
    devices.grid(row=6, columnspan=2, sticky='ew')
    candidates = None

    def search():
        nonlocal candidates
        candidates = None
        devices.delete(0, tk.END)
        save.configure(state='disabled')
        config = {'endpoint': ENDPOINTS.get(region.get(), ''), 'client_id': identifier.get().strip(),
                  'client_secret': secret.get().strip(), 'devices': []}
        if previous and all(config[k] == previous[k] for k in ('endpoint', 'client_id')):
            if not config['client_secret']:
                config['client_secret'] = previous['client_secret']
            if config['client_secret'] == previous['client_secret']:
                config['devices'] = previous['devices']
        try:
            client = TuyaClient(config, discovery=True)
        except Exception as exc:
            status.set(str(exc))
            return
        find.configure(state='disabled')
        status.set('Читаем устройства Smart Life…')

        def finish(result, error):
            nonlocal candidates
            find.configure(state='normal')
            if error:
                status.set(error)
                return
            candidates = result
            selected = {d['id'] for d in config['devices']}
            for i, device in enumerate(result['devices']):
                devices.insert(tk.END, device.get('name') or device['aliases'][0])
                if not selected or device['id'] in selected:
                    devices.selection_set(i)
            save.configure(state='normal')
            status.set('Выберите устройства для голосового управления.')

        background(window, lambda: synchronized_config(client, skip_unsupported=True), finish)

    def store_selection():
        if candidates is None:
            return
        selected = [candidates['devices'][i] for i in devices.curselection()]
        if not selected:
            status.set('Выберите хотя бы одно устройство.')
            return
        try:
            save_config({**candidates, 'devices': selected})
        except Exception as exc:
            status.set(str(exc) if type(exc).__module__.startswith('server.') else 'Не удалось сохранить подключение.')
            return
        secret.set('')
        on_saved()
        window.destroy()

    buttons = ttk.Frame(frame)
    buttons.grid(row=7, columnspan=2, sticky='w', pady=10)
    find = ttk.Button(buttons, text='Найти устройства', command=search)
    find.pack(side='left', padx=(0, 8))
    save = ttk.Button(buttons, text='Подключить выбранные', command=store_selection, state='disabled')
    save.pack(side='left')
    if refresh and previous:
        window.after(50, search)
    return window

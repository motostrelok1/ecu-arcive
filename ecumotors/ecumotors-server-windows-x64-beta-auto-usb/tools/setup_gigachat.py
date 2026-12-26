"""Окно ECUMOTORS AI и подключение личного ключа GigaChat."""
import base64
import json
from pathlib import Path
import sys
import tkinter as tk
from tkinter import ttk, messagebox
import webbrowser
import subprocess

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from server.secret_store import get_secret, save_secret
from server.assistant_settings import preferences, STYLES
from server.voice_catalog import VOICES
from server.news import SOURCES
from server.status_window import attach_server_controls, attach_weather_settings
from server.integrations_window import attach_mailru, attach_smart_home

REGISTRATION = 'https://developers.sber.ru/studio/workspaces/my-space/get/gigachat-api'
GIGACHAT_MODELS = ('GigaChat-2-Max', 'GigaChat-2-Pro', 'GigaChat-2', 'GigaChat-3-Ultra')


def write_config(values):
    path = ROOT/'server/config.local.json'
    config = json.loads(path.read_text(encoding='utf-8'))
    config.update(values)
    temporary = path.with_name('config.tmp.local.json')
    temporary.write_text(json.dumps(config, ensure_ascii=False, indent=2)+'\n', encoding='utf-8')
    temporary.replace(path)


def add_gigachat(frame, window, initial_config):
    ttk.Label(frame, text='Личные испытания: Freemium. У каждой модели отдельная квота.\n'
                         '1. Создайте проект GigaChat API в Studio через Сбер ID.\n'
                         '2. Скопируйте именно Authorization key — ключ авторизации.',
              wraplength=630, justify='left').grid(row=1, column=0, sticky='w', pady=(12, 8))
    ttk.Button(frame, text='Открыть официальный кабинет GigaChat API', command=lambda: webbrowser.open(REGISTRATION)).grid(row=2, column=0, sticky='w', pady=6)
    ttk.Label(frame, text='Ключ авторизации:').grid(row=3, column=0, sticky='w', pady=(12, 4))
    key = tk.StringVar()
    entry = ttk.Entry(frame, textvariable=key, show='•', width=70)
    entry.grid(row=4, column=0, sticky='ew')
    status = tk.StringVar(value='Ключ не выводится в журналы и не передаётся на ESP32.')

    def save():
        try:
            value = key.get().strip()
            if value.startswith('Basic '):
                value = value[6:].strip()
            decoded = base64.b64decode(value, validate=True)
            if not value or len(value) > 8192 or b':' not in decoded:
                raise ValueError
        except Exception:
            messagebox.showerror('Формат ключа', 'Вставьте Authorization key из проекта GigaChat API.\nAccess token и пароль Сбер ID сюда не подходят.', parent=window)
            return False
        try:
            save_secret('GIGACHAT_CREDENTIALS', value)
        except Exception:
            messagebox.showerror('Сохранение', 'Не удалось сохранить зашифрованный ключ. Ключ не выводится в текст ошибки.', parent=window)
            return False
        key.set('')
        status.set('Ключ сохранён для текущего пользователя.')
        return True

    def paste():
        try:
            key.set(window.clipboard_get())
        except tk.TclError:
            status.set('В буфере обмена нет текста.')

    buttons = ttk.Frame(frame)
    buttons.grid(row=5, column=0, sticky='w', pady=8)
    ttk.Button(buttons, text='Вставить из буфера', command=paste).pack(side='left', padx=(0, 8))
    ttk.Button(buttons, text='Сохранить ключ', command=save).pack(side='left')
    consent = tk.BooleanVar(value=initial_config.get('allow_cloud') is True)
    configured_model=initial_config.get('model')
    gigachat_model=tk.StringVar(value=configured_model if configured_model in GIGACHAT_MODELS else GIGACHAT_MODELS[0])
    if initial_config.get('provider') == 'gigachat':
        status.set('Выбран GigaChat. Сохранённый ключ не показывается; повторно вводить его не нужно.')
    ttk.Checkbutton(frame, variable=consent,
                    text='Разрешаю передавать распознанный текст моих вопросов в GigaChat.').grid(row=6, column=0, sticky='w', pady=(16, 4))
    ttk.Label(frame, text='Распознавание и синтез речи остаются на этом компьютере.\n'
                         'Аудиозапись в GigaChat не отправляется. Ключ хранится только на ПК.',
              wraplength=630, justify='left').grid(row=7, column=0, sticky='w', pady=4)

    def enable():
        if not consent.get():
            messagebox.showinfo('Передача текста', 'Для облачной модели нужно разрешить передачу распознанного текста.', parent=window)
            return
        if key.get().strip() and not save():
            return
        try:
            if not get_secret('GIGACHAT_CREDENTIALS'):
                messagebox.showinfo('Нет ключа', 'Сначала сохраните ключ авторизации.', parent=window)
                return
            config = json.loads((ROOT/'server/config.local.json').read_text(encoding='utf-8'))
            local_model = config.get('local_model', config.get('model', 'qwen2.5:1.5b')) if config.get('provider', 'ollama') == 'ollama' else config.get('local_model', 'qwen2.5:1.5b')
            selected_model=gigachat_model.get()
            if selected_model not in GIGACHAT_MODELS:raise ValueError('Неизвестная модель')
            write_config({'provider': 'gigachat', 'model': selected_model, 'gigachat_scope': 'GIGACHAT_API_PERS',
                          'allow_cloud': True, 'local_model': local_model})
        except Exception:
            messagebox.showerror('Настройки', 'Не удалось применить настройки. Секреты не выводятся в текст ошибки.', parent=window)
            return
        status.set('GigaChat Freemium выбран. Следующий голосовой вопрос использует GigaChat; перепрошивка не нужна.')

    def local():
        try:
            config = json.loads((ROOT/'server/config.local.json').read_text(encoding='utf-8'))
            write_config({'provider': 'ollama', 'model': config.get('local_model', 'qwen2.5:1.5b'), 'allow_cloud': False})
            status.set('Включён локальный режим. Передача текста облачной модели отключена.')
        except Exception:
            messagebox.showerror('Настройки', 'Не удалось применить локальный режим.', parent=window)

    controls = ttk.Frame(frame)
    controls.grid(row=8, column=0, sticky='w', pady=(10, 4))
    ttk.Combobox(controls,textvariable=gigachat_model,values=GIGACHAT_MODELS,state='readonly',width=19).pack(side='left',padx=(0,8))
    ttk.Button(controls, text='Включить GigaChat Freemium', command=enable).pack(side='left', padx=(0, 8))
    ttk.Button(controls, text='Вернуть локальный режим', command=local).pack(side='left')
    ttk.Label(frame, textvariable=status, wraplength=580, justify='left', foreground='#155e75').grid(row=9, column=0, sticky='w', pady=6)
    return key, entry


def create_window(*, show_gigachat=False):
    window = tk.Tk()
    window.title('ECUMOTORS AI')
    if sys.platform == 'win32':
        window.iconbitmap(str(ROOT / 'server' / 'ecumotors-ai.ico'))
    window.geometry('730x810')
    window.minsize(660, 510)
    container=ttk.Frame(window);container.pack(fill='both',expand=True)
    canvas=tk.Canvas(container,highlightthickness=0)
    scrollbar=ttk.Scrollbar(container,orient='vertical',command=canvas.yview)
    scrollbar.pack(side='right',fill='y');canvas.pack(side='left',fill='both',expand=True)
    canvas.configure(yscrollcommand=scrollbar.set)
    frame = ttk.Frame(canvas, padding=18)
    contents=canvas.create_window((0,0),window=frame,anchor='nw')
    frame.bind('<Configure>',lambda event:canvas.configure(scrollregion=canvas.bbox('all')))
    canvas.bind('<Configure>',lambda event:canvas.itemconfigure(contents,width=event.width))
    window.bind('<MouseWheel>',lambda event:canvas.yview_scroll(-int(event.delta/120),'units'))
    frame.columnconfigure(0, weight=1)
    ttk.Label(frame, text='ECUMOTORS AI', font=('Segoe UI', 22, 'bold')).grid(row=0, column=0, sticky='w')
    server_frame = ttk.LabelFrame(frame, text='Сервер колонки', padding=10)
    server_frame.grid(row=1, column=0, sticky='ew', pady=(10, 10))
    attach_server_controls(window, server_frame)

    settings_frame = ttk.LabelFrame(frame, text='Настройки помощника', padding=10)
    settings_frame.grid(row=2, column=0, sticky='ew')
    status = tk.StringVar(value='После смены имени активации перезапустите сервер.')
    try:
        initial_config = json.loads((ROOT/'server/config.local.json').read_text(encoding='utf-8'))
    except (OSError, ValueError):
        initial_config = {}
    try:
        saved = preferences(initial_config)
    except (OSError, ValueError):
        saved = preferences({})
    assistant_name = tk.StringVar(value=saved['assistant_name'])
    volume_percent = tk.StringVar(value=str(saved['volume_percent']))
    style_labels = {value[0]: key for key, value in STYLES.items()}
    assistant_style = tk.StringVar(value=STYLES[saved['assistant_style']][0])
    voice_labels={value[0]:key for key,value in VOICES.items()}
    assistant_voice=tk.StringVar(value=VOICES[saved['voice']][0])
    rate_labels={'Спокойный':'slow','Обычный':'medium','Бодрый':'fast'}
    assistant_rate=tk.StringVar(value=next(label for label,code in rate_labels.items() if code==saved['voice_rate']))
    news_labels={value[0]:key for key,value in SOURCES.items()}
    current_news=initial_config.get('news_source','tass')
    assistant_news=tk.StringVar(value=SOURCES.get(current_news,SOURCES['tass'])[0])

    ttk.Label(settings_frame, text='Имя').grid(row=0, column=0, sticky='w')
    ttk.Entry(settings_frame, textvariable=assistant_name, width=28).grid(row=0, column=1, padx=10, sticky='w')
    ttk.Label(settings_frame, text='Характер').grid(row=1, column=0, sticky='w', pady=8)
    ttk.Combobox(settings_frame, textvariable=assistant_style, values=list(style_labels), state='readonly', width=26).grid(row=1, column=1, padx=10, sticky='w')

    ttk.Label(settings_frame, text='Громкость (0–100%)').grid(row=2, column=0, sticky='w')
    ttk.Spinbox(settings_frame, from_=0, to=100, textvariable=volume_percent, width=8).grid(row=2, column=1, sticky='w', padx=10)
    ttk.Label(settings_frame,text='Голос').grid(row=3,column=0,sticky='w',pady=8)
    ttk.Combobox(settings_frame,textvariable=assistant_voice,values=list(voice_labels),state='readonly',width=41).grid(row=3,column=1,padx=10,sticky='w')
    ttk.Label(settings_frame,text='Темп нейроголоса').grid(row=4,column=0,sticky='w')
    ttk.Combobox(settings_frame,textvariable=assistant_rate,values=list(rate_labels),state='readonly',width=26).grid(row=4,column=1,padx=10,sticky='w')

    def preview_voice():
        voice=voice_labels.get(assistant_voice.get())
        rate=rate_labels.get(assistant_rate.get())
        if voice not in VOICES or rate not in ('slow','medium','fast'):return
        sample=ROOT/'server/voice_previews'/f"{voice}-{'medium' if voice=='windows_irina' else rate}.wav"
        if sys.platform=='win32' and sample.is_file():
            import winsound
            winsound.PlaySound(str(sample),winsound.SND_FILENAME|winsound.SND_ASYNC)
            status.set('Воспроизводится пример выбранного голоса на компьютере.')
            return
        subprocess.Popen([sys.executable,'-X','utf8','-m','tools.preview_voice','--voice',voice,'--rate',rate,'--play'],
                         cwd=ROOT,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
        status.set('Воспроизводится пример выбранного голоса на компьютере. Первое включение нейроголоса требует загрузки модели в память.')

    ttk.Button(settings_frame,text='Прослушать пример на компьютере',command=preview_voice).grid(row=5,column=1,sticky='w',padx=10,pady=8)
    ttk.Label(settings_frame,text='Источник новостей').grid(row=6,column=0,sticky='w',pady=8)
    ttk.Combobox(settings_frame,textvariable=assistant_news,values=list(news_labels),state='readonly',width=26).grid(row=6,column=1,sticky='w',padx=10)

    ttk.Label(settings_frame, text='Погода').grid(row=7, column=0, sticky='nw', pady=(5, 0))
    weather_row = ttk.Frame(settings_frame)
    weather_row.grid(row=7, column=1, sticky='w', padx=10, pady=(5, 0))
    attach_weather_settings(window, weather_row)

    def save_assistant():
        try:
            values = preferences({'assistant_name': assistant_name.get(),
                                  'assistant_style': style_labels.get(assistant_style.get()),
                                  'volume_percent': int(volume_percent.get()),
                                  'voice':voice_labels.get(assistant_voice.get()),
                                  'voice_rate':rate_labels.get(assistant_rate.get())})
            source=news_labels.get(assistant_news.get())
            if source not in SOURCES:raise ValueError('Unknown news source')
            values['news_source']=source
            write_config(values)
        except (ValueError, OSError):
            messagebox.showerror('Настройки помощника', 'Имя: 1–32 символа без переводов строк. Громкость: целое число от 0 до 100. Настройки не удалось сохранить.', parent=window)
            return
        status.set('Настройки сохранены. Если изменили имя активации, перезапустите сервер.')

    ttk.Button(settings_frame, text='Сохранить настройки помощника', command=save_assistant).grid(
        row=8, column=0, columnspan=2, sticky='w', pady=(10, 0))
    ttk.Label(settings_frame, textvariable=status, wraplength=610, foreground='#155e75').grid(
        row=9, column=0, columnspan=2, sticky='w', pady=(4, 0))

    providers = ttk.LabelFrame(frame, text='Подключения ИИ', padding=10)
    providers.grid(row=3, column=0, sticky='ew', pady=(10, 0))
    providers.columnconfigure(0, weight=1)
    gigachat = ttk.Frame(providers)
    gigachat.grid(row=1, column=0, sticky='ew')
    gigachat.columnconfigure(0, weight=1)
    key, entry = add_gigachat(gigachat, window, initial_config)
    gigachat.grid_remove()

    def toggle_gigachat():
        if gigachat.winfo_manager():
            key.set('')
            gigachat.grid_remove()
            button.configure(text='Подключение GigaChat')
        else:
            gigachat.grid()
            button.configure(text='Скрыть подключение GigaChat')
            window.update_idletasks()
            canvas.yview_moveto(1)
            entry.focus_set()

    button = ttk.Button(providers, text='Подключение GigaChat', command=toggle_gigachat)
    button.grid(row=0, column=0, sticky='w')
    if show_gigachat:
        toggle_gigachat()
    music = ttk.LabelFrame(frame, text='Музыка Mail.ru / Мой Мир', padding=10)
    music.grid(row=4, column=0, sticky='ew', pady=(10, 0))
    attach_mailru(window, music, write_config)
    home = ttk.LabelFrame(frame, text='Умный дом', padding=10)
    home.grid(row=5, column=0, sticky='ew', pady=(10, 0))
    attach_smart_home(window, home)
    return window


if __name__ == '__main__':
    create_window(show_gigachat=True).mainloop()

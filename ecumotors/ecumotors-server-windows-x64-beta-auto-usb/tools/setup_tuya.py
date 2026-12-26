"""Локальная настройка Tuya: только чтение до голосовой команды владельца."""
from pathlib import Path
import sys
import threading
import tkinter as tk
from tkinter import ttk, messagebox
import webbrowser

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
from server.tuya import ENDPOINTS, TuyaClient, TuyaError, load_config, save_config, normalized


def create_window():
    window = tk.Tk()
    window.title('ECUMOTORS AI — подключение Tuya / Smart Life')
    window.geometry('790x720')
    frame = ttk.Frame(window, padding=22)
    frame.pack(fill='both', expand=True)
    frame.columnconfigure(1, weight=1)
    ttk.Label(frame, text='Tuya / Smart Life — первое устройство', font=('Segoe UI', 16, 'bold')).grid(row=0, columnspan=2, sticky='w')
    ttk.Label(frame, text='1. Добавь устройство в Smart Life или Tuya Smart.\n'
              '2. В официальном кабинете создай проект Smart Home и привяжи\n'
              '   свой аккаунт через QR: Custom Link → только нужное устройство.\n'
              '3. Возьми Access ID, Access Secret и Device ID из своего проекта.\n'
              'Пароль приложения здесь не нужен. Ничего покупать автоматически не будем.',
              wraplength=710, justify='left').grid(row=1, columnspan=2, sticky='w', pady=12)
    ttk.Button(frame, text='Открыть официальный кабинет Tuya', command=lambda: webbrowser.open('https://platform.tuya.com/')).grid(row=2, columnspan=2, sticky='w', pady=5)
    fields = {key: tk.StringVar() for key in ('region','client_id','client_secret','id','aliases','code')}
    fields['aliases'].set('лампу; лампа; лампы; свет')
    labels = [('region','Центр данных проекта'),('client_id','Access ID / Client ID'),
              ('client_secret','Access Secret'),('id','Device ID'),('aliases','Названия через ;'),('code','Выключатель (код Tuya)')]
    widgets = {}
    for row,(key,label) in enumerate(labels, start=3):
        ttk.Label(frame,text=label).grid(row=row,column=0,sticky='w',pady=7,padx=(0,12))
        if key in {'region','code'}:
            widget=ttk.Combobox(frame,textvariable=fields[key],state='readonly',values=list(ENDPOINTS) if key=='region' else [])
        else:
            widget=ttk.Entry(frame,textvariable=fields[key],show='•' if key=='client_secret' else '')
        widget.grid(row=row,column=1,sticky='ew',pady=7)
        widgets[key]=widget
    status=tk.StringVar(value='Выбери фактический центр данных проекта; по стране его не угадываем.')
    ttk.Label(frame,textvariable=status,wraplength=700,justify='left').grid(row=11,columnspan=2,sticky='w',pady=14)
    snapshot=[None]

    def values():
        return {'endpoint':ENDPOINTS.get(fields['region'].get(),''),'client_id':fields['client_id'].get().strip(),
                'client_secret':fields['client_secret'].get().strip(),
                'devices':[{'id':fields['id'].get().strip(),'code':fields['code'].get() or 'switch_led',
                            'aliases':[normalized(s) for s in fields['aliases'].get().split(';') if s.strip()]}]}

    def check():
        try:
            config=values();client=TuyaClient(config)
        except TuyaError as exc:
            messagebox.showerror('Tuya',str(exc));return
        check_button.configure(state='disabled');save_button.configure(state='disabled')
        status.set('Читаю поддерживаемые выключатели. Устройство не переключаю…')
        def finish(codes,error):
            check_button.configure(state='normal')
            if error:
                status.set(error);return
            widgets['code'].configure(values=sorted(codes))
            if fields['code'].get() not in codes:fields['code'].set(sorted(codes)[0])
            snapshot[0]=config
            save_button.configure(state='normal')
            status.set('Доступ подтверждён. Выбери нужный канал; сохранение дополнительно прочитает его состояние.')
        def work():
            try:
                codes=client.functions(config['devices'][0]['id'])
                if not codes:raise TuyaError('У устройства нет поддерживаемого Boolean-выключателя')
                error=None
            except TuyaError as exc:codes=set();error=str(exc)
            window.after(0,lambda:finish(codes,error))
        threading.Thread(target=work,daemon=True).start()

    def save():
        current=values();previous=snapshot[0]
        if previous is None or any(current[k]!=previous[k] for k in ('endpoint','client_id','client_secret')) or current['devices'][0]['id']!=previous['devices'][0]['id']:
            messagebox.showinfo('Tuya','После изменения проекта или устройства повтори проверку');return
        save_button.configure(state='disabled');check_button.configure(state='disabled')
        def finish(error):
            save_button.configure(state='normal');check_button.configure(state='normal')
            status.set(error or 'Сохранено в защищённом хранилище Windows. Прошивка не нужна. Обратись: «Малина» → «включи лампу».')
        def work():
            try:
                client=TuyaClient(current);device=current['devices'][0]
                if device['code'] not in client.functions(device['id']):raise TuyaError('Выбранный канал не поддерживается')
                client.status(device['id'])
                # Окно первого устройства не затирает уже настроенные другие устройства.
                existing=load_config()
                if existing and any(d['id']!=device['id'] for d in existing['devices']):
                    raise TuyaError('Уже настроены другие устройства. Это окно их не перезаписывает')
                save_config(current);error=None
            except TuyaError as exc:error=str(exc)
            except Exception:error='Не удалось сохранить защищённое подключение Tuya'
            window.after(0,lambda:finish(error))
        threading.Thread(target=work,daemon=True).start()

    check_button=ttk.Button(frame,text='Проверить доступ — без переключения',command=check)
    check_button.grid(row=9,columnspan=2,sticky='w',pady=10)
    save_button=ttk.Button(frame,text='Сохранить подключение',command=save,state='disabled')
    save_button.grid(row=10,columnspan=2,sticky='w',pady=5)
    ttk.Label(frame,text='Первый этап: включение, выключение, чтение состояния лампы/розетки.\n'
              'Яркость, цвет, климат, замки и сценарии здесь не подключаются.\n'
              'Ключи остаются на этом ПК, не в прошивке, GigaChat или публичном сайте.',wraplength=710).grid(row=12,columnspan=2,sticky='w',pady=12)
    window.mainloop()


if __name__=='__main__':
    create_window()

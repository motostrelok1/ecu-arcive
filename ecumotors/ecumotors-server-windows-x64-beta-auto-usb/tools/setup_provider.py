"""Локальные настройки поставщика; сохранение само не вызывает API."""
import json
from pathlib import Path
import sys
import tkinter as tk
from tkinter import ttk,messagebox

ROOT=Path(__file__).resolve().parent.parent
sys.path.insert(0,str(ROOT))
from server.secret_store import save_secret

PROVIDERS={
 'gigachat':('GigaChat','GigaChat-3-Ultra','GIGACHAT_CREDENTIALS'),
 'yandex':('Яндекс AI Studio','yandexgpt-lite','YANDEX_API_KEY'),
 'ollama':('Ollama — свой сервер','qwen2.5:1.5b',None),
 'openai':('GPT — официальный OpenAI API','gpt-4.1-mini','OPENAI_API_KEY'),
 'mistral':('Mistral API','mistral-small-latest','MISTRAL_API_KEY')}


def save(provider,model,key='',folder=''):
 if provider not in PROVIDERS or not model.strip() or len(model)>256:
  raise ValueError('Выберите поставщика и модель')
 if provider=='yandex' and not folder.strip():raise ValueError('Нужен ID каталога Яндекса')
 path=ROOT/'server/config.local.json'
 config=json.loads(path.read_text(encoding='utf-8'))
 if key.strip():
  if PROVIDERS[provider][2] is None:raise ValueError('Ollama не требует ключа в этой настройке')
  save_secret(PROVIDERS[provider][2],key.strip())
 config.update(provider=provider,model=model.strip(),allow_cloud=provider!='ollama')
 if provider=='yandex':config['yandex_folder_id']=folder.strip()
 if provider=='ollama':config['ollama_url']='http://127.0.0.1:11434'
 temp=path.with_name('config.provider.tmp.local.json')
 temp.write_text(json.dumps(config,ensure_ascii=False,indent=2)+'\n',encoding='utf-8');temp.replace(path)


def main():
 config=json.loads((ROOT/'server/config.local.json').read_text(encoding='utf-8'))
 window=tk.Tk();window.title('ECUMOTORS AI — поставщик модели');window.geometry('650x470')
 form=ttk.Frame(window,padding=18);form.pack(fill='both',expand=True)
 provider=tk.StringVar(value=config.get('provider','gigachat'))
 names={v[0]:k for k,v in PROVIDERS.items()}
 picker=ttk.Combobox(form,values=list(names),state='readonly',width=48)
 picker.set(PROVIDERS.get(provider.get(),PROVIDERS['gigachat'])[0]);picker.pack(fill='x')
 model=tk.StringVar(value=config.get('model','GigaChat-3-Ultra'))
 folder=tk.StringVar(value=config.get('yandex_folder_id',''))
 key=tk.StringVar()
 for label,var,mask in [('Модель',model,''),('ID каталога — только для Яндекса',folder,''),('Личный API-ключ — пусто: оставить сохранённый',key,'*')]:
  ttk.Label(form,text=label).pack(anchor='w',pady=(12,2))
  ttk.Entry(form,textvariable=var,show=mask).pack(fill='x')
 def selected(event=None):
  provider.set(names[picker.get()]);model.set(PROVIDERS[provider.get()][1]);key.set('')
 picker.bind('<<ComboboxSelected>>',selected)
 ttk.Label(form,wraplength=600,text='Выбранному облачному поставщику будет отправляться текст вопросов. Ключ хранится только на сервере, защищён Windows DPAPI. Сохранение не отправляет пробный запрос. GPT: доступность зависит от официально поддерживаемой страны и аккаунта; бесплатный ChatGPT не равен API.').pack(pady=15)
 def apply():
  try:save(provider.get(),model.get(),key.get(),folder.get())
  except Exception as exc:
   messagebox.showerror('Настройки','Не удалось сохранить: '+type(exc).__name__);return
  key.set('');messagebox.showinfo('Настройки','Сохранено. Следующий вопрос пойдёт выбранному поставщику. Прошивку менять не нужно.')
 ttk.Button(form,text='Сохранить поставщика',command=apply).pack(anchor='w')
 window.mainloop()

if __name__=='__main__':main()

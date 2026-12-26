"""No cloud calls by default. Provider credentials remain on the server."""
import json
import math
import struct
import os
from pathlib import Path
import time
import ssl
import re

import httpx
from server.assistant_settings import preferences, system_prompt, apply_volume
from server.conversation import ConversationMemory, end_requested,SilentStopRequest,silent_stop_requested,game_stop_requested,game_move_letter,SpeechResumeRequest,speech_resume_requested,narration_requested
from server.followup import IgnoredFollowup, should_handle, starts_game
from server.speech_text import for_speech,speech_chunks,speech_segments
from server.voice_catalog import VOICES
from server.radio import RadioRequest,RadioStopRequest,RadioResumeRequest,requested_station,radio_stop_requested,radio_resume_requested,RadioStepRequest,radio_step_requested
from server.music import MusicProviderError,music_query,music_save_requested,music_followup_query,personal_music_requested,music_choice_reply,music_resume_requested,MusicResumeRequest,music_pause_requested,MusicPauseRequest,music_step_requested,MusicStepRequest,MusicControlClarification
from server.music import MusicRestartRequest,music_restart_requested
from server.mailru_music import MailruMusic,MusicRequest,MusicAuthorizationError,MusicNotFound,MusicClarification
from server.volume import VolumeRequest,requested_volume,unclear_volume_command
from server.tuya import HomeController,TuyaError,requested_home,normalized as home_normalized
from server.news import NewsFeed,SOURCES,requested_news
from server.weather import Weather, requested_weather
from server.gigachat_auth import GigaChatAuth
from server.local_clock import requested_time, current_time
from server.conversation import game_city_name
from server.secret_store import get_secret
from server.tts_worker import WindowsTTS

ROOT = Path(__file__).resolve().parent.parent
class ModelResponseBlocked(RuntimeError):
    """Провайдер вернул служебный отказ вместо ответа; без повторного запроса."""

SYSTEM = 'Ты ECUMOTORS AI, русскоязычный голосовой помощник. Отвечай только по-русски, кратко, одним-двумя предложениями, без разметки. Не утверждай, что выполняешь действия с техникой: инструменты не подключены.'


class Pipeline:
    def __init__(self, config, settings_path=None):
        self.config = config
        self.settings_path = Path(settings_path) if settings_path else None
        self._settings_mtime = None
        self.model = None
        self.gigachat_auth = GigaChatAuth(config.get('gigachat_scope'))
        self.tts_worker = WindowsTTS()
        self.neural_worker = None
        self.conversations = ConversationMemory()
        self._conversation_id = None
        self._input_mode = 'addressed'
        self.recipient = None
        self._token_usage = {}
        self._capabilities = set()
        self.news_feed = None
        self.weather = Weather()
        self.home = HomeController()
        self._music_pending = {}
        self._music_choices = {}
        self.last_intent_diagnostic = None
        self.intent_diagnostics_deadline = 0
        self._diagnostic_text = None
        self.music_stt = None
        self.audio_mode = config.get('audio_mode', 'voice')
        if self.audio_mode not in {'voice', 'echo', 'tone'}:
            raise ValueError('Unknown audio mode')

    def refresh_settings(self):
        if self.settings_path is None:
            return
        stamp = self.settings_path.stat().st_mtime_ns
        if stamp == self._settings_mtime:
            return
        settings = json.loads(self.settings_path.read_text(encoding='utf-8'))
        provider = settings.get('provider', 'ollama')
        if provider not in {'ollama', 'gigachat', 'yandex', 'openai', 'mistral'}:
            raise ValueError('Unknown provider in local settings')
        if type(settings.get('allow_cloud', False)) is not bool:
            raise ValueError('allow_cloud must be a boolean')
        if settings.get('news_source','tass') not in SOURCES:raise ValueError('Unknown news source')
        model = settings.get('model')
        if not isinstance(model, str) or not 1 <= len(model) <= 256:
            raise ValueError('Invalid model in local settings')
        changed = dict(self.config)
        for key in ['provider', 'model', 'ollama_url', 'allow_cloud', 'gigachat_scope', 'yandex_folder_id']:
            if key in settings:
                changed[key] = settings[key]
        changed.update(preferences(settings))
        if type(settings.get('music_autoplay_enabled',False)) is not bool:raise ValueError('Invalid music autoplay setting')
        changed['music_autoplay_enabled']=settings.get('music_autoplay_enabled',False)
        if type(settings.get('mailru_music_enabled',False)) is not bool:raise ValueError('Invalid Mail.ru setting')
        changed['mailru_music_enabled']=settings.get('mailru_music_enabled',False)
        if type(settings.get('english_words_enabled',False)) is not bool:raise ValueError('Invalid English speech setting')
        changed['english_words_enabled']=settings.get('english_words_enabled',False)
        if type(settings.get('followup_filter_enabled',True)) is not bool:raise ValueError('Invalid followup filter setting')
        changed['followup_filter_enabled']=settings.get('followup_filter_enabled',True)
        strategy=settings.get('followup_strategy','rules')
        if strategy not in {'rules','semantic-local'}:raise ValueError('Invalid followup strategy')
        changed['followup_strategy']=strategy
        mode=settings.get('foreign_pronunciation','russian')
        if mode not in ('russian','native'):raise ValueError('Invalid foreign pronunciation mode')
        changed['foreign_pronunciation']=mode
        changed['news_source']=settings.get('news_source','tass')
        until=settings.get('local_intent_diagnostics_until',0)
        changed['local_intent_diagnostics_until']=until if type(until) in (int,float) else 0
        changed['allow_cloud'] = settings.get('allow_cloud', False)
        if changed.get('gigachat_scope') != self.config.get('gigachat_scope'):
            self.gigachat_auth = GigaChatAuth(changed.get('gigachat_scope'))
        self.config = changed
        self._settings_mtime = stamp

    def intent_diagnostics_enabled(self):
        until=self.config.get('local_intent_diagnostics_until',0)
        return time.monotonic()<self.intent_diagnostics_deadline or (
            type(until) in (int,float) and time.time()<until<=time.time()+600
        )

    def load_stt_model(self):
        from vosk import Model, SetLogLevel
        SetLogLevel(-1)
        if self.model is None:
            path = ROOT / 'server/models/vosk-model-small-ru-0.22'
            if not path.is_dir():
                raise RuntimeError('Russian Vosk model missing: run tools/bootstrap.py')
            self.model = Model(str(path))
        return self.model

    def await_music_query(self,conversation_id):
        if not conversation_id:return
        if len(self._music_pending)>=8:self._music_pending.pop(next(iter(self._music_pending)))
        self._music_pending[conversation_id]=(time.monotonic()+45,self._dialogue_signature())

    def prepare_music_stt(self):
        if not self.config.get('music_multilingual_stt',False):return False
        from server.music_stt import MusicSTT
        if self.music_stt is None:self.music_stt=MusicSTT()
        self.music_stt.start()
        return True

    def music_query_candidates(self,pcm,original,has_command=False,pending=False,own_music=False):
        yield original
        if own_music or not self.config.get('music_multilingual_stt',False):return
        try:
            if self.music_stt is None:
                from server.music_stt import MusicSTT
                self.music_stt=MusicSTT()
            offset=getattr(self,'_music_title_start',0) if has_command else 0
            clip=pcm[offset:] if offset and len(pcm)-offset>=8000 else pcm
            multilingual=self.music_stt.transcribe(clip)
            candidate=music_query(multilingual,self.config.get('assistant_name',''))
            if candidate is None and (pending or offset):candidate=music_followup_query(multilingual,self.config.get('assistant_name',''))
            if candidate and candidate!=original:yield candidate
        except Exception:
            import logging
            logging.warning('Local music STT unavailable; using Russian recognition')

    def prepare_recipient(self):
        if self.config.get('followup_strategy')=='semantic-local':
            from server.followup_semantic import LocalRecipient
            worker=LocalRecipient()
            try:worker.prepare()
            except (httpx.HTTPError,ValueError,KeyError,TypeError,RuntimeError):
                self.recipient=None
                print('Локальный смысловой слой недоступен; диалог использует резервные правила.',flush=True)
                return False
            self.recipient=worker
            return True
        return False

    def handle_followup(self,text,history,game_active):
        name=self.config.get('assistant_name','')
        if not should_handle(text,history,name,game_active):return False
        from server.followup import words,without_name,COMMAND,QUESTION
        tokens=words(text)
        if without_name(tokens,name)!=tokens:return True
        while tokens and tokens[0] in {'а','и','ну'}:tokens=tokens[1:]
        # Явный вопрос принимается и на новой теме. Семантическая близость
        # к слову «колонка» сама по себе не должна запрещать вопрос о колонках.
        if tokens and tokens[0] in QUESTION:return True
        if tokens and tokens[0]=='ты' and set(tokens[1:4])&{'умеешь','можешь','сможешь','знаешь'}:return True
        # Явные команды и ход начатой игры не задерживаем семантическим запросом.
        if tokens and tokens[0] in COMMAND:return True
        if game_active and len(tokens)<=3:return True
        if self.config.get('followup_strategy')=='semantic-local':
            if self.recipient is None:return True
            try:return self.recipient.classify(text,history,name,game_active)!='human'
            except (httpx.HTTPError,ValueError,KeyError,TypeError,RuntimeError):
                # Отказ локального дополнительного слоя не ломает разговор.
                # Не логировать текст и не отправлять его запасному облачному фильтру.
                return True
        return True

    def warmup(self):
        """Preload only local models; never warm cloud providers or diagnostic modes."""
        if self.audio_mode != 'voice' or self.config.get('provider', 'ollama') != 'ollama':
            return False
        endpoint = self.config.get('ollama_url', 'http://127.0.0.1:11434').rstrip('/')
        if endpoint not in {'http://127.0.0.1:11434', 'http://localhost:11434'}:
            raise ValueError('Warmup requires local Ollama')
        if self.config.get('model', '').endswith(':cloud'):
            raise ValueError('Cloud model warmup is disabled')
        self.load_stt_model()
        with httpx.Client(timeout=120, trust_env=False) as client:
            response = client.post(endpoint+'/api/generate', json={
                'model': self.config.get('model', 'qwen2.5:1.5b'),
                'stream': False, 'keep_alive': '30m', 'options': {'num_ctx': 2048}})
            response.raise_for_status()
        return True

    def stt(self, pcm):
        from vosk import KaldiRecognizer
        recognizer = KaldiRecognizer(self.load_stt_model(), 16000)
        recognizer.SetWords(True)
        parts=[];timed=[];self._music_title_start=0
        for start in range(0,len(pcm),8000):
            if recognizer.AcceptWaveform(pcm[start:start+8000]):
                result=json.loads(recognizer.Result());parts.append(result.get('text',''));timed.extend(result.get('result',[]))
        result=json.loads(recognizer.FinalResult());parts.append(result.get('text',''));timed.extend(result.get('result',[]))
        self._volume_start=next((max(0,int((w['start']-.04)*16000)*2) for w in reversed(timed)
                                 if w.get('word') in {'громкость','громкости','звук'} and 'start' in w),None)
        for word in timed[:5]:
            if word.get('word') in {'песню','трек','композицию','музыку'}:
                self._music_title_start=max(0,int((word.get('end',0)-.05)*16000)*2)
        return ' '.join(p for p in parts if p).strip()

    def model_messages(self, text):
        signature=self._dialogue_signature()
        prompt=system_prompt(self.config)
        starting=starts_game(text,self.config.get('assistant_name',''))
        playing=self.conversations.followup_game(self._conversation_id,signature) or starting
        if playing:
            prompt+=('\nТЕКУЩИЙ РЕЖИМ: ИГРА В ГОРОДА. Партия продолжается, это не справочник городов. '
                     'Пользователь называет город как свой ход. Даже одно название, например «Киев», '
                     'означает ход игры, а не просьбу рассказать об этом городе. '
                     'Учитывай историю ходов. Проверь допустимость хода по согласованным правилам '
                     'и сам назови следующий неповторяющийся город с нужной буквы. '
                     'Речь может быть распознана в косвенном падеже: сначала восстанови название '
                     'города в именительном падеже (Калининграда → Калининград, Москвы → Москва). '
                     'Последнюю букву определяй по восстановленному названию, а не по окончанию падежа. '
                     'Если название неоднозначно, коротко уточни город. '
                     'Для своего хода возьми последнюю значимую букву именно последнего города '
                     'пользователя: конечные ь, ъ, ы пропускай. Не бери букву из своего предыдущего ответа. '
                     'Перед ответом проверь, что первая буква выбранного тобой города совпадает с этой '
                     'буквой и этот город ещё не называли в партии. Эту проверку вслух не описывай. '
                     'Обычный ответ — только название твоего города. Если ход неверный или уже был, '
                     'коротко поясни ошибку и попроси другой ход, не уходи в рассказ о городе. '
                     'Повторное обращение по имени внутри активного диалога не меняет режим. '
                     'После окончания голосового сеанса сервер сбрасывает партию. '
                     'Заканчивай партию по любой просьбе остановиться: «хватит», «всё», «прекрати», '
                     '«остановись», «не хочу больше играть», «больше не надо» и аналогичным командам. '
                     'Если пользователь предлагает начать новую партию, начни её заново.')
        else:
            prompt+=('\nТЕКУЩИЙ РЕЖИМ: ОБЫЧНЫЙ РАЗГОВОР. Игра не запущена. '
                     'Начинать игру можно только по явной просьбе пользователя играть. '
                     'Отдельное слово, имя помощника или название города не является ходом '
                     'и не начинает игру. Отвечай по смыслу вопроса, при неясности уточни.')
        model_text=text
        if playing and not starting:
            model_text=('Продолжаем нашу текущую игру в города. Реплика игрока в этой партии: «'
                        +text+'». Ответь игровым ходом или кратким замечанием по правилам текущей партии.')
            letter=game_move_letter(text,self.config.get('assistant_name',''))
            canonical=game_city_name(text,self.config.get('assistant_name',''))
            if canonical:model_text+=' Название города игрока в именительном падеже: «'+canonical+'».'
            if letter:
                model_text+=(' Если ход игрока допустим, твой следующий город должен начинаться '
                             'с буквы «'+letter+'». Назови только этот город. Проверь первую букву перед ответом.')
        return ([{'role':'system','content':prompt}]
                + self.conversations.messages(self._conversation_id,signature)
                + [{'role':'user','content':model_text}])

    def llm(self, text):
        self.last_stage='llm'
        provider = self.config.get('provider', 'ollama')
        if provider in {'gigachat', 'yandex', 'openai', 'mistral'} and self.config.get('allow_cloud') is not True:
            raise RuntimeError('Передача текста облачному провайдеру не разрешена в настройках')
        messages = self.model_messages(text)
        # trust_env=False avoids proxy settings. TLS verification stays enabled.
        verify = True
        if provider == 'gigachat':
            # Trust this CA only for the explicitly selected GigaChat client.
            # Do not modify Windows, certifi, the ESP32 certificate, or other providers.
            ca_file = Path(os.environ.get('GIGACHAT_CA_FILE', str(ROOT/'server/certificates/russian_trusted_root_ca.pem')))
            verify = ssl.create_default_context()
            verify.load_verify_locations(cafile=str(ca_file))
        with httpx.Client(timeout=120, trust_env=False, verify=verify) as client:
            if provider == 'ollama':
                endpoint = self.config.get('ollama_url', 'http://127.0.0.1:11434').rstrip('/')
                model = self.config.get('model', 'qwen2.5:1.5b')
                # One reconnect for the known local model; never retry paid/cloud calls.
                attempts = 2 if endpoint in {'http://127.0.0.1:11434', 'http://localhost:11434'} and model == 'qwen2.5:1.5b' else 1
                for attempt in range(attempts):
                    try:
                        r = client.post(endpoint + '/api/chat', json={
                            'model': model, 'messages': messages,
                            'stream': False, 'keep_alive': '30m', 'options': {'temperature': 0.3, 'num_predict': 120, 'num_ctx': 2048}})
                        break
                    except (httpx.ReadError, httpx.ConnectError, httpx.RemoteProtocolError):
                        if attempt + 1 == attempts:
                            raise
                r.raise_for_status()
                answer = r.json()['message']['content']
            elif provider == 'yandex':
                # Opt-in only: this sends recognized text to Yandex, not the recording.
                key = get_secret('YANDEX_API_KEY')
                if not key:raise RuntimeError('Не настроен личный API-ключ Яндекса')
                folder = self.config.get('yandex_folder_id') or os.environ.get('YANDEX_FOLDER_ID')
                if not isinstance(folder,str) or not re.fullmatch(r'[A-Za-z0-9_-]{1,128}',folder):
                    raise RuntimeError('Не настроен каталог Yandex AI Studio')
                model=self.config.get('model','yandexgpt-lite')
                if not isinstance(model,str) or not re.fullmatch(r'[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)?',model):
                    raise ValueError('Некорректная модель Яндекса')
                r = client.post('https://ai.api.cloud.yandex.net/foundationModels/v1/completion',
                    headers={'Authorization': 'Api-Key ' + key}, json={
                        'modelUri': f'gpt://{folder}/{model}' + ('' if '/' in model else '/latest'),
                        'completionOptions': {'stream': False, 'temperature': 0.3, 'maxTokens': '150'},
                        'messages': [{'role': m['role'], 'text': m['content']} for m in messages]})
                r.raise_for_status()
                answer = r.json()['result']['alternatives'][0]['message']['text']
            elif provider in {'openai','mistral'}:
                # Только официальный API. OAuth/планы ChatGPT — отдельная интеграция.
                key=get_secret('OPENAI_API_KEY' if provider=='openai' else 'MISTRAL_API_KEY')
                if not key:raise RuntimeError('Не настроен личный API-ключ выбранного поставщика')
                endpoint=('https://api.openai.com/v1/chat/completions' if provider=='openai'
                          else 'https://api.mistral.ai/v1/chat/completions')
                body={'model':self.config.get('model'),'messages':messages,'stream':False}
                body['max_completion_tokens' if provider=='openai' else 'max_tokens']=300
                r=client.post(endpoint,headers={'Authorization':'Bearer '+key},json=body)
                r.raise_for_status();data=r.json()
                usage=data.get('usage',{})
                self._token_usage={k:usage[k] for k in ('prompt_tokens','completion_tokens','total_tokens')
                                   if type(usage.get(k)) is int and usage[k]>=0}
                answer=data['choices'][0]['message']['content']
                if not isinstance(answer,str):raise RuntimeError('Поставщик не вернул текст ответа')
            elif provider == 'gigachat':
                access_token = self.gigachat_auth.get_token(client)
                r = client.post('https://api.giga.chat/v1/chat/completions',
                    headers={'Authorization': 'Bearer ' + access_token},
                    json={'model': self.config.get('model', 'GigaChat'), 'messages': messages,
                          'stream': False, 'max_tokens': 300, 'temperature': 0.2})
                r.raise_for_status()
                data=r.json()
                # Technical provider status only; never log user/model content.
                reason=data.get('choices',[{}])[0].get('finish_reason')
                reason=reason if reason in {'stop','length','blacklist','content_filter','function_call'} else 'other'
                import logging
                logging.getLogger('uvicorn.error').info('GigaChat completion finish_reason=%s',reason)
                usage=data.get('usage',{})
                self._token_usage={key:usage[key] for key in ('prompt_tokens','completion_tokens','total_tokens')
                                   if type(usage.get(key)) is int and usage[key]>=0}
                if reason in {'blacklist','content_filter'}:
                    raise ModelResponseBlocked('Provider declined response')
                answer = data['choices'][0]['message']['content']
            else:
                raise RuntimeError('Unknown provider')
        answer = answer.strip()[:900]
        if not answer:
            raise RuntimeError('Empty model answer')
        return answer

    def tts(self, text):
        if self.config.get('foreign_pronunciation','russian')=='native':
            return self._tts_native_english(text)
        self.last_stage='tts'
        settings=preferences(self.config)
        speaker=VOICES[settings['voice']][1]
        prepared=speech_chunks(for_speech(text,russian_foreign_words=True))
        if speaker is None:
            pcm=b''.join(self.tts_worker.synthesize(part) for part in prepared)
        else:
            if self.neural_worker is None:
                executable=Path(os.environ.get('ECUMOTORS_TTS_PYTHON',str(ROOT/'.tts-venv'/('Scripts/python.exe' if os.name=='nt' else 'bin/python'))))
                if not executable.is_file():raise RuntimeError('Не установлен локальный нейросинтезатор')
                self.neural_worker=WindowsTTS(timeout=90,command=[str(executable),'-X','utf8',str(ROOT/'server/neural_tts_worker.py')])
            pcm=b''.join(self.neural_worker.synthesize(part,speaker=speaker,rate=settings['voice_rate']) for part in prepared)
        return apply_volume(pcm,settings['volume_percent'])

    def _tts_native_english(self, text):
        self.last_stage='tts'
        settings=preferences(self.config)
        speaker=VOICES[settings['voice']][1]
        use_english=(os.name=='nt')
        prepared=for_speech(text,preserve_english_words=use_english)
        segments=speech_segments(prepared) if use_english else [('ru',prepared)]
        if speaker is not None and self.neural_worker is None:
            executable=Path(os.environ.get('ECUMOTORS_TTS_PYTHON',str(ROOT/'.tts-venv'/('Scripts/python.exe' if os.name=='nt' else 'bin/python'))))
            if not executable.is_file():raise RuntimeError('Не установлен локальный нейросинтезатор')
            self.neural_worker=WindowsTTS(timeout=90,command=[str(executable),'-X','utf8',str(ROOT/'server/neural_tts_worker.py')])
        audio=[]
        for language,segment in segments:
            for part in speech_chunks(segment):
                if language=='en':
                    try:
                        piece=self.tts_worker.synthesize(part,language='en')
                    except (RuntimeError,OSError,TimeoutError):
                        # Keep the dialogue usable when the optional English voice is missing.
                        import logging
                        logging.warning('English voice unavailable; using Russian spelling fallback')
                        fallback=speech_chunks(for_speech(part))
                        piece=b''.join(self.tts_worker.synthesize(value) if speaker is None else
                                       self.neural_worker.synthesize(value,speaker=speaker,rate=settings['voice_rate'])
                                       for value in fallback)
                elif speaker is None:
                    piece=self.tts_worker.synthesize(part)
                else:
                    piece=self.neural_worker.synthesize(part,speaker=speaker,rate=settings['voice_rate'])
                audio.append(piece)
        pcm=b''.join(audio)
        return apply_volume(pcm,settings['volume_percent'])

    def _dialogue_signature(self):
        return tuple(self.config.get(key) for key in ('provider','model','assistant_name','assistant_style','voice'))

    def run(self, pcm, conversation_id=None, capabilities=(), input_mode='addressed', music_context=False, wake_prefix=b'', speech_context=False, radio_context=False):
        if type(music_context) is not bool:raise ValueError('Invalid music context')
        self._music_context=music_context
        if input_mode not in {'addressed','followup'}:raise ValueError('Invalid input mode')
        self._conversation_id = conversation_id
        self._input_mode = input_mode
        self._capabilities=set(capabilities)
        try:
            return self._run(pcm,wake_prefix,speech_context,radio_context)
        finally:
            if self._diagnostic_text is not None and self.intent_diagnostics_enabled():
                self.last_intent_diagnostic={'text':self._diagnostic_text,'input_mode':self._input_mode,
                    'music_pending':self._conversation_id in self._music_pending,
                    'music_choice':self._conversation_id in self._music_choices,
                    'pending_before':getattr(self,'_diagnostic_pending_before',False),
                    'choice_before':getattr(self,'_diagnostic_choice_before',False),
                    'contexts_before':getattr(self,'_diagnostic_contexts_before',0),
                    'route':self.last_metrics.get('route'),'at':time.monotonic(),
                    'attempt':self._diagnostic_attempt}
            else:self.last_intent_diagnostic=None
            self._diagnostic_text=None
            self._conversation_id = None
            self._input_mode = 'addressed'
            self._capabilities=set()
            self._music_title_start=0
            self._music_context=False

    def _run(self, pcm, wake_prefix=b'', speech_context=False, radio_context=False):
        self.last_stage='settings'
        self.refresh_settings()
        self.last_metrics = {}
        self._token_usage = {}
        if self.audio_mode == 'echo':
            return pcm
        if self.audio_mode == 'tone':
            # Fixed 440 Hz / 1 second, modest amplitude and 20 ms fade at both ends.
            # Device applies its existing additional 1/3 volume factor.
            samples = []
            for i in range(16000):
                fade = min(1.0, i / 320, (15999 - i) / 320)
                samples.append(round(8000 * fade * math.sin(2 * math.pi * 440 * i / 16000)))
            return struct.pack('<16000h', *samples)
        started = time.perf_counter()
        self.last_stage='stt'
        text = ''
        volume_pcm=pcm
        if wake_prefix:
            name=self.config.get('assistant_name','')
            self._volume_start=None
            combined=self.stt(wake_prefix+pcm)
            match=next(reversed(list(re.finditer(r'\b'+re.escape(name)+r'\b',combined,flags=re.IGNORECASE))),None) if name else None
            if match:
                text=combined[match.end():].lstrip(' ,.!?:;—-')
                if text and self._volume_start is not None and re.match(r'^(?:громкость|громкости|звук)\b',text,re.I):
                    volume_pcm=(wake_prefix+pcm)[self._volume_start:]
        if not text:
            text = self.stt(pcm)
        self._diagnostic_text=text if self.intent_diagnostics_enabled() else None
        if self._diagnostic_text is not None:
            self._diagnostic_attempt=time.monotonic()
            if self._diagnostic_attempt<self.intent_diagnostics_deadline:
                self.last_intent_diagnostic={'text':text,'input_mode':self._input_mode,
                    'attempt':self._diagnostic_attempt,'at':self._diagnostic_attempt}
        if wake_prefix and (not text or text.strip(' ,.!?').casefold()==name.casefold()):
            reply=self.tts('Слушаю.')
            self.last_metrics={'route':'wake_prompt','provider':'local','model':'stt',
                               'input_ms':round(len(pcm)/32),'response_bytes':len(reply),
                               'total_ms':round((time.perf_counter()-started)*1000)}
            return reply
        if starts_game(text,self.config.get('assistant_name','')):
            self.conversations.clear(self._conversation_id)
        game_active=self.conversations.followup_game(self._conversation_id,self._dialogue_signature())
        if text and (silent_stop_requested(text,self.config.get('assistant_name','')) or
                     (game_active and game_stop_requested(text,self.config.get('assistant_name','')))):
            self.conversations.clear(self._conversation_id)
            self._music_pending.pop(self._conversation_id,None);self._music_choices.pop(self._conversation_id,None)
            self.last_metrics={'route':'silent_stop','provider':'local','model':'control','total_ms':round((time.perf_counter()-started)*1000)}
            return SilentStopRequest()
        assistant_name=self.config.get('assistant_name','')
        radio_step=radio_step_requested(text,assistant_name,allow_short=radio_context) if text else None
        if radio_step is not None:
            self.last_metrics={'route':'radio_step','provider':'local','model':'radio',
                               'total_ms':round((time.perf_counter()-started)*1000)}
            return RadioStepRequest(radio_step)
        if text and music_restart_requested(text,assistant_name):
            self.last_metrics={'route':'music_restart','provider':'local','model':'music',
                               'total_ms':round((time.perf_counter()-started)*1000)}
            return MusicRestartRequest()
        if text and speech_resume_requested(text,assistant_name,allow_short=speech_context):
            self.last_metrics={'route':'speech_resume','provider':'local','model':'speech',
                               'total_ms':round((time.perf_counter()-started)*1000)}
            return SpeechResumeRequest()
        if text and radio_resume_requested(text,assistant_name,allow_short=radio_context):
            self.last_metrics={'route':'radio_resume','provider':'local','model':'radio',
                               'total_ms':round((time.perf_counter()-started)*1000)}
            return RadioResumeRequest()
        if text and radio_stop_requested(text,assistant_name):
            self._music_pending.pop(self._conversation_id,None);self._music_choices.pop(self._conversation_id,None)
            self.last_metrics={'route':'radio_stop','provider':'local','model':'radio','input_ms':round(len(pcm)/32),'stt_ms':round((time.perf_counter()-started)*1000),'total_ms':round((time.perf_counter()-started)*1000)}
            return RadioStopRequest('Музыка выключена.' if re.search(r'музык|песн|трек',text,flags=re.IGNORECASE) else 'Радио выключено.')
        explicit_music=music_query(text,assistant_name) if text else None
        station=requested_station(text,assistant_name) if text else None
        music_step=music_step_requested(text,assistant_name) if text else None
        resume_music=music_resume_requested(text,assistant_name,allow_short=self._music_context and self._input_mode=='addressed') if text else False
        home_command=requested_home(text,assistant_name) if text and station is None and explicit_music is None and music_step is None and not resume_music else None
        if game_active and (explicit_music is not None or station is not None or music_step is not None or resume_music or home_command):
            self.conversations.clear(self._conversation_id)
        if home_command:
            name=home_normalized(self.config.get('assistant_name',''))
            addressed=self._input_mode!='followup' or bool(name and home_normalized(text).startswith(name+' '))
            try:home_answer=self.home.handle(home_command,addressed=addressed)
            except TuyaError as exc:home_answer=str(exc)
            if home_answer is not None:
                self._music_pending.pop(self._conversation_id,None);self._music_choices.pop(self._conversation_id,None)
                result=self.tts(home_answer)
                self.last_metrics={'route':'smart_home','provider':'tuya','model':'explicit-control',
                    'total_ms':round((time.perf_counter()-started)*1000),'response_bytes':len(result)}
                return result
        volume_rechecked=None
        # Неясную короткую команду плеера проверяем отдельно от свободной речи.
        pending_value=self._music_pending.get(self._conversation_id)
        pending_controls=bool(pending_value and pending_value[0]>time.monotonic() and pending_value[1]==self._dialogue_signature())
        ambiguous_control=unclear_volume_command(text,self.config.get('assistant_name','')) if text else False
        known_volume=requested_volume(text,self.config.get('volume_percent',100),self.config.get('assistant_name','')) if text else None
        explicit_level=bool(re.fullmatch(r'(?:громкость|громкости|звук)(?: на)?(?: (?:пять|десят|пятьдесят|процент(?:ов|а)?)){0,3}',text.casefold()))
        if ambiguous_control and known_volume is None and (self._music_context or pending_controls or explicit_level):
            from server.volume import recheck_volume
            volume_rechecked=recheck_volume(volume_pcm,self.load_stt_model(),self.config.get('volume_percent',100))
        stt_done = time.perf_counter()
        signature=self._dialogue_signature()
        active_game=self.conversations.followup_game(self._conversation_id,signature)
        now=time.monotonic()
        self._music_pending={k:v for k,v in self._music_pending.items() if v[0]>now and v[1]==signature}
        self._music_choices={k:v for k,v in self._music_choices.items() if v[0]>now and v[1]==signature}
        self._diagnostic_pending_before=self._conversation_id in self._music_pending
        self._diagnostic_choice_before=self._conversation_id in self._music_choices
        self._diagnostic_contexts_before=len(self._music_pending)
        choices=self._music_choices.get(self._conversation_id)
        if choices and text:
            reply=music_choice_reply(text,len(choices[2]),self.config.get('assistant_name',''))
            self._music_choices.pop(self._conversation_id,None)
            if reply is not None:
                self._music_choices.pop(self._conversation_id,None);self._music_pending.pop(self._conversation_id,None)
                if reply=='cancel':
                    self.last_metrics={'route':'music_cancelled','provider':'local','model':'music','total_ms':round((time.perf_counter()-started)*1000)}
                    return IgnoredFollowup('music_cancelled')
                try:
                    catalog=MailruMusic(cache_ttl=300)
                    track=catalog.confirm(choices[2][reply].id)
                    self.last_metrics={'route':'mailru_music','provider':'local','model':'mailru','total_ms':round((time.perf_counter()-started)*1000)}
                    return MusicRequest(track,catalog=catalog)
                except MusicProviderError:
                    self.last_metrics={'route':'music_unavailable','provider':'local','model':'music','total_ms':round((time.perf_counter()-started)*1000)}
                    return self.tts('Эта запись сейчас недоступна в твоём списке. Назови другую песню?')

        pending=(self._conversation_id in self._music_pending)
        continued_music=music_followup_query(text,self.config.get('assistant_name','')) if pending and text and explicit_music is None else None
        if pending:self._music_pending.pop(self._conversation_id,None)
        selected_music=explicit_music if explicit_music is not None else continued_music
        own_music=explicit_music=='' and personal_music_requested(text,assistant_name)
        pause_music=music_pause_requested(text,self.config.get('assistant_name','')) if text else False
        volume=requested_volume(text,self.config.get('volume_percent',100),self.config.get('assistant_name','')) if text else None
        if volume_rechecked is not None:volume=volume_rechecked
        unclear_control=bool(text and (self._music_context or pending) and volume is None and ambiguous_control)
        if self._input_mode=='followup' and not unclear_control and selected_music is None and volume is None and not resume_music and not pause_music and music_step is None and self.config.get('followup_filter_enabled',True) is True:
            history=self.conversations.messages(self._conversation_id,signature)
            if not self.handle_followup(text,history,active_game):
                # Окончание голосового сеанса и партии обрабатывает HTTP-слой.
                self.last_metrics={'route':'followup_ignored','provider':'local','model':'address-filter',
                    'input_ms':round(len(pcm)/32),'stt_ms':round((stt_done-started)*1000),
                    'answer_ms':0,'tts_ms':0,'total_ms':round((stt_done-started)*1000),'response_bytes':0,
                    'prompt_tokens':0,'completion_tokens':0,'total_tokens':0}
                return IgnoredFollowup('not_clearly_addressed')
        self.last_stage='routing'
        game=None
        if volume is not None:
            if self.settings_path:
                settings=json.loads(self.settings_path.read_text(encoding='utf-8'))
                settings['volume_percent']=volume
                temp=self.settings_path.with_name(self.settings_path.name+'.volume.tmp')
                temp.write_text(json.dumps(settings,ensure_ascii=False,indent=2),encoding='utf-8')
                temp.replace(self.settings_path)
            self.config['volume_percent']=volume
            self.last_metrics={'route':'volume','provider':'local','model':'volume','total_ms':round((time.perf_counter()-started)*1000)}
            return VolumeRequest(volume)
        if unclear_control:
            self.last_metrics={'route':'music_control_clarification','provider':'local','model':'music','total_ms':round((time.perf_counter()-started)*1000)}
            return MusicControlClarification()
        news=requested_news(text,self.config.get('assistant_name','')) if text else None
        weather_request=requested_weather(text,assistant_name) if text else None
        if requested_time(text,assistant_name):
            route='local_clock'
            answer=current_time()
        elif station is not None:
            if station is False:
                route='radio_search'
                if 'media-v1' not in self._capabilities:answer='Для радио нужна прошивка с поддержкой воспроизведения.'
                else:
                    from server.radio_directory import RadioDirectory,RadioLookupError
                    from server.radio import station_query
                    try:found=RadioDirectory().find(station_query(text,self.config.get('assistant_name','')))
                    except RadioLookupError as exc:answer=str(exc)
                    else:
                        self.last_metrics={'route':'radio_directory','provider':'local','model':'radio','total_ms':round((time.perf_counter()-started)*1000)}
                        return RadioRequest(found)
            elif 'media-v1' not in self._capabilities:
                route='media_unsupported';answer='Радиоплеер подготовлен, но на этой прошивке ещё не включён. Для радио нужно обновить прошивку колонки.'
            else:
                self.last_metrics={'route':'radio','provider':'local','model':'radio','input_ms':round(len(pcm)/32),
                    'stt_ms':round((stt_done-started)*1000),'answer_ms':0,'tts_ms':0,'total_ms':round((time.perf_counter()-started)*1000),
                    'response_bytes':0,'prompt_tokens':0,'completion_tokens':0,'total_tokens':0}
                return RadioRequest(station)
        elif music_step is not None:
            self.last_metrics={'route':'music_step','provider':'local','model':'music','total_ms':round((time.perf_counter()-started)*1000)}
            return MusicStepRequest(music_step)
        elif pause_music:
            self.last_metrics={'route':'music_pause','provider':'local','model':'music','total_ms':round((time.perf_counter()-started)*1000)}
            return MusicPauseRequest()
        elif resume_music:
            self.last_metrics={'route':'music_resume','provider':'local','model':'music','total_ms':round((time.perf_counter()-started)*1000)}
            return MusicResumeRequest()
        elif text and music_save_requested(text,self.config.get('assistant_name','')):
            route='music_save_unavailable'
            answer='Добавление песен в Mail.ru голосом пока не подключено. Добавь песню в свою музыку на сайте Мой Мир.'
        elif selected_music=='' and not own_music:
            route='music_selection'
            if self._conversation_id:self._music_pending[self._conversation_id]=(time.monotonic()+45,signature)
            answer='Какую песню включить? Назови название и исполнителя?'
        elif selected_music is not None:
            route='music_unavailable'
            if self.config.get('mailru_music_enabled',False) and 'media-v1' in self._capabilities:
                try:
                    client=MailruMusic(cache_ttl=300);track=None;last_error=None;clarification=None
                    for query in self.music_query_candidates(pcm,selected_music,explicit_music is not None,pending,own_music):
                        try:track=client.choose(query);break
                        except MusicClarification as exc:
                            clarification=exc;break
                        except MusicNotFound as exc:last_error=exc
                    if track is None:raise clarification or last_error or MusicNotFound('Нет совпадения')
                    self.last_metrics={'route':'mailru_music','provider':'local','model':'mailru',
                        'input_ms':round(len(pcm)/32),'stt_ms':round((stt_done-started)*1000),
                        'total_ms':round((time.perf_counter()-started)*1000),'response_bytes':0,
                        'prompt_tokens':0,'completion_tokens':0,'total_tokens':0}
                    return MusicRequest(track,autoplay=own_music,catalog=client)
                except MusicClarification as exc:
                    route='music_clarification'
                    if self._conversation_id:
                        if len(self._music_choices)>=8:self._music_choices.pop(next(iter(self._music_choices)))
                        self._music_choices[self._conversation_id]=(time.monotonic()+45,signature,exc.candidates)
                        self._music_pending[self._conversation_id]=(time.monotonic()+45,signature)
                    if len(exc.candidates)==1:
                        t=exc.candidates[0]
                        answer=f'В твоём списке есть {t.title}, исполнитель {t.artist}. Эту песню включить?'
                    else:
                        names='; '.join(f'{i+1}: {t.title}, {t.artist}' for i,t in enumerate(exc.candidates))
                        answer=f'В твоём списке есть несколько вариантов: {names}. Какой включить?'
                except MusicNotFound:
                    if own_music:
                        route='music_collection_empty'
                        answer='В твоей коллекции Mail.ru сейчас нет доступных песен.'
                    else:
                        route='music_not_found'
                        if self._conversation_id:
                            if len(self._music_pending)>=8:self._music_pending.pop(next(iter(self._music_pending)))
                            self._music_pending[self._conversation_id]=(time.monotonic()+45,signature)
                        answer='Не нашла эту песню среди доступных записей в твоей коллекции Mail.ru. Назови песню и исполнителя?'
                except MusicAuthorizationError:
                    route='music_authorization_unavailable'
                    answer='Не удалось обновить подключение Mail.ru. Нужно повторно подключить аккаунт в настройках.'
                except Exception:
                    route='music_provider_unavailable'
                    answer='Сейчас не удалось получить музыку от Mail.ru. Попробуй немного позже.'
            else:
                answer='Подключение музыки пока не включено для этого устройства.'
        elif weather_request is not None:
            route='weather'
            answer=self.weather.spoken(weather_request)
        elif (text and self._conversation_id and
              self.conversations.last_route(self._conversation_id,self._dialogue_signature())=='news' and
              re.fullmatch(r'(?:расскажи )?подробнее[.!?]?',text.strip(),flags=re.IGNORECASE)):
            route='news_limitation'
            answer='Я получила только заголовки из новостной ленты. Подробности нужно проверить в полной публикации источника, я не буду их придумывать.'
        elif news is not None:
            route='news'
            try:
                source=self.config.get('news_source','tass')
                if self.news_feed is None or self.news_feed.source_id!=source:self.news_feed=NewsFeed(source)
                answer=self.news_feed.spoken_summary(news.topic)
            except Exception:
                route='news_unavailable'
                answer='Сейчас не удалось получить свежие новости из выбранного источника. Я не буду заменять их предположениями.'
        elif (self.config.get('legacy_local_answers',False) and text and self._conversation_id and
              self.conversations.last_route(self._conversation_id,self._dialogue_signature()) in {'calculator','calculator_repeat'} and
              re.fullmatch(r'(?:а )?(?:какой (?:же )?результат|какой ответ|сколько получилось|повтори(?: результат| ответ)?)[.!?]?',text.strip(),flags=re.IGNORECASE)):
            answer=self.conversations.messages(self._conversation_id,self._dialogue_signature())[-1]['content']
            route='calculator_repeat'
        elif text and self._conversation_id and end_requested(text, self.config.get('assistant_name','')):
            self.conversations.clear(self._conversation_id)
            route = 'conversation_end'
            answer = 'Хорошо, закончим. До следующего обращения.'
        elif text:
            route='llm'
            if self.config.get('legacy_local_answers',False):
                # Archived behavior for reproducing old tests/rollback only.
                from server.calculator import calculate
                from server.cities import respond as city_turn
                if self._conversation_id:
                    game=city_turn(text,self.conversations.game_state(self._conversation_id,self._dialogue_signature()))
                if game is not None:
                    answer=game[0];route='cities'
                else:
                    answer=calculate(text,self.config.get('assistant_name',''))
                    route='calculator' if answer is not None else 'llm'
            if route=='llm':
                try:answer=self.llm(text)
                except ModelResponseBlocked:
                    route='model_response_blocked'
                    answer=('GigaChat не принял этот ход. Повтори название города.' if active_game
                            else 'GigaChat не смог ответить на этот запрос.')
                if route=='llm' and active_game:
                    # Check a known city returned by the model; never select its replacement locally.
                    chosen=game_city_name(answer,self.config.get('assistant_name',''))
                    move=game_city_name(text,self.config.get('assistant_name',''))
                    if chosen and move:
                        previous={game_city_name(m['content'],self.config.get('assistant_name',''))
                                  for m in self.conversations.messages(self._conversation_id,signature)}
                        letter=game_move_letter(text,self.config.get('assistant_name',''))
                        if chosen[0].upper()!=letter or chosen in previous or chosen==move:
                            route='model_game_invalid'
                            answer='Не получилось подобрать корректный ход. Повтори свой город.'
        else:
            route = 'not_heard'
            answer = 'Я не расслышал вопрос. Попробуйте говорить ближе к микрофону.'
        answer_done = time.perf_counter()
        result = self.tts(answer)
        finished = time.perf_counter()
        if text and route not in {'not_heard','conversation_end','model_response_blocked','model_game_invalid'}:
            self.conversations.append(self._conversation_id,self._dialogue_signature(),text,answer)
            self.conversations.set_followup_game(self._conversation_id,active_game or starts_game(text,self.config.get('assistant_name','')))
            self.conversations.set_last_route(self._conversation_id,route)
            if game is not None:
                self.conversations.set_game_state(self._conversation_id,game[1])
        # Technical timings only: no recognized question, answer, keys, or recording.
        self.last_metrics = {'route': route,
                             'resumable_narration': route == 'llm' and narration_requested(text, assistant_name),
                             'provider': self.config.get('provider', 'ollama') if route == 'llm' else 'local',
                             'model': self.config.get('model') if route == 'llm' else route,
                             'input_ms': round(len(pcm)/32),
                             'stt_ms': round((stt_done-started)*1000),
                             'answer_ms': round((answer_done-stt_done)*1000),
                             'tts_ms': round((finished-answer_done)*1000),
                             'total_ms': round((finished-started)*1000),
                             'response_bytes': len(result),
                             'prompt_tokens': self._token_usage.get('prompt_tokens',0),
                             'completion_tokens': self._token_usage.get('completion_tokens',0),
                             'total_tokens': self._token_usage.get('total_tokens',0)}
        return result

import asyncio
from collections import deque
from contextlib import asynccontextmanager
import json
import logging
import re
from pathlib import Path
import secrets
import time

from fastapi import FastAPI, HTTPException, Request, Response
from starlette.concurrency import run_in_threadpool
from starlette.requests import ClientDisconnect
from starlette.responses import StreamingResponse
from starlette.background import BackgroundTask
from server.pipeline import Pipeline, ROOT
from server.radio import RadioRequest,RadioStopRequest,RadioResumeRequest,RadioSession,playback_resume_position,RadioStepRequest
from server.mailru_music import MusicRequest,MailruSession,MailruMusic
from server.music_playback import MusicPlaylistSession
from server.followup import IgnoredFollowup
from server.conversation import SilentStopRequest,SpeechResumeRequest
from server.volume import VolumeRequest
from server.music import MusicResumeRequest,MusicRestartRequest,MusicPauseRequest,MusicStepRequest,MusicControlClarification,MusicProviderError
from server.assistant_settings import apply_volume
from server.wake_phrase import WakePhrase
from server.speech_playback import PCM_BYTES_PER_SECOND,SpeechBookmark,SpeechPlayback

MAX_AUDIO = 16000 * 2 * 12
UPLOAD_LOG = logging.getLogger('uvicorn.error')


def create_app(config=None, pipeline=None, audio_mode='voice', local_shutdown=None):
    if config is None:
        config = json.loads((ROOT/'server/config.local.json').read_text(encoding='utf-8'))
    if audio_mode not in {'voice', 'echo', 'tone'}:
        raise ValueError('Unknown audio mode')
    config = dict(config, audio_mode=audio_mode)
    expected = config['device_token']
    if len(expected) < 32:
        raise ValueError('Device token must have at least 32 characters')
    pipeline = pipeline or Pipeline(config)
    decoder=[None]
    wake_phrase=WakePhrase()
    speech=SpeechPlayback()
    @asynccontextmanager
    async def lifespan(app):
        yield
        wake_phrase.clear()
        speech.clear()
        if decoder[0]:await run_in_threadpool(decoder[0].close)
    app = FastAPI(lifespan=lifespan,title='ECUMOTORS AI experimental', docs_url=None, redoc_url=None, openapi_url=None)
    lock, recent = asyncio.Lock(), deque()
    active_radio=[None]
    last_music=[None]
    saved_music=None
    saved_radio=None
    suspended_media=None
    active_media_dialogue=None
    last_paused=None
    voice_requests=0
    def game_in_progress(conversation_id):
        return (isinstance(pipeline,Pipeline) and
                pipeline.conversations.followup_game(conversation_id,pipeline._dialogue_signature()))
    def end_game(conversation_id,reason):
        if game_in_progress(conversation_id):
            pipeline.conversations.clear(conversation_id)
            UPLOAD_LOG.info('City game ended reason=%s',reason)
    request_limit=config.get('request_limit_per_minute',60)
    if type(request_limit) is not int or not 1<=request_limit<=60:
        raise ValueError('Invalid request rate limit')

    @app.post('/v1/conversation/end')
    async def conversation_end(request: Request):
        if not secrets.compare_digest(request.headers.get('authorization','').encode(),('Bearer '+expected).encode()):
            raise HTTPException(401,'Unauthorized')
        conversation_id=request.headers.get('x-conversation-id','')
        if not re.fullmatch(r'[a-fA-F0-9]{32}',conversation_id):
            raise HTTPException(400,'Invalid conversation id')
        # Закрытие конкретной партии после незавершённого upload не зависит
        # от того, успел ли ASGI получить событие disconnect до нового запроса.
        async with lock:
            end_game(conversation_id.lower(),'device_end_cue')
        return Response(status_code=204,headers={'Cache-Control':'no-store'})

    @app.get('/health')
    async def health():
        if config.get('public_health_only') is True:
            return {'service':'ECUMOTORS AI','status':'alive'}
        return {'service': 'ECUMOTORS AI', 'status': 'alive', 'server_wake': {'enabled':wake is not None,'chunks':wake.chunks if wake else 0,'detections':wake.detections if wake else 0,'playback_chunks':wake.playback_chunks if wake else 0,'playback_detections':wake.playback_detections if wake else 0,'diagnostics':wake.diagnostics if wake else {},'decode_queue':dict(decoder[0].metrics) if decoder[0] else None},
                'voice_busy':lock.locked(),'voice_requests':voice_requests}

    def require_local_client(request):
        if (not request.client or request.client.host not in {'127.0.0.1','::1'}
            or not secrets.compare_digest(request.headers.get('authorization','').encode(),('Bearer '+expected).encode())):
            raise HTTPException(404)

    def take_intent_diagnostic():
        value=getattr(pipeline,'last_intent_diagnostic',None)
        pipeline.last_intent_diagnostic=None
        if not value or time.monotonic()-value['at']>90:return {}
        return {key:item for key,item in value.items() if key!='at'}

    @app.get('/local/intent-diagnostic')
    async def intent_diagnostic(request: Request, response: Response):
        require_local_client(request)
        if not isinstance(pipeline,Pipeline) or not pipeline.intent_diagnostics_enabled():
            raise HTTPException(404)
        response.headers['Cache-Control']='no-store'
        return take_intent_diagnostic()

    if local_shutdown is not None:
        def expire_intent(deadline):
            if pipeline.intent_diagnostics_deadline==deadline:
                pipeline.last_intent_diagnostic=None

        @app.post('/local/intent-diagnostic')
        async def watch_intent(request: Request, response: Response):
            require_local_client(request)
            # Only a viewer on this PC can request text, briefly and in RAM.
            if time.monotonic()>=pipeline.intent_diagnostics_deadline:
                pipeline.last_intent_diagnostic=None
            pipeline.intent_diagnostics_deadline=time.monotonic()+3
            asyncio.get_running_loop().call_later(3,expire_intent,pipeline.intent_diagnostics_deadline)
            response.headers['Cache-Control']='no-store'
            return take_intent_diagnostic()

        @app.post('/local/shutdown')
        async def shutdown(request: Request):
            require_local_client(request)
            return Response(status_code=204,background=BackgroundTask(local_shutdown))

    # Enabled only by an explicit local-server launch option. No cloud path here.
    wake = None
    wake_lock, wake_recent = asyncio.Lock(), deque()
    if config.get('server_wake_name'):
        from server.server_wake import ServerWake
        wake = ServerWake(pipeline.load_stt_model, config['server_wake_name'])
    app.state.server_wake = wake
    # Keep HTTP audio ingestion independent of Vosk latency on clean installs too.
    # An explicit False retains the synchronous diagnostic/rollback path.
    if wake is not None and config.get('wake_async_decode', True) is True:
        from server.wake_queue import WakeDecodeQueue
        decoder[0]=WakeDecodeQueue(wake)
    app.state.wake_decoder=decoder[0]

    def music_position(session):
        if not hasattr(session,'track'):
            return None
        point=getattr(session,'interrupted_at',0) or getattr(session,'closed_at',0) or time.monotonic()
        position=playback_resume_position(session,point)
        if position is not None:
            return MusicRequest(session.track,position,autoplay=isinstance(session,MusicPlaylistSession),catalog=getattr(session,'catalog',None))

    def prepare_music(music):
        if music.autoplay or getattr(pipeline,'config',config).get('music_autoplay_enabled',False) is True:
            session=MusicPlaylistSession(music.track,music.start_seconds,catalog=music.catalog or MailruMusic(cache_ttl=300),session_factory=MailruSession)
        else:
            session=MailruSession(music.track,start_seconds=music.start_seconds) if music.start_seconds else MailruSession(music.track)
            session.catalog=music.catalog
        try:
            return session.prepare()
        except Exception:
            session.close()
            raise

    def radio_position(session):
        if not hasattr(session,'station') or hasattr(session,'track'):
            return None
        point=getattr(session,'interrupted_at',0) or getattr(session,'closed_at',0) or time.monotonic()
        if playback_resume_position(session,point) is not None:
            return RadioRequest(session.station)

    def prepare_radio(radio):
        if radio.step:
            from itertools import islice
            from server.radio_directory import adjacent_stations
            for station in islice(adjacent_stations(radio.station,radio.step),3):
                try:
                    return prepare_radio(RadioRequest(station))
                except Exception:
                    UPLOAD_LOG.info('Radio step skipped unavailable stream')
            raise RuntimeError('No adjacent station available')
        if not radio.station.id.startswith('browser:'):
            return RadioSession(radio.station).prepare()
        from server.radio_directory import alternatives
        for candidate in alternatives(radio.station):
            session=RadioSession(candidate)
            try:
                return session.prepare()
            except Exception:
                session.close()
        raise RuntimeError('All station streams unavailable')

    def media_response(session,headers,prefix=b'',*,resume_capable=False):
        headers.update({'X-Audio-Mode':'media','X-Conversation-State':'closed'})
        if hasattr(session,'track'):
            headers['X-Media-Kind']='music'
        elif resume_capable:
            headers['X-Music-Pending']='yes'

        def media_blocks():
            levels=[]
            try:
                # TTS уже учитывает громкость; повторно ослаблять подтверждение нельзя.
                for offset in range(0,len(prefix),1024):
                    piece=prefix[offset:offset+1024]
                    yield piece
                    time.sleep(len(piece)/32000)
                for block in session.pcm():
                    percent=getattr(pipeline,'config',config).get('volume_percent',100)
                    if not levels or percent!=levels[-1]:levels.append(percent)
                    yield apply_volume(block,percent)
            finally:
                session.close()
                UPLOAD_LOG.info('Media buffer waits=%s max_wait_ms=%s pcm_bytes=%s gain_changes=%s gain_first=%s gain_last=%s',
                    getattr(session,'buffer_waits',0),getattr(session,'maximum_wait_ms',0),getattr(session,'played_bytes',0),max(0,len(levels)-1),levels[0] if levels else None,levels[-1] if levels else None)

        return StreamingResponse(media_blocks(),media_type='application/octet-stream',headers=headers,
                                 background=BackgroundTask(session.close))

    def speech_response(bookmark,headers,dialogue,*,track=False):
        reply=speech.start(bookmark,dialogue) if track else None
        if reply is not None:
            headers['X-Playback-Id']=reply.identity
            # The deployed C3 already uses this header to request resumed audio after the cue.
            headers['X-Music-Pending']='yes'

        async def blocks():
            if reply is not None:
                reply.started=time.monotonic()
            for offset in range(bookmark.offset,len(bookmark.pcm),1024):
                yield bookmark.pcm[offset:offset+1024]
                await asyncio.sleep(0)

        return StreamingResponse(blocks(),media_type='application/octet-stream',headers=headers)

    @app.post('/v1/wake')
    async def wake_audio(request: Request):
        nonlocal suspended_media
        supplied=request.headers.get('authorization','')
        if not secrets.compare_digest(supplied.encode(),('Bearer '+expected).encode()):
            raise HTTPException(401,'Unauthorized device')
        if wake is None:
            raise HTTPException(404,'Server wake disabled')
        if request.headers.get('content-type','').split(';')[0]!='application/octet-stream':
            raise HTTPException(415,'Expected PCM16 LE mono 16000 Hz')
        wake_mode=request.headers.get('x-wake-mode','idle')
        if wake_mode not in {'idle','playback-aec'}:raise HTTPException(400,'Invalid wake mode')
        session=request.headers.get('x-wake-session','')
        sequence=request.headers.get('x-wake-sequence','')
        if not re.fullmatch(r'[a-f0-9]{32}',session) or not re.fullmatch(r'[0-9]{1,10}',sequence):
            raise HTTPException(400,'Invalid wake sequence')
        if lock.locked() or wake_lock.locked():
            raise HTTPException(429,'Server busy')
        now=time.monotonic()
        while wake_recent and wake_recent[0]<now-60:wake_recent.popleft()
        if len(wake_recent)>=500:raise HTTPException(429,'Wake rate limit')
        async with wake_lock:
            wake_recent.append(now)
            pcm=bytearray()
            receive_started=last_chunk=time.monotonic()
            try:
                async with asyncio.timeout(3):
                    async for chunk in request.stream():
                        if len(pcm)+len(chunk)>20480:raise HTTPException(413,'Wake chunk too large')
                        pcm.extend(chunk)
                        if chunk:last_chunk=time.monotonic()
            except (TimeoutError, ClientDisconnect) as error:
                now=time.monotonic()
                timed_out=isinstance(error,TimeoutError)
                UPLOAD_LOG.info('Wake upload %s mode=%s bytes=%d elapsed_ms=%d idle_ms=%d',
                                'timeout' if timed_out else 'disconnect',wake_mode,len(pcm),
                                (now-receive_started)*1000,(now-last_chunk)*1000)
                if timed_out:raise HTTPException(408,'Wake chunk timeout') from None
                raise HTTPException(400,'Wake upload cancelled') from None
            if not 640<=len(pcm)<=20480 or len(pcm)%2:
                raise HTTPException(400,'Invalid wake PCM')
            try:
                warmup=wake_mode=='playback-aec' and sequence=='0' and len(pcm)==640 and not any(pcm)
                inline=request.headers.get('x-wake-inline')=='1'
                if inline and not warmup:
                    wake_phrase.add(session,int(sequence),pcm)
                if decoder[0]:
                    if warmup:hit=await run_in_threadpool(decoder[0].warmup,session,int(sequence),bytes(pcm))
                    else:hit=decoder[0].submit(session,int(sequence),bytes(pcm),wake_mode)
                else:hit=await run_in_threadpool(wake.feed,session,int(sequence),bytes(pcm),playback_warmup=warmup)
            except ValueError:raise HTTPException(429,'Wake session limit') from None
            except Exception:
                logging.error('Local server wake unavailable')
                raise HTTPException(503,'Local wake unavailable') from None
        if wake_mode=='playback-aec' and not decoder[0]:
            wake.playback_chunks+=1
            wake.playback_detections+=int(hit)
        if hit and wake_mode=='playback-aec' and active_radio[0] is not None and not getattr(active_radio[0],'interrupted_at',0):
            active_radio[0].interrupted_at=time.monotonic()
            if active_media_dialogue and active_media_dialogue[0] is active_radio[0]:
                bookmark=music_position(active_radio[0]) or radio_position(active_radio[0])
                if bookmark:
                    suspended_media=(active_media_dialogue[1],time.monotonic()+300,bookmark)
        if hit and wake_mode=='playback-aec' and active_radio[0] is None:
            speech.interrupt()
        if hit:
            if inline:
                wake_phrase.confirm(session)
            logging.getLogger('uvicorn.error').info('Server wake detected; local Vosk; mode=%s chunks=%s detections=%s',wake_mode,wake.chunks,wake.detections)
        return Response(status_code=200 if hit else 204,headers={'Cache-Control':'no-store'})

    @app.post('/v1/voice')
    async def voice(request: Request):
        nonlocal saved_music,saved_radio,suspended_media,active_media_dialogue,voice_requests,last_paused
        supplied = request.headers.get('authorization', '')
        if not secrets.compare_digest(supplied.encode(), ('Bearer ' + expected).encode()):
            raise HTTPException(401, 'Unauthorized device')
        if request.headers.get('content-type', '').split(';')[0] != 'application/octet-stream':
            raise HTTPException(415, 'Expected PCM16 LE mono 16000 Hz')
        conversation_id=request.headers.get('x-conversation-id') or None
        input_mode=request.headers.get('x-input-mode')
        if input_mode is not None and input_mode not in {'addressed','followup'}:
            raise HTTPException(400,'Invalid input mode')
        if conversation_id and not re.fullmatch(r'[a-fA-F0-9]{32}',conversation_id):
            raise HTTPException(400,'Invalid conversation id')
        if conversation_id:
            conversation_id=conversation_id.lower()
        device_capabilities=request.headers.get('x-device-capabilities','').split(',')
        capabilities={'media-v1'} if 'media-v1' in device_capabilities else set()
        barge_capable='barge-v1' in device_capabilities
        auto_resume=bool(conversation_id and capabilities and 'music-resume-v1' in device_capabilities)
        if lock.locked():
            logging.warning('Voice request rejected: server busy')
            raise HTTPException(429, 'Server busy')
        now = time.monotonic()
        while recent and recent[0] < now-60:
            recent.popleft()
        if len(recent) >= request_limit:
            logging.warning('Локальный лимит сервера: %s голосовых запросов/мин',request_limit)
            end_game(conversation_id,'local_request_limit')
            retry=min(60,max(1,int(60-(now-recent[0]))+1))
            raise HTTPException(429, f'Локальный лимит сервера: {request_limit} голосовых запросов в минуту',
                                headers={'Retry-After':str(retry)})
        # Lock covers body receive, model execution, TTS. Never queue unlimited audio.
        async with lock:
            voice_requests+=1
            pcm = bytearray()
            receive_started=last_chunk=time.monotonic()
            try:
                async with asyncio.timeout(20):
                    async for chunk in request.stream():
                        if len(pcm) + len(chunk) > MAX_AUDIO:
                            end_game(conversation_id,'upload_too_large')
                            raise HTTPException(413, 'Recording exceeds 12 seconds')
                        pcm.extend(chunk)
                        if chunk:last_chunk=time.monotonic()
            except (TimeoutError, ClientDisconnect) as error:
                now=time.monotonic()
                timed_out=isinstance(error,TimeoutError)
                UPLOAD_LOG.info('Voice upload %s mode=%s bytes=%d elapsed_ms=%d idle_ms=%d',
                                'timeout' if timed_out else 'disconnect',input_mode or 'default',len(pcm),
                                (now-receive_started)*1000,(now-last_chunk)*1000)
                # C3 cancels the followup upload when its silence cue ends listening.
                end_game(conversation_id,'upload_timeout' if timed_out else 'upload_disconnect')
                if timed_out:raise HTTPException(408,'Audio receive timeout') from None
                raise HTTPException(400, 'Audio upload cancelled') from None
            if len(pcm) < 8000 or len(pcm) % 2:
                if input_mode=='followup':end_game(conversation_id,'invalid_followup')
                raise HTTPException(400, 'Invalid PCM length')
            # Invalid/accidental short presses do not consume the AI request budget.
            recent.append(time.monotonic())
            processing_started=time.monotonic()
            radio_session=None
            media_prefix=b''
            try:
                playback_id=request.headers.get('x-interrupted-playback')
                if auto_resume and playback_id:
                    speech.interrupt(playback_id,request.headers.get('x-played-bytes'))
                active_media_dialogue=None
                previous_volume=getattr(pipeline,'config',config).get('volume_percent',100)
                previous_media=active_radio[0]
                interrupted_music=music_position(previous_media)
                interrupted_radio=radio_position(previous_media)
                if suspended_media and (suspended_media[0]!=conversation_id or suspended_media[1]<=time.monotonic()):
                    suspended_media=None
                current_radio=interrupted_radio
                if suspended_media and isinstance(suspended_media[2],RadioRequest) and not interrupted_music:
                    current_radio=suspended_media[2]
                context=previous_media is not None and playback_resume_position(previous_media,getattr(previous_media,'interrupted_at',0) or time.monotonic()) is not None
                extra={}
                if isinstance(pipeline,Pipeline):
                    extra['music_context']=context or saved_music is not None
                    if speech.pending_for(conversation_id) or (speech.saved is not None and not context and last_paused=='speech'):
                        extra['speech_context']=True
                    if current_radio or (not context and saved_radio is not None and last_paused=='radio'):
                        extra['radio_context']=True
                    wake_prefix=wake_phrase.take(request.headers.get('x-wake-session'))
                    if wake_prefix:
                        extra['wake_prefix']=wake_prefix
                        UPLOAD_LOG.info('Inline wake PCM prefix_ms=%s',round(len(wake_prefix)/32))
                if input_mode is not None:
                    result=await run_in_threadpool(pipeline.run,bytes(pcm),conversation_id=conversation_id,capabilities=capabilities,input_mode=input_mode,**extra)
                elif capabilities:
                    result=await run_in_threadpool(pipeline.run,bytes(pcm),conversation_id=conversation_id,capabilities=capabilities,**extra)
                elif conversation_id:
                    result = await run_in_threadpool(pipeline.run, bytes(pcm), conversation_id=conversation_id,**extra)
                else:
                    result = await run_in_threadpool(pipeline.run, bytes(pcm),**extra)
                metrics = getattr(pipeline, 'last_metrics', {})
                if isinstance(result,RadioStepRequest):
                    source=current_radio or saved_radio
                    if source is None or 'media-v1' not in capabilities:
                        result=await run_in_threadpool(pipeline.tts,'Сначала включи радио.')
                    else:
                        result=RadioRequest(source.station,result.direction)
                if isinstance(result,(SilentStopRequest,RadioStopRequest,MusicPauseRequest)):
                    stopped_speech=isinstance(result,(SilentStopRequest,MusicPauseRequest)) and speech.pause(conversation_id)
                    bookmark=interrupted_music or interrupted_radio or (suspended_media[2] if suspended_media else None)
                    if isinstance(bookmark,MusicRequest):
                        saved_music=bookmark
                        last_paused='music'
                    elif isinstance(bookmark,RadioRequest):
                        saved_radio=bookmark
                        last_paused='radio'
                    if stopped_speech:
                        last_paused='speech'
                    suspended_media=None
                elif isinstance(result,(MusicRequest,RadioRequest,MusicResumeRequest,MusicRestartRequest,RadioResumeRequest,MusicStepRequest)):
                    suspended_media=None
                elif auto_resume and (interrupted_music or interrupted_radio) and not isinstance(result,(VolumeRequest,MusicControlClarification)):
                    suspended_media=(conversation_id,time.monotonic()+300,interrupted_music or interrupted_radio)
                if isinstance(result,SilentStopRequest):
                    if active_radio[0]:await run_in_threadpool(active_radio[0].close)
                    active_radio[0]=None
                    result=IgnoredFollowup('silent_stop')
                control_clarification=isinstance(result,MusicControlClarification)
                if control_clarification:result=await run_in_threadpool(pipeline.tts,result.message)
                if isinstance(result,MusicStepRequest):
                    previous=last_music[0]
                    if (previous is not None and time.monotonic()-getattr(previous,'started_at',0)<1800
                        and 'media-v1' in capabilities):
                        try:
                            catalog=getattr(previous,'catalog',None) or MailruMusic(cache_ttl=300)
                            lookup_started=time.monotonic()
                            track=await run_in_threadpool(catalog.adjacent,previous.track.id,result.direction)
                            UPLOAD_LOG.info('Music step lookup_ms=%s',round((time.monotonic()-lookup_started)*1000))
                            result=MusicRequest(track,autoplay=isinstance(previous,MusicPlaylistSession),catalog=catalog)
                        except MusicProviderError:
                            result=await run_in_threadpool(pipeline.tts,'Не удалось переключить песню в твоей музыке Mail.ru. Попробуй позже.')
                    else:
                        result=await run_in_threadpool(pipeline.tts,'Сначала включи песню или свою музыку, затем можно переключать треки.')
                if isinstance(result,MusicPauseRequest):
                    if active_radio[0]:await run_in_threadpool(active_radio[0].close)
                    active_radio[0]=None
                    result=IgnoredFollowup('music_paused')
                if isinstance(result,MusicResumeRequest):
                    previous=last_music[0]
                    bookmark=saved_music or music_position(previous)
                    if bookmark is not None and 'media-v1' in capabilities:
                        try:
                            catalog=MailruMusic(cache_ttl=300)
                            track=await run_in_threadpool(catalog.confirm,bookmark.track.id)
                            result=MusicRequest(track,bookmark.start_seconds,autoplay=bookmark.autoplay,catalog=catalog)
                            UPLOAD_LOG.info('Explicit music resume position_ms=%s',round(bookmark.start_seconds*1000))
                        except MusicProviderError:
                            result=await run_in_threadpool(pipeline.tts,'Сейчас не удалось подтвердить доступ к этой песне в Mail.ru. Попробуй позже.')
                    else:
                        if hasattr(pipeline,'await_music_query'):pipeline.await_music_query(conversation_id)
                        result=await run_in_threadpool(pipeline.tts,'Нет сохранённой приостановленной песни. Какую песню включить?')
                if isinstance(result,MusicRestartRequest):
                    previous=previous_media if previous_media is not None else last_music[0]
                    if hasattr(previous,'track') and 'media-v1' in capabilities:
                        result=MusicRequest(previous.track,autoplay=isinstance(previous,MusicPlaylistSession),
                                            catalog=getattr(previous,'catalog',None))
                        UPLOAD_LOG.info('Music restarted from beginning')
                    else:
                        result=await run_in_threadpool(pipeline.tts,'Сначала включи песню, которую хочешь повторить.')
                if isinstance(result,SpeechResumeRequest):
                    bookmark=speech.take(conversation_id)
                    if bookmark is not None:
                        result=bookmark
                        UPLOAD_LOG.info('Explicit speech resume position_ms=%s',round(bookmark.offset*1000/PCM_BYTES_PER_SECOND))
                    else:
                        result=await run_in_threadpool(pipeline.tts,'Сейчас нет приостановленного рассказа или чтения.')
                if isinstance(result,RadioResumeRequest):
                    result=saved_radio or interrupted_radio
                    if result is None:
                        result=await run_in_threadpool(pipeline.tts,'Сейчас нет приостановленного радио.')
                if metrics.get('route')=='smart_home' and active_radio[0] is not None and 'media-v1' in capabilities and not (auto_resume and interrupted_music):
                    previous=active_radio[0]
                    point=getattr(previous,'interrupted_at',0) or time.monotonic()
                    position=playback_resume_position(previous,point)
                    if position is not None:
                        media_prefix=result if isinstance(result,bytes) else b''
                        result=MusicRequest(previous.track,position,autoplay=isinstance(previous,MusicPlaylistSession),catalog=getattr(previous,'catalog',None)) if hasattr(previous,'track') else RadioRequest(previous.station)
                        logging.getLogger('uvicorn.error').info('Home control media resume position_ms=%s',round(position*1000))
                if isinstance(result,VolumeRequest):
                    previous=active_radio[0]
                    interrupted=(getattr(previous,'interrupted_at',0) if previous is not None else 0) or time.monotonic()
                    position=playback_resume_position(previous,interrupted) if previous is not None else None
                    if position is not None and 'media-v1' in capabilities:
                        if hasattr(previous,'track'):
                            result=MusicRequest(previous.track,position,autoplay=isinstance(previous,MusicPlaylistSession),catalog=getattr(previous,'catalog',None))
                        else:result=RadioRequest(previous.station)
                    else:
                        result=IgnoredFollowup('volume_applied')
                    logging.getLogger('uvicorn.error').info('Volume previous_percent=%s applied_percent=%s media_resume=%s position_ms=%s',previous_volume,getattr(pipeline,'config',config).get('volume_percent'),radio_session is not None or isinstance(result,(MusicRequest,RadioRequest)),round(position*1000) if position is not None else None)
                elif not control_clarification and not isinstance(result,(MusicRequest,RadioRequest,RadioStopRequest)):
                    # Новый обычный вопрос завершает прежний музыкальный контекст.
                    if active_radio[0]:await run_in_threadpool(active_radio[0].close)
                    active_radio[0]=None
                if isinstance(result,RadioStopRequest):
                    if active_radio[0]:await run_in_threadpool(active_radio[0].close)
                    active_radio[0]=None
                    tts_started=time.perf_counter()
                    result=await run_in_threadpool(pipeline.tts,result.message)
                    tts_ms=round((time.perf_counter()-tts_started)*1000)
                    metrics=dict(metrics,tts_ms=tts_ms,total_ms=metrics.get('total_ms',0)+tts_ms,response_bytes=len(result))
                if isinstance(result,(RadioRequest,MusicRequest)):
                    if active_radio[0]:await run_in_threadpool(active_radio[0].close)
                    try:
                        if isinstance(result,MusicRequest):
                            prepare_started=time.monotonic()
                            radio_session=await run_in_threadpool(prepare_music,result)
                            UPLOAD_LOG.info('Music source prepare_ms=%s command_ms=%s',
                                round((time.monotonic()-prepare_started)*1000),round((time.monotonic()-processing_started)*1000))
                            saved_music=None
                            last_music[0]=radio_session
                        else:
                            radio_session=await run_in_threadpool(prepare_radio,result)
                            saved_radio=None
                        suspended_media=None
                        if auto_resume:
                            active_media_dialogue=(radio_session,conversation_id)
                        active_radio[0]=radio_session
                        speech.reply=None
                    except Exception:
                        is_music=isinstance(result,MusicRequest)
                        if isinstance(result,RadioRequest) and result.step:
                            saved_radio=RadioRequest(result.station)
                            last_paused='radio'
                        result=await run_in_threadpool(pipeline.tts,'Не удалось воспроизвести песню. Попробуй другую.' if is_music else 'Радиостанция сейчас недоступна. Попробуй включить её позже.')
                        metrics=dict(metrics,route='music_unavailable' if is_music else 'radio_unavailable')
                if metrics:
                    logging.getLogger('uvicorn.error').info(
                        'Voice stages provider=%s model=%s route=%s input_ms=%s stt_ms=%s answer_ms=%s tts_ms=%s total_ms=%s response_bytes=%s prompt_tokens=%s completion_tokens=%s total_tokens=%s',
                        *(metrics.get(key) for key in ('provider', 'model', 'route', 'input_ms', 'stt_ms', 'answer_ms', 'tts_ms', 'total_ms', 'response_bytes','prompt_tokens','completion_tokens','total_tokens')))
            except Exception as exc:
                # Avoid logging request contents, text, keys or provider response bodies.
                logging.error('Voice pipeline failed stage=%s type=%s',getattr(pipeline,'last_stage','unknown'),type(exc).__name__)
                end_game(conversation_id,'pipeline_error')
                raise HTTPException(503, 'Voice pipeline unavailable; check local diagnostics') from None
        headers={'X-Audio-Format':'pcm_s16le;rate=16000;channels=1','Cache-Control':'no-store'}
        if isinstance(result,IgnoredFollowup) or radio_session is not None or metrics.get('route') in {'conversation_end','not_heard','music_collection_empty','radio_stop','smart_home'}:
            end_game(conversation_id,'dialogue_closed')
        if auto_resume and not game_in_progress(conversation_id) and ((suspended_media and suspended_media[0]==conversation_id) or speech.pending_for(conversation_id)):
            headers['X-Music-Pending']='yes'
        if isinstance(result,IgnoredFollowup):
            headers['X-Conversation-State']='closed'
            return Response(status_code=204,headers=headers)
        if conversation_id:
            headers['X-Conversation-State']='closed' if metrics.get('route') in {'conversation_end','not_heard','music_collection_empty','radio_stop','smart_home'} else 'open'
        if radio_session is not None:
            return media_response(radio_session,headers,media_prefix,resume_capable=auto_resume)
        if isinstance(result,SpeechBookmark):
            return speech_response(result,headers,conversation_id,track=auto_resume and barge_capable)
        if barge_capable:
            track=auto_resume and not speech.pending_for(conversation_id) and metrics.get('resumable_narration',False)
            return speech_response(SpeechBookmark(result),headers,conversation_id,track=track)
        return Response(result, media_type='application/octet-stream', headers=headers)

    @app.post('/v1/media/resume')
    async def resume_after_dialogue(request: Request):
        nonlocal saved_music,saved_radio,suspended_media,active_media_dialogue
        if not secrets.compare_digest(request.headers.get('authorization','').encode(),('Bearer '+expected).encode()):
            raise HTTPException(401,'Unauthorized device')
        conversation_id=request.headers.get('x-conversation-id','').lower()
        if lock.locked():
            raise HTTPException(429,'Server busy')
        headers={'X-Audio-Format':'pcm_s16le;rate=16000;channels=1','Cache-Control':'no-store'}
        async with lock:
            if game_in_progress(conversation_id):return Response(status_code=204)
            playback_id=request.headers.get('x-interrupted-playback')
            if playback_id:
                speech.interrupt(playback_id,request.headers.get('x-played-bytes'))
            spoken=speech.take(conversation_id,automatic=True)
            if spoken is not None:
                UPLOAD_LOG.info('Speech resumed after dialogue position_ms=%s',round(spoken.offset*1000/PCM_BYTES_PER_SECOND))
                return speech_response(spoken,headers,conversation_id,track=True)
            if not suspended_media or suspended_media[0]!=conversation_id or suspended_media[1]<=time.monotonic():
                return Response(status_code=204)
            _,_,bookmark=suspended_media
            suspended_media=None
            is_music=isinstance(bookmark,MusicRequest)
            if is_music:
                saved_music=bookmark
            else:
                saved_radio=bookmark
            try:
                session=await run_in_threadpool(prepare_music if is_music else prepare_radio,bookmark)
            except Exception:
                UPLOAD_LOG.warning('Automatic media resume unavailable')
                return Response(status_code=204)
            if is_music:
                saved_music=None
                last_music[0]=session
            else:
                saved_radio=None
            active_radio[0]=session
            active_media_dialogue=(session,conversation_id)
            speech.reply=None
        if is_music:
            UPLOAD_LOG.info('Music resumed after dialogue position_ms=%s',round(bookmark.start_seconds*1000))
        else:
            UPLOAD_LOG.info('Radio returned to live stream after dialogue')
        return media_response(session,headers,resume_capable=True)

    return app

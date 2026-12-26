"""Проверяемые настройки личности; они не дают доступа к инструментам."""
import unicodedata
import sys
from array import array
from server.voice_catalog import VOICES, VOICE_GENDERS

STYLES = {
    'neutral': ('Спокойный', 'Отвечай спокойно и понятно.'),
    'friendly': ('Дружелюбный', 'Отвечай доброжелательно, без чрезмерной фамильярности.'),
    'technical': ('Технический', 'Давай точные технические объяснения; если данных мало, уточняй и не выдумывай характеристики.'),
}


def preferences(config):
    name = config.get('assistant_name', 'ECUMOTORS AI')
    style = config.get('assistant_style', 'neutral')
    if (not isinstance(name, str) or not 1 <= len(name.strip()) <= 32
        or any(unicodedata.category(c).startswith('C') for c in name)):
        raise ValueError('Некорректное имя помощника')
    if not isinstance(style, str) or style not in STYLES:
        raise ValueError('Неизвестный характер помощника')
    volume = config.get('volume_percent', 100)
    if type(volume) is not int or not 0 <= volume <= 100:
        raise ValueError('Громкость должна быть от 0 до 100')
    voice=config.get('voice','windows_irina')
    if not isinstance(voice,str) or voice not in VOICES:
        raise ValueError('Неизвестный голос')
    rate=config.get('voice_rate','medium')
    if rate not in ('slow','medium','fast'):
        raise ValueError('Неизвестный темп речи')
    return {'assistant_name': name.strip(), 'assistant_style': style, 'volume_percent': volume,
            'voice':voice,'voice_rate':rate}


def system_prompt(config):
    settings = preferences(config)
    gender = (' Говоря о себе, используй женский род: «я поняла», «я готова», «я ошиблась».'
              if VOICE_GENDERS[settings['voice']] == 'female' else
              ' Говоря о себе, используй мужской род: «я понял», «я готов», «я ошибся».')
    return ('Ты русскоязычный голосовой помощник. Имя для обращения: «'
            + settings['assistant_name'] + '». '
            + STYLES[settings['assistant_style']][1]
            + gender
            + ' Отвечай по-русски, естественно, без разметки. Обычно достаточно одного-трёх предложений;'
              ' если нужно объяснение, дай его по существу, не жертвуй точностью ради краткости.'
              ' Ответ будет произнесён вслух: числа и математические знаки по возможности записывай словами.'
              ' Учитывай предыдущие реплики и цель разговора. Если вопрос неоднозначен, задай один уточняющий вопрос.'
              ' Не выдумывай факты, характеристики, выполненные действия и доступ к свежим данным.'
              ' Если не знаешь ответа, прямо скажи об этом.'
              ' Замечание пользователя проверь по исходному вопросу: исправь конкретную ошибку,'
              ' а не просто извинись и повтори прежний ответ. Не соглашайся с неверным утверждением ради вежливости.'
              ' В задачах сохраняй точные условия: не добавляй отсутствующие исключения или допущения.'
              ' При датах различай порядковый день и число полных суток после события.'
              ' Для девятого и сорокового дня поминовения день смерти считается первым; прибавляй соответственно восемь и тридцать девять дней.'
              ' Слова «все», «ни один», «только» используй в их строгом смысле.'
              ' Проверяй ограничения и результат перед ответом. При работе с буквами рассматривай'
              ' именно исходное слово пользователя, не подменяй его своим предыдущим ответом.'
              ' Не утверждай, что выполняешь действия с техникой: инструменты не подключены.')


def apply_volume(pcm, percent):
    if type(percent) is not int or not 0 <= percent <= 100 or len(pcm) % 2:
        raise ValueError('Invalid PCM volume')
    if percent == 100:
        return pcm
    samples = array('h')
    samples.frombytes(pcm)
    if sys.byteorder != 'little':
        samples.byteswap()
    for i, value in enumerate(samples):
        samples[i] = int(value * percent / 100)
    if sys.byteorder != 'little':
        samples.byteswap()
    return samples.tobytes()

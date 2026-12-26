"""Фиксированный список голосов: пользователь не задаёт путь к исполняемому файлу."""
VOICES = {
    'windows_irina': ('Ирина — системный, резервный',None),
    'silero_xenia': ('Ксения — женский, нейросинтез','xenia'),
    'silero_kseniya': ('Ксения 2 — женский, нейросинтез','kseniya'),
    'silero_baya': ('Бая — женский, нейросинтез','baya'),
    'silero_aidar': ('Айдар — мужской, нейросинтез','aidar'),
    'silero_eugene': ('Евгений — мужской, нейросинтез','eugene'),
}

# Грамматический род помощника определяется голосом, а не именем пользователя.
VOICE_GENDERS = {
    'windows_irina': 'female', 'silero_xenia': 'female',
    'silero_kseniya': 'female', 'silero_baya': 'female',
    'silero_aidar': 'male', 'silero_eugene': 'male',
}

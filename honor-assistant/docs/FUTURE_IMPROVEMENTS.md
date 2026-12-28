# Перспективные доработки

Дата исследования: 28.12.2026.

**Статус: исследовательский резерв, не входит в текущий план разработки.** Здесь фиксируются идеи, внешние исследования и варианты для последующего согласования. Наличие записи не означает утверждения задачи, смены модели, начала реализации или прохождения испытаний. Активная последовательность работ остаётся в [ROADMAP.md](ROADMAP.md); измеренные результаты — в [STATUS.md](STATUS.md).

## 1. Jev / Laya — альтернативный механизм принятия решений

### 1.1. Зачем исследовать

В действующем прототипе GigaAM преобразует речь в текст, GigaEdge локально выбирает функцию, GigaChat обслуживает сложные запросы и поиск; Audio Lab развивает системный AEC, KWS, VAD/EOU и Supertonic 3 TTS. Это базовый контур, его не меняем. Jev и Laya интересны исключительно как возможные дополнительные движки выбора намерения и действия (intent / typed decision), не как ASR, KWS или синтезатор речи.

- Jev (TypeSafe) — специализированная облачная модель для выбора из заданных вариантов, оценки условий и маршрутизации. [Документация моделей](https://docs.typesafe.ai/models), [Jev 1.16 на OpenRouter](https://openrouter.ai/typesafe/jev-1.16). Модель 1.16 принимает текст и изображение, не сырое аудио; публичных весов для локального ARM64-запуска этой версии не найдено. Условия API и цены меняются; перед экспериментом проверить заново.
- Laya — локальный классификатор типизированных решений на энкодере, [исходники](https://github.com/NandhaKishorM/laya). Не универсальный генеративный чат и не гарантированный drop-in аналог function calling: варианты, схему аргументов, контекст и правила исполнения задаёт приложение.

### 1.2. Hugging Face: официальные веса

[Поиск Laya](https://huggingface.co/models?search=laya) содержит также одноимённые нерелевантные модели. [Профиль Convai Innovations](https://huggingface.co/convaiinnovations) — источник официальных весов. Три базовых кандидата:

| Репозиторий | Архитектура, параметры | Контекст по карточке | Назначение |
|---|---|---|---|
| [convaiinnovations/laya](https://huggingface.co/convaiinnovations/laya) | ModernBERT-large, 421M | 512 | Базовый англоязычный checkpoint (основной репозиторий также содержит другие checkpoints) |
| [convaiinnovations/laya-multilingual](https://huggingface.co/convaiinnovations/laya-multilingual) | mmBERT-base, 322M | 1024 по умолчанию; архитектура до 8192 | Многоязычные решения, включая русский; приоритетный исходный checkpoint |
| [convaiinnovations/laya-typed-decisions](https://huggingface.co/convaiinnovations/laya-typed-decisions) | ModernBERT-large, 421M | 1024 | Специализированные сценарии: журналы агентов, поддержка, счета и инциденты; не универсальная замена маршрутизатора |

Карточки указывают Apache-2.0. Для конкретной загрузки проверять лицензию checkpoint, конвертации и среды исполнения; сохранять notices, фиксировать ревизию и SHA-256. Не скачивать все веса основного репозитория без необходимости.

### 1.3. Hugging Face: сторонние конвертации

| Вариант | Формат / размер файлов | Что известно и что проверить |
|---|---|---|
| [Perfica-Dev/laya-multilingual-base-onnx](https://huggingface.co/Perfica-Dev/laya-multilingual-base-onnx) | ONNX, выборочный dynamic INT8 + FP32, ~364 MB | Базовые Laya weights без доменного fine-tune. Квантованы MatMul/Gather, 22 MLP down-projections оставлены FP32. Авторы проверили FP32 export против PyTorch на нескольких формах входа. **Первый кандидат для будущего ARM64-теста**, качество именно INT8 на русских командах не гарантировано. |
| [Sharjeelbaig/laya-multilingual-onnx-int8](https://huggingface.co/Sharjeelbaig/laya-multilingual-onnx-int8) | ONNX INT8, ~332 MB | Меньше по размеру. Автор прямо указывает, что parity с исходной FP32 не проверена; не считать production-ready. [FP32 вариант](https://huggingface.co/Sharjeelbaig/laya-multilingual-onnx). |
| [onnx-community/laya-multilingual-ONNX](https://huggingface.co/onnx-community/laya-multilingual-ONNX) | FP32 ~1,29 GB; FP16 ~0,65 GB (граф + external data) | Контрольный экспорт. FP16 не обязательно быстрее на Android CPU; проверить EP, совместимость ops и память. |
| [Perfica-Dev/laya-multilingual-onnx](https://huggingface.co/Perfica-Dev/laya-multilingual-onnx) | ~364 MB, выборочный INT8 + FP32 | Текущая ревизия r27 дообучена на собственных задачах Quick judge для кодовых агентов. **Не путать с base-onnx.** Чужие latency/quality метрики не переносить на Honor. |
| [mizchi/laya-multilingual-onnx](https://huggingface.co/mizchi/laya-multilingual-onnx) | ONNX FP16, ориентация на WebGPU | Возможный браузерный клиент; [исходная MLX конвертация](https://huggingface.co/aac6fef/laya-multilingual-mlx) для Apple Silicon. |
| [FluidInference/laya-coreml](https://huggingface.co/FluidInference/laya-coreml) | Core ML FP16 ~614 MB или int8 embedding ~448–453 MB на один размер контекста | Исходные мультиязычные веса, варианты контекста 128/256/512/1024, 32 варианта ответа. Автор проверял на Apple M5 Pro. Подход для будущих Apple-клиентов; iPhone отдельно тестировать. Не APK. |

Размеры ориентировочные, по опубликованным карточкам/файлам; это не RAM и не размер полного приложения. Наличие ONNX ещё не доказывает работоспособность JNI/ARM64. У [laya-java](https://github.com/NandhaKishorM/laya/tree/main/laya-java) есть Java 17/ONNX API, но Android не заявлен как поддерживаемая платформа. Возможный путь после согласования — отдельный WSL-экспорт pinned checkpoint и тест ONNX Runtime Android/ARM64 с токенизатором, корректной обработкой decision head, масок вариантов и top-k.

### 1.4. Релевантные проекты на GitHub

| Проект | Что взять как практику, а не готовый компонент |
|---|---|
| [pranav6266/omarchy-agent](https://github.com/pranav6266/omarchy-agent) | Локальный голосовой помощник: Whisper, WebRTC VAD, Laya, Ollama, Piper; разделение решения, озвучивания и исполнения приложений/заметок/напоминаний. |
| [allenporter/home-assistant-laya](https://github.com/allenporter/home-assistant-laya) | Сужение набора реальных сущностей до короткого списка, последовательные typed decisions, fallback на LLM, отделение принятия решения от вызовов Home Assistant. |
| [allenporter/home-assistant-typesafe](https://github.com/allenporter/home-assistant-typesafe) | Облачный вариант принятия решений; пример интерфейса отдельного движка. |
| [henryklunaris/hey-jev](https://github.com/henryklunaris/hey-jev) | Голосовой помощник на macOS с Jev, активация, громкость, приложения и таймеры; прообраз функциональных команд, не Android-порт. |
| [davidzha712/ha-jev-autopilot](https://github.com/davidzha712/ha-jev-autopilot) | Модель предлагает решение, детерминированный исполнитель проверяет его и разрешённые действия. |
| [4nt0ineB/typed-decision-bench](https://github.com/4nt0ineB/typed-decision-bench) | Сравнение Jev, OpenJev, Laya и LLM на одинаковых текстовых задачах; можно изучить методологию. |
| [alexa/massive](https://github.com/alexa/massive) | Мультиязычный корпус намерений и слотов для создания воспроизводимых русскоязычных тестов. |

Качество обязательно проверить самостоятельно: [публичные бенчмарки Laya](https://github.com/NandhaKishorM/laya/blob/main/BENCHMARKS.md) демонстрируют зависимость результатов от языка, числа вариантов, домена и калибровки. Независимый typed-decision-bench содержит разные результаты для английского и французского. Не переносить benchmark чужого устройства, задачи, модели или языка на наш контур.

### 1.5. Возможное применение в Honor Assistant (гипотеза)

После основной стабилизации и отдельного решения пользователя можно исследовать интерфейс DecisionEngine:

```text
KWS -> AEC/VAD/EOU -> GigaAM -> текст
                               |
                локальный маршрутизатор / DecisionEngine
                (GigaEdge baseline | Laya | Jev opt-in)
                               |
                проверка намерения, параметров, allowlist
                               |
                локальные skills / уточнение / GigaChat
                               |
                      ответ -> Supertonic TTS
```

- GigaEdge остаётся проверенной базой (GGUF 87 MiB, ~0,29–0,42 с в предыдущих тестах виртуальных устройств; не полная задержка голосового запроса).
- Laya может выбирать категорию запроса, нужный модуль (календарь, задачи, будильники, громкость, диалоговые темы), конкретную функцию или уточняющий вопрос среди переданных приложением кандидатов. При низкой уверенности, конфликте или нескольких командах — уточнение, повторное решение или fallback. Аргументы извлекаются и валидируются отдельно.
- Jev может сравниваться как облачный decision backend только с явным разрешением на сеть; API-ключ локально, текст/контекст минимизировать, тайм-аут и безопасный offline fallback. Для обычного диалога/резюме/интернет-поиска GigaChat пока сохраняется.
- Выбор намерения никогда сам по себе не подтверждает выполнение: отдельный deterministic executor, проверка типов, permission/allowlist, подтверждение опасных или необратимых действий, журнал фактического результата. Не отправлять реальные команды виртуального тестового стенда.
- Если понадобится сравнение: отдельный прототип, одна и та же размеченная выборка 100–200 русских текстовых команд, включая перефразирования, несколько намерений, отрицания, неоднозначные запросы и нерелевантный текст; метрики accuracy/slot accuracy, ошибочные действия (особенно false positive), p50/p95 latency (cold/warm), RAM, нагрев, батарея, устойчивость при соседнем ASR/TTS, доля offline и сетевой fallback. Сначала без сети и без реальных действий; затем облачный вариант отдельно. Зафиксировать версии, thresholds и результаты. Сравнивать с GigaEdge; не подменять текущий движок без выигрыша и согласования.

Все перечисленные шаги — **возможный будущий эксперимент, а не очередные тесты текущего этапа**. Не меняем APK, зависимости, модель, архитектуру действующего аудиотракта, ROADMAP или STATUS. Никакие Jev/Laya-модели в рамках исследования не установлены и аппаратно не испытаны.

package com.honorassistant.audiolab

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.widget.EditText
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.view.View
import android.text.InputFilter
import java.util.Locale

class MainActivity : Activity() {
    companion object {
        private const val HISTORY_EXPORT=501
        private const val HISTORY_IMPORT=502
        private val historyBusy=java.util.concurrent.atomic.AtomicBoolean(false)
    }
    private lateinit var historyExport: Button
    private lateinit var historyImport: Button
    private lateinit var historyView: Button
    private lateinit var root: LinearLayout
    private lateinit var autoToken: EditText
    private lateinit var bridgeMode: CheckBox
    private lateinit var barge: CheckBox
    private lateinit var endWord: CheckBox
    private lateinit var commandWait: Spinner
    private val secondsOptions=listOf(5,10,15,20)
    private lateinit var waitNotice: Spinner
    private val waitNoticeOptions=intArrayOf(0,1500,2000,2500,3000,4000,5000)
    private lateinit var clearHistory: Button
    private lateinit var pasteToken: Button
    private lateinit var autoStart: Button
    private lateinit var autoStop: Button
    private lateinit var autoDetails: TextView
    private lateinit var state: TextView
    private lateinit var aec: CheckBox
    private lateinit var communication: CheckBox
    private lateinit var lowLatency: CheckBox
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var playback: Button
    private lateinit var pause: Button
    private lateinit var voice: Button
    private lateinit var speak: Button
    private lateinit var stopSpeech: Button
    private lateinit var speechText: EditText
    private lateinit var speaker: Spinner
    private lateinit var speed: Spinner
    private lateinit var ttsDetails: TextView
    private val speeds = floatArrayOf(.7f, .85f, 1f, 1.15f, 1.3f, 1.5f)
    private lateinit var capture: Button
    private lateinit var export: Button
    private lateinit var sampleText: TextView
    private lateinit var measure: Button
    private lateinit var wakeName: Spinner
    private lateinit var fastWake: CheckBox
    private lateinit var cueLevel: Spinner
    private val cueLevels = intArrayOf(12, 16, 23, 32)
    private lateinit var wakeArm: Button
    private lateinit var wakeProbe: Button
    private lateinit var wakeCancel: Button
    private lateinit var wakeText: TextView
    private lateinit var vadArm: Button
    private lateinit var vadCancel: Button
    private lateinit var vadExport: Button
    private lateinit var vadText: TextView
    private lateinit var vadMargin: Spinner
    private lateinit var vadEou: Spinner
    private val eouOptions = intArrayOf(500, 800, 1200, 2000)
    private val margins = intArrayOf(6, 10, 14)
    private lateinit var micMeter: ProgressBar
    private lateinit var refMeter: ProgressBar
    private lateinit var micText: TextView
    private lateinit var refText: TextView
    private lateinit var details: TextView
    private lateinit var result: TextView
    private var startPending = false
    private val handler = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            render(AudioLabService.snapshot)
            handler.postDelayed(this, 200)
        }
    }
    private val ink = Color.rgb(23,42,44)
    private val muted = Color.rgb(77,99,101)
    private val teal = Color.rgb(24,107,103)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(24))
            setBackgroundColor(Color.rgb(241,245,244))
        }
        scroll.addView(root)
        setContentView(scroll)
        text(root, "Honor Audio Lab", 26, true)
        text(root, "Локальный ассистент • v0.7.7", 14, false, muted)
        val controls = panel()
        state = text(controls, "Остановлено", 17, true, teal)
        val row = row(controls)
        start = button(row, "Старт микрофона") { startLab() }
        stop = button(row, "Стоп") {
            startPending = false
            stopService(Intent(this, AudioLabService::class.java))
        }
        val micSettings = foldedSection(controls, "Настройки микрофона / AEC")
        aec = check(micSettings, "Запросить системное AEC", true)
        communication = check(micSettings, "Источник VOICE_COMMUNICATION (иначе MIC)", true)
        lowLatency = check(micSettings, "Запросить LOW_LATENCY (отдельный эксперимент)", false)
        text(micSettings, "Параметры применяются после нового запуска микрофона.", 13, false, muted)
        button(row(micSettings),"Настройки батареи приложения"){
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:$packageName"))) }
        }
        val mwwLabel=text(controls, "", 13, false, muted)
        fun updateWakeLabel(){mwwLabel.text=if(ModelSpec.local(this).isFile()) "Алиса • microWakeWord" else "Алиса • Vosk до импорта модели"}
        updateWakeLabel()
        button(row(controls),"Импорт Алисы (.tflite)") {
            if(AudioLabService.snapshot.running)Toast.makeText(this,"Сначала остановите микрофон",Toast.LENGTH_LONG).show()
            else startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="*/*"; addCategory(Intent.CATEGORY_OPENABLE) },760)
        }
        val autoPanel = panel()
        text(autoPanel, "Автоматический помощник • Алиса", 18, true)
        text(autoPanel, "Встроенный GigaAM работает без Termux и интернета. Резервный мост — только для сравнения.", 13, false, muted)
        text(autoPanel,"Скажите «Алиса». Дождитесь реплики, затем задайте один вопрос. Для следующего вопроса снова скажите имя.",13,false,muted)
        val settings=getSharedPreferences("auto77", MODE_PRIVATE)
        barge=check(autoPanel,"Прерывать ответ только по слову «Алиса»",settings.getBoolean("barge",true))
        barge.setOnCheckedChangeListener { _,v -> settings.edit().putBoolean("barge",v).apply() }
        endWord=check(autoPanel,"Завершать запись по слову «Приём»",settings.getBoolean("endWord",true))
        endWord.setOnCheckedChangeListener { _,v -> settings.edit().putBoolean("endWord",v).apply() }
        text(autoPanel,"Фраза ожидания ответа",14,true)
        waitNotice=Spinner(this).apply {
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,
                listOf("Выключена","Через 1,5 с","Через 2 с","Через 2,5 с","Через 3 с","Через 4 с","Через 5 с"))
            autoPanel.addView(this,LinearLayout.LayoutParams(-1,-2))
            setSelection(settings.getInt("notice",3).coerceIn(0,waitNoticeOptions.lastIndex))
        }
        val options=foldedSection(autoPanel,"Ожидание начала команды")
        commandWait=Spinner(this).apply {
            adapter=ArrayAdapter(this@MainActivity,android.R.layout.simple_spinner_dropdown_item,secondsOptions.map{"$it секунд"})
            options.addView(this,LinearLayout.LayoutParams(-1,-2))
            setSelection(secondsOptions.indexOf(settings.getInt("seconds",10)).coerceAtLeast(0))
        }
        val bridgePanel=foldedSection(autoPanel,"Резервный ASR через Termux")
        bridgeMode=check(bridgePanel,"Использовать мост вместо встроенного ASR",false)
        autoToken = EditText(this).apply {
            hint = "Токен ASR (64 символа)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(64))
            setSingleLine(true)
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            bridgePanel.addView(this, LinearLayout.LayoutParams(-1,-2))
        }
        pasteToken = button(row(bridgePanel), "Вставить токен") {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val value = clip?.let { if (it.itemCount > 0) it.getItemAt(0).text?.toString()?.trim() else null }
            if (value != null && value.matches(Regex("[0-9a-fA-F]{64}"))) {
                autoToken.setText(value)
                Toast.makeText(this, "Токен вставлен", Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this, "В буфере нет 64-значного токена", Toast.LENGTH_SHORT).show()
        }
        val autoRow = row(autoPanel)
        autoStart = button(autoRow, "Начать авто") {
            saveAutoOptions()
            if (AudioLabService.snapshot.running) startService(
                Intent(this, AudioLabService::class.java).setAction(AudioLabService.AUTO_START)
                    .putExtra("bridgeToken", if(bridgeMode.isChecked)autoToken.text.toString().trim() else "")
                    .putExtra("bridgeMode",bridgeMode.isChecked)
                    .putExtra("barge",barge.isChecked)
                    .putExtra("endWord",endWord.isChecked)
                    .putExtra("waitNoticeMs",waitNoticeOptions[waitNotice.selectedItemPosition])
                    .putExtra("margin", margins[vadMargin.selectedItemPosition])
                    .putExtra("eouMs", eouOptions[vadEou.selectedItemPosition])
                    .putExtra("cuePercent", cueLevels[cueLevel.selectedItemPosition])
                    .putExtra("sid", speaker.selectedItemPosition)
                    .putExtra("speed", speeds[speed.selectedItemPosition]))
        }
        autoStop = button(autoRow, "Стоп авто") { command(AudioLabService.AUTO_STOP); autoToken.text.clear() }
        autoDetails = text(autoPanel, "AUTO=OFF", 13, true).apply { typeface = Typeface.MONOSPACE }
        button(row(autoPanel), "Копировать отчёт") { copyReport() }
        val privacy=foldedSection(autoPanel,"Локальная память")
        text(privacy,"Вопросы и ответы сохраняются в приватных папках бесед на телефоне. Сырые аудиозаписи не сохраняются автоматически.",13,false,muted)
        text(privacy,"Чтобы просмотреть, перенести или очистить память, нажмите «Стоп». ZIP содержит текст бесед без паролей и аудио. Храните архив в выбранном защищённом месте.",13,false,muted)
        historyView=button(row(privacy),"Просмотр бесед") { showHistory() }
        val backupRow=row(privacy)
        historyExport=button(backupRow,"Экспорт ZIP") {
            if(historyAvailable())startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
                addCategory(Intent.CATEGORY_OPENABLE);type="application/zip"
                putExtra(Intent.EXTRA_TITLE,"HonorAssistant-conversations.zip")
            },HISTORY_EXPORT)
        }
        historyImport=button(backupRow,"Импорт ZIP") {
            if(historyAvailable())startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
                addCategory(Intent.CATEGORY_OPENABLE);type="application/zip"
            },HISTORY_IMPORT)
        }
        clearHistory=button(row(privacy),"Очистить все беседы") {
            if(historyAvailable()) android.app.AlertDialog.Builder(this)
                .setTitle("Удалить все сохранённые беседы?")
                .setMessage("Восстановить историю после удаления нельзя.")
                .setNegativeButton("Отмена",null)
                .setPositiveButton("Удалить") { _,_ ->
                    if(!historyAvailable())return@setPositiveButton
                    val dir=java.io.File(filesDir,"conversations")
                    val ok=!dir.exists()||dir.deleteRecursively()
                    Toast.makeText(this,if(ok)"История удалена" else "Не удалось удалить всю историю",Toast.LENGTH_LONG).show()
                }.show()
        }
        val help = foldedSection(autoPanel, "Как пользоваться")
        text(help, "Скажите «Алиса» и дождитесь конца приглашения. Через короткую паузу задайте вопрос. Для завершения сделайте паузу и скажите «Приём». Чтобы перебить ответ, скажите «Алиса» и снова дождитесь приглашения. При первом запуске Silero готовит 12 реплик в фоне. Остановить микрофон можно через уведомление.",12,false,muted)
        val manual = foldedSection(panel(), "Настройки и ручные тесты")
        button(row(manual),"Оптимизация батареи Android") {
            runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                .onFailure{ Toast.makeText(this,"Откройте настройки батареи вручную",Toast.LENGTH_SHORT).show() }
        }
        val vadPanel = foldedSection(manual, "VAD / конец фразы")
        text(vadPanel, "Один ручной тест. После «Начать VAD» молчите до «ГОВОРИТЕ» (калибровка 0,5 с), затем произнесите фразу и замолчите. Сохраните WAV только по кнопке.", 13, false, muted)
        vadMargin = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Высокая (+6 дБ, минимум −62 dBFS)", "Обычная (+10 дБ, минимум −56 dBFS)", "Низкая (+14 дБ, минимум −50 dBFS)"))
            vadPanel.addView(this, LinearLayout.LayoutParams(-1,-2))
            setSelection(settings.getInt("margin",1).coerceIn(0,margins.lastIndex))
        }
        text(vadPanel, "Пауза завершения фразы", 14, true)
        vadEou = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Быстрая — 500 мс", "Обычная — 800 мс", "Комфортная — 1200 мс", "Длинная — 2000 мс"))
            vadPanel.addView(this, LinearLayout.LayoutParams(-1,-2))
            setSelection(settings.getInt("eou",2).coerceIn(0,eouOptions.lastIndex))
        }
        val wakePanel = foldedSection(manual, "Активационная фраза")
        text(wakePanel, "После «СЛУШАЮ ФРАЗУ» скажите имя, затем вопрос — с паузой или без неё. Если команда уже звучит, START пропускается. При паузе дождитесь START. В контрольном режиме всегда ждите сигнал. Второй сигнал означает окончание захвата. До активации WAV не создаётся; KWS при воспроизведении на паузе.", 13, false, muted)
        wakeName = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, WakeDetector.names)
            wakePanel.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        fastWake = check(wakePanel, "Быстрый KWS + вопрос без паузы (эксперимент)", true)
        text(wakePanel, "Снимите галочку для сравнения с точным режимом 0.5.3.", 12, false, muted)
        val wakePrefs = getSharedPreferences("wake_settings", MODE_PRIVATE)
        text(wakePanel, "Громкость сигналов START и END", 14, true)
        cueLevel = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("Тихая — 12%", "Как в 0.5.1 — 16%", "Обычная — 23%", "Громче — 32%"))
            wakePanel.addView(this, LinearLayout.LayoutParams(-1, -2))
            setSelection(wakePrefs.getInt("cueLevelIndex", 2).coerceIn(0, cueLevels.lastIndex))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    wakePrefs.edit().putInt("cueLevelIndex", position).apply()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        text(wakePanel, "Отдельно от системной громкости и голоса. Уровень применяется при следующем KWS.", 12, false, muted)
        val wakeRow = row(wakePanel)
        wakeArm = button(wakeRow, "Начать KWS") {
            if (AudioLabService.snapshot.running) startService(
                Intent(this, AudioLabService::class.java).setAction(AudioLabService.WAKE_ARM)
                    .putExtra("fastWake", fastWake.isChecked)
                    .putExtra("name", WakeDetector.names[wakeName.selectedItemPosition])
                    .putExtra("cuePercent", cueLevels[cueLevel.selectedItemPosition])
                    .putExtra("margin", margins[vadMargin.selectedItemPosition])
                    .putExtra("eouMs", eouOptions[vadEou.selectedItemPosition]))
        }
        wakeCancel = button(wakeRow, "Стоп / очистить") { command(AudioLabService.WAKE_CANCEL) }
        wakeProbe = button(row(wakePanel), "Проверить произношение (10 с)") {
            if (AudioLabService.snapshot.running) startService(
                Intent(this, AudioLabService::class.java).setAction(AudioLabService.WAKE_PROBE)
                    .putExtra("name", WakeDetector.names[wakeName.selectedItemPosition])
                    .putExtra("cuePercent", cueLevels[cueLevel.selectedItemPosition])
                    .putExtra("margin", margins[vadMargin.selectedItemPosition])
                    .putExtra("eouMs", eouOptions[vadEou.selectedItemPosition]))
        }
        text(wakePanel, "Только по этой кнопке: произнесите одну тестовую фразу. Покажем первый финальный текст, уверенность и интервалы слов в RAM. Без активации, сигналов, WAV и отправки данных. Копирование отчёта включит этот тестовый текст; «Стоп / очистить» удаляет его.", 12, false, muted)
        wakeText = text(wakePanel, "KWS не запущен", 13, true).apply { typeface = Typeface.MONOSPACE }
        val vadRow = row(vadPanel)
        vadArm = button(vadRow, "Начать VAD") {
            if (AudioLabService.snapshot.running) startService(
                Intent(this, AudioLabService::class.java).setAction(AudioLabService.VAD_ARM)
                    .putExtra("margin", margins[vadMargin.selectedItemPosition])
                    .putExtra("eouMs", eouOptions[vadEou.selectedItemPosition]))
        }
        vadCancel = button(vadRow, "Отмена VAD") { command(AudioLabService.VAD_CANCEL) }
        vadExport = button(row(vadPanel), "Сохранить фразу WAV") { command(AudioLabService.VAD_EXPORT) }
        vadText = text(vadPanel, "Не запущено", 13, true).apply { typeface = Typeface.MONOSPACE }
        val output = foldedSection(manual, "Тестовый сигнал")
        text(output, "Шум или фиксированная речевая запись. Микрофон не выводится на динамик. Начните с низкой громкости.", 13, false, muted)
        val outrow = row(output)
        playback = button(outrow, "Шум") { command(AudioLabService.PLAY) }
        voice = button(outrow, "Речь") { command(AudioLabService.PLAY_VOICE) }
        pause = button(row(output), "Выключить звук") { command(AudioLabService.PAUSE) }
        val ttsPanel = foldedSection(controls, "Голос • Silero / Supertonic")
        val prefs = getSharedPreferences("speech", MODE_PRIVATE)
        text(ttsPanel, "Выберите голос до запуска авто. Для Silero установите полную RuVoice TTS. Фразы ожидания — Supertonic №7 при выборе Silero.", 13, false)
        speaker = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                (0..9).map { "Supertonic №$it" } + SileroSpeech.names.map { "Silero • $it" })
            ttsPanel.addView(this, LinearLayout.LayoutParams(-1, -2))
            setSelection(prefs.getInt("sid", if(runCatching{packageManager.getApplicationInfo(SileroSpeech.PKG,0).enabled}.getOrDefault(false))12 else 7).coerceIn(0, 14))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    prefs.edit().putInt("sid", position).apply()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        text(ttsPanel, "Скорость", 14, true)
        speed = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                speeds.map { "$it×" })
            ttsPanel.addView(this, LinearLayout.LayoutParams(-1, -2))
            setSelection(prefs.getInt("speed", 2).coerceIn(0, speeds.lastIndex))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    prefs.edit().putInt("speed", position).apply()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }
        speechText = EditText(this).apply {
            setText("Сегодня хороший день. Сейчас проверю и сообщу тебе результат. " +
                "Я продолжаю говорить, пока ты задаёшь новый вопрос. " +
                "Мы проверяем локальный синтез речи и одновременное прослушивание микрофона.")
            filters = arrayOf(InputFilter.LengthFilter(1000))
            minLines = 4
            gravity = android.view.Gravity.TOP
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            ttsPanel.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val ttsRow = row(ttsPanel)
        speak = button(ttsRow, "Прослушать") {
            if (AudioLabService.snapshot.running && speechText.text.isNotBlank()) {
                startService(Intent(this, AudioLabService::class.java).setAction(AudioLabService.SPEAK)
                    .putExtra("text", speechText.text.toString())
                    .putExtra("sid", speaker.selectedItemPosition)
                    .putExtra("speed", speeds[speed.selectedItemPosition]))
            }
        }
        stopSpeech = button(ttsRow, "Стоп речи") { command(AudioLabService.STOP_SPEECH) }
        ttsDetails = text(ttsPanel, "Синтез не запущен", 13, false).apply { typeface = Typeface.MONOSPACE }
        text(ttsPanel, "Первый запуск включает загрузку модели. TRACK_FIRST_WRITE — первый принятый PCM, не акустическая задержка. Стоп речи прерывает незавершённый замер.", 12, false, muted)
        val meters = foldedSection(manual, "Уровни микрофона и динамика")
        micText = text(meters, "Микрофон: — dBFS", 16, true)
        micMeter = meter(meters)
        refText = text(meters, "Генерируемый PCM: — dBFS", 16, true)
        refMeter = meter(meters)
        text(meters, "MIC — после системной обработки. REF — цифровой тестовый сигнал, не аппаратный loopback.", 12, false, muted)
        val tests = foldedSection(manual, "Замер 10 секунд")
        measure = button(row(tests), "Начать замер") { command(AudioLabService.MEASURE) }
        result = text(tests, "Замер не запущен", 14, true)
        text(tests, "Для сравнения AEC off/on не меняйте громкость и положение телефона. Во время замера echo-only молчите.", 13, false, muted)
        val speech = foldedSection(manual, "Запись для GigaAM")
        text(speech, "Записывается PCM микрофона после Android AEC. 10 с в памяти; WAV в Download/HonorAudioLab только по кнопке. Стоп удаляет несохранённую запись. Не меняйте громкость во время теста.", 13, false, muted)
        capture = button(row(speech), "Записать 10 с") { command(AudioLabService.CAPTURE) }
        export = button(row(speech), "Сохранить WAV") { command(AudioLabService.EXPORT) }
        sampleText = text(speech, "Запись не начата", 14, true)
        val telem = foldedSection(panel(), "Диагностика")
        details = text(telem, "", 13, false).apply { typeface = Typeface.MONOSPACE }
        render(AudioLabService.snapshot)
    }
    private fun historyAvailable() =
        !AudioLabService.snapshot.running && !startPending && !historyBusy.get()
    private fun showHistory() {
        if(!historyAvailable()||!historyBusy.compareAndSet(false,true))return
        Thread({
            val result=runCatching {
                val dir=java.io.File(filesDir,"conversations")
                if(!dir.isDirectory)emptyList() else ConversationStore(dir).allTopics()
            }
            historyBusy.set(false)
            runOnUiThread {
                if(isFinishing||isDestroyed)return@runOnUiThread
                result.fold({ topics ->
                    if(topics.isEmpty())Toast.makeText(this,"Нет сохранённых бесед",Toast.LENGTH_SHORT).show()
                    else android.app.AlertDialog.Builder(this).setTitle("Беседы")
                        .setItems(topics.map { it.title+" ("+it.turns.size+")" }.toTypedArray()){_,index->
                            val topic=topics[index]
                            val view=ScrollView(this)
                            val body=TextView(this).apply{
                                setPadding(dp(16),dp(8),dp(16),dp(8))
                                text=buildString{
                                    if(topic.turns.size>50)append("Последние 50 вопросов. Полная история в ZIP.\n\n")
                                    topic.turns.takeLast(50).forEach { turn ->
                                        append("Вопрос: ").append(turn.question).append("\nОтвет: ").append(turn.answer)
                                        append("\nСтатус: ").append(turn.status).append("\n\n")
                                    }
                                }
                            }
                            view.addView(body)
                            android.app.AlertDialog.Builder(this).setTitle(topic.title).setView(view).setPositiveButton("Закрыть",null).show()
                        }.setNegativeButton("Закрыть",null).show()
                },{Toast.makeText(this,"Ошибка чтения памяти",Toast.LENGTH_LONG).show()})
            }
        },"history-view").start()
    }
    @Deprecated("Android Activity result API")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode==760){
            val source=data?.data ?: return
            if(resultCode!=RESULT_OK)return
            runCatching { ModelSpec.importAlisa(this,contentResolver.openInputStream(source)); recreate() }
                .onFailure { Toast.makeText(this,it.message,Toast.LENGTH_LONG).show() }
            return
        }
        if(requestCode !in listOf(HISTORY_EXPORT,HISTORY_IMPORT)||resultCode!=RESULT_OK)return
        val uri=data?.data ?:return
        if(!historyAvailable()||!historyBusy.compareAndSet(false,true))return
        val root=java.io.File(filesDir,"conversations").toPath()
        Thread({
            val result=runCatching {
                if(requestCode==HISTORY_EXPORT){
                    val n=contentResolver.openOutputStream(uri,"w")?.use { HistoryBackup.exportTo(root,it) }
                        ?:error("Не удалось открыть файл")
                    "Экспортировано бесед: $n"
                }else{
                    val r=contentResolver.openInputStream(uri)?.use { HistoryBackup.importFrom(root,it) }
                        ?:error("Не удалось открыть файл")
                    "Добавлено бесед: ${r.added}. Уже существующих пропущено: ${r.skipped}."
                }
            }
            historyBusy.set(false)
            runOnUiThread { if(!isFinishing&&!isDestroyed)
                Toast.makeText(this,result.getOrElse { "Ошибка архива: ${it.message ?: it.javaClass.simpleName}" },Toast.LENGTH_LONG).show() }
        },"history-backup").start()
    }
    private fun startLab() {
        if (AudioLabService.snapshot.running || startPending || historyBusy.get()) return
        val missing = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            missing += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            missing += Manifest.permission.POST_NOTIFICATIONS
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), 10)
            Toast.makeText(this, "Разрешите доступ, затем снова нажмите Старт", Toast.LENGTH_LONG).show()
            return
        }
        if (!getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            Toast.makeText(this, "Включите уведомления приложения в настройках Android", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(this, AudioLabService::class.java).setAction(AudioLabService.START)
            .putExtra("aec", aec.isChecked).putExtra("communication", communication.isChecked)
            .putExtra("lowLatency", lowLatency.isChecked)
        startPending = true
        try {
            startForegroundService(intent)
            handler.postDelayed({ startPending = false }, 3000)
        } catch (e: Exception) {
            startPending = false
            Toast.makeText(this, "Ошибка запуска: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
    private fun command(action: String) {
        if (!AudioLabService.snapshot.running) return
        startService(Intent(this, AudioLabService::class.java).setAction(action))
    }
    private fun render(s: LabSnapshot) {
        if (s.running || s.error != null) startPending = false
        val active = s.running
        val measuring = s.measurement?.let { !it.finished } == true && active
        val recording = s.sample?.let { !it.finished } == true && active
        val busy = measuring || recording || s.exporting || s.vadActive || s.cueBusy || s.autoActive
        clearHistory.isEnabled=historyAvailable()
        historyView.isEnabled=historyAvailable()
        historyExport.isEnabled=historyAvailable()
        historyImport.isEnabled=historyAvailable()
        bridgeMode.isEnabled=!s.autoActive
        barge.isEnabled=!s.autoActive
        endWord.isEnabled=!s.autoActive
        commandWait.isEnabled=!s.autoActive
        waitNotice.isEnabled=!s.autoActive
        autoToken.isEnabled = !s.autoActive && bridgeMode.isChecked
        pasteToken.isEnabled = !s.autoActive && bridgeMode.isChecked
        autoStart.isEnabled = active && !busy && !s.wakeActive && !s.speechPending && !s.playing
        autoStop.isEnabled = active && (s.autoActive || s.autoReport.startsWith("AUTO=ERROR"))
        val autoLines = s.autoReport.lines()
        val headline = autoLines.firstOrNull().orEmpty()
        val autoError = headline.substringAfter("; AUTO_ERROR=", "").takeUnless { it.isBlank() || it == "—" }
        autoDetails.text = buildString {
            append(headline.substringBefore("; ASR_READY_MS="))
            append("\nKWS=${s.wakeState}; VAD=${s.vadState}")
            autoError?.let { append("\nОшибка: ").append(it) }
            autoLines.drop(1).filter { it.startsWith("TOPIC:") || it.startsWith("TEXT:") || it.startsWith("ANSWER:") }.filterNot { it.endsWith(": —") }.forEach { append("\n").append(it) }
        }
        state.text = if (active && s.autoActive) "МИКРОФОН ВКЛЮЧЁН • АВТО-РЕЖИМ" else if (active && s.wakeActive && s.wakeProbe) "МИКРОФОН ВКЛЮЧЁН • ПРОИЗНОШЕНИЕ" else if (active && s.wakeActive) "МИКРОФОН ВКЛЮЧЁН • ТЕСТ KWS" else if (active && s.vadActive) "МИКРОФОН ВКЛЮЧЁН • ТЕСТ VAD" else if (recording) "МИКРОФОН ВКЛЮЧЁН • ЗАПИСЬ WAV В ПАМЯТИ" else s.status
        state.setTextColor(if (active) teal else if (s.error == null) muted else Color.rgb(166,42,39))
        for (view in listOf(aec, communication, lowLatency, start)) view.isEnabled = !active && !startPending && !historyBusy.get()
        stop.isEnabled = active || startPending
        playback.isEnabled = active && !s.playing && !busy && !s.speechPending
        voice.isEnabled = active && !s.playing && !busy && !s.speechPending
        pause.isEnabled = active && s.playing && !busy && !s.speechPending
        speak.isEnabled = active && !s.playing && !busy && !s.speechPending
        stopSpeech.isEnabled = active && s.speechPending
        speaker.isEnabled = !s.speechPending
        speed.isEnabled = !s.speechPending
        speechText.isEnabled = !s.speechPending
        ttsDetails.text = s.speech.ifBlank { "Синтез не запущен" }
        measure.isEnabled = active && !s.wakeActive && !busy && (!s.speechPending || s.playing)
        capture.isEnabled = active && !s.wakeActive && !busy && (!s.speechPending || s.playing)
        export.isEnabled = active && !s.wakeActive && !busy && s.sample?.finished == true
        vadArm.isEnabled = active && !s.wakeActive && !busy && (!s.speechPending || s.playing)
        vadCancel.isEnabled = active && (s.vadActive || s.vadExportable || s.cueBusy) && !s.exporting
        vadExport.isEnabled = active && !s.wakeActive && !busy && s.vadExportable
        vadMargin.isEnabled = !s.vadActive && !s.wakeActive
        vadEou.isEnabled = !s.vadActive && !s.wakeActive
        fastWake.isEnabled = !s.wakeActive && !s.vadActive && !s.cueBusy
        wakeName.isEnabled = !s.wakeActive && !s.vadActive && !s.cueBusy
        cueLevel.isEnabled = !s.wakeActive && !s.vadActive && !s.cueBusy
        wakeArm.isEnabled = active && !busy && !s.wakeActive
        wakeProbe.isEnabled = active && !busy && !s.wakeActive && !s.playing && !s.speechPending
        wakeCancel.isEnabled = active && (s.wakeActive || s.wakeState == "PROBE_DONE")
        val wakeLabel = when (s.wakeState) {
            "LOADING" -> "Загрузка модели"
            "LISTENING" -> if (s.wakeProbe) "ПРОИЗНЕСИТЕ ТЕСТОВУЮ ФРАЗУ" else "СЛУШАЮ ФРАЗУ"
            "PROBE_DONE" -> "Диагностика готова — активации нет"
            "PAUSED" -> "Пауза KWS: воспроизводится звук"
            "HIT_PENDING", "DETECTED" -> if (s.cueBusy && !s.vadExportable && !s.vadActive)
                "Фраза подтверждена — дождитесь сигнала и ГОВОРИТЕ" else "Фраза подтверждена"
            "EARLY_REJECTED" -> "Ранняя гипотеза не подтверждена — повторите тест"
            "TIMEOUT" -> "Время ожидания истекло"
            "CANCELLED" -> "KWS отменён"
            "ERROR" -> "Ошибка KWS"
            else -> "KWS не запущен"
        }
        wakeText.text = wakeLabel + "\n" + s.wakeReport + "\n" + s.cueReport
        val vadLabel = when (s.vadState) {
            "CALIBRATING" -> "Калибровка — молчите"
            "WAITING" -> "ГОВОРИТЕ"
            "CANDIDATE" -> "Проверяем звук — продолжайте говорить"
            "RECORDING" -> "Речь — замолчите для завершения"
            "DONE" -> "Фраза готова — можно сохранить WAV"
            "LIMIT" -> "Лимит 25 с — фраза обрезана"
            "TIMEOUT" -> "Нет речи — повторите тест"
            "CANCELLED" -> "Отменено"
            else -> "VAD не запущен"
        }
        vadText.text = vadLabel + "\n" + s.vadReport +
            if (s.exportStatus.isBlank()) "" else "\n${s.exportStatus}"
        val rec = s.sample
        sampleText.text = (if (rec == null) "Запись не начата" else
            "${if (rec.finished) "Готово" else "Запись…"}: ${rec.collected}/${rec.target} • ${db(rec.db)} dBFS\n" +
            "Вывод: ${rec.mode} • громкость: ${rec.volume}") +
            if (s.exportStatus.isBlank()) "" else "\n${s.exportStatus}"
        micText.text = "MIC (после Android): ${db(s.micDb)} dBFS"
        refText.text = "Тестовый PCM: ${db(s.refDb)} dBFS"
        micMeter.progress = meterValue(s.micDb)
        refMeter.progress = meterValue(s.refDb)
        result.text = s.measurement?.let { m ->
            val secs = m.collected.toDouble()/RATE
            if (m.finished) "Готово: ${db(m.db)} dBFS за 10 с"
            else "${"%.1f".format(Locale.US, secs)} / 10 с • ${db(m.db)} dBFS" +
                if (!active) " (прерван)" else ""
        } ?: "Замер не запущен"
        if (s.autoActive) {
            for (view in listOf(playback,voice,pause,speak,stopSpeech,speaker,speed,speechText,measure,capture,export,
                vadArm,vadCancel,vadExport,vadMargin,vadEou,wakeName,fastWake,cueLevel,wakeArm,wakeProbe,wakeCancel))
                view.isEnabled = false
        }
        details.text = diagnostic(s)
    }
    private fun diagnostic(s: LabSnapshot): String = listOf(
        "Источник: " + if (s.config.communicationSource) "VOICE_COMMUNICATION" else "MIC",
        "Запрошенный AEC: ${s.config.requestAec}",
        "AEC: ${s.aec}",
        "Вход: ${s.captureRoute}",
        "Выход: ${s.playbackRoute}",
        "PCM: 16000 Hz · mono · 16 bit / 20 ms",
        "Режим Track: ${s.performanceMode} (запрос lowLatency=${s.config.lowLatency})",
        "Буферы (samples): in=${s.captureBuffer}, out=${s.playbackBuffer}",
        "Громкость связи: ${s.systemVolume}",
        "MIC peak: ${s.micPeak} / 32768; clipping=${s.clipped}",
        "Отсчёты: rx=${s.captureSamples}; tx=${s.playbackSamples}",
        "Partial read/write: ${s.partialReads}/${s.partialWrites}",
        "Underruns вывода: ${s.underruns}",
        "Тип воспроизведения: ${s.playbackKind}",
        "Запись: ${s.sample?.let { "${it.collected}/${it.target}; RMS=${db(it.db)} dBFS; ${it.mode}; volume=${it.volume}" } ?: "—"}",
        "Экспорт: ${s.exportStatus.ifBlank { "—" }}",
        "Ошибка: ${s.error ?: "—"}",
        s.speech.ifBlank { "TTS: —" },
        s.vadReport.ifBlank { "VAD=IDLE" },
        s.wakeReport.ifBlank { "KWS=IDLE" },
        s.cueReport.ifBlank { "CUE: —" },
        s.autoReport
    ).joinToString("\n")
    private fun copyReport() {
        val s = AudioLabService.snapshot
        val m = s.measurement
        val report = "Honor Audio Lab 0.7.7\n${s.status}\n${diagnostic(s)}\n" +
            "MIC=${db(s.micDb)} dBFS REF=${db(s.refDb)} dBFS\n" +
            if (m != null) "measurement=${db(m.db)} dBFS, samples=${m.collected}/${m.target}" else "measurement=none"
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Audio Lab report", report))
        Toast.makeText(this, "Отчёт без записей звука скопирован", Toast.LENGTH_SHORT).show()
    }
    private fun db(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun meterValue(v: Double) = ((v.coerceIn(-60.0,0.0)+60)*100/60).toInt()
    private fun panel(): LinearLayout {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = GradientDrawable().apply {
                setColor(Color.WHITE); cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.rgb(221,231,229))
            }
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(12); root.addView(p, lp); return p
    }
    /** Manual lab panels keep their existing widgets and state but start collapsed. */
    private fun foldedSection(parent: LinearLayout, title: String): LinearLayout {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val header = Button(this).apply {
            text = "▸ $title"
            isAllCaps = false
            textSize = 15f
            minHeight = dp(48)
            gravity = android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START
            setOnClickListener {
                val expanded = body.visibility != View.VISIBLE
                body.visibility = if (expanded) View.VISIBLE else View.GONE
                text = if (expanded) "▾ $title" else "▸ $title"
            }
        }
        parent.addView(header, LinearLayout.LayoutParams(-1,-2))
        parent.addView(body, LinearLayout.LayoutParams(-1,-2))
        return body
    }
    private fun row(p: LinearLayout) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        p.addView(this, LinearLayout.LayoutParams(-1,-2))
    }
    private fun text(p: LinearLayout, value: String, size: Int, bold: Boolean, color: Int = ink): TextView =
        TextView(this).apply {
            text = value; textSize = size.toFloat(); setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0,dp(3),0,dp(3)); p.addView(this)
        }
    private fun saveAutoOptions(){
        getSharedPreferences("auto77",MODE_PRIVATE).edit()
            .putInt("seconds",secondsOptions.getOrElse(commandWait.selectedItemPosition){10})
            .putInt("notice",waitNotice.selectedItemPosition)
            .putInt("margin",vadMargin.selectedItemPosition)
            .putInt("eou",vadEou.selectedItemPosition).apply()
    }
    override fun onPause(){super.onPause();if(::vadEou.isInitialized)saveAutoOptions()}
    private fun check(p: LinearLayout, label: String, checked: Boolean) = CheckBox(this).apply {
        text = label; isChecked = checked; setTextColor(ink); p.addView(this)
    }
    private fun button(p: LinearLayout, label: String, action: () -> Unit): Button = Button(this).apply {
        text = label; isAllCaps = false; setOnClickListener { action() }
        minHeight = dp(48); textSize = 14f
        p.addView(this, LinearLayout.LayoutParams(0,-2,1f))
    }
    private fun meter(p: LinearLayout) = ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply {
        max = 100; p.addView(this, LinearLayout.LayoutParams(-1,dp(12)))
    }
    override fun onStart() {
        super.onStart()
        if(AudioLabService.snapshot.running)runCatching { command(AudioLabService.UI_VISIBLE) }
        handler.post(refresh)
    }
    override fun onStop() {
        // Only the explicitly started automatic session stays active offscreen.
        handler.removeCallbacksAndMessages(null)
        if(AudioLabService.snapshot.running || startPending)
            runCatching { startService(Intent(this, AudioLabService::class.java).setAction(AudioLabService.UI_HIDDEN)) }
        startPending = false
        super.onStop()
    }
}

package com.eayd.arkive.ai

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.eayd.arkive.i18n.AppLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale

/**
 * Ses motorunda telefonda çalışan (internet gerektirmeyen) sesi seçer. İnternetli telefon sesinde özet metni ses
 * motorunun şirketine giderdi; bu dilde yalnızca böyle ses varsa kullanıcıdan ses paketini indirmesi istenir.
 */
object SpeechVoices {

    /**
     * Motoru [locale] diline ve telefonda çalışan bir sese ayarlar; kullanıcı bir ses seçtiyse ([preferred]) ve o ses
     * hala yüklüyse onu kullanır. true dönerse okumaya hazırdır; false dönerse bu dilde telefonda çalışan ses yoktur.
     */
    fun useLocal(engine: TextToSpeech, locale: Locale, preferred: String? = null): Boolean {
        val result = engine.setLanguage(locale)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) return false
        val voices = allVoices(engine)
        val infos = voices.map(::info)
        val chosen = SpeechText.pickVoice(infos, iso3(locale), locale.country.ifEmpty { null }, preferred)
        if (chosen != null && engine.setVoice(voices[infos.indexOf(chosen)]) == TextToSpeech.SUCCESS) return true
        // Motor ses listesi vermiyorsa ya da ses değiştirilemediyse motorun seçtiği sese bakılır.
        val current = runCatching { engine.voice }.getOrNull()
        return current?.isNetworkConnectionRequired != true
    }

    /** [locale] dilinde, internet gerektirmeyen ve yüklü sesler; en iyisi başta. */
    fun localVoices(engine: TextToSpeech, locale: Locale): List<Voice> {
        val voices = allVoices(engine)
        val infos = voices.map(::info)
        return SpeechText.localVoices(infos, iso3(locale), locale.country.ifEmpty { null })
            .map { voices[infos.indexOf(it)] }
    }

    private fun allVoices(engine: TextToSpeech): List<Voice> =
        runCatching { engine.voices }.getOrNull()?.filterNotNull().orEmpty().sortedBy { it.name }

    private fun info(voice: Voice) = SpeechText.VoiceInfo(
        name = voice.name,
        language = iso3(voice.locale),
        country = voice.locale.country,
        network = voice.isNetworkConnectionRequired,
        installed = TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features.orEmpty(),
        quality = voice.quality,
        latency = voice.latency,
    )

    /** Dilin üç harfli kodu ("tr" ve "tur" aynı dil sayılsın diye). */
    private fun iso3(locale: Locale): String = runCatching { locale.isO3Language }.getOrNull() ?: locale.language
}

/**
 * Seslendirme tercihleri: okuma hızı ve okuma sesi. Ses seçimi [NATURAL] (telefonda çalışan doğal ses, varsayılan),
 * [PHONE_AUTO] (metin okuma motorunun en iyi yerel sesi) ya da metin okuma motorundaki bir sesin adıdır.
 */
object SpeechSettings {
    const val PREFS = "summary_speech"
    const val KEY_SPEED = "speed"
    private const val KEY_VOICE = "voice"

    /** Telefonda çalışan doğal ses (EMA Lightning, [EmaTts]). */
    const val NATURAL = "@dogal"

    /** Metin okuma motorunun en iyi yerel sesi. */
    const val PHONE_AUTO = "@telefon"

    private val _voice = MutableStateFlow(NATURAL)
    private var loaded = false

    /** Seçilen ses; hiç seçilmediyse [NATURAL]. */
    fun voice(context: Context): StateFlow<String> {
        load(context)
        return _voice.asStateFlow()
    }

    fun choice(context: Context): String {
        load(context)
        return _voice.value
    }

    /** Doğal ses yalnızca Türkçe okur; İngilizce özetler metin okuma motoruyla okunur. */
    fun useNatural(context: Context, language: AppLanguage): Boolean =
        language == AppLanguage.Turkish && choice(context) == NATURAL

    /** Telefonda okunacak sesin adı; null ise en iyi yerel ses. */
    fun phoneVoice(context: Context): String? = choice(context).takeUnless { it.startsWith("@") }

    fun setVoice(context: Context, value: String) {
        load(context)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_VOICE, value)
            .apply()
        _voice.value = value
    }

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _voice.value = prefs.getString(KEY_VOICE, null)?.takeUnless { it == "@sunucu" } ?: NATURAL
        loaded = true
    }
}

/**
 * Okuma sesi penceresi için: doğal ses modelinin uygulamada olup olmadığına bakar, metin okuma motorundaki yerel
 * sesleri listeler ve seçilen sesle kısa bir deneme metni okur. [open] ile açılır, [close] ile kapanır.
 */
class VoicePreview(context: Context, private val language: AppLanguage) {

    data class Option(val name: String, val quality: Int)

    /** Metin okuma motorunun sesleri. */
    sealed interface State {
        data object Loading : State
        data object NoEngine : State
        data object NoVoice : State
        data class Ready(val voices: List<Option>) : State
    }

    /** Doğal ses: İngilizce özette gösterilmez; [Missing] model dosyaları uygulamaya eklenmemiş. */
    enum class Natural { Hidden, Available, Missing }

    private val appContext = context.applicationContext
    private val _state = MutableStateFlow<State>(State.Loading)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _natural = MutableStateFlow(
        when {
            language != AppLanguage.Turkish -> Natural.Hidden
            EmaTts.isInstalled(appContext) -> Natural.Available
            else -> Natural.Missing
        },
    )
    val natural: StateFlow<Natural> = _natural.asStateFlow()

    /** Okunan seçenek ([SpeechSettings.NATURAL], [SpeechSettings.PHONE_AUTO] ya da ses adı); okuma yoksa null. */
    private val _playing = MutableStateFlow<String?>(null)
    val playing: StateFlow<String?> = _playing.asStateFlow()

    private var tts: TextToSpeech? = null
    private val main = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val naturalSpeech = lazy {
        NaturalSpeech(
            appContext,
            attributes,
            object : NaturalSpeech.Listener {
                override fun onSentence(index: Int) = Unit
                override fun onFinished() = finished(SpeechSettings.NATURAL)
                override fun onFailed(index: Int) {
                    _natural.value = Natural.Missing
                    finished(SpeechSettings.NATURAL)
                }
            },
        )
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) = Unit

        override fun onDone(utteranceId: String) {
            main.post { finished(utteranceId) }
        }

        @Deprecated("Eski Android sürümleri bunu çağırır.")
        override fun onError(utteranceId: String) {
            main.post { finished(utteranceId) }
        }

        override fun onError(utteranceId: String, errorCode: Int) {
            main.post { finished(utteranceId) }
        }
    }

    fun open() {
        if (tts != null) return
        tts = TextToSpeech(appContext) { status -> main.post { onInit(status) } }
    }

    private fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            _state.value = State.NoEngine
            return
        }
        engine.setAudioAttributes(attributes)
        engine.setOnUtteranceProgressListener(progress)
        engine.setLanguage(language.locale)
        val voices = SpeechVoices.localVoices(engine, language.locale)
        _state.value = if (voices.isEmpty()) State.NoVoice else State.Ready(voices.map { Option(it.name, it.quality) })
    }

    /** [choice] sesiyle deneme metnini okur; aynı ses okunuyorsa durdurur. */
    fun toggle(choice: String) {
        val wasPlaying = _playing.value
        stopAll()
        if (wasPlaying == choice) return
        if (choice == SpeechSettings.NATURAL) {
            naturalSpeech.value.play(listOf(SpeechReading.spoken(sample(language), language)), 0)
            _playing.value = choice
            return
        }
        val engine = tts ?: return
        if (_state.value !is State.Ready) return
        if (!SpeechVoices.useLocal(engine, language.locale, choice.takeUnless { it.startsWith("@") })) return
        engine.speak(SpeechReading.spoken(sample(language), language), TextToSpeech.QUEUE_FLUSH, null, choice)
        _playing.value = choice
    }

    private fun stopAll() {
        tts?.stop()
        if (naturalSpeech.isInitialized()) naturalSpeech.value.stop()
        _playing.value = null
    }

    private fun finished(choice: String) {
        _playing.update { if (it == choice) null else it }
    }

    fun close() {
        stopAll()
        if (naturalSpeech.isInitialized()) naturalSpeech.value.release()
        tts?.shutdown()
        tts = null
    }

    companion object {
        /** Deneme metni sesin dilinde; sayılar ve tarih, okunuş düzeltmesini de duyursun diye. */
        fun sample(language: AppLanguage): String = when (language) {
            AppLanguage.Turkish ->
                "Merhaba, özetleriniz bu sesle okunacak. " +
                    "Toplantı 14.01.2027 Perşembe saat 13.30'da, bütçe ise 1.250,50 TL."
            AppLanguage.English ->
                "Hello, your summaries will be read in this voice. The meeting is on Thursday, January 14 at 1:30 PM."
        }
    }
}

package com.ussdpay.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import timber.log.Timber
import java.util.*
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/**
 * Voice feedback engine — speaks USSD responses and status updates
 * to the blind user via Android Text-to-Speech.
 *
 * Supports English and Hindi. More languages to be added.
 */
class VoiceFeedbackEngine(context: Context) {

    private var tts: TextToSpeech? = null
    private var isReady = false
    private var currentLocale: Locale = Locale("en", "IN") // Indian English

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(currentLocale)
                isReady = result != TextToSpeech.LANG_MISSING_DATA
                        && result != TextToSpeech.LANG_NOT_SUPPORTED
                if (isReady) {
                    tts?.setSpeechRate(0.9f) // Slightly slower for clarity
                    Timber.d("TTS initialized: $currentLocale")
                } else {
                    Timber.w("TTS language not supported: $currentLocale")
                }
            } else {
                Timber.e("TTS initialization failed with status: $status")
            }
        }
    }

    /**
     * Speak text aloud. Fire-and-forget.
     */
    fun speak(text: String) {
        if (!isReady) {
            Timber.w("TTS not ready, skipping: $text")
            return
        }
        Timber.d("Speaking: $text")
        tts?.speak(text, TextToSpeech.QUEUE_ADD, null, UUID.randomUUID().toString())
    }

    /**
     * Speak text and wait for completion (suspending).
     */
    suspend fun speakAndWait(text: String): Unit = suspendCoroutine { cont ->
        if (!isReady) {
            Timber.w("TTS not ready, skipping: $text")
            cont.resume(Unit)
            return@suspendCoroutine
        }

        val utteranceId = UUID.randomUUID().toString()
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) {
                if (id == utteranceId) cont.resume(Unit)
            }
            override fun onError(id: String?) {
                if (id == utteranceId) cont.resume(Unit)
            }
        })
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
    }

    /**
     * Speak a USSD flow result in natural language.
     */
    fun speakBalance(balance: String?, rawResponse: String) {
        if (balance != null) {
            speak("Your account balance is rupees $balance")
        } else {
            speak("Balance check result: $rawResponse")
        }
    }

    fun speakTransferResult(success: Boolean, amount: String?, recipient: String, txnId: String?) {
        if (success) {
            val msg = buildString {
                append("Payment successful. ")
                if (amount != null) append("Rupees $amount sent to $recipient. ")
                if (txnId != null) append("Transaction ID is $txnId")
            }
            speak(msg)
        } else {
            speak("Payment failed to $recipient. Please try again.")
        }
    }

    fun speakError(error: String?) {
        speak("An error occurred: ${error ?: "Unknown error"}. Please try again.")
    }

    /**
     * Switch language.
     */
    fun setLanguage(locale: Locale) {
        currentLocale = locale
        tts?.setLanguage(locale)?.let { result ->
            isReady = result != TextToSpeech.LANG_MISSING_DATA
                    && result != TextToSpeech.LANG_NOT_SUPPORTED
            Timber.d("TTS language changed to $locale, ready=$isReady")
        }
    }

    fun setHindi() = setLanguage(Locale("hi", "IN"))
    fun setEnglish() = setLanguage(Locale("en", "IN"))

    fun stop() {
        tts?.stop()
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
        tts = null
        isReady = false
    }
}

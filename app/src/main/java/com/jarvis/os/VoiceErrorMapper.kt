package com.jarvis.os

import android.speech.SpeechRecognizer
import java.io.EOFException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Maps raw network, WebSocket, audio, and SpeechRecognizer errors to clean, user-friendly Arabic messages
 * plus deterministic recovery actions.
 */
object VoiceErrorMapper {
    enum class RecoveryAction {
        RETRY_BACKOFF,
        FALLBACK_MODEL,
        PROMPT_PERMISSION,
        SILENT_RESTART,
        USER_STOP
    }

    fun mapThrowable(t: Throwable?): String = when (t) {
        is UnknownHostException -> "لا يوجد اتصال بالإنترنت حالياً — تحقق من الشبكة وحاول مجدداً."
        is SocketTimeoutException -> "انتهت مهلة الاتصال بالخادم — الشبكة بطيئة حالياً."
        is SocketException, is EOFException -> "انقطع الاتصال مؤقتاً — يمكنك إعادة المحاولة الآن."
        is SSLException -> "تعذر تأمين الاتصال بالخادم — تحقق من الوقت والتاريخ أو الشبكة."
        is SecurityException -> "مطلوب إذن الميكروفون أو الاتصال لإتمام هذه الخطوة."
        is IllegalStateException -> "الميكروفون مشغول بتطبيق آخر حالياً — حاول بعد لحظة."
        else -> "حدث خلل مؤقت في الاتصال الصوتي — أعد المحاولة."
    }

    fun isRetryableNetwork(t: Throwable?): Boolean =
        t is SocketException || t is EOFException || t is SocketTimeoutException

    fun isSpeechSilence(errorCode: Int): Boolean =
        errorCode == SpeechRecognizer.ERROR_NO_MATCH ||
            errorCode == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
            errorCode == 6 || errorCode == 7

    fun mapWebSocketCloseCode(code: Int): Pair<String, RecoveryAction> = when (code) {
        1000 -> "انتهى البث الحي." to RecoveryAction.USER_STOP
        1006 -> "انقطع الاتصال مؤقتاً — جاري إعادة الربط." to RecoveryAction.RETRY_BACKOFF
        1007 -> "بيانات جلسة غير صالحة — حاول إعادة البدء." to RecoveryAction.USER_STOP
        1008 -> "انتهت المهلة أو النموذج غير متاح حالياً." to RecoveryAction.FALLBACK_MODEL
        1011 -> "خطأ مؤقت في خادم Gemini — جاري إعادة المحاولة." to RecoveryAction.RETRY_BACKOFF
        else -> "انقطع البث الحي ($code)." to RecoveryAction.USER_STOP
    }

    fun mapSpeechRecognizerError(errorCode: Int): String = when (errorCode) {
        1, 2 -> "مشكلة مؤقتة في الشبكة أثناء التعرف على الصوت."
        3 -> "تعذر التقاط الصوت من الميكروفون."
        4 -> "خادم التعرف على الصوت مشغول حالياً."
        6 -> "انتهى وقت الانتظار بدون كلام — تكلّم بوضوح وحاول مرة أخرى."
        7 -> "لم ألتقط كلاماً واضحاً — جرّب إعادة النطق."
        8 -> "خدمة الصوت مشغولة حالياً — انتظر لحظة."
        9 -> "مطلوب إذن الميكروفون لتفعيل الاستماع الصوتي."
        else -> "تعذر التعرف على الصوت حالياً (كود: $errorCode)."
    }
}

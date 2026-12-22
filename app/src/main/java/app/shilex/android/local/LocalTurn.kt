package app.shilex.android.local

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.shilex.android.Diag
import app.shilex.android.assistant.VoiceService
import app.shilex.android.assistant.VoiceSession
import app.shilex.android.audio.MusicPause
import app.shilex.android.control.ControlService
import app.shilex.android.control.ControlSession
import app.shilex.android.control.LockedUse
import app.shilex.android.data.Network
import app.shilex.android.data.UsageStats
import app.shilex.android.wake.WakePhrase
import app.shilex.android.data.Settings
import app.shilex.android.learn.Habits
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What a local turn is doing, for the Home screen. */
enum class LocalPhase { Idle, Listening, Doing, Speaking }

/**
 * One request after the mic is tapped, handled on the phone: speech → [LocalRouter] →
 * [LocalActions] → a short spoken reply. Requests it doesn't know go to a Gemini session
 * with the words already heard. Speech is heard by the phone's own on-device recogniser if it
 * has one, else by Vosk offline ([OfflineSpeech]); the phone's network recogniser only if the
 * user allowed it in Settings (it sends the audio to its provider, usually Google).
 */
class LocalTurn private constructor(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val settings = Settings(context)
    private val actions = LocalActions(context)
    private val steps = StepRunner(context, actions, main)
    private val musicPause = MusicPause(context)
    private val offline = OfflineSpeech.get(context)
    private val listener = CommandListener(context, Events())
    private val voice = ReplyVoice(context, main) { afterSpeech() }
    private var heardAt = 0L
    private var heardFrom = 0L
    // After the mic is tapped, commands follow one another until the silence interval runs out ([ListenWindow]).
    private val personal = Personal(context, main, actions)
    private val briefer = app.shilex.android.notify.Briefer(context)
    private val wifi = WifiOffer(context, main, { reply(it) }, { handOff(it) })
    private val window = ListenWindow({ settings.listenSeconds * 1000L }, SystemClock::elapsedRealtime)
    private val expire = Runnable { listener.close().also { windowClosed() } }
    private var kind: String? = null
    private var freshNext = true
    private var typedTurn = false
    private var endAfterReply = false
    private var followUp = false // false until the first request after the mic tap was heard
    private var wifiFor: String? = null // a request waiting for the answer to "Shall I turn on Wi-Fi?"
    @Volatile private var mediaUntrusted = false
    private var afterSpeech: () -> Unit = {}

    @Volatile var active = false
        private set

    private val _phase = MutableStateFlow(LocalPhase.Idle)
    val phase: StateFlow<LocalPhase> = _phase.asStateFlow()

    /** A Home-screen quick action: runs [command] at once, without speech. */
    fun runNow(command: LocalCommand): String {
        val result = runCatching { actions.run(command) }.getOrElse { LocalResult("That didn't work.") }
        if (!result.handOff) habits()?.record(command, hourNow())
        val reply = if (result.handOff) "Ask by voice for this one." else result.reply.ifEmpty { "Done." }
        ActivityLog.add(ActivityLog.Entry(command.label, reply, local = true))
        return reply
    }

    fun recogniser(): String? = listener.kind()

    /**
     * True if this turn took over; false means the caller should start Gemini as before.
     */
    fun start(): Boolean {
        if (active) return true
        val kind = recogniser() ?: return false.also { Diag.i("local: no allowed speech recogniser, using Gemini") }
        this.kind = kind
        followUp = false
        personal.newSession()
        active = true
        typedTurn = false
        endAfterReply = false
        freshNext = true
        mediaUntrusted = false
        _phase.value = LocalPhase.Listening
        VoiceService.start(context) // keeps listening alive in other apps
        musicPause.pause()
        warmUpVoice()
        main.postDelayed({ listen(kind) }, MIC_HANDOVER_MS)
        return true
    }

    /**
     * A typed request (Home or the orb's box): the same path as speech, phone first then Gemini,
     * without the microphone; the reply is spoken. A running Gemini chat gets it as the next turn.
     */
    fun typed(text: String) {
        if (VoiceSession.get(context).active) return VoiceSession.get(context).start(text)
        if (!active && text.isNotBlank()) begin(text, listenAfter = false)
    }

    /**
     * A phone-only command said during a Gemini chat (go back, tap Send): the chat ends and the
     * phone does it, then keeps listening for the next command as after a mic tap.
     */
    fun takeOver(text: String) {
        if (active) return
        kind = recogniser() ?: return
        begin(text, listenAfter = true)
    }

    private fun begin(text: String, listenAfter: Boolean) {
        active = true; typedTurn = !listenAfter; followUp = listenAfter
        endAfterReply = false; freshNext = true; mediaUntrusted = false
        heardAt = SystemClock.elapsedRealtime().also { heardFrom = it }
        warmUpVoice()
        main.postDelayed({ handle(listOf(text)) }, if (voice.ready) 0 else ReplyVoice.WARMUP_MS)
    }

    /** Says [text] aloud outside a turn (lock screen, a script that couldn't finish). */
    fun speak(text: String) {
        main.removeCallbacksAndMessages(SHUTDOWN)
        voice.notice(text)
    }

    /**
     * Opens listening again for the next command, with a fresh interval. Not after a typed request
     * or an ending command, not on a locked phone, and not while a video plays again (its speech
     * would be heard as commands): then listening ends until the mic is tapped.
     */
    private fun listenAgain() {
        val k = kind ?: recogniser()
        if (k == null || typedTurn || endAfterReply || LockedUse.locked(context) || musicPause.othersPlaying()) return finish()
        freshNext = true
        _phase.value = LocalPhase.Listening
        VoiceService.listeningTone()
        main.postDelayed({ listen(k) }, TONE_MS)
    }

    private fun listen(kind: String) {
        heardFrom = SystemClock.elapsedRealtime()
        listener.listen(kind)
    }

    /** The silence interval ran out: a short cue, and listening ends. */
    private fun windowClosed() {
        Diag.i("local: no command within the interval, stopped listening")
        VoiceService.stoppedTone()
        finish()
    }

    private fun next(step: ListenWindow.Next) {
        when (step) {
            is ListenWindow.Next.Rearm -> kind?.let { k -> main.postDelayed({ if (active) listen(k) }, step.afterMs) } ?: finish()
            ListenWindow.Next.Expire -> windowClosed()
            ListenWindow.Next.GiveUp -> reply(LocalResult("I can't hear you right now. Tap the mic to try again.")).also { endAfterReply = true }
        }
    }

    private inner class Events : CommandListener.Events {
        override fun ready() {
            window.ready(freshNext)
            freshNext = false
            main.removeCallbacks(expire)
            window.remainingMs()?.let { main.postDelayed(expire, it) }
        }

        override fun speechStarted() {
            window.speechStarted()
            main.removeCallbacks(expire) // the interval pauses while the user speaks
        }

        override fun heard(texts: List<String>) {
            heardAt = SystemClock.elapsedRealtime()
            main.removeCallbacks(expire)
            window.heard()
            handle(texts)
        }

        override fun nothingHeard() {
            main.removeCallbacks(expire)
            if (active) next(window.nothingHeard())
        }

        override fun failed(error: Int) {
            main.removeCallbacks(expire)
            if (active) next(window.failed())
        }

        override fun unavailable() = handOff(null)
    }

    private fun handle(texts: List<String>) {
        ControlService.instance?.overlay?.showListening(false)
        // Only the name ("Hey Shilex") with nothing asked: just listen once more.
        if (texts.isNotEmpty() && WakePhrase.onlyThePhrase(texts.first())) {
            Diag.i("local: heard only the name, listening again")
            reply(LocalResult("", followUp = true))
            return
        }
        val firstUtterance = !followUp || typedTurn
        followUp = true
        wifiFor?.let { pending ->
            wifiFor = null
            if (wifi.answer(texts, pending)) return
        }
        personal.before(texts)?.let { return reply(LocalResult(it)) }
        briefer.request(texts)?.let { return speakBriefing(it) }
        _phase.value = LocalPhase.Doing
        ControlSession.touch()
        val locked = LockedUse.locked(context)
        // Several requests in one sentence: all on the phone in order, or all to Gemini.
        when (val plan = Steps.plan(texts)) {
            is Steps.Plan.Local -> return if (locked && !plan.commands.all(LockedUse::allows)) unlockFirst() else runSteps(plan.commands)
            Steps.Plan.Mixed -> if (!mediaUntrusted) {
                Diag.i("local: several requests (${texts.take(3).joinToString(" | ") { Steps.shape(it) }}), not all on the phone, asking Gemini")
                return handOff(texts.firstOrNull())
            }
            Steps.Plan.Single -> Unit
        }
        // Phrases learned from earlier Gemini fallbacks run locally too.
        val command = actions.pick(texts) ?: personal.alias(texts) ?: habits()?.lookup(texts)
        if (command == null) texts.firstOrNull()?.let(personal::missed)
        if (command == null) texts.firstOrNull()?.let(personal::missed)
        // A follow-up that isn't a phone command may be someone else talking or a TV: it is ignored,
        // never sent to Gemini, unless the user addresses Shilex ("Shilex, what's the weather?").
        if (command == null && !firstUtterance && texts.none { HindiWords.latin(it).trim().lowercase().matches(Regex("^(hey |hi |ok |okay |yeah |a )?shilex\\b.*")) }) {
            Diag.i("local: follow-up wasn't a phone command, ignored")
            _phase.value = LocalPhase.Listening
            return next(window.nothingHeard()) // quietly, no tone: it may not have been the user
        }
        if (command == null && mediaUntrusted) {
            Diag.i("local: no local match while media played, not sending to Gemini")
            reply(LocalResult("Sorry, I didn't catch that. Tap the mic and try again."))
            return
        }
        if (command == null) {
            if (!app.shilex.android.data.Network.online(context)) {
                Diag.i("local: offline and no local match")
                reply(LocalResult("I didn't catch that offline. Try call, open app, volume, flashlight, timer, or alarm."))
                return
            }
            Diag.i("local: no local match, asking Gemini")
            handOff(texts.firstOrNull())
            return
        }
        if (locked && !LockedUse.allows(command)) return unlockFirst()
        if (command in ENDS || command is LocalCommand.PlayVideo || command == LocalCommand.SkipAd || command == LocalCommand.Media(MediaKey.Play)) endAfterReply = true
        readyAudio(command)
        val result = runCatching { actions.run(command, heardFrom) }.getOrElse {
            Diag.w("local: ${command.javaClass.simpleName} failed (${it.javaClass.simpleName})")
            LocalResult("Sorry, that didn't work.")
        }
        if (result.handOff) {
            Diag.i("local: ${command.javaClass.simpleName} needs Gemini")
            handOff(texts.firstOrNull())
            return
        }
        Diag.i("local: ${command.javaClass.simpleName} done in ${SystemClock.elapsedRealtime() - heardAt} ms")
        record(command, result)
        val question = personal.after(command, ok = !result.reply.startsWith("Sorry") && command !in ENDS)
        reply(if (question == null) result else result.copy(reply = question)) // the question alone: short, then listen
    }

    private fun unlockFirst() {
        Diag.i("local: refused, phone locked")
        reply(LocalResult(LockedUse.UNLOCK_FIRST))
    }

    /** A briefing, part by part; each part's messages count as heard only once it was spoken to the end. */
    private fun speakBriefing(plan: app.shilex.android.notify.Briefer.Plan) {
        afterSpeech = { NoisyGuard.release(context); listenAgain() }
        _phase.value = LocalPhase.Speaking
        NoisyGuard.watch(context) { voice.stop() } // headphones unplugged: pause, don't go on aloud
        val briefed = app.shilex.android.notify.Briefed.get(context)
        if (!voice.parts(plan.parts) { i -> plan.delivers.getOrNull(i)?.takeIf { it.isNotEmpty() }?.let(briefed::mark) }) finish()
    }

    private fun runSteps(commands: List<LocalCommand>) {
        Diag.i("local: ${commands.size} steps in one request")
        steps.run(commands, heardFrom, ::readyAudio, ::record, ::reply)
    }

    /**
     * Music commands talk to the player, so give its audio back first; "pause" keeps it paused.
     * "Cancel" resumes at the end of the turn, after the spoken "Okay" (resuming before it
     * made YouTube pause twice and stay paused).
     */
    private fun readyAudio(command: LocalCommand) = when {
        // The user chose to stop or leave the video: never press Play again for it.
        command == LocalCommand.Media(MediaKey.Pause) || command == LocalCommand.Home -> musicPause.release()
        command is LocalCommand.Media || command is LocalCommand.PlayVideo || command == LocalCommand.SkipAd -> musicPause.resume()
        else -> Unit
    }

    private fun record(command: LocalCommand, result: LocalResult) {
        UsageStats.commandDone(context, command.label, local = true, ok = !result.reply.startsWith("Sorry"), ms = SystemClock.elapsedRealtime() - heardFrom)
        habits()?.record(command, hourNow())
        ActivityLog.add(ActivityLog.Entry(command.label, result.reply.ifEmpty { "Done." }, local = true))
    }

    /** Speaks the reply, then listens for the next command ([listenAgain] decides if the window stays open). */
    private fun reply(result: LocalResult) {
        afterSpeech = ::listenAgain
        if (result.reply.isEmpty()) main.postDelayed({ afterSpeech() }, SETTLE_MS) else say(result.reply)
    }

    private fun handOff(text: String?) {
        // No internet: say so now (instead of silence while Gemini retries) and offer to turn on Wi-Fi.
        if (!Network.online(context)) {
            Diag.i("local: offline, Gemini not tried")
            if (typedTurn || ControlService.instance == null) return reply(LocalResult(Network.OFFLINE_REPLY))
            wifiFor = text.orEmpty()
            return reply(LocalResult("There's no internet. Shall I turn on Wi-Fi?"))
        }
        VoiceService.workingTone() // Gemini takes a moment: the user hears it was understood
        text?.let { habits()?.expect(it) }
        active = false
        _phase.value = LocalPhase.Idle
        musicPause.resume()
        VoiceSession.get(context).start(firstText = text)
    }

    private fun habits(): Habits? = if (settings.learning) Habits.get(context) else null

    private fun hourNow() = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)

    private fun finish() {
        main.removeCallbacks(expire)
        listener.close()
        ControlService.instance?.overlay?.showListening(false)
        active = false
        _phase.value = LocalPhase.Idle
        musicPause.resume()
        VoiceService.stop(context)
        main.postDelayed(::shutDownVoice, SHUTDOWN, VOICE_IDLE_MS)
    }

    private fun warmUpVoice() {
        main.removeCallbacksAndMessages(SHUTDOWN)
        voice.warmUp()
    }

    private fun say(reply: String) {
        _phase.value = LocalPhase.Speaking
        if (!voice.reply(reply)) {
            Diag.w("local: no voice for the reply")
            finish()
        }
    }

    private fun shutDownVoice() {
        if (active) return
        offline.release()
        voice.shutDown()
    }

    companion object {
        private const val MIC_HANDOVER_MS = 300L
        private const val TONE_MS = 250L
        private const val SETTLE_MS = 700L // the screen changes after a tap before listening again
        /** Commands after which listening closes. */
        private val ENDS = setOf(LocalCommand.Stop, LocalCommand.StopListening, LocalCommand.TurnOff, LocalCommand.HandsFreeOff)
        private const val VOICE_IDLE_MS = 5 * 60_000L // keeps the speech model and voice loaded
        private val SHUTDOWN = Any()

        @Volatile private var instance: LocalTurn? = null

        fun get(context: Context): LocalTurn = instance ?: synchronized(this) {
            instance ?: LocalTurn(context.applicationContext).also { instance = it }
        }
    }
}

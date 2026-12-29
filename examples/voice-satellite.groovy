// Voice satellite: keeps one "listen and answer" session waiting on the microphone of a voice satellite and plays the
// answers on a speaker of your choice. Made for ESPHome satellites without a speaker of their own.
//
// An example to adapt, only tried with one home-made satellite. The firmware is not included: besides the voice assistant
// it needs a switch that starts listening, see BOARD in the settings.
//
// Works with every set of default interpreters (Settings > Voice):
// - only the Local Command Interpreter: simple commands, no cloud service
// - only the Claude add-on
// - both, the local one first: Claude gets what the local one does not understand
// The set is read again for every session, so a change counts after the next request.
//
// What it does:
// - Request received: short chime and, if you like, a flicker of one light. Nothing heard: neither.
// - After an answer the satellite listens again without the wake word. A tick means your turn, a falling tone means
//   that it stopped listening.
// - "Yes" or "no" to a confirmation of the Claude add-on is carried out here, without asking Claude again. The Local
//   Command Interpreter handles the replies to its own questions itself.
// - Claude takes a while: "I need to check." (questions and longer requests), or "Hang on, I need to think." if the
//   add-on reports it on a channel, which its preview 0.2.0 does not do yet. The answer waits for the end of such a phrase; the phrase is not part of the conversation.
// - No answer at all: it says so, forgets the conversation and starts over.
// - Music on the speaker is paused for chime and answer, then faded back in. A silent speaker stays silent.
//
// Needs openHAB 5.3, the Groovy Scripting add-on, speech-to-text, text-to-speech and a default voice. English only.
//
// Set it up as a rule with one Groovy script (this file) and these triggers (Code tab). Use your own Item names, and
// leave out the triggers for what you do not have:
//
// triggers:
//   - {id: "1", type: core.SystemStartlevelTrigger, configuration: {startlevel: 100}}
//   - {id: "2", type: core.ItemStateUpdateTrigger, configuration: {itemName: Satellite_State, state: IDLE}}
//   - {id: "3", type: timer.GenericCronTrigger, configuration: {cronExpression: "20 * * * * ? *"}}
//   - {id: "4", type: core.ItemStateChangeTrigger, configuration: {itemName: Satellite_State, previousState: LISTENING, state: IDLE}}
//   - {id: "5", type: core.ItemStateChangeTrigger, configuration: {itemName: Satellite_State, state: LISTENING}}
//   - {id: "6", type: core.ItemCommandTrigger, configuration: {itemName: Speaker_Control}}   # speaker with Items
//   - {id: "7", type: core.ItemCommandTrigger, configuration: {itemName: Speaker_Volume}}    # speaker with Items
//   - {id: "8", type: core.ChannelEventTrigger, configuration: {channelUID: "anthropic:account:home:status"}}  # Claude
//
// Several satellites: one rule each, with its own NAME, SOURCE, BOARD and Items.
import groovy.json.JsonSlurper
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.openhab.core.audio.AudioFormat
import org.openhab.core.audio.AudioManager
import org.openhab.core.audio.AudioSink
import org.openhab.core.audio.AudioStream
import org.openhab.core.audio.ByteArrayAudioStream
import org.openhab.core.audio.FileAudioStream
import org.openhab.core.common.ThreadPoolManager
import org.openhab.core.events.EventPublisher
import org.openhab.core.items.ItemRegistry
import org.openhab.core.items.events.ItemCommandEvent
import org.openhab.core.items.events.ItemEventFactory
import org.openhab.core.library.types.OnOffType
import org.openhab.core.library.types.PercentType
import org.openhab.core.library.types.PlayPauseType
import org.openhab.core.library.types.StringType
import org.openhab.core.voice.VoiceManager
import org.openhab.core.voice.stt.STTEvent
import org.openhab.core.voice.stt.STTListener
import org.openhab.core.voice.stt.STTService
import org.openhab.core.voice.stt.STTServiceHandle
import org.openhab.core.voice.stt.SpeechRecognitionErrorEvent
import org.openhab.core.voice.stt.SpeechRecognitionEvent
import org.openhab.core.voice.text.HumanLanguageInterpreter
import org.openhab.core.voice.text.InterpreterContext
import org.openhab.core.voice.text.conversation.ConversationManager
import org.openhab.core.voice.text.conversation.ConversationRole
import org.openhab.core.voice.tts.TTSService
import org.openhab.core.voice.tts.Voice
import org.osgi.framework.FrameworkUtil
import org.slf4j.LoggerFactory

// ===== Settings: adapt these to your home =====
NAME = 'satellite'  // different for every satellite; letters, digits, '_' and '-' only
SOURCE = 'esphome:device:satellite:source:voice_assistant' // audio source (microphone) of the satellite
SINK = 'webaudio'                                          // audio sink (speaker) for the answers
// Items of the satellite, all with this prefix. Needed: State (String, "voice assistant" channel: IDLE, LISTENING, ...)
// and Listen (Switch, ON starts listening without the wake word). Optional Switches: Thinking and Speaking (lights of
// the satellite), Privacy (ON: no listening after an answer), AckSound (OFF: no sounds), AckLight (OFF: no flicker)
BOARD = 'Satellite_'
// Items of the speaker. Leave '' what it does not have. Without 'state' and 'control' music is not paused.
SPEAKER_ITEMS = [state: '',    // String or Player: PLAYING or PLAY while music plays, for example 'Speaker_State'
                 control: '',  // Player, for example 'Speaker_Control'
                 volume: '',   // Dimmer, for example 'Speaker_Volume'. Without it the audio sink is asked
                 group: '']    // Sonos only: current AV transport URI. No chimes and phrases while it is grouped
ANSWER_VOLUME = null // volume in percent for answers, or null: leave the volume as it is
CHIME_VOLUME = null  // the same for chimes
SOUNDS = '/etc/openhab/sounds/'       // folder of the three sounds; a missing file is left out
CHIME_FILE = SOUNDS + 'voice-ack.wav' // request received
TURN_FILE = SOUNDS + 'voice-listen.wav' // your turn: added to the end of an answer (16 bit, mono, 44100 Hz)
END_FILE = SOUNDS + 'voice-end.wav'   // stopped listening
ACK_LIGHT = [item: '', command: 'BREATHE'] // light that flickers, for example the alert channel of a Hue light
LIGHT_GROUP = ''     // group of all lights, for "the lights are on". Lights with a semantic tag are found without it
THINK_CHANNEL = 'anthropic:account:home:status' // reports that Claude has to think, if your Claude add-on has it; or ''

// Texts
CHECK_TEXT = 'I need to check.'          // a question or a longer request without an answer after CHECK_DELAY_MS
THINK_TEXT = 'Hang on, I need to think.' // Claude has to think
STUCK_TEXT = "Sorry, I got stuck. Let's start over." // no answer in time
MISS_TEXT = "Sorry, I didn't catch that. Can you say it again?" // said once, a second miss ends with the end tone
SPOKEN_STYLE = 'Your answers are spoken aloud. Use one short sentence. When you ask for a confirmation, give the number and kind of devices, never their names.'

// Usually fine as they are
FOLLOW_UP_AFTER_EVERY_ANSWER = true // false: listen again only after an answer that asks something ("?")
MAX_FOLLOW_UPS = 8              // replies in a row without the wake word
CONVERSATION_IDLE_MINUTES = 5   // the conversation is forgotten after this time without a message (0 = never)
ANSWER_TIMEOUT_SECONDS = 30     // no answer: STUCK_TEXT, the conversation and open questions are forgotten (0 = never)
THINK_TIMEOUT_SECONDS = 90      // the same once Claude has reported that it has to think
CHECK_DELAY_MS = 2500
THINK_AFTER_CHECK_MS = 5000     // CHECK_TEXT was said already: THINK_TEXT only if there is no answer this long after it
STT_SILENCE_MS = 4700           // a bit less than speech-to-text waits for the first word (Whisper: initSilenceSeconds = 5)
AT_ONCE = ['localai', 'system', 'rulehli'] // interpreters that answer at once; the first other one is the assistant (Claude)
// ===== End of the settings =====

CONVERSATION_ID = 'voice-' + NAME // all turns share this conversation, so that "switch it off again" is understood
COPY_KEY = 'voiceSatellite_' + NAME
STATE_ITEM = BOARD + 'State'

/** Remembers what the speaker did before the first sound and puts it back after the last one. */
class Speaker {
    Closure readState, readVolume, writeVolume, control, grouped, pause, run
    def log
    int fadeMs = 10000
    static final int STEPS = 20

    private Map saved                 // state before the first sound; null = nothing to restore
    private boolean fading
    private String expected           // our own PLAY/PAUSE, to tell it from other people's commands
    private final AtomicInteger turn = new AtomicInteger() // a new sound cancels a running restore

    boolean isPlaying() { readState.call() in ['PLAYING', 'PLAY'] }

    private void send(String cmd) { synchronized (this) { expected = cmd }; control.call(cmd) }

    /** Before each sound. Keeps the state from before the first sound. */
    void begin() {
        turn.incrementAndGet()
        boolean playing = isPlaying()
        synchronized (this) {
            if (saved == null) saved = [volume: readVolume.call(), playing: playing]
            else if (playing && !fading) saved.playing = true // started by a command in the meantime
            fading = false
        }
        if (playing) {
            send('PAUSE')
            pause.call(700)
        }
    }

    /** After each sound: wait until the speaker reports for one second that it has stopped. False: a new sound began. */
    boolean settle() {
        int mine = turn.get()
        int quiet = 0
        for (int i = 0; i < 15 && quiet < 5; i++) {
            pause.call(200)
            if (turn.get() != mine) return false
            quiet = isPlaying() ? 0 : quiet + 1
        }
        if (isPlaying()) { // some bindings resume by themselves after a sound
            log.info('voice speaker: music came back too early, paused it')
            send('PAUSE'); pause.call(700)
        }
        return turn.get() == mine
    }

    void restoreVolume() { def s = saved; if (s?.volume != null) writeVolume.call(s.volume) }

    /** After the last sound. */
    void end() {
        int mine = turn.get()
        run.call {
            def s = saved
            if (s == null || turn.get() != mine) return
            if (!s.playing) {
                restoreVolume()
                for (int i = 0; i < 20 && turn.get() == mine; i++) {
                    if (saved == null) return
                    if (isPlaying()) { log.info('voice speaker: music started by itself, paused it'); send('PAUSE'); break }
                    pause.call(200)
                }
                if (turn.get() == mine) saved = null
                return
            }
            if (s.volume == null) { send('PLAY'); saved = null; return } // unknown volume: no fade
            synchronized (this) { fading = true }
            writeVolume.call(0); pause.call(500)
            if (turn.get() != mine) return
            send('PLAY')
            int target = s.volume as int
            for (int i = 1; i <= STEPS; i++) {
                pause.call((int) (fadeMs / STEPS))
                if (turn.get() != mine || saved == null) return
                writeVolume.call(Math.round(target * i / STEPS) as int)
            }
            synchronized (this) { if (turn.get() == mine) { saved = null; fading = false } }
            log.info('voice speaker: music faded back in to {}', target)
        }
    }

    /** No answer came: put everything back anyway. */
    void giveUpAfter(int ms) {
        int mine = turn.get()
        run.call { pause.call(ms); if (turn.get() == mine && saved != null) end() }
    }

    /** Someone else (voice command, app via openHAB, rule) controls the speaker: their wish wins. */
    void onControl(String cmd) {
        synchronized (this) {
            if (cmd == expected) { expected = null; return }
            if (saved == null || !(cmd in ['PLAY', 'PAUSE'])) return
            saved.playing = cmd == 'PLAY'
            if (!fading || cmd == 'PLAY') return
            turn.incrementAndGet(); fading = false
        }
        restoreVolume(); saved = null
    }

    void onVolume(Integer volume) {
        synchronized (this) {
            if (saved == null || volume == null) return
            if (fading) { turn.incrementAndGet(); fading = false; saved = null } else saved.volume = volume
        }
    }
}

/** Lets the board listen again after an answer that ends with a question. */
class FollowUp {
    Closure allowed, listen, quiet, pause, run
    int limit = 3
    boolean always // listen after every answer, not only after questions
    private boolean question // the last answer asked something
    private boolean asked, played, armed // question asked, spoken completely, openHAB session ready
    private boolean open, started        // the board was told to listen, and does
    private int count, serial
    private int misses // replies in a row in which nothing was understood
    private boolean reply // the text just understood was said after a question
    int silenceMs = 4700 // a session without any speech lasts longer
    private long emptyAt, closedAt, listenedAt
    private long resultAt, heardAt, playedAt // end of speech-to-text, text understood, answer spoken

    /** A listening session is waiting for the board. */
    synchronized void session() {
        if (open) { open = false; quiet.call() } // the board was lost while it listened for a reply
        armed = true
        tryOpen()
    }

    /** The text of an answer, before it is spoken. */
    synchronized void answer(String text) {
        serial++
        played = false
        question = text.contains('?')
        asked = (question || always) && count < limit && allowed.call()
    }

    /** The answer was spoken. True: a reply is expected. */
    synchronized boolean spoken() {
        played = true
        playedAt = System.currentTimeMillis()
        boolean expected = asked
        tryOpen()
        if (asked) later(10000) { if (asked) { asked = false; quiet.call() } } // no session in time
        return expected
    }

    private void tryOpen() {
        if (!(asked && played && armed)) return
        asked = false; open = true; started = false; count++
        listen.call()
        later(5000) { if (open && !started) { open = false; quiet.call() } } // the board did not start
    }

    private void later(int ms, Closure task) {
        int mine = serial
        FollowUp me = this
        run.call { pause.call(ms); synchronized (me) { if (serial == mine) task.call() } }
    }

    /** The board listens. True: for a reply, false: after the wake word or the button. */
    synchronized boolean listening() {
        closedAt = 0
        listenedAt = System.currentTimeMillis()
        if (open) started = true else { count = 0; asked = false; misses = 0 }
        return open
    }

    /** The board has stopped listening, the result may still be on its way. */
    synchronized void closed() { closedAt = System.currentTimeMillis(); armed = false }

    synchronized boolean isArmed() { armed }

    /** A reply is expected and the answer was spoken: only the session is missing. */
    synchronized boolean isHurry() { asked && played }

    /** Speech was heard: listening ended early, or the board stopped a while before the result came. */
    synchronized boolean heardSomething() {
        long now = System.currentTimeMillis()
        (closedAt > 0 && now - closedAt > 300) || (listenedAt > 0 && now - listenedAt < silenceMs)
    }

    /** For the log: time since the board stopped listening. */
    synchronized long sinceClosed() { closedAt > 0 ? System.currentTimeMillis() - closedAt : -1 }

    /** End of a session. True: nothing was heard after a question, stay silent. */
    synchronized boolean result(boolean heard) {
        resultAt = System.currentTimeMillis()
        boolean silent = open && !heard
        reply = open && question
        armed = false; open = false
        if (!heard) emptyAt = System.currentTimeMillis()
        if (silent) quiet.call()
        return silent
    }

    synchronized boolean isAsked() { asked }

    /** The board listens for a reply (not after the wake word). */
    synchronized boolean isOpen() { open }

    /** The board listens for the answer to a question (not just after a statement). */
    synchronized boolean isReplyToQuestion() { open && question }

    /** The request being answered is the reply to a question. */
    synchronized boolean isAnsweringQuestion() { reply }

    /** Nothing was understood. True: ask once more, false: give up. */
    synchronized boolean miss() { ++misses <= 1 }

    /** Something was understood. */
    synchronized void understood() { misses = 0; heardAt = System.currentTimeMillis() }

    /**
     * Nothing is going on: no speech is being captured or transcribed, no answer is pending or being spoken, no reply
     * window is open or about to open, and the last activity is at least quietMs ago.
     */
    synchronized boolean isQuiet(long quietMs) {
        long now = System.currentTimeMillis()
        boolean capturing = listenedAt > resultAt            // the board listened, the text has not come yet
        boolean answering = heardAt > 0 && heardAt >= playedAt // understood, the answer is not spoken yet
        long last = [listenedAt, resultAt, heardAt, playedAt, closedAt].max()
        !capturing && !answering && !open && !asked && now - last >= quietMs
    }

    /** Changes with every answer: tells whether an answer came since. */
    synchronized int answers() { serial }

    synchronized boolean justEmpty() { System.currentTimeMillis() - emptyAt < 1500 }
}

/** Speech-to-text that tells FollowUp what came out, and says nothing when a reply stays away. */
class WatchedStt implements STTService {
    STTService stt
    FollowUp followUp
    Closure onMiss = {}, onHeard = {}
    String missText

    String getId() { stt.getId() }
    String getUID() { stt.getUID() }
    String getLabel(Locale locale) { stt.getLabel(locale) }
    Set<Locale> getSupportedLocales() { stt.getSupportedLocales() }
    Set<AudioFormat> getSupportedFormats() { stt.getSupportedFormats() }

    STTServiceHandle recognize(STTListener listener, AudioStream stream, Locale locale) {
        stt.recognize(new WatchedListener(listener: listener, followUp: followUp, onMiss: onMiss, onHeard: onHeard, missText: missText), stream, locale)
    }
}

class WatchedListener implements STTListener {
    STTListener listener
    FollowUp followUp
    Closure onMiss = {}, onHeard = {}
    String missText = "Sorry, I didn't catch that. Can you say it again?"

    void sttEventReceived(STTEvent event) {
        STTEvent out = event
        try {
            if (event instanceof SpeechRecognitionEvent) {
                followUp.result(true)
                followUp.understood()
                onHeard.call()
            } else if (event instanceof SpeechRecognitionErrorEvent) {
                // the answer to a question, or speech without words: nothing was understood. Silence after a
                // statement is no miss: it just ends with the end tone
                boolean missed = followUp.isReplyToQuestion() || followUp.heardSomething()
                if (missed) onMiss.call() // a miss never confirms held back commands
                if (missed && followUp.miss()) { // ask once more
                    followUp.result(true)
                    out = new SpeechRecognitionErrorEvent(missText)
                } else if (followUp.result(false) || missed) out = new SpeechRecognitionErrorEvent('') // openHAB does not speak an empty message
            }
        } catch (Exception e) {
            LoggerFactory.getLogger('org.openhab.automation.script.voiceSatellite').warn('voice satellite: follow-up failed', e)
        }
        listener.sttEventReceived(out) // always, or the session never ends and the board stays deaf
    }
}

/** Text-to-speech that shows FollowUp the answer and ends a question with a tick. */
class WatchedTts implements TTSService {
    static final int RATE = 44100
    TTSService tts
    FollowUp followUp
    String tickFile

    String getId() { tts.getId() }
    String getUID() { tts.getUID() }
    String getLabel(Locale locale) { tts.getLabel(locale) }
    Set<Voice> getAvailableVoices() { tts.getAvailableVoices() }

    /** One WAV format, so that the tick can be added. All formats if the service does not offer it. */
    Set<AudioFormat> getSupportedFormats() {
        def all = tts.getSupportedFormats()
        def wav = all.find { it.container == AudioFormat.CONTAINER_WAVE && it.codec == AudioFormat.CODEC_PCM_SIGNED && it.bitDepth == 16 && it.frequency == RATE }
        wav == null ? all : [wav] as Set
    }

    AudioStream synthesize(String text, Voice voice, AudioFormat format) {
        followUp.answer(text)
        AudioStream speech = tts.synthesize(text, voice, format)
        if (!followUp.isAsked() || format.container != AudioFormat.CONTAINER_WAVE || format.frequency != RATE) return speech
        byte[] bytes = speech.withCloseable { it.readAllBytes() }
        try {
            return new ByteArrayAudioStream(withTick(bytes, new File(tickFile).bytes), format)
        } catch (Exception e) { // rather without a tick than silent
            return new ByteArrayAudioStream(bytes, format)
        }
    }

    /** Samples of a 16 bit mono WAV file. */
    static byte[] samples(byte[] wav) {
        def b = java.nio.ByteBuffer.wrap(wav).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        int p = 12
        while (p + 8 <= wav.length) {
            int size = b.getInt(p + 4)
            if (new String(wav, p, 4, 'US-ASCII') == 'data') return Arrays.copyOfRange(wav, p + 8, Math.min(wav.length, p + 8 + (size < 0 ? wav.length : size)))
            p += 8 + size + (size & 1)
        }
        throw new IllegalArgumentException('no data in WAV')
    }

    static byte[] withTick(byte[] speechWav, byte[] tickWav) {
        byte[] speech = samples(speechWav), tick = samples(tickWav)
        int end = speech.length & ~1 // cut the silence at the end, so that it is your turn at once
        while (end >= 2 && Math.abs((speech[end - 2] & 0xff) | (speech[end - 1] << 8)) < 250) end -= 2
        int gap = (int) (0.12 * RATE) * 2, tickLength = Math.min(tick.length, (int) (0.2 * RATE) * 2)
        int size = end + gap + tickLength
        def b = java.nio.ByteBuffer.allocate(44 + size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put('RIFF'.bytes).putInt(36 + size).put('WAVEfmt '.bytes).putInt(16).putShort((short) 1).putShort((short) 1)
        b.putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16).put('data'.bytes).putInt(size)
        b.put(speech, 0, end).put(new byte[gap]).put(tick, 0, tickLength)
        return b.array()
    }
}

/**
 * Carries out "yes" and "no" to a confirmation of the Claude add-on ("confirmMultipleDevices") at once.
 * The add-on writes the commands it held back into the conversation; exactly these are sent, with openHAB's own
 * tool, which checks the voice permissions. Anything else goes to Claude.
 */
class QuickConfirm implements HumanLanguageInterpreter {
    static final String TOOL = 'item-send-command', HELD = 'Not executed: confirmation needed'
    static final long EXPIRY = 120000
    HumanLanguageInterpreter hli
    Closure isLight // isLight(item name)
    Closure timing = { String what -> }
    private volatile List<Map> held // commands waiting for a yes
    private String heldQuestion // the answer that asked for them; a yes counts only while it is the last one
    private long heldAt
    private String note    // what Claude has not seen yet

    String getId() { hli.getId() }
    String getUID() { hli.getUID() }
    String getLabel(Locale locale) { hli.getLabel(locale) }
    String interpret(Locale locale, String text) { hli.interpret(locale, text) }
    String getGrammar(Locale locale, String format) { hli.getGrammar(locale, format) }
    Set<Locale> getSupportedLocales() { hli.getSupportedLocales() }
    Set<String> getSupportedGrammarFormats() { hli.getSupportedGrammarFormats() }

    /** Forgets commands that wait for a yes. Not synchronized: it must not wait for a request that got stuck. */
    void drop() { held = null; heldQuestion = null }

    /** The last answer before the current request, or null. */
    static String lastAnswer(List messages) {
        for (int i = messages.size() - 2; i >= 0; i--) { // the last message is the request itself
            if (messages[i].role() == ConversationRole.OPENHAB) return messages[i].content()
        }
        return null
    }

    /** 'yes', 'no' or null if it is anything else. */
    static String yesNo(String text) {
        def t = text.toLowerCase(Locale.ROOT).replaceAll(/[^a-z]+/, ' ').trim()
        def more = '( (please|sure|yes|yeah|okay|ok|go ahead|do it|do that|of course|thanks|thank you))*'
        if (t ==~ ('(yes|yeah|yep|yup|sure|okay|ok|please|go ahead|do it|do that|please do)' + more)) return t == 'please' ? null : 'yes'
        if (t ==~ /(no|nope|nah|cancel|stop|never mind|don t|do not)( (no|please|thanks|thank you|cancel|stop|don t|do not|do it|do that|never mind))*/) return 'no'
        return null
    }

    synchronized String interpret(Locale locale, InterpreterContext context) {
        def conversation = context.conversation()
        def message = conversation.getLastMessage()
        String text = message.content()
        // only while the confirmation question is still the last answer: anything said in between (also to the
        // local AI, which this wrapper never sees) or a cleared conversation makes a later yes not count
        def commands = held != null && System.currentTimeMillis() - heldAt < EXPIRY
            && heldQuestion != null && heldQuestion == lastAnswer(conversation.getMessages()) ? held : null
        def tool = context.tools().find { it.getUID() == TOOL }
        held = null
        def decision = commands != null && tool != null ? yesNo(text) : null
        if (decision != null) {
            String answer = decision == 'yes' ? send(commands, tool, locale) : "Okay, I won't."
            note = decision == 'yes' ? "(I said yes to your last question and openHAB has already sent those commands. Result: ${answer}) " : '(I said no to your last question. Nothing was done.) '
            conversation.addMessage(ConversationRole.OPENHAB, answer)
            timing.call("answered here: ${answer}".toString())
            return answer
        }
        if (note != null) {
            conversation.removeSinceMessage(message.id())
            conversation.addMessage(ConversationRole.USER, (note + text).toString())
            note = null
        }
        String answer = hli.interpret(locale, context)
        held = answer.contains('?') ? heldBack(conversation.getMessages()) : null
        heldQuestion = held != null ? answer : null
        heldAt = System.currentTimeMillis()
        timing.call("answer from Claude${held ? ', ' + held.size() + ' commands wait for a yes' : ''}".toString())
        return answer
    }

    /** The commands that were held back, or null if that is not perfectly clear. */
    static List<Map> heldBack(List messages) {
        def found = []
        // only this request's tool calls: the conversation now keeps earlier requests and their held back calls
        int start = 0
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages[i].role() == ConversationRole.USER) { start = i + 1; break }
        }
        for (int i = start; i + 1 < messages.size(); i++) {
            if (messages[i].role() != ConversationRole.TOOL_CALL || messages[i + 1].role() != ConversationRole.TOOL_RETURN) continue
            if (!messages[i + 1].content().contains(HELD)) continue
            def call = new JsonSlurper().parseText(messages[i].content())
            if (call.tool != TOOL || !(call.params?.itemName instanceof String) || !(call.params?.command instanceof String)) return null
            found << (call.params as Map)
        }
        return found && found*.itemName.toSet().size() == found.size() ? found : null
    }

    private String send(List<Map> commands, tool, Locale locale) {
        def failed = 0
        commands.each {
            try { tool.call(new HashMap<String, Object>(it), locale) } catch (Exception e) {
                failed++
                LoggerFactory.getLogger('org.openhab.automation.script.voiceSatellite').warn('voice satellite: {} not sent: {}', it, e.message)
            }
        }
        if (failed) return "Sorry, ${failed} of ${commands.size()} commands did not work.".toString()
        def values = commands*.command*.toUpperCase().toSet()
        if (values.size() == 1 && values[0] in ['ON', 'OFF'] && commands.every { isLight.call(it.itemName) }) return "Okay, the lights are ${values[0].toLowerCase()}.".toString()
        return 'Okay, done.'
    }
}

/**
 * Says something while Claude works on a request. The clock starts when the request is handed to Claude. Everything
 * said here goes only to the speaker: neither the conversation nor QuickConfirm nor FollowUp notice it.
 */
class Progress {
    /** One request that Claude works on. */
    static class Request { String conversation; boolean thinking; CompletableFuture answered = new CompletableFuture(), checkSaid }

    static final def COMMAND = /(turn|switch|set|dim|brighten|open|close|shut|play|pause|resume|stop|start|skip|next|mute|unmute|raise|lower|increase|decrease|lock|unlock|put|make|activate|deactivate|enable|disable|run|shuffle)/
    static final def QUESTION = /(what|what s|whats|which|who|whose|when|where|why|how|is|are|am|was|were|do|does|did|has|have|had|can|could|will|would|should|may|tell|explain|check|find|compare)/
    static final int LONGER = 7 // words of a request that is neither a question nor a command

    Closure say // say(text, answered): speaks unless the future 'answered' is done first; returns a future for the end
    Closure run, pause
    def log
    String checkText, thinkText
    int checkDelayMs, thinkAfterCheckMs
    private Request current

    /** Whether "I need to check" suits the request: a question or a longer request, no command and no short reply. */
    static boolean mayCheck(String text) {
        def t = text.replaceFirst(/^\(I said (yes|no) .*?\) /, '') // what QuickConfirm adds for Claude
        def words = t.toLowerCase(Locale.ROOT).replaceAll(/[^\p{L}\p{N}]+/, ' ').trim()
        if (words.isEmpty() || words.split(' ').length <= 3 || QuickConfirm.yesNo(t) != null) return false
        def core = words.replaceFirst(/^((hey|hi|okay|ok|claude|please|and|so|now|then|well) )+/, '')
        def command = core.replaceFirst(/^(can|could|would|will) you (please )?|^(let s|let us|i want to|i would like to|i d like to) /, '')
        if (command ==~ (COMMAND + '( .*)?')) return false
        return t.trim().endsWith('?') || core ==~ (QUESTION + '( .*)?') || words.split(' ').length >= LONGER
    }

    /** Claude gets a request. */
    Request begin(String conversation, boolean check) {
        def r = new Request(conversation: conversation)
        synchronized (this) { current = r }
        if (check) run.call { pause.call(checkDelayMs); sayCheck(r) }
        return r
    }

    private void sayCheck(Request r) {
        synchronized (this) {
            if (r.answered.isDone() || r.thinking) return
            r.checkSaid = say.call(checkText, r.answered)
        }
    }

    /** The add-on reports on its status channel. Ignored if the board waits for nothing, or for another conversation. */
    void signal(String payload) {
        def parts = (payload ?: '').split(':', 2)
        if (parts[0] != 'THINKING') return
        Request r
        CompletableFuture checkSaid
        synchronized (this) {
            r = current
            if (r == null || r.thinking || (parts.length > 1 && parts[1] != r.conversation)) return
            r.thinking = true
            checkSaid = r.checkSaid
            if (checkSaid == null) { say.call(thinkText, r.answered); return }
        }
        checkSaid.whenComplete { result, error ->
            run.call {
                pause.call(thinkAfterCheckMs)
                if (!r.answered.isDone()) say.call(thinkText, r.answered)
            }
        }
    }

    /** Claude has answered or failed: nothing more is said for this request. */
    void finish(Request r) {
        synchronized (this) { if (current.is(r)) current = null }
        r?.answered?.complete(null)
    }

    /** The board has given up waiting. */
    void giveUp() { finish(current) }

    /** The request being worked on needs more time than usual. */
    synchronized boolean isThinking() { current != null && current.thinking }
}

/** Claude, with something said if it takes a while. Problems with that never cost the answer. */
class ProgressHli implements HumanLanguageInterpreter {
    HumanLanguageInterpreter hli
    Progress progress
    FollowUp followUp

    String getId() { hli.getId() }
    String getUID() { hli.getUID() }
    String getLabel(Locale locale) { hli.getLabel(locale) }
    String interpret(Locale locale, String text) { hli.interpret(locale, text) }
    String getGrammar(Locale locale, String format) { hli.getGrammar(locale, format) }
    Set<Locale> getSupportedLocales() { hli.getSupportedLocales() }
    Set<String> getSupportedGrammarFormats() { hli.getSupportedGrammarFormats() }

    String interpret(Locale locale, InterpreterContext context) {
        Progress.Request r = null
        try {
            def text = context.conversation().getLastMessage()?.content() ?: ''
            r = progress.begin(context.conversation().getId(), !followUp.isAnsweringQuestion() && Progress.mayCheck(text))
        } catch (Exception e) { progress.log.warn('voice satellite: no progress phrase: {}', e.toString()) }
        try { return hli.interpret(locale, context) } finally { progress.finish(r) }
    }
}

/** The answer speaker: waits for the chime, pauses music, plays at its own volume, restores. */
class AnswerSink implements AudioSink {
    AudioSink sink
    Speaker speaker
    Integer answerVolume // null: unchanged; not named 'volume': Groovy would call setVolume() and change the real speaker
    AtomicReference<CompletableFuture> chime
    Closure onAnswer, onSpoken // onSpoken returns true if a reply is expected
    Closure onStart = { }

    String getId() { sink.getId() }
    String getLabel(Locale locale) { sink.getLabel(locale) }
    Set<AudioFormat> getSupportedFormats() { sink.getSupportedFormats() }
    Set<Class<? extends AudioStream>> getSupportedStreams() { sink.getSupportedStreams() }
    PercentType getVolume() { sink.getVolume() }
    void setVolume(PercentType v) { sink.setVolume(v) }
    void process(AudioStream stream) { processAndComplete(stream) }

    CompletableFuture<Void> processAndComplete(AudioStream stream) {
        chime.get().handle { result, error -> null }.thenCompose { ignored -> play(stream) }
    }

    CompletableFuture<Void> play(AudioStream stream) {
        onAnswer.call()
        if (speaker.grouped.call()) // the binding refuses sounds here
            return sink.processAndComplete(stream).whenComplete { result, error -> onSpoken.call() }
        speaker.begin()
        try {
            speaker.writeVolume.call(answerVolume)
            speaker.pause.call(300)
            onStart.call()
            return sink.processAndComplete(stream).whenComplete { result, error ->
                boolean wait = onSpoken.call() // first, so that a reply is not missed
                speaker.run.call {
                    if (!speaker.settle()) return
                    if (wait) { speaker.restoreVolume(); speaker.giveUpAfter(60000) } else speaker.end()
                }
            }
        } catch (Exception e) {
            onSpoken.call()
            speaker.end()
            throw e
        }
    }
}
// --- end of classes ---

LIGHT_TAGS = ['LightSource', 'Lightbulb', 'LightStripe', 'AccentLight', 'Chandelier', 'Downlight', 'FloodLight', 'Lamp', 'Pendant', 'Sconce', 'SpotLight', 'TrackLight', 'WallLight']
log = LoggerFactory.getLogger('org.openhab.automation.script.voiceSatellite')
def bundle = FrameworkUtil.getBundle(VoiceManager)
service = { Class c -> def ref = bundle.bundleContext.getServiceReference(c.name); ref == null ? null : bundle.bundleContext.getService(ref) }
scheduler = ThreadPoolManager.getScheduledPool('voiceSatellite')
// not named 'command': openHAB sets and removes a variable of that name when a command triggers the rule
hasItem = { String item -> item && service(ItemRegistry).get(item) != null } // Items that do not exist are left out
sendCommand = { String item, cmd -> if (hasItem(item)) service(EventPublisher).post(ItemEventFactory.createCommandEvent(item, cmd)) }
itemState = { String item -> def i = item ? service(ItemRegistry).get(item) : null; i == null ? '' : i.state.toString() }

// Shared by all runs of this rule
if (!binding.hasVariable('replying')) replying = false
// After an update of this rule, the old copy may still be waiting to start a session: only the newest one may
if (!binding.hasVariable('copyId')) { copyId = UUID.randomUUID().toString(); System.setProperty(COPY_KEY, copyId) }
if (!binding.hasVariable('chime')) chime = new AtomicReference<CompletableFuture>(CompletableFuture.completedFuture(null))
if (!binding.hasVariable('speaker')) speaker = new Speaker(log: log,
    readState: { itemState(SPEAKER_ITEMS.state) },
    readVolume: {
        def v = itemState(SPEAKER_ITEMS.volume)
        if (v.isNumber()) return (v as BigDecimal).intValue()
        try { return service(AudioManager).getSink(SINK)?.getVolume()?.intValue() } catch (Exception e) { return null } // not every sink knows it
    },
    writeVolume: { Integer v ->
        if (v == null) return
        try { service(AudioManager).getSink(SINK)?.setVolume(new PercentType(v)) } catch (Exception e) { log.debug('voice satellite: cannot set the volume: {}', e.message) }
    },
    control: { String c -> sendCommand(SPEAKER_ITEMS.control, PlayPauseType.valueOf(c)) },
    grouped: { itemState(SPEAKER_ITEMS.group).startsWith('x-rincon:') },
    pause: { int ms -> Thread.sleep(ms) },
    // own threads: these tasks sleep for up to a minute and would fill the shared pool
    run: { Closure task -> Thread.startDaemon('voiceSatellite') { try { task.call() } catch (Exception e) { log.warn('voice satellite: background task failed', e) } } })

timing = { String what -> long t = followUp.sinceClosed(); log.info('voice satellite: {}{}', what, t < 0 ? '' : ' (' + t + ' ms after the board stopped listening)') }
if (!binding.hasVariable('followUp')) followUp = new FollowUp(limit: MAX_FOLLOW_UPS, always: FOLLOW_UP_AFTER_EVERY_ANSWER, silenceMs: STT_SILENCE_MS,
    allowed: { itemState(BOARD + 'Privacy') != 'ON' },
    listen: { timing('listening for a reply'); sendCommand(BOARD + 'Listen', OnOffType.ON) },
    quiet: {
        log.info('voice satellite: no reply, stopped listening')
        playShort(END_FILE, true)
        sendCommand(BOARD + 'Speaking', OnOffType.OFF)
        // the board starts pulsing when a session ends
        scheduler.schedule({ sendCommand(BOARD + 'Thinking', OnOffType.OFF) } as Runnable, 700, TimeUnit.MILLISECONDS)
    },
    pause: speaker.pause, run: speaker.run)

// Short sounds, one after the other. An answer waits for them (AnswerSink)
playShort = { String file, boolean last ->
    if (itemState(BOARD + 'AckSound') == 'OFF' || speaker.grouped.call() || !new File(file).isFile()) { // no value counts as ON
        if (last) speaker.end()
        return
    }
    def before = chime.get()
    def done = new CompletableFuture<Void>()
    chime.set(done.orTimeout(20, TimeUnit.SECONDS))
    speaker.run.call {
        try {
            before.handle { result, error -> null }.get(20, TimeUnit.SECONDS)
            def sink = service(AudioManager).getSink(SINK)
            if (sink != null) {
                speaker.begin()
                speaker.writeVolume.call(CHIME_VOLUME)
                sink.processAndComplete(new FileAudioStream(new File(file))).get(10, TimeUnit.SECONDS)
                speaker.settle()
                if (last) speaker.end() else { speaker.restoreVolume(); speaker.giveUpAfter(60000) }
            }
        } catch (Exception e) {
            log.warn('voice satellite: sound {} failed: {}', file, e.toString())
            speaker.end()
        } finally {
            done.complete(null)
        }
    }
}

// A phrase while Claude works. It queues like the chimes and the answer waits for its end (AnswerSink), but volume and
// music stay as they are for the answer. If the answer comes before the phrase is heard, the phrase is dropped.
if (!binding.hasVariable('phrases')) phrases = [:]
if (!binding.hasVariable('phraseHeard')) phraseHeard = new AtomicInteger() // 1: a phrase was heard: volume and music are not back yet
sayPhrase = { String text, CompletableFuture answered ->
    def done = new CompletableFuture<Void>()
    if (speaker.grouped.call()) { done.complete(null); return done } // the binding refuses sounds here
    def before = chime.getAndSet(done.orTimeout(20, TimeUnit.SECONDS))
    def state = new AtomicInteger() // 0: not heard yet, 1: heard, 2: dropped, the answer came first
    speaker.run.call {
        try {
            def vm = service(VoiceManager)
            def sink = service(AudioManager).getSink(SINK)
            if (!phrases[text]) {
                def tts = vm.getTTS()
                def voice = vm.getDefaultVoice() ?: vm.getPreferredVoice(tts.getAvailableVoices())
                def format = new WatchedTts(tts: tts).getSupportedFormats().find { f -> sink.getSupportedFormats().any { f.isCompatible(it) } }
                phrases[text] = [tts.synthesize(text, voice, format).withCloseable { it.readAllBytes() }, format]
            }
            before.handle { result, error -> null }.get(20, TimeUnit.SECONDS)
            if (!done.isDone() && !answered.isDone() && state.compareAndSet(0, 1)) {
                phraseHeard.set(1)
                speaker.begin()
                speaker.writeVolume.call(ANSWER_VOLUME)
                speaker.pause.call(300)
                timing("saying: ${text}".toString())
                sink.processAndComplete(new ByteArrayAudioStream(phrases[text][0], phrases[text][1])).get(10, TimeUnit.SECONDS)
                speaker.settle()
            }
        } catch (Exception e) {
            log.warn('voice satellite: cannot say "{}": {}', text, e.toString())
        } finally {
            done.complete(null)
            if (state.get() == 1) speaker.giveUpAfter((THINK_TIMEOUT_SECONDS + 30) * 1000) // only if no answer follows at all
        }
    }
    // do not let the answer wait for a phrase that is not heard yet, for example because the speech service hangs
    answered.whenComplete { r, e -> before.whenComplete { r2, e2 -> if (state.compareAndSet(0, 2)) done.complete(null) } }
    return done
}
if (!binding.hasVariable('progress')) progress = new Progress(log: log, checkText: CHECK_TEXT, thinkText: THINK_TEXT, checkDelayMs: CHECK_DELAY_MS,
    thinkAfterCheckMs: THINK_AFTER_CHECK_MS, say: { String text, CompletableFuture answered -> sayPhrase(text, answered) }, run: speaker.run, pause: speaker.pause)

// The board has stopped listening
acknowledge = {
    Thread.sleep(300) // the result "nothing heard" comes at about the same time
    if (followUp.justEmpty()) return
    if (itemState(BOARD + 'AckLight') != 'OFF') sendCommand(ACK_LIGHT.item, new StringType(ACK_LIGHT.command))
    if (!replying) playShort(CHIME_FILE, false) // after a reply the answer itself comes soon enough
}

/**
 * Clears the satellite's conversation once it has been idle for CONVERSATION_IDLE_MINUTES. The waiting session was built
 * with the old conversation object, so it is stopped as well; arm() then starts a new one with a fresh conversation.
 */
expireConversation = {
    if (CONVERSATION_IDLE_MINUTES <= 0) return
    def cm = service(ConversationManager)
    def c = cm?.getConversation(CONVERSATION_ID, false)
    if (c == null || c.messages.isEmpty()) return
    if (c.lastUpdated.isAfter(Instant.now().minus(Duration.ofMinutes(CONVERSATION_IDLE_MINUTES)))) return
    // never in the middle of a turn: the board listens, speech is transcribed, an interpreter works or an answer is
    // spoken. The board's state alone is not enough: it is IDLE again while Whisper still transcribes
    if (itemState(STATE_ITEM) != 'IDLE' || itemState(BOARD + 'Thinking') == 'ON' || itemState(BOARD + 'Speaking') == 'ON') return
    if (!followUp.isQuiet(10000)) return
    cm.removeConversation(CONVERSATION_ID)
    def source = service(AudioManager).getSource(SOURCE)
    if (source != null) {
        try { service(VoiceManager).stopDialog(source) } catch (IllegalStateException e) { /* no session waiting */ }
    }
    log.info('voice satellite: conversation expired after {} min, starting fresh', CONVERSATION_IDLE_MINUTES)
}

/** Speech was understood: if no answer follows within ANSWER_TIMEOUT_SECONDS, start over. */
watchAnswer = {
    if (ANSWER_TIMEOUT_SECONDS <= 0) return
    int before = followUp.answers()
    speaker.run.call {
        Thread.sleep(ANSWER_TIMEOUT_SECONDS * 1000L)
        int seconds = ANSWER_TIMEOUT_SECONDS
        if (followUp.answers() == before && progress.isThinking())
            while (followUp.answers() == before && seconds < THINK_TIMEOUT_SECONDS) { Thread.sleep(1000); seconds++ }
        if (followUp.answers() == before) startOver(seconds)
    }
}

/** No answer came: say so, forget the pending confirmation and the conversation, listen for the wake word again. */
startOver = { int seconds ->
    log.warn('voice satellite: no answer after {} s, starting over', seconds)
    progress.giveUp()
    quick.drop()
    try { service(ConversationManager)?.removeConversation(CONVERSATION_ID) } catch (Exception e) { log.warn('voice satellite: cannot clear the conversation: {}', e.message) }
    def source = service(AudioManager).getSource(SOURCE)
    if (source != null) {
        try { service(VoiceManager).stopDialog(source) } catch (IllegalStateException e) { /* already ended */ }
    }
    sendCommand(BOARD + 'Thinking', OnOffType.OFF)
    sendCommand(BOARD + 'Speaking', OnOffType.OFF)
    try { service(VoiceManager).say(STUCK_TEXT, null, SINK) } catch (Exception e) { log.warn('voice satellite: cannot say that it got stuck: {}', e.message) }
    if (phraseHeard.getAndSet(0) == 1) speaker.giveUpAfter(10000)
    armSoon()
}

/** One try to start the next session. False: the previous one is still busy. */
arm = {
    if (System.getProperty(COPY_KEY) != copyId) return true
    try { expireConversation() } catch (Exception e) { log.warn('voice satellite: cannot expire the conversation: {}', e.message) }
    try {
        def vm = service(VoiceManager)
        def am = service(AudioManager)
        def source = am.getSource(SOURCE)
        def out = am.getSink(SINK)
        if (source == null || out == null) { // board or speaker offline; the next trigger tries again
            def what = "microphone ${SOURCE}: ${source == null ? 'not found' : 'found'}, speaker ${SINK}: ${out == null ? 'not found' : 'found'}".toString()
            if (missing != what) log.warn('voice satellite: microphone or speaker not found ({})', what) // once
            missing = what
            return true
        }
        missing = null
        def sink = new AnswerSink(sink: out, speaker: speaker, answerVolume: ANSWER_VOLUME, chime: chime,
            onAnswer: { sendCommand(BOARD + 'Speaking', OnOffType.ON); sendCommand(BOARD + 'Thinking', OnOffType.OFF) },
            onStart: { phraseHeard.set(0); timing('answer goes to the speaker') },
            onSpoken: {
                timing('answer spoken')
                boolean reply = followUp.spoken()
                if (!reply) sendCommand(BOARD + 'Speaking', OnOffType.OFF) // else the board does it when it listens
                if (itemState(BOARD + 'Thinking') == 'ON') sendCommand(BOARD + 'Thinking', OnOffType.OFF)
                return reply
            })
        // default interpreters in their order. The quick yes/no and the phrases belong to the assistant (Claude), if there
        // is one; the others are asked as they are
        def hlis = vm.getDefaultHLIs()
        if (!hlis) throw new IllegalStateException('no default interpreter is available')
        def assistant = hlis.find { !(it.getId() in AT_ONCE) }
        if (assistant == null) quick.drop() else quick.hli = new ProgressHli(hli: assistant, progress: progress, followUp: followUp)
        // no dialog group, so the waiting session does not block other voice dialogs
        def builder = vm.dialogContextBuilder.withSource(source).withSink(sink).withDialogGroup('')
            .withConversation(service(ConversationManager).getConversation(CONVERSATION_ID))
            .withSTT(new WatchedStt(stt: vm.getSTT(), followUp: followUp, onMiss: { quick.drop() }, onHeard: { watchAnswer() }, missText: MISS_TEXT)).withHLIs(hlis.collect { it.is(assistant) ? quick : it })
            .withTTS(new WatchedTts(tts: vm.getTTS(), followUp: followUp, tickFile: TURN_FILE))
        def prompt = builder.build().systemPrompt()
        vm.listenAndAnswer(builder.withSystemPrompt((prompt ?: '') + '\n' + SPOKEN_STYLE).build())
        followUp.session()
        log.info('voice satellite: waiting for the next command, answers on {}, interpreters {}', out.getLabel(null), hlis*.getId())
        return true
    } catch (IllegalStateException e) {
        if (e.message?.contains('already started')) return false
        log.warn('voice satellite: cannot start the voice session: {}', e.message)
    } catch (Exception e) {
        log.warn('voice satellite: cannot start the voice session', e)
    }
    return true
}

/** A light: in LIGHT_GROUP, or it or its equipment has a semantic tag for lights. */
isLight = { String name ->
    def item = service(ItemRegistry).get(name)
    if (item == null) return false
    if (LIGHT_GROUP && (name == LIGHT_GROUP || LIGHT_GROUP in item.groupNames)) return true
    ([item] + item.groupNames.collect { service(ItemRegistry).get(it) }).any { it?.tags?.any { tag -> tag in LIGHT_TAGS } }
}
if (!binding.hasVariable('quick')) quick = new QuickConfirm(timing: timing, isLight: { String name -> isLight(name) })
if (!binding.hasVariable('missing')) missing = null // what was not found last time
if (!binding.hasVariable('arming')) arming = new AtomicInteger()

// Start the next session as soon as the previous one is over
armSoon = {
    if (!arming.compareAndSet(0, 1)) return
    speaker.run.call {
        try {
            long end = System.currentTimeMillis() + 150000
            while (System.currentTimeMillis() < end && !arm()) Thread.sleep(followUp.isHurry() ? 30 : 250)
        } finally { arming.set(0) }
    }
}

def ev = binding.hasVariable('event') ? binding.getVariable('event') : null
def item = ev != null && ev.metaClass.respondsTo(ev, 'getItemName') ? ev.itemName : null
if (ev != null && ev.metaClass.respondsTo(ev, 'getChannel') && ev.metaClass.respondsTo(ev, 'getEvent')) {
    if (ev.channel.toString() == THINK_CHANNEL) progress.signal(ev.event)
} else if (ev instanceof ItemCommandEvent && item == SPEAKER_ITEMS.control) {
    speaker.onControl(ev.itemCommand.toString())
} else if (ev instanceof ItemCommandEvent && item == SPEAKER_ITEMS.volume) {
    speaker.onVolume(ev.itemCommand instanceof PercentType ? ev.itemCommand.intValue() : null)
} else if (item == STATE_ITEM && ev.metaClass.respondsTo(ev, 'getOldItemState')) {
    if (ev.itemState.toString() == 'LISTENING') replying = followUp.listening()
    else { // LISTENING -> IDLE
        followUp.closed()
        armSoon()
        acknowledge()
    }
} else if (arming.get() == 0) {
    arm() // start, reconnect, or the minute check that repairs a lost session
}

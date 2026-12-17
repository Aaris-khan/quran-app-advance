package com.aaris.quran;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import com.aaris.quran.core.VoiceBiasHints;
import com.aaris.quran.core.TextMatch;
import com.aaris.quran.core.VoiceSessionPolicy;
import com.aaris.quran.core.VoiceTranscript;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.DoubleConsumer;

/**
 * Owns one foreground listening session until the user stops it. A speech provider
 * may end an individual utterance at any time; those endpoints do not turn the
 * user's microphone switch off. Provider restarts can have short capture gaps.
 * No audio is saved, uploaded by this app, or recorded while the app is suspended.
 * The selected system provider may use its own network service when permitted.
 *
 * All methods and callbacks run on the main thread. Call close() on destruction.
 */
public final class PersistentVoiceController implements AutoCloseable {
    public enum State { OFF, STARTING, LISTENING, HEARING, PROCESSING, RETRYING, SUSPENDED, UNAVAILABLE }

    public interface Listener {
        void onStateChanged(State state, String detail);
        void onTranscript(VoiceTranscript.Update update);
        default boolean followingReader() { return false; }
        /** A search microphone can also be armed over a freshly opened Quran page. */
        default boolean readerContext() { return followingReader(); }
        /** Supply current, visible source text via setBiasingPhrases once per supported request. */
        default void onPrepareHints() { }
        /** No audio is sent to a phone service until it is explicitly allowed. */
        default void onPhoneServiceNeeded() { }
        /** A bounded visual input level, 0..1; no audio samples are exposed. */
        default void onLevel(float level) { }
    }

    // Optional provider discovery must not cost the first few words.
    private static final long SUPPORT_WAIT_MS = 450, FIXED_LANGUAGE_WAIT_MS = 180;
    private static final long STREAM_STALL_MS = 12_000;
    private static final long READER_STALL_MS = 8_000, FIRST_PARTIAL_STALL_MS = 18_000;
    private static final long STREAM_FINAL_MS = 3_500;
    private static final long STARTUP_WAIT_MS = 12000;
    private static final long RESULT_WAIT_MS = 15000;
    private static final int SERVICE_FAILURES_BEFORE_FALLBACK = 3;
    private static final long FAST_EMPTY_REQUEST_MS = 1000;
    private static final int FAST_EMPTY_REQUESTS_BEFORE_RECOVERY = 3;
    // Optional partial/level callbacks cannot prove whether a provider is alive.
    // After speech actually starts, deliberately finish an unchanging utterance
    // after this lease, allowing its captured audio a normal final-result grace.
    // A long provider that emits no partials can therefore have a capture gap.
    // Ready silence has no lease and never turns the user's switch off.
    private static final long SPEECH_PROGRESS_WAIT_MS = 10 * 60 * 1000L;

    interface AudioInput {
        void attach(Intent request);
        void start(Runnable unavailable, Runnable denied, DoubleConsumer level);
        void close();
    }
    interface InputFactory { AudioInput create() throws java.io.IOException; }

    private final InputFactory inputFactory;
    private AudioInput input;
    private boolean softVoice, inputUnsupported;
    // Don't retry a rejected pipe on every quick tap. The two speech
    // services can have different input support. No audio or decision
    // survives this controller, and a new session can probe again later.
    private static final long INPUT_RECHECK_MS = 60_000;
    private long offlineRetryAfter, phoneRetryAfter;
    // The descriptor closes at end-of-speech, before the provider reports the
    // outcome. Keep the capture mode until this particular request finishes.
    private boolean requestUsedBoost, requestSegmented, segmentationDisabled;
    private boolean readerRequest, streaming;
    private long lastPartialAt = -1;
    private String lastPartial = "";
    private Runnable segmentClose;
    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final VoiceSessionPolicy policy = new VoiceSessionPolicy();
    private final VoiceTranscript transcript = new VoiceTranscript();
    private SpeechRecognizer recognizer;
    private BroadcastReceiver muteReceiver;
    private Runnable retry, startupWatchdog, resultWatchdog, supportFallback, progressWatchdog;
    private State state = State.OFF;
    private String detail = "Microphone off", languageTag = "hi-IN", detectedLanguage = "";
    private boolean allowSystemProvider, requestedAutoSwitch, automaticDisabled;
    private boolean forceSystemProvider, preferPhone, basicRequest, onDevice, capabilityChecked, listeningStarted;
    private String requestLanguage;
    private boolean speechObserved, stopRequested, requestHasOptionalExtras;
    private int onDeviceServiceFailures, fastEmptyRequests;
    private List<String> installedLanguages = Collections.emptyList();
    private List<String> biasingPhrases = Collections.emptyList();
    private List<String> requestBiasingPhrases = Collections.emptyList();
    private long utteranceSequence, currentUtterance, lastLevelAt, lastSpeechProgressAt, requestStartedAt;

    public PersistentVoiceController(Context context, Listener listener) {
        this(context, listener, Build.VERSION.SDK_INT >= 33 ? SoftVoiceInput::new : null);
    }

    PersistentVoiceController(Context context, Listener listener, InputFactory factory) {
        inputFactory = factory;
        requireMainThread();
        if (context == null || listener == null) throw new IllegalArgumentException("Context and listener are required");
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    void setSoftVoice(boolean enabled) {
        requireMainThread();
        if (policy.isClosed() || softVoice == enabled) return;
        softVoice = enabled;
        inputUnsupported = false;
        if (policy.isEnabled()) startNewPhrase();
    }

    boolean softVoiceUnavailable() { return softVoice && (inputUnsupported || basicRequest || inputFactory == null); }
    boolean usingSoftVoice() { return input != null; }

    private void cancelSegmentClose() {
        if (segmentClose != null) main.removeCallbacks(segmentClose);
        segmentClose = null;
    }

    private void closeInput() {
        cancelSegmentClose();
        AudioInput previous = input;
        input = null;
        if (previous != null) previous.close();
    }

    // External-input services may omit onRmsChanged entirely. Coalesce the
    // actual pipe levels to one pending UI update. A level is never speech
    // evidence and cannot renew a provider watchdog or change the transcript.
    private final class InputMeter implements DoubleConsumer, Runnable {
        private final AudioInput owner;
        private final long epoch, request;
        private final AtomicBoolean queued = new AtomicBoolean();
        private volatile float latest;

        InputMeter(AudioInput owner, long epoch, long request) {
            this.owner = owner;
            this.epoch = epoch;
            this.request = request;
        }
        @Override public void accept(double value) {
            latest = (float) value;
            if (queued.compareAndSet(false, true)) main.post(this);
        }
        @Override public void run() {
            queued.set(false);
            if (input == owner && accepts(epoch, request)) listener.onLevel(latest);
        }
    }

    private void retryStandardInput(long epoch, long request) {
        if (!accepts(epoch, request) || !requestUsedBoost) return;
        inputUnsupported = true;
        if (onDevice) offlineRetryAfter = now() + INPUT_RECHECK_MS;
        else phoneRetryAfter = now() + INPUT_RECHECK_MS;
        switchBackend(epoch, request, "Reconnecting microphone…");
    }

    /** Optional source-derived hints, applied only to the next request; never interrupt capture. */
    public void setBiasingPhrases(List<String> phrases) {
        requireMainThread();
        if (policy.isClosed()) return;
        biasingPhrases = VoiceBiasHints.sanitize(phrases);
    }

    /**
     * allowSystemProvider must reflect the caller's existing speech-provider consent.
     * false strictly requires a supported on-device service; PREFER_OFFLINE alone
     * is not an enforceable privacy boundary on arbitrary speech providers.
     */
    public void start(String languageTag, boolean allowSystemProvider, boolean autoLanguageSwitch) {
        start(languageTag, allowSystemProvider, autoLanguageSwitch, false);
    }

    /** Direct phone recognition is an explicit user choice, never an offline retry. */
    public void start(String languageTag, boolean allowSystemProvider, boolean autoLanguageSwitch, boolean phoneOnly) {
        start(languageTag, allowSystemProvider, autoLanguageSwitch, phoneOnly, null);
    }

    VoiceSessionPolicy.RetryState retryState() { return policy.retryState(); }

    void start(String languageTag, boolean allowSystemProvider, boolean autoLanguageSwitch, boolean phoneOnly,
               VoiceSessionPolicy.RetryState retained) {
        requireMainThread();
        if (policy.isClosed()) return;
        boolean direct = allowSystemProvider && phoneOnly;
        String chosen = canonicalLanguage(languageTag);
        if (policy.isEnabled() && this.languageTag.equals(chosen)
                && this.allowSystemProvider == allowSystemProvider
                && requestedAutoSwitch == autoLanguageSwitch && preferPhone == direct) return;
        // Invalidate callbacks before cancellation can emit any provider callbacks.
        // A different language or detection mode still uses the same provider.
        // Preserve both a normal release gap and any provider retry deadline/failure
        // count across that reconfiguration. Even a healthy provider needs the gap.
        boolean reconfiguring = policy.isEnabled()
                && this.allowSystemProvider == allowSystemProvider && preferPhone == direct;
        if (reconfiguring) policy.restart(now());
        else policy.stop();
        removeScheduledWork();
        releaseRecognizer();
        transcript.reset();
        this.languageTag = chosen;
        this.allowSystemProvider = allowSystemProvider;
        requestedAutoSwitch = autoLanguageSwitch;
        preferPhone = forceSystemProvider = direct;
        requestLanguage = chosen;
        basicRequest = automaticDisabled = capabilityChecked = segmentationDisabled = false;
        onDeviceServiceFailures = fastEmptyRequests = 0;
        installedLanguages = Collections.emptyList();
        detectedLanguage = "";
        if (!reconfiguring) {
            inputUnsupported = false;
            policy.start(now(), retained);
        }
        startMuteMonitor();
        if (!policy.isForeground()) changeState(State.SUSPENDED, "Microphone paused while the app is in the background");
        else if (reconfiguring || policy.nextStartAt() > now()) {
            changeState(State.RETRYING, policy.consecutiveFailures() > 0
                    ? "Speech provider is recovering. Microphone will retry shortly…"
                    : reconfiguring ? "Updating speech settings… Microphone stays on" : "Resuming microphone…");
            scheduleNext();
        } else beginRequest();
    }

    public void stop() {
        requireMainThread();
        policy.stop();
        stopMuteMonitor();
        removeScheduledWork();
        releaseRecognizer();
        transcript.reset();
        listener.onLevel(0f);
        changeState(State.OFF, "Microphone off");
    }

    /**
     * Explicit user intent starts a separate phrase, for example switching from
     * recitation following to search. Clearing text alone cannot fence a provider's
     * cumulative partial/final, so release this request and rearm after the normal
     * short provider gap. Automatic reader following must not call this method.
     * Provider consent and the desired microphone switch are preserved.
     */
    public void startNewPhrase() {
        requireMainThread();
        if (policy.isClosed()) return;
        boolean enabled = policy.isEnabled();
        policy.restart(now()); // Invalidate callbacks before cancel() can produce one.
        removeScheduledWork();
        releaseRecognizer();
        transcript.reset();
        fastEmptyRequests = 0;
        detectedLanguage = "";
        listener.onLevel(0f);
        if (!enabled) return;
        if (!policy.isForeground()) {
            changeState(State.SUSPENDED, "Microphone paused while the app is in the background");
        } else {
            changeState(State.RETRYING, "Starting a new phrase… Microphone stays on");
            scheduleNext();
        }
    }

    /** A complete spoken lookup can start a new search without interrupting capture. */
    void markSearchReference(VoiceTranscript.Update update, int scope) {
        requireMainThread();
        transcript.markSearchReference(update, scope);
    }

    /** Preserves the user's switch but releases capture immediately when backgrounded. */
    public void setForeground(boolean foreground) {
        requireMainThread();
        if (policy.isClosed() || policy.isForeground() == foreground) return;
        policy.setForeground(foreground, now());
        if (foreground) startMuteMonitor();
        else stopMuteMonitor();
        fastEmptyRequests = 0;
        removeScheduledWork();
        releaseRecognizer();
        transcript.discardPartial(currentUtterance);
        listener.onLevel(0f);
        if (!policy.isEnabled()) return;
        if (foreground) {
            if (policy.nextStartAt() > now()) {
                changeState(State.RETRYING, "Speech provider is recovering. Microphone will retry shortly…");
                scheduleNext();
            } else beginRequest();
        } else changeState(State.SUSPENDED, "Microphone paused while the app is in the background");
    }

    public boolean isEnabled() { return policy.isEnabled(); }
    public State state() { return state; }
    public boolean isOnDevice() { return recognizer != null && onDevice; }
    public boolean usingOnDevice() { return isOnDevice(); }
    boolean automaticLanguageRequested() {
        return Build.VERSION.SDK_INT >= 34 && requestedAutoSwitch && !listener.readerContext()
                && !automaticDisabled && !basicRequest;
    }
    public String languageTag() { return languageTag; }
    String activeLanguage() { return requestLanguage == null ? languageTag : requestLanguage; }
    public String detectedLanguage() { return detectedLanguage; }

    @Override public void close() {
        requireMainThread();
        if (policy.isClosed()) return;
        policy.close();
        stopMuteMonitor();
        removeScheduledWork();
        releaseRecognizer();
        transcript.reset();
        listener.onLevel(0f);
        changeState(State.OFF, "Microphone off");
    }

    private void beginRequest() {
        requireMainThread();
        retry = null;
        long request = policy.begin(now());
        if (request == 0) return;
        long epoch = policy.epoch();
        requestStartedAt = now();
        currentUtterance = ++utteranceSequence;
        listeningStarted = false;
        speechObserved = stopRequested = false;
        requestBiasingPhrases = Collections.emptyList();
        requestHasOptionalExtras = false;
        requestUsedBoost = requestSegmented = streaming = false;
        readerRequest = listener.readerContext();
        if (readerRequest && requestedAutoSwitch && !requestLanguage.equals(languageTag)
                && !Locale.forLanguageTag(requestLanguage).getLanguage().equals(Locale.forLanguageTag(languageTag).getLanguage())) {
            // Auto search may have selected another installed language. A new
            // reader request needs a fresh check for its Arabic base model.
            requestLanguage = languageTag;
            capabilityChecked = false;
        }
        lastPartial = "";
        lastPartialAt = -1;
        if (!captureAllowed(epoch, request)) return;
        try {
            boolean nextOnDevice = !forceSystemProvider && Build.VERSION.SDK_INT >= 31
                    && SpeechRecognizer.isOnDeviceRecognitionAvailable(context);
            if (onDevice != nextOnDevice) {
                // A lifecycle pause may already have released the old instance.
                // Its language model and optional-feature knowledge still belong
                // to that provider and must not leak into the replacement.
                releaseRecognizer();
                capabilityChecked = false;
                installedLanguages = Collections.emptyList();
                requestLanguage = languageTag;
                detectedLanguage = "";
                basicRequest = automaticDisabled = segmentationDisabled = false;
                onDeviceServiceFailures = 0;
                inputUnsupported = false;
            }
            onDevice = nextOnDevice;
            if (now() < (onDevice ? offlineRetryAfter : phoneRetryAfter)) inputUnsupported = true;
            if (!onDevice && !allowSystemProvider) {
                offlineUnavailable(epoch, request);
                return;
            }
            if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) {
                unavailable(epoch, request, "Enable a speech recognition service in phone settings.");
                return;
            }
            if (recognizer == null) {
                try {
                    if (onDevice && Build.VERSION.SDK_INT >= 31) recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context);
                    else recognizer = SpeechRecognizer.createSpeechRecognizer(context);
                } catch (SecurityException exception) {
                    throw exception; // Permission failures remain fatal, never a provider fallback.
                } catch (RuntimeException exception) {
                    // Installed/available can race a provider update. A failed factory has no
                    // listener or startup watchdog to report the service failure later.
                    serviceFailed(epoch, request, "Speech service could not start. Reconnecting…");
                    return;
                }
            }
            if (Build.VERSION.SDK_INT >= 33 && !basicRequest) {
                listener.onPrepareHints();
                if (!accepts(epoch, request)) return;
                // The capability probe, live request and recovery share an immutable snapshot.
                requestBiasingPhrases = biasingPhrases;
            }
            // Normal terminal callbacks permit sequential reuse. The new listener
            // fences old listener/timer work; fault and lifecycle paths still destroy.
            recognizer.setRecognitionListener(new SessionListener(epoch, request));
            changeState(State.STARTING, "Preparing microphone · " + providerLabel());
            if (!accepts(epoch, request)) return;
            if (Build.VERSION.SDK_INT >= 33 && !capabilityChecked) checkSupport(epoch, request);
            else listen(epoch, request);
        } catch (SecurityException exception) {
            unavailable(epoch, request, "Microphone access was denied. Check the app permission.");
        } catch (RuntimeException exception) {
            serviceFailed(epoch, request, "Speech service is reconnecting…");
        }
    }

    private Intent recognitionIntent() {
        requestHasOptionalExtras = false;
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, requestLanguage)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, VoiceTranscript.MAX_ALTERNATIVES);
        // Do not use enormous silence durations: providers may ignore them or delay finals.
        if (onDevice) intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        if (basicRequest) return intent;
        if (Build.VERSION.SDK_INT >= 33 && !requestBiasingPhrases.isEmpty()) {
            // This is only a provider hint, never an instruction to replace its transcript.
            intent.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, new ArrayList<>(requestBiasingPhrases));
            requestHasOptionalExtras = true;
        }
        if (Build.VERSION.SDK_INT >= 34 && automaticLanguageRequested()) {
            requestHasOptionalExtras = true;
            intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true);
            ArrayList<String> allowed = new ArrayList<>();
            Collections.addAll(allowed, "ar", "hi-IN", "ur", "en-IN", "en-US");
            if (!allowed.contains(languageTag)) allowed.add(languageTag);
            ArrayList<String> switchable = new ArrayList<>();
            for (String installed : installedLanguages) {
                if (!isRelevantLanguage(installed)) continue;
                // Providers may match exact BCP 47 tags. A switchable ar-SA or ur-PK
                // must not be excluded by a detection list containing only ar or ur.
                if (!allowed.contains(installed)) allowed.add(installed);
                switchable.add(installed);
            }
            intent.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES, allowed);
            // Language switching needs downloaded models. Detection alone is safe when
            // the provider cannot tell us which switching models are present.
            if (switchable.size() >= 2) {
                intent.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED);
                intent.putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, switchable);
            }
        }
        return intent;
    }

    @android.annotation.TargetApi(33)
    private void checkSupport(long epoch, long request) {
        if (!accepts(epoch, request) || recognizer == null) return;
        Intent intent = recognitionIntent();
        supportFallback = () -> {
            supportFallback = null;
            if (!accepts(epoch, request) || listeningStarted) return;
            // Capability introspection is optional; do not strand a usable service.
            capabilityChecked = true;
            listen(epoch, request);
        };
        // Automatic search needs the installed model list to select a fallback.
        // Fixed-language requests already have a usable base language.
        main.postDelayed(supportFallback, automaticLanguageRequested() ? SUPPORT_WAIT_MS : FIXED_LANGUAGE_WAIT_MS);
        try {
            Api33.check(recognizer, intent, main, new SupportCallback() {
                @Override public void supported(List<String> installed) {
                    if (!accepts(epoch, request) || listeningStarted) return;
                    removeSupportFallback();
                    capabilityChecked = true;
                    installedLanguages = canonicalModels(installed);
                    if (onDevice && !installedLanguages.isEmpty()) {
                        String model = installedLanguage(installedLanguages, languageTag);
                        // Auto search can start with another installed language
                        // if the preferred Arabic model is missing. A reader or
                        // a fixed-language search must honor its chosen language.
                        // Android 13 can report installed models even though
                        // it cannot switch languages within a live request.
                        if (model == null && requestedAutoSwitch && !automaticDisabled && !readerRequest) {
                            for (String fallback : new String[]{"hi-IN", "ur-PK", "en-IN"}) {
                                model = installedLanguage(installedLanguages, fallback);
                                if (model != null) break;
                            }
                        }
                        if (model == null) {
                            unsupportedLanguage(epoch, request);
                            return;
                        }
                        requestLanguage = model;
                    }
                    listen(epoch, request);
                }
                @Override public void unsupported(int error) {
                    if (!accepts(epoch, request) || listeningStarted) return;
                    removeSupportFallback();
                    if (error >= SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                            && error <= SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                        // Introspection is optional, permission and provider failures are not.
                        // Honor the same terminal policy before any audio capture is started.
                        handleError(epoch, request, error);
                    } else {
                        // ERROR_CANNOT_CHECK_SUPPORT and unknown capability-only errors do
                        // not establish that normal recognition is unavailable.
                        capabilityChecked = true;
                        listen(epoch, request);
                    }
                }
            });
        } catch (SecurityException exception) {
            unavailable(epoch, request, "Microphone access was denied. Check the app permission.");
        } catch (RuntimeException ignored) {
            removeSupportFallback();
            capabilityChecked = true;
            listen(epoch, request);
        }
    }

    // Mute or permission can change in the background, during a provider cooldown
    // or while the asynchronous model check is pending. Do not retry a user mute.
    private boolean captureAllowed(long epoch, long request) {
        String restriction = captureRestriction();
        if (restriction == null) return true;
        unavailable(epoch, request, restriction);
        return false;
    }

    private String captureRestriction() {
        try {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                return "Microphone permission is required. Tap the microphone to allow it.";
            }
            AudioManager audio = context.getSystemService(AudioManager.class);
            if (audio != null && audio.isMicrophoneMute()) {
                return "Mic muted. Turn on microphone access in your phone settings, then tap the mic.";
            }
            return null;
        } catch (RuntimeException failure) {
            return "Could not check microphone access. Check phone settings, then tap the mic.";
        }
    }

    /** A mute during quiet capture or a retry gap must take effect before the next endpoint. */
    private void startMuteMonitor() {
        if (Build.VERSION.SDK_INT < 28 || muteReceiver != null || !policy.isEnabled()
                || !policy.isForeground() || policy.isClosed()) return;
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) {
                if (intent == null || !AudioManager.ACTION_MICROPHONE_MUTE_CHANGED.equals(intent.getAction())
                        || !policy.isEnabled() || !policy.isForeground() || policy.isClosed()) return;
                // This protected broadcast has no state payload. Re-read the actual device
                // state so an unmute notification can neither stop nor restart capture.
                String restriction = captureRestriction();
                if (restriction == null) return;
                // A cooldown has no active request token. Revoke the whole user session
                // before cancel() can report late words; unmute always needs another tap.
                policy.stop();
                stopMuteMonitor();
                removeScheduledWork();
                releaseRecognizer();
                transcript.reset();
                listener.onLevel(0f);
                changeState(State.UNAVAILABLE, restriction);
            }
        };
        try {
            IntentFilter filter = new IntentFilter(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else context.registerReceiver(receiver, filter);
            muteReceiver = receiver;
        } catch (RuntimeException ignored) {
            // Boundary permission/mute checks remain authoritative if an OEM cannot
            // register this optional live notification. Never create a polling loop.
        }
    }

    private void stopMuteMonitor() {
        BroadcastReceiver previous = muteReceiver;
        muteReceiver = null;
        if (previous != null) {
            try { context.unregisterReceiver(previous); }
            catch (RuntimeException ignored) { }
        }
    }

    private void listen(long epoch, long request) {
        if (!accepts(epoch, request) || listeningStarted || recognizer == null) return;
        if (!captureAllowed(epoch, request)) return;
        listeningStarted = true;
        startupWatchdog = () -> {
            if (requestSegmented) retryUnsegmented(epoch, request);
            else if (requestUsedBoost) retryStandardInput(epoch, request);
            else serviceFailed(epoch, request, "Speech service did not become ready. Reconnecting…");
        };
        main.postDelayed(startupWatchdog, STARTUP_WAIT_MS);
        try {
            Intent intent = recognitionIntent();
            // Never start recording during capability discovery. The pipe belongs
            // to this one live request, including when the recognizer is reused.
            if (softVoice && !inputUnsupported && !basicRequest && inputFactory != null) {
                try {
                    input = inputFactory.create();
                } catch (SecurityException denied) {
                    throw denied;
                } catch (java.io.IOException | RuntimeException unavailable) {
                    // A pipe allocation failure is local to the optional input. The
                    // recognizer and its original, unmodified intent are still usable.
                    inputUnsupported = true;
                }
                if (input != null) {
                    requestUsedBoost = true;
                    input.attach(intent);
                }
            }
            // Ask for consecutive endpoints on the same microphone. Engines
            // that ignore this continue to use ordinary onResults. Disable
            // just this extra if the service rejects the live request.
            if (Build.VERSION.SDK_INT >= 33 && readerRequest && !basicRequest && !segmentationDisabled) {
                requestSegmented = true;
                if (input != null) {
                    intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
                } else {
                    intent.putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION,
                            RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS);
                    intent.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L);
                }
            }
            recognizer.startListening(intent);
            if (accepts(epoch, request) && input != null) {
                AudioInput active = input;
                active.start(() -> main.post(() -> {
                            if (input == active) retryStandardInput(epoch, request);
                        }),
                        () -> main.post(() -> {
                            if (accepts(epoch, request) && input == active)
                                unavailable(epoch, request, "Microphone access was denied. Check the app permission.");
                        }), new InputMeter(active, epoch, request));
            }
        } catch (SecurityException exception) {
            unavailable(epoch, request, "Microphone access was denied. Check the app permission.");
        } catch (RuntimeException exception) {
            if (requestSegmented) retryUnsegmented(epoch, request);
            else if (requestUsedBoost || input != null) retryStandardInput(epoch, request);
            else serviceFailed(epoch, request, "Speech service could not start. Reconnecting…");
        }
    }

    private void retryUnsegmented(long epoch, long request) {
        if (!accepts(epoch, request)) return;
        segmentationDisabled = true;
        switchBackend(epoch, request, "Continuous speech unavailable. Resuming ordinary phrases…");
    }

    private void unsupportedLanguage(long epoch, long request) {
        if (!accepts(epoch, request)) return;
        if (automaticLanguageRequested()) {
            automaticDisabled = true;
            capabilityChecked = false;
            switchBackend(epoch, request, "Automatic language detection is unavailable. Using " + languageName() + "…");
        } else if (onDevice && allowSystemProvider && !forceSystemProvider) {
            forceSystemProvider = true;
            capabilityChecked = false;
            installedLanguages = Collections.emptyList();
            switchBackend(epoch, request, "Offline speech is unavailable for this language. Connecting to your selected phone service…");
        } else if (onDevice && !allowSystemProvider) {
            offlineUnavailable(epoch, request);
        } else {
            unavailable(epoch, request, "No " + languageName() + " model. Hold the mic for settings.");
        }
    }

    private void offlineUnavailable(long epoch, long request) {
        if (!accepts(epoch, request)) return;
        boolean available = false;
        try { available = SpeechRecognizer.isRecognitionAvailable(context); }
        catch (RuntimeException ignored) { /* Discovery must never grant consent. */ }
        unavailable(epoch, request, "Offline " + languageName() + " unavailable. Hold the mic for settings.");
        if (available && state == State.UNAVAILABLE && !allowSystemProvider) listener.onPhoneServiceNeeded();
    }

    private void switchBackend(long epoch, long request, String message) {
        if (!policy.retryWithNewBackend(epoch, request, now())) return;
        // A change of audio input alone preserves the installed model,
        // including a regional fallback on Android 13.
        if (forceSystemProvider || !capabilityChecked) requestLanguage = languageTag;
        transcript.discardPartial(currentUtterance);
        removeScheduledWork();
        releaseRecognizer();
        listener.onLevel(0f);
        changeState(State.RETRYING, message);
        scheduleNext();
    }

    private void unavailable(long epoch, long request, String message) {
        finish(epoch, request, VoiceSessionPolicy.End.FATAL, message);
    }

    /** Service startup failures, disconnects and missing readiness can exhaust preferred retries. */
    private void serviceFailed(long epoch, long request, String message) {
        if (!accepts(epoch, request)) return;
        if (onDevice && allowSystemProvider && !forceSystemProvider) {
            onDeviceServiceFailures = Math.min(SERVICE_FAILURES_BEFORE_FALLBACK, onDeviceServiceFailures + 1);
            boolean phoneServiceAvailable = false;
            if (onDeviceServiceFailures >= SERVICE_FAILURES_BEFORE_FALLBACK) {
                try { phoneServiceAvailable = SpeechRecognizer.isRecognitionAvailable(context); }
                catch (RuntimeException ignored) { /* Keep the existing bounded retry if discovery fails. */ }
            }
            if (phoneServiceAvailable) {
                forceSystemProvider = true;
                capabilityChecked = false;
                installedLanguages = Collections.emptyList();
                switchBackend(epoch, request,
                        "On-device speech is not responding. Connecting to your allowed phone provider…");
                return;
            }
        }
        finish(epoch, request, VoiceSessionPolicy.End.TRANSIENT, message);
    }

    private void finish(long epoch, long request, VoiceSessionPolicy.End reason, String message) {
        if (!accepts(epoch, request)) return;
        long time = now();
        if (reason == VoiceSessionPolicy.End.SILENCE || reason == VoiceSessionPolicy.End.NO_MATCH) {
            if (!speechObserved && time - requestStartedAt < FAST_EMPTY_REQUEST_MS) {
                fastEmptyRequests = Math.min(FAST_EMPTY_REQUESTS_BEFORE_RECOVERY, fastEmptyRequests + 1);
                if (fastEmptyRequests == FAST_EMPTY_REQUESTS_BEFORE_RECOVERY) {
                    if (requestSegmented) {
                        fastEmptyRequests = 0;
                        retryUnsegmented(epoch, request);
                        return;
                    }
                    if (requestUsedBoost) {
                        fastEmptyRequests = 0;
                        retryStandardInput(epoch, request);
                        return;
                    }
                    // A provider can return a terminal empty/no-match immediately forever.
                    // Treat only that repeated sub-second loop as a service retry; a real
                    // quiet wait or observed speech still keeps normal low-gap reuse.
                    reason = VoiceSessionPolicy.End.TRANSIENT;
                    message = "Speech service returned no words repeatedly. Reconnecting…";
                }
            } else fastEmptyRequests = 0;
        } else if (reason == VoiceSessionPolicy.End.RESULT) fastEmptyRequests = 0;
        if (!policy.finish(epoch, request, reason, time)) return;
        closeInput();
        transcript.discardPartial(currentUtterance);
        removeScheduledWork();
        if (reason == VoiceSessionPolicy.End.RESULT || reason == VoiceSessionPolicy.End.SILENCE
                || reason == VoiceSessionPolicy.End.NO_MATCH) {
            // Completed quiet/no-match requests demonstrate a working endpoint too.
            // They break a service-fault streak and never trigger provider fallback.
            onDeviceServiceFailures = 0;
            // The provider has finished this request. Avoid rebinding a healthy
            // service for every phrase; never overlap a new start with a result wait.
            listeningStarted = false;
            speechObserved = stopRequested = false;
        } else releaseRecognizer();
        listener.onLevel(0f);
        if (reason == VoiceSessionPolicy.End.FATAL) {
            stopMuteMonitor();
            changeState(State.UNAVAILABLE, message);
        } else {
            changeState(State.RETRYING, message);
            scheduleNext();
        }
    }

    private void handleError(long epoch, long request, int error) {
        if (!accepts(epoch, request)) return;
        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            unavailable(epoch, request, "Microphone access was denied. Check the app permission.");
        } else if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
            unsupportedLanguage(epoch, request);
        } else if (error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            finish(epoch, request, VoiceSessionPolicy.End.SILENCE, "Still on · Ready for your next phrase");
        } else if (error == SpeechRecognizer.ERROR_NO_MATCH) {
            finish(epoch, request, VoiceSessionPolicy.End.NO_MATCH, "No words recognized. Check the voice language.");
        } else if (error == SpeechRecognizer.ERROR_TOO_MANY_REQUESTS) {
            finish(epoch, request, VoiceSessionPolicy.End.RATE_LIMIT, "Speech provider is busy. Microphone will retry shortly…");
        } else if (requestSegmented && error == SpeechRecognizer.ERROR_CLIENT) {
            retryUnsegmented(epoch, request);
        } else if (requestUsedBoost && (error == SpeechRecognizer.ERROR_CLIENT
                || error == SpeechRecognizer.ERROR_AUDIO || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY)) {
            // First retry only the capture path. Preserve language, hints and offline consent.
            retryStandardInput(epoch, request);
        } else if (error == SpeechRecognizer.ERROR_CLIENT && !basicRequest && requestHasOptionalExtras) {
            // Some engines reject optional extras even after reporting support.
            basicRequest = automaticDisabled = capabilityChecked = true;
            switchBackend(epoch, request, "Retrying with basic speech recognition…");
        } else if (error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED
                || error == SpeechRecognizer.ERROR_SERVER || error == SpeechRecognizer.ERROR_CLIENT) {
            serviceFailed(epoch, request, "Speech service error. Retrying…");
        } else if (error == SpeechRecognizer.ERROR_AUDIO || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
            finish(epoch, request, VoiceSessionPolicy.End.TRANSIENT, "Mic busy. Check microphone access or close other recording apps.");
        } else if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
            finish(epoch, request, VoiceSessionPolicy.End.TRANSIENT, "Speech service offline. Check your connection.");
        } else {
            finish(epoch, request, VoiceSessionPolicy.End.TRANSIENT, "Speech service is reconnecting… Tap the microphone to stop");
        }
    }

    private void scheduleNext() {
        if (!policy.isEnabled() || !policy.isForeground() || policy.isClosed()
                || policy.activeRequest() != 0 || policy.nextStartAt() == Long.MAX_VALUE) return;
        if (retry != null) main.removeCallbacks(retry);
        long epoch = policy.epoch();
        retry = () -> {
            retry = null;
            if (policy.epoch() == epoch && policy.isEnabled() && policy.isForeground()) beginRequest();
        };
        main.postDelayed(retry, Math.max(0, policy.nextStartAt() - now()));
    }

    private void providerReady(long epoch, long request) {
        if (!accepts(epoch, request)) return;
        // Level changes alone are not readiness. Providers may report actual
        // speech/text before onReadyForSpeech, which is sufficient to clear this.
        if (startupWatchdog != null) main.removeCallbacks(startupWatchdog);
        startupWatchdog = null;
    }

    private void observeSpeech(long epoch, long request, boolean changedText) {
        if (!accepts(epoch, request)) return;
        providerReady(epoch, request);
        if (!speechObserved || changedText) lastSpeechProgressAt = now();
        speechObserved = true;
        if (stopRequested || resultWatchdog != null || progressWatchdog != null) return;
        progressWatchdog = () -> checkSpeechProgress(epoch, request);
        main.postDelayed(progressWatchdog, progressWaitMs());
    }

    private long progressWaitMs() {
        // A recognizer that has emitted one real partial can freeze before
        // the second. Keep the long lease for services that only emit finals.
        if (readerRequest && lastPartialAt >= 0)
            return streaming ? READER_STALL_MS : FIRST_PARTIAL_STALL_MS;
        return streaming ? STREAM_STALL_MS : SPEECH_PROGRESS_WAIT_MS;
    }

    private void checkSpeechProgress(long epoch, long request) {
        if (!accepts(epoch, request)) return;
        progressWatchdog = null;
        if (!speechObserved || stopRequested || resultWatchdog != null) return;
        long remaining = progressWaitMs() - (now() - lastSpeechProgressAt);
        if (remaining > 0) {
            progressWatchdog = () -> checkSpeechProgress(epoch, request);
            main.postDelayed(progressWatchdog, remaining);
            return;
        }
        // This is a bounded utterance lease, not a claim that optional callbacks
        // prove failure. Ask for captured speech before canceling a stuck request.
        stopRequested = true;
        closeInput();
        awaitFinalResult(epoch, request, "Refreshing speech capture… Microphone stays on");
        if (!accepts(epoch, request) || recognizer == null) return;
        try {
            recognizer.stopListening();
        } catch (SecurityException exception) {
            unavailable(epoch, request, "Microphone access was denied. Check the app permission.");
        } catch (RuntimeException exception) {
            finish(epoch, request, VoiceSessionPolicy.End.TRANSIENT, "Speech service is reconnecting…");
        }
    }

    private void awaitFinalResult(long epoch, long request, String message) {
        if (!accepts(epoch, request) || resultWatchdog != null) return;
        providerReady(epoch, request);
        removeProgressWatchdog();
        // Duplicate endpoints and late partials must never extend this deadline.
        resultWatchdog = () -> {
            if (requestSegmented) retryUnsegmented(epoch, request);
            else if (requestUsedBoost) retryStandardInput(epoch, request);
            else serviceFailed(epoch, request, "Speech results were delayed. Reconnecting…");
        };
        main.postDelayed(resultWatchdog, streaming || readerRequest && lastPartialAt >= 0
                ? STREAM_FINAL_MS : RESULT_WAIT_MS);
        changeState(State.PROCESSING, message);
    }

    private boolean publish(long epoch, long request, Bundle result, boolean isFinal) {
        if (!accepts(epoch, request) || result == null) return false;
        ArrayList<String> candidates = VoiceResultCandidates.read(result);
        if (candidates == null || candidates.isEmpty()) return false;
        // Provider order is retained; optional/missing/-1 confidence values never
        // manufacture an accuracy percentage or discard a useful alternative.
        VoiceTranscript.Update update = listener.followingReader()
                ? transcript.acceptReader(currentUtterance, candidates, isFinal, now())
                : transcript.accept(currentUtterance, candidates, isFinal, now());
        if (update == null) return false;
        // A fast provider that has demonstrably been streaming and then
        // freezes should not strand the reader until the long utterance
        // lease. Quiet readiness and providers without partials keep it.
        String primary = update.utteranceHypotheses.get(0);
        // Punctuation and diacritic churn is not new reading progress. Keep
        // the original provider text in the transcript and on screen.
        if (readerRequest) primary = TextMatch.normalize(primary);
        boolean changed = !lastPartial.equals(primary);
        if (!isFinal && changed && !stopRequested && resultWatchdog == null) {
            lastPartial = primary;
            long time = now();
            if (readerRequest && lastPartialAt < 0) removeProgressWatchdog();
            if (!streaming && lastPartialAt >= 0 && time - lastPartialAt <= 2500) {
                streaming = true;
                removeProgressWatchdog();
            }
            lastPartialAt = time;
        }
        observeSpeech(epoch, request, changed);
        listener.onTranscript(update);
        return true;
    }

    private final class SessionListener implements RecognitionListener {
        private final long epoch, request;
        private boolean receivedSegment;
        SessionListener(long epoch, long request) { this.epoch = epoch; this.request = request; }

        // Registration precedes asynchronous model discovery. A listener may
        // already exist even though no audio request has been started yet.
        private boolean liveRequest() { return listeningStarted && accepts(epoch, request); }

        @Override public void onReadyForSpeech(Bundle params) {
            if (!liveRequest()) return;
            providerReady(epoch, request);
            if (!speechObserved && resultWatchdog == null) changeState(State.LISTENING, "Listening · " + providerLabel());
        }
        @Override public void onBeginningOfSpeech() {
            if (!liveRequest()) return;
            observeSpeech(epoch, request, false);
            if (resultWatchdog == null) changeState(State.HEARING, "Hearing you · " + providerLabel());
        }
        @Override public void onRmsChanged(float rmsdB) {
            if (!liveRequest() || requestUsedBoost || resultWatchdog != null) return;
            long time = now();
            if (time - lastLevelAt < 80) return;
            lastLevelAt = time;
            listener.onLevel(Float.isNaN(rmsdB) ? 0f : Math.max(0f, Math.min(1f, (rmsdB + 2f) / 12f)));
        }
        @Override public void onBufferReceived(byte[] buffer) { /* Audio is neither stored nor exposed. */ }
        @Override public void onEndOfSpeech() {
            if (!liveRequest()) return;
            // For an external segmented session, closing the descriptor
            // signals EOF. Allow the accompanying segment callback to claim
            // this endpoint before interrupting capture. Never extend the
            // grace period on duplicate endpoints. Stop/mute still close now.
            if (requestSegmented && input != null && !stopRequested) {
                if (segmentClose == null) {
                    segmentClose = this::closeAtEndpoint;
                    main.postDelayed(segmentClose, 550);
                }
            } else closeInput();
            awaitFinalResult(epoch, request, "Finishing this phrase… Microphone stays on");
        }
        private void closeAtEndpoint() {
            if (liveRequest()) closeInput();
        }
        @Override public void onError(int error) {
            handleError(epoch, request, error);
        }
        @Override public void onResults(Bundle results) {
            if (!liveRequest()) return;
            finishResults(publish(epoch, request, results, true) || receivedSegment);
        }
        private void finishResults(boolean recognized) {
            // Listener code may stop/reconfigure the controller; finish rechecks the token.
            finish(epoch, request, recognized ? VoiceSessionPolicy.End.RESULT : VoiceSessionPolicy.End.NO_MATCH,
                    recognized ? "Still on · Ready for your next phrase" : "No words recognized. Check the voice language.");
        }
        @Override public void onPartialResults(Bundle partialResults) {
            if (!liveRequest()) return;
            if (publish(epoch, request, partialResults, false) && accepts(epoch, request)
                    && resultWatchdog == null) changeState(State.HEARING, "Hearing you · " + providerLabel());
        }
        @Override public void onEvent(int eventType, Bundle params) { }
        @Override public void onSegmentResults(Bundle segmentResults) {
            if (!liveRequest()) return;
            if (!publish(epoch, request, segmentResults, true) || !accepts(epoch, request)) return;
            receivedSegment = true;
            currentUtterance = ++utteranceSequence;
            if (!stopRequested && (!requestUsedBoost || input != null)) {
                // A segment can continue while the provider owns a live mic. After
                // external-input EOF it cannot reopen the pipe. Keep the original
                // final deadline until the terminal callback or standard-mic retry.
                cancelSegmentClose();
                removeResultWatchdog();
                removeProgressWatchdog();
                lastPartial = "";
                speechObserved = streaming = false;
                lastPartialAt = -1;
                changeState(State.LISTENING, "Listening · " + providerLabel());
            }
        }
        @Override public void onEndOfSegmentedSession() {
            // An empty segmented endpoint needs the same loop protection as empty onResults.
            if (liveRequest()) finishResults(receivedSegment);
        }
        @Override public void onLanguageDetection(Bundle results) {
            if (!liveRequest() || results == null || Build.VERSION.SDK_INT < 34) return;
            try {
                String detected = results.getString(SpeechRecognizer.DETECTED_LANGUAGE);
                if (detected != null && !detected.isEmpty()) detectedLanguage = detected;
            } catch (RuntimeException ignored) {
                // Optional provider metadata must not interrupt a live phrase.
            }
        }
    }

    private boolean accepts(long epoch, long request) { return policy.accepts(epoch, request); }
    private String languageName() { return Locale.forLanguageTag(languageTag).getDisplayLanguage(Locale.getDefault()); }
    private String providerLabel() {
        String language = automaticLanguageRequested() ? "Auto · "
                + Locale.forLanguageTag(requestLanguage).getDisplayLanguage(Locale.getDefault()) + " fallback" : languageName();
        return language + (onDevice ? " · on device" : " · phone speech service");
    }

    private void changeState(State next, String message) {
        if (state == next && detail.equals(message)) return;
        state = next; detail = message;
        listener.onStateChanged(next, message);
    }

    private void removeSupportFallback() {
        if (supportFallback != null) main.removeCallbacks(supportFallback);
        supportFallback = null;
    }

    private void removeScheduledWork() {
        if (retry != null) main.removeCallbacks(retry);
        if (startupWatchdog != null) main.removeCallbacks(startupWatchdog);
        removeResultWatchdog();
        removeProgressWatchdog();
        removeSupportFallback();
        retry = startupWatchdog = null;
    }

    private void removeResultWatchdog() {
        if (resultWatchdog != null) main.removeCallbacks(resultWatchdog);
        resultWatchdog = null;
    }

    private void removeProgressWatchdog() {
        if (progressWatchdog != null) main.removeCallbacks(progressWatchdog);
        progressWatchdog = null;
    }

    private void releaseRecognizer() {
        lastPartial = "";
        closeInput();
        requestUsedBoost = false;
        SpeechRecognizer previous = recognizer;
        recognizer = null;
        listeningStarted = false;
        speechObserved = stopRequested = false;
        if (previous == null) return;
        try { previous.cancel(); } catch (RuntimeException ignored) { }
        try { previous.destroy(); } catch (RuntimeException ignored) { }
    }

    private static String canonicalLanguage(String tag) {
        if (tag == null || tag.trim().isEmpty()) return "hi-IN";
        String canonical = Locale.forLanguageTag(tag.replace('_', '-')).toLanguageTag();
        return canonical.equals("und") ? "hi-IN" : canonical;
    }

    private static List<String> canonicalModels(List<String> languages) {
        ArrayList<String> result = new ArrayList<>();
        if (languages == null) return result;
        for (String value : languages) {
            if (value == null || value.trim().isEmpty()) continue;
            String tag = Locale.forLanguageTag(value.trim().replace('_', '-')).toLanguageTag();
            if (!tag.equals("und") && !result.contains(tag)) result.add(tag);
        }
        return result;
    }

    // Providers can advertise only a regional model (e.g. ar-SA) for a generic request.
    private static String installedLanguage(List<String> languages, String wanted) {
        String base = Locale.forLanguageTag(wanted).getLanguage();
        String fallback = null;
        for (String value : languages) {
            if (value == null || value.trim().isEmpty()) continue;
            Locale model = Locale.forLanguageTag(value.replace('_', '-'));
            String tag = model.toLanguageTag();
            if (tag.equalsIgnoreCase(wanted)) return tag;
            if (fallback == null && model.getLanguage().equals(base)) fallback = tag;
        }
        return fallback;
    }

    private boolean isRelevantLanguage(String value) {
        String base = Locale.forLanguageTag(value).getLanguage();
        return base.equals("ar") || base.equals("hi") || base.equals("ur") || base.equals("en")
                || base.equals(Locale.forLanguageTag(languageTag).getLanguage());
    }

    private static long now() { return SystemClock.uptimeMillis(); }
    private static void requireMainThread() {
        if (Looper.myLooper() != Looper.getMainLooper()) throw new IllegalStateException("Voice controller requires the main thread");
    }

    private interface SupportCallback {
        void supported(List<String> installed);
        void unsupported(int error);
    }

    /** Keep API-33 types isolated from class loading on the supported API-26 path. */
    @android.annotation.TargetApi(33)
    private static final class Api33 {
        static void check(SpeechRecognizer recognizer, Intent intent, Handler handler, SupportCallback callback) {
            recognizer.checkRecognitionSupport(intent, command -> handler.post(command),
                    new android.speech.RecognitionSupportCallback() {
                        @Override public void onSupportResult(android.speech.RecognitionSupport support) {
                            callback.supported(support.getInstalledOnDeviceLanguages());
                        }
                        @Override public void onError(int error) { callback.unsupported(error); }
                    });
        }
    }
}

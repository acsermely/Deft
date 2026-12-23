//! speech.*: the Mac's voices, and its own speech recognition.
use super::{holds, invalid, text, Call};
use crate::types::{BridgeError, Outcome};
use serde_json::{json, Value};
use std::sync::atomic::{AtomicU64, Ordering};

#[cfg(not(target_os = "linux"))]
use mac as platform;
#[cfg(target_os = "linux")]
use linux as platform;
#[cfg(target_os = "linux")]
mod linux;

pub fn invoke(call: &Call) -> Outcome {
    let number = |key: &str| call.args.get(key).and_then(Value::as_f64).unwrap_or(1.0);
    let lang = call.args.get("lang").and_then(Value::as_str);
    match call.method {
        "speech.speak" => {
            let words = text(call.args, "text")?;
            if words.trim().is_empty() || words.chars().count() > 4000 {
                return Err(invalid("text must be 1 to 4000 characters"));
            }
            let (rate, pitch) = (number("rate"), number("pitch"));
            if ![rate, pitch].iter().all(|n| (0.25..=4.0).contains(n)) {
                return Err(invalid("rate and pitch are 0.25 to 4"));
            }
            static NEXT: AtomicU64 = AtomicU64::new(1);
            let id = match call.args.get("id").and_then(Value::as_str) {
                Some(id) => id.to_string(),
                None => format!("t{}", NEXT.fetch_add(1, Ordering::Relaxed)),
            };
            platform::speak(call, &id, words, lang, rate as f32, pitch as f32)?;
            Ok(json!({ "id": id }))
        }
        "speech.stop" => {
            platform::stop(&call.app.id);
            Ok(Value::Null)
        }
        "speech.voices" => platform::voices(&call.app.id),
        "speech.recognize" => {
            if !holds(call, "microphone") {
                return Err(BridgeError::new("not_granted", "Listening needs the microphone too: declare it"));
            }
            if !call.ui.recent_tap(call.app) {
                return Err(BridgeError::new("cancelled", "Listening needs a tap in the app first"));
            }
            platform::recognize(call, lang, call.args.get("offline") == Some(&json!(true)))
        }
        "speech.finish" | "speech.cancel" => {
            platform::end(&call.app.id, call.method == "speech.finish");
            Ok(Value::Null)
        }
        _ => Err(BridgeError::new("unsupported", format!("No method {}", call.method))),
    }
}

pub fn release(app: &str) {
    // On Linux the app's connection is only dropped: asking the daemon from here could hold up the page's close.
    #[cfg(target_os = "linux")]
    linux::close(app);
    #[cfg(not(target_os = "linux"))]
    {
        platform::stop(app);
        platform::end(app, false);
    }
}

pub fn ask_system() -> Result<(), BridgeError> {
    platform::allowed()
}

/// The web's rate (1 = normal, up to 4) on the Mac's scale (0.5 = normal, up to 1).
#[cfg_attr(not(target_os = "macos"), allow(dead_code))]
fn mac_rate(rate: f32) -> f32 {
    if rate <= 1.0 { rate / 2.0 } else { 0.5 + (rate - 1.0) / 6.0 }
}

#[cfg(target_os = "macos")]
mod mac {
    use super::*;
    use crate::events;
    use block2::RcBlock;
    use dispatch2::DispatchQueue;
    use objc2::{define_class, msg_send, rc::Retained, runtime::{Bool, NSObject, ProtocolObject}, AnyThread, DefinedClass};
    use objc2_avf_audio::*;
    use objc2_foundation::{NSBundle, NSError, NSLocale, NSObjectProtocol, NSString};
    use objc2_speech::*;
    use std::{cell::RefCell, collections::HashMap, ptr::NonNull, sync::{mpsc, LazyLock, Mutex}, time::{Duration, Instant}};

    // ---- speaking ----

    pub struct Ivars {
        app: String,
        /// The page's id for each utterance under way, by its address.
        ids: Mutex<HashMap<usize, String>>,
    }

    impl Ivars {
        fn ids(&self) -> std::sync::MutexGuard<'_, HashMap<usize, String>> {
            self.ids.lock().unwrap_or_else(|e| e.into_inner())
        }
    }

    define_class!(
        #[unsafe(super(NSObject))]
        #[ivars = Ivars]
        struct Listener;

        unsafe impl NSObjectProtocol for Listener {}

        unsafe impl AVSpeechSynthesizerDelegate for Listener {
            #[unsafe(method(speechSynthesizer:didFinishSpeechUtterance:))]
            fn finished(&self, _: &AVSpeechSynthesizer, what: &AVSpeechUtterance) {
                if let Some(id) = self.ivars().ids().remove(&(what as *const _ as usize)) {
                    events::emit(&self.ivars().app, "speech.done", json!({ "id": id }));
                }
            }

            #[unsafe(method(speechSynthesizer:didCancelSpeechUtterance:))]
            fn cancelled(&self, _: &AVSpeechSynthesizer, what: &AVSpeechUtterance) {
                self.ivars().ids().remove(&(what as *const _ as usize));
            }
        }
    );

    // The voice reports on the main thread, so it lives there.
    thread_local!(static VOICES: RefCell<HashMap<String, (Retained<AVSpeechSynthesizer>, Retained<Listener>)>> = RefCell::default());

    pub fn speak(call: &Call, id: &str, words: &str, lang: Option<&str>, rate: f32, pitch: f32) -> Result<(), BridgeError> {
        let voice = match lang {
            None => None,
            Some(lang) => Some(
                unsafe { AVSpeechSynthesisVoice::voiceWithLanguage(Some(&NSString::from_str(lang))) }
                    .map(|v| unsafe { v.identifier() }.to_string())
                    .ok_or_else(|| BridgeError::new("unavailable", format!("This Mac has no voice for {lang}")))?,
            ),
        };
        let (app, id, words) = (call.app.id.clone(), id.to_string(), words.to_string());
        call.ui.on_main(Box::new(move || {
            VOICES.with_borrow_mut(|voices| unsafe {
                let (synth, listener) = voices.entry(app.clone()).or_insert_with(|| {
                    let this = Listener::alloc().set_ivars(Ivars { app, ids: Mutex::default() });
                    let listener: Retained<Listener> = msg_send![super(this), init];
                    let synth = AVSpeechSynthesizer::new();
                    synth.setDelegate(Some(ProtocolObject::from_ref(&*listener)));
                    (synth, listener)
                });
                // A new text takes the place of the one before.
                synth.stopSpeakingAtBoundary(AVSpeechBoundary::Immediate);
                let what = AVSpeechUtterance::initWithString(AVSpeechUtterance::alloc(), &NSString::from_str(&words));
                what.setRate(mac_rate(rate));
                what.setPitchMultiplier(pitch.clamp(0.5, 2.0));
                if let Some(voice) = voice {
                    what.setVoice(AVSpeechSynthesisVoice::voiceWithIdentifier(&NSString::from_str(&voice)).as_deref());
                }
                listener.ivars().ids().insert(&*what as *const _ as usize, id);
                synth.speakUtterance(&what);
            });
        }));
        Ok(())
    }

    /// Also called on the main thread, so it does not wait.
    pub fn stop(app: &str) {
        let app = app.to_string();
        DispatchQueue::main().exec_async(move || {
            let synth = VOICES.with_borrow(|voices| voices.get(&app).map(|v| v.0.clone()));
            if let Some(synth) = synth {
                unsafe { synth.stopSpeakingAtBoundary(AVSpeechBoundary::Immediate) };
            }
        });
    }

    pub fn voices(_: &str) -> Outcome {
        let all = unsafe { AVSpeechSynthesisVoice::speechVoices() };
        Ok(all.iter()
            .map(|v| json!({ "name": unsafe { v.name() }.to_string(), "lang": unsafe { v.language() }.to_string(), "offline": true }))
            .collect())
    }

    // ---- listening ----

    enum Heard {
        Words { best: String, others: Vec<String>, last: bool },
        Failed,
        Finish,
        Cancel,
    }

    static LISTENING: LazyLock<Mutex<HashMap<String, mpsc::Sender<Heard>>>> = LazyLock::new(Default::default);

    fn listening() -> std::sync::MutexGuard<'static, HashMap<String, mpsc::Sender<Heard>>> {
        LISTENING.lock().unwrap_or_else(|e| e.into_inner())
    }

    pub fn end(app: &str, keep: bool) {
        if let Some(to) = listening().get(app) {
            let _ = to.send(if keep { Heard::Finish } else { Heard::Cancel });
        }
    }

    pub fn allowed() -> Result<(), BridgeError> {
        // macOS stops a process that asks without saying why in its Info.plist.
        if NSBundle::mainBundle().bundleIdentifier().is_none() {
            return Err(BridgeError::new("unavailable", "Listening needs the Barebone app bundle"));
        }
        let missing = |what: &str| {
            BridgeError::new("os_permission_missing", format!("Allow this app in System Settings, Privacy & Security, {what}"))
        };
        let wait = Duration::from_secs(120);
        let (tx, rx) = mpsc::channel();
        let microphone = RcBlock::new(move |ok: Bool| {
            let _ = tx.send(ok.as_bool());
        });
        unsafe { AVAudioApplication::requestRecordPermissionWithCompletionHandler(&microphone) };
        if rx.recv_timeout(wait) != Ok(true) {
            return Err(missing("Microphone"));
        }
        let (tx, rx) = mpsc::channel();
        let speech = RcBlock::new(move |status: SFSpeechRecognizerAuthorizationStatus| {
            let _ = tx.send(status == SFSpeechRecognizerAuthorizationStatus::Authorized);
        });
        unsafe { SFSpeechRecognizer::requestAuthorization(&speech) };
        if rx.recv_timeout(wait) != Ok(true) {
            return Err(missing("Speech Recognition"));
        }
        Ok(())
    }

    /// Takes the app off the list however listening ends.
    struct Turn(String);

    impl Drop for Turn {
        fn drop(&mut self) {
            listening().remove(&self.0);
        }
    }

    pub fn recognize(call: &Call, lang: Option<&str>, offline: bool) -> Outcome {
        allowed()?;
        let (tx, rx) = mpsc::channel();
        {
            let mut now = listening();
            if now.contains_key(&call.app.id) {
                return Err(BridgeError::new("in_use", "Already listening"));
            }
            now.insert(call.app.id.clone(), tx.clone());
        }
        let _turn = Turn(call.app.id.clone());
        let failed = |what: &str| BridgeError::new("failed", what);
        let cancelled = |what: &str| BridgeError::new("cancelled", what);
        unsafe {
            let recognizer = match lang {
                Some(lang) => {
                    let locale = NSLocale::initWithLocaleIdentifier(NSLocale::alloc(), &NSString::from_str(lang));
                    SFSpeechRecognizer::initWithLocale(SFSpeechRecognizer::alloc(), &locale)
                }
                None => SFSpeechRecognizer::init(SFSpeechRecognizer::alloc()),
            };
            let recognizer = recognizer
                .filter(|r| r.isAvailable())
                .ok_or_else(|| BridgeError::new("unavailable", "This Mac can't recognise that language"))?;
            let request = SFSpeechAudioBufferRecognitionRequest::new();
            request.setShouldReportPartialResults(true);
            request.setRequiresOnDeviceRecognition(offline && recognizer.supportsOnDeviceRecognition());

            let engine = AVAudioEngine::new();
            let microphone = engine.inputNode();
            let format = microphone.outputFormatForBus(0);
            if format.sampleRate() == 0.0 {
                return Err(BridgeError::new("unavailable", "This Mac has no microphone"));
            }
            let to = request.clone();
            let sound = RcBlock::new(move |buffer: NonNull<AVAudioPCMBuffer>, _: NonNull<AVAudioTime>| {
                to.appendAudioPCMBuffer(buffer.as_ref());
            });
            microphone.installTapOnBus_bufferSize_format_block(0, 1024, Some(&format), RcBlock::as_ptr(&sound));
            let on_result = RcBlock::new(move |result: *mut SFSpeechRecognitionResult, _: *mut NSError| {
                let _ = tx.send(match result.as_ref() {
                    None => Heard::Failed,
                    Some(result) => Heard::Words {
                        best: result.bestTranscription().formattedString().to_string(),
                        others: result.transcriptions().iter().map(|t| t.formattedString().to_string()).collect(),
                        last: result.isFinal(),
                    },
                });
            });
            let task = recognizer.recognitionTaskWithRequest_resultHandler(&request, &on_result);
            engine.prepare();
            let started = engine.startAndReturnError();
            let stop = || {
                engine.stop();
                microphone.removeTapOnBus(0);
                request.endAudio();
            };
            if started.is_err() {
                stop();
                task.cancel();
                return Err(failed("The microphone could not start"));
            }
            events::emit(&call.app.id, "speech.listening", json!({}));

            // The Mac does not say when a sentence is over: that is 1.5 s without a new word.
            let mut until = Instant::now() + Duration::from_secs(15);
            let latest = Instant::now() + Duration::from_secs(60);
            let mut words: Option<(String, Vec<String>)> = None;
            let mut ending = false;
            loop {
                let wait = until.min(latest).saturating_duration_since(Instant::now());
                match rx.recv_timeout(wait) {
                    Ok(Heard::Words { best, others, last }) => {
                        let new = words.as_ref().is_none_or(|w| w.0 != best);
                        if new && !last && !ending {
                            events::emit(&call.app.id, "speech.partial", json!({ "text": best }));
                            until = Instant::now() + Duration::from_millis(1500);
                        }
                        // The last result can come back empty after a good partial one.
                        if !best.is_empty() {
                            words = Some((best, others));
                        }
                        if last {
                            break;
                        }
                    }
                    Ok(Heard::Cancel) => {
                        stop();
                        task.cancel();
                        return Err(cancelled("Listening was cancelled"));
                    }
                    Ok(Heard::Failed) => break,
                    Ok(Heard::Finish) | Err(_) if !ending => {
                        ending = true;
                        stop();
                        // Time for the final, better text.
                        until = Instant::now() + Duration::from_secs(3);
                        if words.is_none() {
                            break;
                        }
                    }
                    Ok(Heard::Finish) => {}
                    Err(_) => break,
                }
            }
            if !ending {
                stop();
            }
            task.cancel();
            let (best, others) = words.ok_or_else(|| cancelled("Nothing was heard"))?;
            let others: Vec<String> = others.into_iter().filter(|o| *o != best).take(5).collect();
            Ok(json!({ "text": best, "alternatives": others }))
        }
    }
}

#[cfg(not(any(target_os = "macos", target_os = "linux")))]
mod mac {
    use super::*;

    const NO: &str = "Speech is not available on this platform yet";
    pub fn speak(_: &Call, _: &str, _: &str, _: Option<&str>, _: f32, _: f32) -> Result<(), BridgeError> {
        Err(BridgeError::new("unsupported", NO))
    }
    pub fn stop(_: &str) {}
    pub fn end(_: &str, _: bool) {}
    pub fn voices(_: &str) -> Outcome { Err(BridgeError::new("unsupported", NO)) }
    pub fn allowed() -> Result<(), BridgeError> { Ok(()) }
    pub fn recognize(_: &Call, _: Option<&str>, _: bool) -> Outcome { Err(BridgeError::new("unsupported", NO)) }
}

#[cfg(test)]
mod tests {
    #[test]
    fn rates_cover_the_macs_scale() {
        assert_eq!([0.25, 1.0, 4.0].map(super::mac_rate), [0.125, 0.5, 1.0]);
    }
}

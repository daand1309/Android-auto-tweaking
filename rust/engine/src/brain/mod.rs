//! What the drive does: events in, commands out, time passed in. The port of `brain/DriveBrain.kt`, the same rules, delays,
//! log lines and questions in the same order; while both exist a change goes into both (`BrainCompared.kt` compares them).

pub mod wire;

use std::collections::VecDeque;

// PlaybackState's own numbers.
const STATE_NONE: i32 = 0;
const STATE_STOPPED: i32 = 1;
const STATE_PAUSED: i32 = 2;
const STATE_PLAYING: i32 = 3;
const STATE_BUFFERING: i32 = 6;
const STATE_ERROR: i32 = 7;

const DROP_STOP_MS: i64 = 2_000;
const SETTLE_MS: i64 = 15_000;
const PAUSE_GRACE_MS: i64 = 3_000;
const START_BOUNCE_GRACE_MS: i64 = 500;
const ERROR_PAUSE_GRACE_MS: i64 = 12_000;
const RESUME_WINDOW_MS: i64 = 10 * 60 * 1000;
const RESUME_MAX_IN_WINDOW: usize = 4;
const VOICE_CLUE: &str = " was speaking when it stopped";
const UPDATE_RESTART_MS: i64 = 180_000;
const IGNITION_CHECK_MS: i64 = 15_000;
const IGNITION_END_DRIVE_MS: i64 = 10 * 60_000;
const DRIVE_MODE_RETRIES: i32 = 3;
const DRIVE_MODE_MIN_GAP_MS: i64 = 3_000;
const DRIVE_MODE_RETRY_WINDOW_MS: i64 = 5 * 60_000;

// MusicStatus, CarCheck, DriveUpdates
const MUSIC_EVERY_MS: i64 = 60_000;
const WATCH_EVERY_MS: i64 = 10_000;
const WATCH_SILENT_LOOKS: i32 = 2;
const WATCH_MAX: usize = 5;
const WATCH_WINDOW_MS: i64 = 10 * 60_000;
const CAR_CHECK_EVERY_MS: i64 = 20_000;
const CAR_CHECK_FOR_MS: i64 = 30 * 60_000;
const FIRST_UPDATE_MS: i64 = 8 * 60 * 1000;
const UPDATE_INTERVAL_MS: i64 = 10 * 60 * 1000;

// DriveHold
const HOLD_STATE: &str = "Android Auto reconnecting";
const IGNITION_OFF_AFTER_MS: i64 = 15_000;
const MAX_HOLD_WITH_OBD_MS: i64 = 5 * 60_000;
const MAX_HOLD_ADAPTER_RECONNECTING_MS: i64 = 3 * 60_000;

// StartRules
const SETTLE_WINDOW_MS: i64 = 45_000;
const MAX_QUICK_RESTARTS: i32 = 3;
const MAX_BOUNCES: usize = 3;
const BOUNCE_WINDOW_MS: i64 = 2 * 60_000;
const AFTER_RECOVERY_MS: i64 = 6_000;
const AFTER_VOICE_MS: i64 = 6_000;
const SELF_RECOVER_MS: i64 = 10_000;

fn quick_restart(since_first: i64, since_last: i64, used: i32, window: i64) -> bool {
    window > 0 && since_last < window && since_first < SETTLE_WINDOW_MS && used < MAX_QUICK_RESTARTS
}

fn is_bounce(stop_after_play: i64, played: bool, window: i64) -> bool {
    played && (0..window).contains(&stop_after_play)
}

fn needs_premium(error: Option<&str>) -> bool {
    // Java's ignoreCase also takes the Turkish i's for an i.
    let low = |c| match c {
        'ı' | 'İ' => 'i',
        c => char::to_ascii_lowercase(&c),
    };
    error.is_some_and(|e| e.chars().map(low).collect::<String>().contains("premium"))
}

fn state_name(s: i32) -> String {
    match s {
        STATE_PLAYING => "PLAYING",
        STATE_PAUSED => "PAUSED",
        STATE_STOPPED => "STOPPED",
        STATE_BUFFERING => "BUFFERING",
        8 => "CONNECTING",
        STATE_ERROR => "ERROR",
        STATE_NONE => "NONE",
        9..=11 => "SKIPPING",
        -1 => "no session",
        _ => return format!("state{s}"),
    }
    .into()
}

/// Delayed work; see `DriveBrain.Tm`. An alert and an update are numbers Kotlin knows the real things by.
#[derive(Clone)]
pub enum Tm {
    MusicMinute,
    MusicWatch,
    DriveUpdate,
    IgnitionCheck,
    HoldCheck,
    CarCheck,
    HeldPlay,
    HeldRadio,
    HeldStart,
    Greet {
        generation: i32,
        other: Option<String>,
    },
    StartAction {
        generation: i32,
        other: Option<String>,
    },
    DriveModeCheck {
        generation: i32,
        opened: bool,
    },
    PendingPause,
    Resume,
    BounceReplay {
        generation: i32,
        waits: i32,
    },
    OwnSpeechCheck,
    AlertRetry {
        alert: i32,
        generation: i32,
        attempt: i32,
    },
    DeliverUpdate {
        found: i32,
        generation: i32,
        attempt: i32,
    },
    SayOverMusic {
        text: String,
        title: String,
        what: String,
        waited: i32,
    },
    SongAnnounce {
        generation: i32,
        waits: i32,
    },
}

pub enum Event {
    CarState {
        connected: bool,
        name: String,
        first_override: Option<bool>,
    },
    Timer(Tm),
    IgnitionOff {
        silent_ms: i64,
    },
    EndDrive {
        reason: String,
    },
    DriveModeOnScreen,
    ScreenOff,
    AdapterLinked,
    CarCheckAnswer {
        connected: bool,
        name: String,
    },
    WelcomeDone {
        generation: i32,
        paused_for_welcome: bool,
        other: Option<String>,
    },
    YtmState {
        prev: i32,
        s: i32,
        error_message: Option<String>,
    },
    StartLoopSucceeded,
    StartLoopEnded,
    UserPause,
    UserPlay,
    Alert {
        alert: i32,
        generation: i32,
    },
    UpdateFound {
        found: i32,
        generation: i32,
    },
    UpdateAnswered {
        found: i32,
        generation: i32,
        yes: bool,
    },
    SayOverMusic {
        text: String,
        title: String,
        what: String,
    },
    OwnSpeechDone {
        what: String,
        generation: Option<i32>,
    },
    StartMusic {
        reason: String,
        delay_ms: i64,
        require_car: bool,
    },
}

pub enum Command {
    Log(String),
    After {
        timer: Tm,
        ms: i64,
        replace: bool,
    },
    Cancel(Tm),
    SetLastCarState(String),
    ObdCarScreen(bool),
    ClearUpdateMidDrive,
    RadioWasOnOff,
    RadioWasOnFromPlayer,
    RadioWasOnIfPlaying,
    RadioStop(String),
    RadioPlayLast,
    ResetDiagnostics,
    LogEnvironment,
    ParkingClear,
    ParkingRememberDropSpot,
    ParkingForgetDropSpot,
    NewDriveUpdates,
    MarkDataStart,
    ClearAdapterReminder,
    StartObd,
    ApplyConnectVolume,
    AskCarState,
    OpenDriveMode {
        after_screen_off: bool,
        generation: i32,
    },
    PostDriveModeNotification,
    CancelDriveModeNotification,
    CloseDriveMode,
    BriefingEnd,
    UpdatePromptCancel,
    DisconnectMusicBrowser,
    WrapUp {
        mins: i64,
        pauses: i32,
        resumes: i32,
        last_pause_clue: String,
    },
    VoiceStop(String),
    WelcomeCancel(String),
    Welcome {
        song: Option<i32>,
        generation: i32,
        paused_for_welcome: bool,
        other: Option<String>,
    },
    PauseMusic,
    PauseMusicFresh,
    PlayMusicController,
    BeginStart {
        reason: String,
        delay_ms: i64,
        require_car: bool,
    },
    CancelStart,
    LogOtherSound,
    PlayFreshAfterBounce,
    AnnounceSong {
        song: i32,
        generation: i32,
    },
    CheckDriveUpdates,
    LogMusicStatus,
    SpeakAlert {
        text: String,
        urgent: bool,
    },
    SpeakUpdate {
        found: i32,
        with_intro: bool,
    },
    AskUpdate {
        found: i32,
        generation: i32,
    },
    DeclineUpdate,
    SpeakOverMusic {
        text: String,
        title: String,
        what: String,
    },
}

pub enum AlertGate {
    Go,
    Skip,
    SkipWithLog(String),
}

/// A song: the text for the log and Kotlin's number for the real thing.
pub struct Song {
    pub label: String,
    pub handle: i32,
}

/// A question that got no answer (Kotlin's side threw).
#[derive(Debug)]
pub struct Failed;

pub type Ask<T> = Result<T, Failed>;

/// What the brain asks of the world (`DriveBrain.World`). The numbers are what `RustBrain.ask` knows the questions by.
pub trait World {
    /// Question `what` about `arg` (0 when it is about nothing), answered as bytes.
    fn ask(&mut self, what: i32, arg: i32) -> Ask<Vec<u8>>;
    /// `DriveHold.holdWithoutObdMs`, which Kotlin reads by itself and not through its `World`.
    fn hold_without_obd_ms(&self) -> i64;

    fn auto_open_drive_mode(&mut self) -> Ask<bool> {
        wire::yes(self.ask(0, 0))
    }
    fn auto_start(&mut self) -> Ask<bool> {
        wire::yes(self.ask(1, 0))
    }
    fn greeting_enabled(&mut self) -> Ask<bool> {
        wire::yes(self.ask(2, 0))
    }
    fn start_delay_sec(&mut self) -> Ask<i32> {
        wire::int(self.ask(3, 0))
    }
    fn radio_was_on(&mut self) -> Ask<bool> {
        wire::yes(self.ask(4, 0))
    }
    fn radio_resume(&mut self) -> Ask<bool> {
        wire::yes(self.ask(5, 0))
    }
    fn announce_song(&mut self) -> Ask<bool> {
        wire::yes(self.ask(6, 0))
    }
    fn pause_on_disconnect(&mut self) -> Ask<bool> {
        wire::yes(self.ask(7, 0))
    }
    fn last_greeting_at(&mut self) -> Ask<i64> {
        wire::long(self.ask(8, 0))
    }
    fn update_mid_drive_at(&mut self) -> Ask<i64> {
        wire::long(self.ask(9, 0))
    }
    fn wall_ms(&mut self) -> Ask<i64> {
        wire::long(self.ask(10, 0))
    }
    fn ytm_state(&mut self) -> Ask<Option<i32>> {
        wire::maybe_int(self.ask(11, 0))
    }
    fn fresh_ytm_state(&mut self) -> Ask<Option<i32>> {
        wire::maybe_int(self.ask(12, 0))
    }
    fn ytm_found(&mut self) -> Ask<bool> {
        wire::yes(self.ask(13, 0))
    }
    fn other_app_playing(&mut self) -> Ask<Option<String>> {
        wire::maybe_text(self.ask(14, 0))
    }
    fn current_song(&mut self) -> Ask<Option<Song>> {
        wire::song(self.ask(15, 0))
    }
    fn drive_mode_on_screen(&mut self) -> Ask<bool> {
        wire::yes(self.ask(16, 0))
    }
    fn obd_connected(&mut self) -> Ask<bool> {
        wire::yes(self.ask(17, 0))
    }
    fn obd_ecu_silent_ms(&mut self) -> Ask<i64> {
        wire::long(self.ask(18, 0))
    }
    fn obd_adapter_seen(&mut self) -> Ask<bool> {
        wire::yes(self.ask(19, 0))
    }
    fn obd_car_off_for_ms(&mut self) -> Ask<i64> {
        wire::long(self.ask(20, 0))
    }
    fn auto_resume(&mut self) -> Ask<bool> {
        wire::yes(self.ask(21, 0))
    }
    fn resume_delay_sec(&mut self) -> Ask<i32> {
        wire::int(self.ask(22, 0))
    }
    fn start_bounce_ms(&mut self) -> Ask<i64> {
        wire::long(self.ask(23, 0))
    }
    fn play_bounce_ms(&mut self) -> Ask<i64> {
        wire::long(self.ask(24, 0))
    }
    fn radio_on(&mut self) -> Ask<bool> {
        wire::yes(self.ask(25, 0))
    }
    fn ask_before_updates(&mut self) -> Ask<bool> {
        wire::yes(self.ask(26, 0))
    }
    fn alert_gate(&mut self, alert: i32) -> Ask<AlertGate> {
        wire::gate(self.ask(27, alert))
    }
    fn alert_kind(&mut self, alert: i32) -> Ask<String> {
        wire::text(self.ask(28, alert))
    }
    fn alert_timely(&mut self, alert: i32) -> Ask<bool> {
        wire::yes(self.ask(29, alert))
    }
    fn alert_urgent(&mut self, alert: i32) -> Ask<bool> {
        wire::yes(self.ask(30, alert))
    }
    fn alert_text(&mut self, alert: i32) -> Ask<String> {
        wire::text(self.ask(31, alert))
    }
    fn obd_speed_kmh(&mut self) -> Ask<i32> {
        wire::int(self.ask(32, 0))
    }
    fn other_speaking(&mut self) -> Ask<bool> {
        wire::yes(self.ask(33, 0))
    }
    fn resume_blocker(&mut self) -> Ask<Option<String>> {
        wire::maybe_text(self.ask(34, 0))
    }
    fn diagnose(&mut self, suppressed: bool) -> Ask<Vec<String>> {
        wire::texts(self.ask(35, suppressed.into()))
    }
    fn voice_speaking(&mut self) -> Ask<bool> {
        wire::yes(self.ask(36, 0))
    }
    fn silence_unexplained(&mut self) -> Ask<bool> {
        wire::yes(self.ask(37, 0))
    }
}

/// The state; see `DriveBrain`.
pub struct Brain {
    pub car_connected: bool,
    pub connect_gen: i32,
    pub first_car_event: bool,
    pub car_connected_at: i64,
    pub holding_since: i64,
    pub drive_ended: bool,
    pub reconnected_at: i64,
    pub paused_at_drop: bool,
    pub music_started_this_drive: bool,
    pub car_off_logged: bool,
    pub car_check_since: i64,
    pub drive_mode_offered: bool,
    pub last_drive_mode_post_at: i64,
    pub drive_mode_retries: i32,
    pub drive_mode_offered_at: i64,
    pub drive_mode_shown: bool,
    pub announce_song_after_start: bool,
    pub suppress_pause_until: i64,
    pub last_started_at: i64,
    pub bounce_retried: bool,
    pub first_start_at: i64,
    pub quick_restarts: i32,
    pub bounce_retry_pending: bool,
    pub pauses_this_drive: i32,
    pub resumes_this_drive: i32,
    pub brief_interruptions: i32,
    pub last_pause_clue: String,
    pub unexplained_pause_at: i64,
    pub last_auto_resume_at: i64,
    pub user_paused_via_ui: bool,
    pub resume_this_drive: Option<bool>,
    pub resume_times: VecDeque<i64>,
    pub self_recovered_at: i64,
    pub premium_hint_given: bool,
    pub premium_reset_tried: bool,
    pub last_playing_at: i64,
    pub last_stop_at: i64,
    pub last_stop_state: i32,
    pub bounce_times: VecDeque<i64>,
    pub watch_silent_looks: i32,
    pub watch_plays: VecDeque<i64>,
    pub watch_gave_up_told: bool,
    pub start_active: bool,
    pub pending_pause: bool,
    pub resume_pending: bool,
    pub resume_waits: i32,
    pub bounce_replay_pending: bool,
    pub playing_before_own_speech: bool,
    pub own_speech_ended_at: i64,
    pub own_speech_what: String,
    pub own_speech_gen: i32,
    now: i64,
    out: Vec<Command>,
}

impl Default for Brain {
    fn default() -> Self {
        Brain {
            car_connected: false,
            connect_gen: 0,
            first_car_event: true,
            car_connected_at: 0,
            holding_since: 0,
            drive_ended: false,
            reconnected_at: 0,
            paused_at_drop: false,
            music_started_this_drive: false,
            car_off_logged: false,
            car_check_since: 0,
            drive_mode_offered: false,
            last_drive_mode_post_at: 0,
            drive_mode_retries: 0,
            drive_mode_offered_at: 0,
            drive_mode_shown: false,
            announce_song_after_start: false,
            suppress_pause_until: 0,
            last_started_at: 0,
            bounce_retried: false,
            first_start_at: 0,
            quick_restarts: 0,
            bounce_retry_pending: false,
            pauses_this_drive: 0,
            resumes_this_drive: 0,
            brief_interruptions: 0,
            last_pause_clue: String::new(),
            unexplained_pause_at: 0,
            last_auto_resume_at: 0,
            user_paused_via_ui: false,
            resume_this_drive: None,
            resume_times: VecDeque::new(),
            self_recovered_at: 0,
            premium_hint_given: false,
            premium_reset_tried: false,
            last_playing_at: 0,
            last_stop_at: 0,
            last_stop_state: STATE_NONE,
            bounce_times: VecDeque::new(),
            watch_silent_looks: 0,
            watch_plays: VecDeque::new(),
            watch_gave_up_told: false,
            start_active: false,
            pending_pause: false,
            resume_pending: false,
            resume_waits: 0,
            bounce_replay_pending: false,
            playing_before_own_speech: false,
            own_speech_ended_at: 0,
            own_speech_what: String::new(),
            own_speech_gen: 0,
            now: 0,
            out: Vec::new(),
        }
    }
}

/// Drops the times longer than `window` ago.
fn forget(times: &mut VecDeque<i64>, now: i64, window: i64) {
    while times.front().is_some_and(|t| now - t > window) {
        times.pop_front();
    }
}

impl Brain {
    pub fn in_drive(&self) -> bool {
        self.car_connected || self.holding_since > 0
    }

    // ------------------------------------------------------------------------------ the one entry

    pub fn on(&mut self, w: &mut impl World, event: Event, now_ms: i64) -> Ask<Vec<Command>> {
        self.now = now_ms;
        self.out = Vec::new();
        match event {
            Event::CarState {
                connected,
                name,
                first_override,
            } => {
                if let Some(first) = first_override {
                    self.first_car_event = first;
                }
                self.on_car_state(w, connected, &name)?;
            }
            Event::Timer(t) => self.on_timer(w, t)?,
            Event::IgnitionOff { silent_ms } => self.ignition_off(w, silent_ms)?,
            Event::EndDrive { reason } => self.end_drive(&reason),
            Event::DriveModeOnScreen => self.drive_mode_shown = true,
            Event::ScreenOff => self.on_screen_off(w)?,
            Event::AdapterLinked => {
                if !self.drive_ended {
                    self.offer_drive_mode(w, "adapter connected")?;
                }
            }
            Event::CarCheckAnswer { connected, name } => {
                if !self.car_connected && self.car_check_since > 0 {
                    self.log("CAR: Android Auto is connected (asked it directly) - its announcement never came; carrying on");
                    self.on_car_state(w, connected, &name)?;
                }
            }
            Event::WelcomeDone {
                generation,
                paused_for_welcome,
                other,
            } => self.on_welcome_done(w, generation, paused_for_welcome, other)?,
            Event::StartMusic {
                reason,
                delay_ms,
                require_car,
            } => self.start_music(w, &reason, delay_ms, require_car)?,
            Event::YtmState {
                prev,
                s,
                error_message,
            } => self.on_ytm_state(w, prev, s, error_message.as_deref())?,
            Event::StartLoopSucceeded => {
                self.start_active = false;
                self.on_music_started();
            }
            Event::StartLoopEnded => self.start_active = false,
            Event::UserPause => self.user_paused_via_ui = true,
            Event::UserPlay => self.user_paused_via_ui = false,
            Event::Alert { alert, generation } => self.on_alert(w, alert, generation, 0)?,
            Event::UpdateFound { found, generation } => {
                self.deliver_update(w, found, generation, 0)?
            }
            Event::UpdateAnswered {
                found,
                generation,
                yes,
            } => {
                if self.car_connected && generation == self.connect_gen {
                    self.emit(if yes {
                        Command::SpeakUpdate {
                            found,
                            with_intro: false,
                        }
                    } else {
                        Command::DeclineUpdate
                    });
                }
            }
            Event::SayOverMusic { text, title, what } => {
                self.say_over_music(w, text, title, what, 0)?
            }
            Event::OwnSpeechDone { what, generation } => {
                if generation.is_none_or(|g| g == self.connect_gen) {
                    self.own_speech_done(&what);
                }
            }
        }
        Ok(std::mem::take(&mut self.out))
    }

    fn log(&mut self, text: impl Into<String>) {
        self.out.push(Command::Log(text.into()));
    }
    fn emit(&mut self, c: Command) {
        self.out.push(c);
    }
    fn after(&mut self, timer: Tm, ms: i64) {
        self.emit(Command::After {
            timer,
            ms,
            replace: true,
        });
    }
    /// One more beside any already waiting (`replace = false`).
    fn also_after(&mut self, timer: Tm, ms: i64) {
        self.emit(Command::After {
            timer,
            ms,
            replace: false,
        });
    }
    fn cancel(&mut self, t: Tm) {
        self.emit(Command::Cancel(t));
    }

    fn on_timer(&mut self, w: &mut impl World, t: Tm) -> Ask<()> {
        match t {
            Tm::MusicMinute => {
                if !self.in_drive() || self.drive_ended {
                    return Ok(());
                }
                self.emit(Command::LogMusicStatus);
                self.after(Tm::MusicMinute, MUSIC_EVERY_MS);
            }
            Tm::MusicWatch => self.music_watch(w),
            Tm::DriveUpdate => {
                if !self.car_connected {
                    return Ok(());
                }
                self.emit(Command::CheckDriveUpdates);
                self.after(Tm::DriveUpdate, UPDATE_INTERVAL_MS);
            }
            Tm::IgnitionCheck => self.ignition_check(w)?,
            Tm::HoldCheck => self.hold_check(w)?,
            Tm::CarCheck => self.car_check(),
            Tm::HeldPlay => {
                if self.car_connected {
                    self.emit(Command::PlayMusicController);
                    self.log("Music resumed after Android Auto came back");
                }
            }
            Tm::HeldRadio => {
                if self.car_connected && !w.radio_on()? {
                    self.emit(Command::RadioWasOnOff);
                    self.log("START: the radio was on before Android Auto dropped - back on");
                    self.emit(Command::RadioPlayLast);
                }
            }
            Tm::HeldStart => {
                if self.car_connected {
                    self.start_music(w, "Android Auto came back", 0, true)?;
                }
            }
            Tm::Greet { generation, other } => self.greet(w, generation, other)?,
            Tm::StartAction { generation, other } => self.start_action(w, generation, other)?,
            Tm::PendingPause => {
                self.pending_pause = false;
                if w.ytm_state()? != Some(STATE_PLAYING) {
                    self.on_confirmed_pause(w)?;
                }
            }
            Tm::Resume => self.resume_timer(w)?,
            Tm::BounceReplay { generation, waits } => {
                self.bounce_replay_pending = false;
                if !self.car_connected
                    || generation != self.connect_gen
                    || self.user_paused_via_ui
                    || w.radio_on()?
                {
                    return Ok(());
                }
                if !w.ytm_found()? {
                    return Ok(());
                }
                if w.fresh_ytm_state()? == Some(STATE_PLAYING) {
                    return Ok(());
                }
                // Never over a call, Assistant or the navigation voice, like the normal resume. After ~15 min: leave it.
                if let Some(blocker) = w.resume_blocker()? {
                    if waits == 0 {
                        self.log(format!("Pressing play again waits - {blocker}"));
                    }
                    if waits < 300 {
                        self.bounce_replay_pending = true;
                        self.also_after(
                            Tm::BounceReplay {
                                generation,
                                waits: waits + 1,
                            },
                            3_000,
                        );
                    }
                    return Ok(());
                }
                self.emit(Command::PlayFreshAfterBounce);
            }
            Tm::OwnSpeechCheck => {
                let (what, generation) = (self.own_speech_what.clone(), self.own_speech_gen);
                self.check_after_own_speech(w, &what, generation)?;
            }
            Tm::SongAnnounce { generation, waits } => self.song_announce(w, generation, waits)?,
            Tm::AlertRetry {
                alert,
                generation,
                attempt,
            } => self.on_alert(w, alert, generation, attempt)?,
            Tm::DeliverUpdate {
                found,
                generation,
                attempt,
            } => self.deliver_update(w, found, generation, attempt)?,
            Tm::SayOverMusic {
                text,
                title,
                what,
                waited,
            } => self.say_over_music(w, text, title, what, waited)?,
            Tm::DriveModeCheck { generation, opened } => {
                if generation != self.connect_gen || self.drive_ended {
                    return Ok(());
                }
                if opened && (w.drive_mode_on_screen()? || self.drive_mode_shown) {
                    self.log("Drive Mode: opened directly");
                } else {
                    self.emit(Command::PostDriveModeNotification);
                }
            }
        }
        Ok(())
    }

    // ------------------------------------------------------------------ Android Auto comes and goes

    fn on_car_state(&mut self, w: &mut impl World, now_connected: bool, name: &str) -> Ask<()> {
        // A fresh instance that hears "connected" as its very first event didn't see the car
        // connect: Android just re-delivered the current state on rebind (mid-drive).
        self.emit(Command::SetLastCarState(name.into()));
        let was_first_event = self.first_car_event;
        self.first_car_event = false;
        let started_mid_drive = was_first_event && now_connected;
        if now_connected == self.car_connected {
            return Ok(());
        }
        self.car_connected = now_connected;
        self.emit(Command::ObdCarScreen(now_connected));
        self.connect_gen += 1;
        let generation = self.connect_gen;
        if now_connected {
            self.stop_car_check();
        } else {
            self.start_car_check();
        }

        if now_connected && self.holding_since > 0 {
            return self.resume_held_drive(w, name);
        }
        if now_connected {
            self.connected(w, name, generation, was_first_event, started_mid_drive)
        } else {
            self.dropped(w)
        }
    }

    fn connected(
        &mut self,
        w: &mut impl World,
        name: &str,
        generation: i32,
        was_first_event: bool,
        started_mid_drive: bool,
    ) -> Ask<()> {
        self.cancel(Tm::MusicMinute);
        self.after(Tm::MusicMinute, MUSIC_EVERY_MS);
        self.cancel(Tm::MusicWatch);
        self.watch_silent_looks = 0;
        self.watch_plays.clear();
        self.watch_gave_up_told = false;
        self.after(Tm::MusicWatch, WATCH_EVERY_MS);
        self.car_connected_at = self.now;
        self.drive_ended = false;
        self.drive_mode_shown = false;
        self.drive_mode_retries = 0;
        self.car_off_logged = false;
        self.pauses_this_drive = 0;
        self.resumes_this_drive = 0;
        self.brief_interruptions = 0;
        self.premium_hint_given = false;
        self.premium_reset_tried = false;
        self.self_recovered_at = 0;
        self.bounce_times.clear();
        self.last_playing_at = 0;
        self.last_stop_at = 0;
        self.emit(Command::ResetDiagnostics);
        self.cancel_pending_pause();
        self.resume_times.clear();
        self.resume_this_drive = None;
        self.first_start_at = 0;
        self.quick_restarts = 0;
        self.last_auto_resume_at = 0;
        self.last_pause_clue = String::new();
        self.unexplained_pause_at = 0;
        self.user_paused_via_ui = false;
        self.announce_song_after_start = false;
        self.music_started_this_drive = false;
        self.log(format!("=== CAR: {name} ==="));
        self.emit(Command::LogEnvironment);
        self.emit(Command::ParkingClear); // you're driving: the old parked spot is no longer where the car is
        self.emit(Command::NewDriveUpdates);
        self.emit(Command::MarkDataStart);
        self.emit(Command::ClearAdapterReminder); // driving again: last time's reminder is out of date
        self.emit(Command::StartObd);
        self.cancel(Tm::DriveUpdate);
        self.after(Tm::DriveUpdate, FIRST_UPDATE_MS);
        self.cancel(Tm::IgnitionCheck);
        self.after(Tm::IgnitionCheck, IGNITION_CHECK_MS);
        if w.auto_open_drive_mode()? {
            if started_mid_drive {
                // Mid-drive service restart: the connection never ended, so Drive Mode was
                // already offered when it did. Don't pop it over the user again.
                self.log("Drive Mode: monitor started mid-drive - not opening it again");
                self.drive_mode_offered = true;
            } else {
                self.offer_drive_mode(w, "Android Auto connected")?;
            }
        }
        if was_first_event && w.ytm_found()? {
            // Restarted by our own update, installed mid-drive: the restart stopped the music - put it back on.
            let updated_at = w.update_mid_drive_at()?;
            if updated_at > 0 {
                self.emit(Command::ClearUpdateMidDrive);
                if (0..=UPDATE_RESTART_MS).contains(&(w.wall_ms()? - updated_at)) {
                    self.log(
                        "Monitor started mid-drive after an update - putting the music back on",
                    );
                    self.music_started_this_drive = true;
                    return self.start_music(w, "after the update", 1500, true);
                }
            }
            // The monitor was (re)started by Android in the middle of a drive. Don't touch playback.
            self.log("Monitor started mid-drive - not changing what's playing");
            return Ok(());
        }
        self.emit(Command::ApplyConnectVolume);
        let other = w.other_app_playing()?;
        let wall = w.wall_ms()?;
        let recently_greeted = wall - w.last_greeting_at()? < 10 * 60 * 1000;
        if !w.greeting_enabled()? {
            let ms = i64::from(w.start_delay_sec()?) * 1000;
            self.also_after(Tm::StartAction { generation, other }, ms);
        } else if recently_greeted {
            self.log("GREETING: skipped (already greeted in the last 10 min)");
            let ms = i64::from(w.start_delay_sec()?) * 1000;
            self.also_after(Tm::StartAction { generation, other }, ms);
        } else {
            let ms = i64::from(w.start_delay_sec()?) * 1000;
            self.also_after(Tm::Greet { generation, other }, ms);
        }
        Ok(())
    }

    /// The delayed start: the greeting is over (or was skipped), now the music.
    fn start_action(
        &mut self,
        w: &mut impl World,
        generation: i32,
        other: Option<String>,
    ) -> Ask<()> {
        if generation != self.connect_gen {
            return Ok(()); // stale: the car disconnected/reconnected since
        }
        // A greeting cut short at the end of the drive still continues (it has to release what
        // it holds): this is the line that stops it starting the music.
        if self.drive_ended {
            self.log("START: not starting - the drive is over");
            return Ok(());
        }
        if !w.auto_start()? {
            self.log("Auto-start is turned off in settings");
        } else if let Some(other) = other {
            self.log(format!(
                "START: skipped - {other} is already playing, not taking over"
            ));
        } else if w.radio_was_on()? && w.radio_resume()? {
            // The radio was on when you parked: that again, not YouTube Music.
            self.emit(Command::RadioWasOnOff);
            self.log("START: the radio was on when you parked - starting it again");
            self.emit(Command::RadioPlayLast);
        } else {
            self.start_music(w, "Android Auto connected", 0, true)?;
        }
        Ok(())
    }

    fn greet(&mut self, w: &mut impl World, generation: i32, other: Option<String>) -> Ask<()> {
        // Greeting first, then the music (startMusic checks we're still in the car).
        if !(self.car_connected && generation == self.connect_gen) {
            return Ok(());
        }
        // Radio coming back: no "up first: <YouTube Music song>".
        let song = if w.radio_was_on()? && w.radio_resume()? {
            None
        } else {
            w.current_song()?
        };
        self.announce_song_after_start =
            song.is_none() && w.announce_song()? && w.auto_start()? && other.is_none();
        if let Some(song) = &song {
            self.log(format!("Queued song: {}", song.label));
        }
        // If Android Auto auto-started music, pause it so the welcome is heard clearly,
        // and don't count that stop as a pause.
        self.suppress_pause_until = self.now + 90_000;
        let paused_for_welcome = w.ytm_state()? == Some(STATE_PLAYING);
        if paused_for_welcome {
            self.log("GREETING: music already playing (Android Auto auto-start?) - pausing it for the welcome");
            self.emit(Command::PauseMusic);
        }
        self.emit(Command::Welcome {
            song: song.map(|s| s.handle),
            generation,
            paused_for_welcome,
            other,
        });
        Ok(())
    }

    fn on_welcome_done(
        &mut self,
        w: &mut impl World,
        generation: i32,
        paused_for_welcome: bool,
        other: Option<String>,
    ) -> Ask<()> {
        self.suppress_pause_until = 0;
        if !self.car_connected || generation != self.connect_gen {
            return Ok(());
        }
        if paused_for_welcome && (!w.auto_start()? || other.is_some()) {
            // Auto-start won't run, so put back the music we paused for the welcome.
            self.emit(Command::PlayMusicController);
            self.log("GREETING: done - resumed the music we paused");
            Ok(())
        } else {
            self.start_action(w, generation, other)
        }
    }

    fn dropped(&mut self, w: &mut impl World) -> Ask<()> {
        // Android Auto dropped. Stop what needs the car right now, but don't end the drive yet:
        // a stall + restart reboots the head unit (voltage dip) and Android Auto comes back.
        self.emit(Command::BriefingEnd);
        self.emit(Command::UpdatePromptCancel);
        self.cancel(Tm::DriveUpdate);
        self.cancel(Tm::IgnitionCheck);
        self.cancel_start();
        self.cancel_resume();
        self.cancel_pending_pause();
        self.announce_song_after_start = false;
        self.suppress_pause_until = 0;
        self.emit(Command::CancelDriveModeNotification);
        self.paused_at_drop = false;
        // The radio is a car thing: off when you leave, whatever the YouTube Music setting says.
        // Android Auto dropping takes the sound a moment before we hear about the drop: count that as on.
        self.emit(Command::RadioWasOnFromPlayer);
        self.emit(Command::RadioStop(
            "you left the car (or Android Auto dropped)".into(),
        ));
        // The greeting talks to whoever is in the car, and nobody is. Its continuation still runs -
        // that is where WelcomeAnnouncer releases its busy flag - but it cannot start music:
        // carConnected is false and connectGen moved on.
        self.emit(Command::VoiceStop("the car disconnected".into()));
        // ...and if it had not started yet, it never will: the welcome prepares its text first.
        self.emit(Command::WelcomeCancel("the car disconnected".into()));
        if w.pause_on_disconnect()? {
            if w.fresh_ytm_state()? == Some(STATE_PLAYING) {
                self.emit(Command::PauseMusicFresh);
                self.paused_at_drop = true;
                self.log("Paused music because you left the car (or Android Auto dropped)");
            } else if !self.user_paused_via_ui
                && self.last_stop_at >= self.last_playing_at
                && self.last_playing_at > 0
                && self.now - self.last_stop_at < DROP_STOP_MS
            {
                // YouTube Music often stops itself a moment before we hear of the drop (15 Dec: 0.24 s): same thing.
                self.paused_at_drop = true;
                self.log("Music stopped with Android Auto dropping - it comes back with it");
            }
        }
        if self.drive_ended {
            // Already wrapped up (the car was switched off while Android Auto stayed up): there is
            // no drive left to hold, so don't start a reconnect watch that would only end it again.
            self.holding_since = 0;
            self.emit(Command::SetLastCarState("not connected".into()));
            self.cancel(Tm::HoldCheck);
            self.log("CAR: Android Auto dropped after the drive had already ended");
            return Ok(());
        }
        self.holding_since = self.now;
        self.emit(Command::ParkingRememberDropSpot); // where the car is NOW (by the time the hold ends you may have walked off)
        self.emit(Command::SetLastCarState(HOLD_STATE.into()));
        let how = if w.obd_connected()? {
            "(OBD will tell if the ignition is off)".into()
        } else {
            format!("(no OBD: waiting {}s)", w.hold_without_obd_ms() / 1000)
        };
        self.log(format!(
            "CAR: Android Auto dropped - holding the drive in case it's a stall/restart {how}"
        ));
        self.cancel(Tm::HoldCheck);
        self.after(Tm::HoldCheck, 0);
        Ok(())
    }

    // ------------------------------------------------------------------ backup: ask Android Auto

    fn start_car_check(&mut self) {
        self.car_check_since = self.now;
        self.cancel(Tm::CarCheck);
        self.after(Tm::CarCheck, CAR_CHECK_EVERY_MS);
    }

    fn stop_car_check(&mut self) {
        self.car_check_since = 0;
        self.cancel(Tm::CarCheck);
    }

    fn car_check(&mut self) {
        if self.car_connected || !(0..CAR_CHECK_FOR_MS).contains(&(self.now - self.car_check_since))
        {
            self.car_check_since = 0;
            return;
        }
        self.emit(Command::AskCarState);
        self.after(Tm::CarCheck, CAR_CHECK_EVERY_MS);
    }

    // ------------------------------------------------------------ stall / head-unit reboot safeguard

    fn ignition_check(&mut self, w: &mut impl World) -> Ask<()> {
        if !self.car_connected || self.holding_since > 0 || self.drive_ended {
            return Ok(());
        }
        let off = w.obd_car_off_for_ms()?;
        if off == 0 {
            // Back on (or never off): the drive simply continues.
            if self.car_off_logged {
                // A spot remembered while it stood still is not where the car is now: otherwise a
                // short stop would be saved as the parking place at the end of the drive.
                self.car_off_logged = false;
                self.emit(Command::ParkingForgetDropSpot);
            }
        } else {
            if !self.car_off_logged {
                self.car_off_logged = true;
                self.log(format!(
                    "=== CAR: switched off (the car's computer has been quiet for {}s) ===",
                    off / 1000
                ));
                // Save where the car is standing now: by the time the drive is wrapped up you may
                // have walked off, and a fresh fix then would be the wrong spot.
                self.emit(Command::ParkingRememberDropSpot);
            }
            if off >= IGNITION_END_DRIVE_MS {
                return self.ignition_off(w, off);
            }
        }
        self.after(Tm::IgnitionCheck, IGNITION_CHECK_MS);
        Ok(())
    }

    /// Switched off long enough that the drive is over, even though Android Auto never dropped.
    fn ignition_off(&mut self, w: &mut impl World, silent_ms: i64) -> Ask<()> {
        self.log(format!(
            "=== CAR: quiet for {} min - wrapping up the drive (Android Auto stayed connected) ===",
            silent_ms / 60_000
        ));
        if w.pause_on_disconnect()? && w.fresh_ytm_state()? == Some(STATE_PLAYING) {
            self.emit(Command::PauseMusicFresh);
            self.log("Paused music because the car was switched off");
        }
        self.emit(Command::BriefingEnd);
        self.emit(Command::UpdatePromptCancel);
        self.cancel(Tm::DriveUpdate);
        self.cancel_start();
        self.cancel_resume();
        self.cancel_pending_pause();
        self.announce_song_after_start = false;
        self.suppress_pause_until = 0;
        self.emit(Command::CancelDriveModeNotification);
        self.car_connected = false; // out of the car: a new drive starts when Android Auto says so again
        self.connect_gen += 1;
        self.end_drive("ignition is off");
        Ok(())
    }

    fn hold_check(&mut self, w: &mut impl World) -> Ask<()> {
        if self.holding_since == 0 {
            return Ok(());
        }
        let since = self.now - self.holding_since;
        let obd = w.obd_connected()?;
        let silent = w.obd_ecu_silent_ms()?;
        let seen = w.obd_adapter_seen()?;
        let without = w.hold_without_obd_ms();
        // `DriveHold.decide`: why the drive is over, or None to hold on.
        let gone = "Android Auto didn't come back";
        let end = if obd {
            if silent >= IGNITION_OFF_AFTER_MS {
                Some("ignition is off")
            } else {
                (since >= MAX_HOLD_WITH_OBD_MS).then_some(gone)
            }
        } else if seen {
            (since >= MAX_HOLD_ADAPTER_RECONNECTING_MS.max(without)).then_some(gone)
        } else {
            (since >= without).then_some(gone)
        };
        match end {
            Some(reason) => self.end_drive(reason),
            None => self.after(Tm::HoldCheck, 3_000),
        }
        Ok(())
    }

    /// Android Auto is back within the hold: same drive, nothing restarts.
    fn resume_held_drive(&mut self, w: &mut impl World, name: &str) -> Ask<()> {
        let secs = (self.now - self.holding_since) / 1000;
        self.holding_since = 0;
        self.cancel(Tm::HoldCheck);
        self.emit(Command::SetLastCarState(name.into()));
        self.log(format!(
            "=== CAR: Android Auto is back after {secs}s - same drive continues (no new greeting) ==="
        ));
        self.reconnected_at = self.now;
        self.also_after(Tm::DriveUpdate, UPDATE_INTERVAL_MS);
        // The ignition watcher stopped while the drive was on hold: it has to watch again now.
        self.cancel(Tm::IgnitionCheck);
        self.after(Tm::IgnitionCheck, IGNITION_CHECK_MS);
        if self.paused_at_drop {
            self.paused_at_drop = false;
            // Give Android Auto a moment to settle, then put the music back.
            self.also_after(Tm::HeldPlay, 5_000);
        } else if w.radio_was_on()? && w.radio_resume()? {
            // The radio was on when Android Auto dropped: the radio again, not YouTube Music.
            self.also_after(Tm::HeldRadio, 3_000);
        } else if !self.music_started_this_drive
            && w.auto_start()?
            && !self.user_paused_via_ui
            && w.other_app_playing()?.is_none()
        {
            // Stalled before the music had even started (e.g. during the greeting): start it now.
            self.also_after(Tm::HeldStart, 3_000);
        }
        Ok(())
    }

    /// You really left (ignition off, or Android Auto stayed away): wrap up the drive.
    fn end_drive(&mut self, reason: &str) {
        let already_ended = self.drive_ended;
        self.drive_ended = true;
        // First, before anything below logs "(the drive ended)": whoever reads the state then sees it ended.
        self.emit(Command::SetLastCarState("not connected".into()));
        // Whatever is being said belongs to this drive. Stopping also runs the continuation (the
        // WelcomeAnnouncer/media-menu release); startAction refuses the music because driveEnded is
        // set. Idempotent, so the disconnect path and the skip button are not disturbed.
        self.emit(Command::VoiceStop("the drive ended".into()));
        self.emit(Command::WelcomeCancel("the drive ended".into()));
        // The radio is a car thing too, and it is not only sound: its MediaPlayer holds a partial wake
        // lock, so a radio left running after the ignition goes off keeps playing into an empty car and
        // keeps the phone awake. Remember it was on, so the next drive can bring it back.
        self.emit(Command::RadioWasOnIfPlaying);
        self.emit(Command::RadioStop("the drive ended".into()));
        self.emit(Command::CloseDriveMode); // even when it's in the background (it used to wait until you unlocked)
        self.resume_this_drive = None; // this drive's auto-resume choice ends with it
        self.emit(Command::DisconnectMusicBrowser);
        self.cancel(Tm::OwnSpeechCheck); // nothing from this drive may fire into the next one
        self.drive_mode_offered = false; // a new drive gets its own pop-up
        // The gap guard is about one drive's burst of requests, not about the clock: drive and park
        // again within three seconds and the next car would have been told "already on its way".
        self.last_drive_mode_post_at = 0;
        self.drive_mode_retries = 0;
        self.drive_mode_shown = false;
        self.reconnected_at = 0;
        self.holding_since = 0;
        self.paused_at_drop = false;
        self.cancel(Tm::HoldCheck);
        self.cancel(Tm::IgnitionCheck);
        self.cancel(Tm::MusicMinute);
        self.cancel(Tm::MusicWatch);
        self.emit(Command::SetLastCarState("not connected".into()));
        if already_ended {
            return; // wrapped up already: only the state above still needs fixing
        }
        let mins = (self.now - self.car_connected_at) / 60000;
        let brief = if self.brief_interruptions > 0 {
            format!(", {} brief blip(s) ignored", self.brief_interruptions)
        } else {
            String::new()
        };
        self.log(format!(
            "=== CAR: drive ended ({reason}) after {mins} min. Pauses: {}, auto-resumes: {}{brief} ===",
            self.pauses_this_drive, self.resumes_this_drive
        ));
        self.emit(Command::WrapUp {
            mins,
            pauses: self.pauses_this_drive,
            resumes: self.resumes_this_drive,
            last_pause_clue: self.last_pause_clue.clone(),
        });
    }

    // ------------------------------------------------------------------------------- Drive Mode

    /// Brings Drive Mode up once per drive. Both the adapter and Android Auto announce the car; whichever
    /// comes first opens it and the second one is ignored, so it never pops twice.
    fn offer_drive_mode(&mut self, w: &mut impl World, reason: &str) -> Ask<()> {
        if !w.auto_open_drive_mode()? {
            return Ok(());
        }
        if self.drive_mode_offered {
            self.log(format!(
                "Drive Mode: already opened for this drive ({reason})"
            ));
            return Ok(());
        }
        self.drive_mode_offered = true;
        self.drive_mode_offered_at = self.now;
        self.log(format!("Drive Mode: opening ({reason})"));
        self.open_drive_mode(false);
        Ok(())
    }

    fn open_drive_mode(&mut self, after_screen_off: bool) {
        // The screen going off right after a connect used to fire a second full-screen request while the
        // first was still being delivered, so Drive Mode started twice (two activities, two ticks).
        if self.now - self.last_drive_mode_post_at < DRIVE_MODE_MIN_GAP_MS {
            self.log("Drive Mode: request already on its way - not asking again");
            return;
        }
        self.last_drive_mode_post_at = self.now;
        self.emit(Command::OpenDriveMode {
            after_screen_off,
            generation: self.connect_gen,
        });
    }

    fn on_screen_off(&mut self, w: &mut impl World) -> Ask<()> {
        if !w.auto_open_drive_mode()? || !self.drive_mode_offered || self.drive_ended {
            return Ok(());
        }
        if self.drive_mode_shown || w.drive_mode_on_screen()? {
            return Ok(());
        }
        if self.now - self.drive_mode_offered_at > DRIVE_MODE_RETRY_WINDOW_MS {
            return Ok(());
        }
        if self.drive_mode_retries >= DRIVE_MODE_RETRIES {
            return Ok(());
        }
        self.drive_mode_retries += 1;
        self.log("Drive Mode: screen went off with Drive Mode not on screen - opening it now");
        self.open_drive_mode(true);
        Ok(())
    }

    // ----------------------------------------------------------------------------------- the music

    /// The safety net under every other rule: music meant to be on, silent for ~20 s with nothing explaining it ->
    /// press play. Not while we speak or before the music has started this drive (the greeting decides when it starts).
    fn music_watch(&mut self, w: &mut impl World) {
        if !self.in_drive() || self.drive_ended {
            return;
        }
        // A question that fails here skips this look, not the next one (Kotlin's runCatching).
        let _ = self.look_at_music(w);
        self.after(Tm::MusicWatch, WATCH_EVERY_MS);
    }

    fn look_at_music(&mut self, w: &mut impl World) -> Ask<()> {
        let quiet_now = self.car_connected
            && self.music_started_this_drive
            && !w.voice_speaking()?
            && self.now >= self.suppress_pause_until
            && w.silence_unexplained()?;
        self.watch_silent_looks = if quiet_now {
            self.watch_silent_looks + 1
        } else {
            0
        };
        forget(&mut self.watch_plays, self.now, WATCH_WINDOW_MS);
        if self.watch_silent_looks >= WATCH_SILENT_LOOKS && self.watch_plays.len() < WATCH_MAX {
            self.watch_plays.push_back(self.now);
            self.watch_silent_looks = 0;
            self.watch_gave_up_told = false;
            self.log(format!(
                "MUSIC: silent ~{}s with nothing bringing it back - pressing play (watchdog, {} of {WATCH_MAX} in 10 min)",
                i64::from(WATCH_SILENT_LOOKS) * WATCH_EVERY_MS / 1000,
                self.watch_plays.len()
            ));
            self.start_music(w, "watchdog", 0, true)?;
        } else if quiet_now && self.watch_plays.len() >= WATCH_MAX && !self.watch_gave_up_told {
            self.watch_gave_up_told = true;
            self.log(format!(
                "MUSIC: watchdog pressed play {WATCH_MAX} times in 10 min - YouTube Music keeps stopping; leaving it for now"
            ));
        }
        Ok(())
    }

    /// Opens YouTube Music and presses play, retrying until it is really playing (the service runs the loop).
    fn start_music(
        &mut self,
        w: &mut impl World,
        reason: &str,
        delay_ms: i64,
        require_car: bool,
    ) -> Ask<()> {
        self.cancel_start();
        // The radio is playing: only you (a play button) may switch back to YouTube Music.
        if w.radio_on()?
            && !["play", "voice", "manual"]
                .iter()
                .any(|word| reason.contains(word))
        {
            self.log(format!("START: skipped ({reason}) - the radio is on"));
            return Ok(());
        }
        let wait = if delay_ms > 0 {
            format!(" in {}s", delay_ms / 1000)
        } else {
            String::new()
        };
        self.log(format!(
            "START: trying to start YouTube Music ({reason}){wait}"
        ));
        self.start_active = true;
        self.emit(Command::BeginStart {
            reason: reason.into(),
            delay_ms,
            require_car,
        });
        Ok(())
    }

    /// Called once when a start attempt succeeds: announces the song if the greeting couldn't.
    fn on_music_started(&mut self) {
        if !self.announce_song_after_start {
            return;
        }
        self.announce_song_after_start = false;
        // Give the player a moment to publish the track info, then announce it.
        let generation = self.connect_gen;
        self.also_after(
            Tm::SongAnnounce {
                generation,
                waits: 0,
            },
            2_500,
        );
    }

    fn song_announce(&mut self, w: &mut impl World, generation: i32, waits: i32) -> Ask<()> {
        // The forecast you just said yes to may be talking: announce the song after it.
        if w.voice_speaking()? && waits < 40 {
            self.also_after(
                Tm::SongAnnounce {
                    generation,
                    waits: waits + 1,
                },
                500,
            );
            return Ok(());
        }
        if let Some(song) = w.current_song()?
            && self.car_connected
            && generation == self.connect_gen
        {
            self.suppress_pause_until = self.now + 15_000;
            self.playing_before_own_speech = true; // the music has just started: this is what we announce
            self.post_own_speech_check("song announcement", 16_000); // fallback, if "done" never comes
            self.emit(Command::AnnounceSong {
                song: song.handle,
                generation,
            });
        }
        Ok(())
    }

    fn cancel_start(&mut self) {
        self.start_active = false;
        self.emit(Command::CancelStart);
    }

    fn cancel_resume(&mut self) {
        self.cancel(Tm::Resume);
        self.resume_pending = false;
    }

    fn cancel_pending_pause(&mut self) {
        self.cancel(Tm::PendingPause);
        self.pending_pause = false;
    }

    // -------------------------------------------------------------- YouTube Music's own state

    fn on_ytm_state(
        &mut self,
        w: &mut impl World,
        prev: i32,
        s: i32,
        error_message: Option<&str>,
    ) -> Ask<()> {
        if s == STATE_PLAYING && self.start_active {
            // Finish the start routine the moment music plays, so it can never
            // "fight" a pause that happens right after (pause handling deals with that).
            self.log("START: success - YouTube Music is playing");
            // A fresh start gets one quick retry; the retry itself must not hand out another one,
            // or something that keeps stopping the music (or you) would be fought forever.
            self.last_started_at = self.now;
            if self.first_start_at == 0 {
                self.first_start_at = self.last_started_at;
            }
            if self.bounce_retry_pending {
                self.bounce_retry_pending = false;
            } else {
                self.bounce_retried = false;
            }
            self.cancel_start();
            self.on_music_started();
        }
        if !self.car_connected {
            return Ok(());
        }
        if s == STATE_PLAYING {
            self.music_started_this_drive = true;
        }

        let extra = if s == STATE_ERROR {
            format!(" error='{}'", error_message.unwrap_or("null"))
        } else {
            String::new()
        };
        self.log(format!(
            "YouTube Music: {} -> {}{extra}",
            state_name(prev),
            state_name(s)
        ));
        if s == STATE_ERROR && !self.premium_hint_given && needs_premium(error_message) {
            self.premium_hint_given = true;
            self.log(
                "HINT: YouTube Music says this needs Premium - YouTube checking the patched app. It goes with \
                 the short stops while you drive; Bijrijder puts the music back on. If a newer Morphe patch \
                 comes out, updating may stop them.",
            );
        }

        match s {
            STATE_PLAYING => {
                self.last_playing_at = self.now;
                let left_paused = self.user_paused_via_ui; // taken for your pause, or really yours
                self.user_paused_via_ui = false;
                if self.pending_pause {
                    // It stopped and came right back (the Morphe "Premium" blip, a buffer hiccup):
                    // never counted as a pause.
                    self.cancel_pending_pause();
                    self.brief_interruptions += 1;
                    self.log("Brief interruption - playback recovered on its own (not counted)");
                }
                let since = self.now - self.unexplained_pause_at;
                if (self.resume_pending || left_paused)
                    && self.unexplained_pause_at > 0
                    && (0..SELF_RECOVER_MS).contains(&since)
                {
                    // Nobody pressed anything and it played on within seconds: the music app's own
                    // hiccup (buffering, the Morphe "Premium" check), not you - uncount it.
                    self.pauses_this_drive = 0.max(self.pauses_this_drive - 1);
                    self.brief_interruptions += 1;
                    self.log(format!(
                        "Music came back by itself after {}s - a music app hiccup, not counted as a pause after all",
                        since / 1000
                    ));
                    self.self_recovered_at = self.now;
                } else if self.resume_pending {
                    self.log("Music came back by itself - auto-resume not needed");
                }
                self.unexplained_pause_at = 0;
                self.cancel_resume();
            }
            STATE_PAUSED | STATE_STOPPED | STATE_ERROR | STATE_NONE => {
                if self.user_paused_via_ui {
                    // You paused it from the car screen / Drive Mode: not an interruption at all.
                } else if self.pending_pause {
                    // Already waiting to see whether this stop recovers. An ERROR is the slower
                    // "Premium" blip, so it gets the full longer grace from here instead of the
                    // short one that is still running.
                    if s == STATE_ERROR {
                        self.schedule_pending_pause(w, s)?;
                    }
                } else if (prev == STATE_PLAYING || prev == STATE_BUFFERING)
                    && !self.resume_pending
                    && self.now >= self.suppress_pause_until
                {
                    // Wait out a possible self-recovering blip before treating it as a real pause.
                    self.schedule_pending_pause(w, s)?;
                }
            }
            _ => {}
        }
        Ok(())
    }

    /// Waits out the grace for a stop before calling it a real pause (ERROR stops get longer).
    fn schedule_pending_pause(&mut self, w: &mut impl World, stop_state: i32) -> Ask<()> {
        self.cancel_pending_pause();
        self.last_stop_at = self.now;
        self.last_stop_state = stop_state;
        // What else is sounding at the moment of the stop (a Waze prompt? an assistant?): the clue for stops
        // that come back by themselves or stay unexplained.
        if self.car_connected && self.now >= self.suppress_pause_until {
            self.emit(Command::LogOtherSound);
        }
        self.pending_pause = true;
        let ms = if stop_state == STATE_ERROR {
            ERROR_PAUSE_GRACE_MS
        } else if self.quick_restarts == 0
            && self.last_started_at > 0
            && quick_restart(
                self.now - self.first_start_at,
                self.now - self.last_started_at,
                0,
                w.start_bounce_ms()?,
            )
        {
            // The first stop right after the start is YouTube Music settling. Later ones keep the full wait: it can stop
            // for up to half a minute, and three quick tries would all be used up by then.
            START_BOUNCE_GRACE_MS
        } else {
            PAUSE_GRACE_MS
        };
        self.after(Tm::PendingPause, ms);
        Ok(())
    }

    /// A stop that lasted past the grace period: a genuine pause.
    fn on_confirmed_pause(&mut self, w: &mut impl World) -> Ask<()> {
        if self.user_paused_via_ui {
            // stays set until it plays again: it also keeps the watchdog quiet
            self.log("Paused from the car screen - leaving it paused");
            return Ok(());
        }
        // Seen twice on the ASX: the music stops ~1 s after the app started it (YouTube Music / Android
        // Auto settling). Press play again quickly, once per start - not a real pause.
        let now = self.now;
        if self.last_started_at > 0
            && quick_restart(
                now - self.first_start_at,
                now - self.last_started_at,
                self.quick_restarts,
                w.start_bounce_ms()?,
            )
        {
            self.quick_restarts += 1;
            self.bounce_retried = true;
            self.bounce_retry_pending = true;
            self.log(format!(
                "Music stopped right after starting - pressing play again in 1.5s (not counted, {} of {MAX_QUICK_RESTARTS})",
                self.quick_restarts
            ));
            return self.schedule_resume(w, Some(1_500));
        }
        // YouTube Music stops ~1.1 s after almost every play - ours, auto-resume's and yours (26 Nov 18:19:08
        // car-screen play -> paused 18:19:09.97). That is it undoing the play, not you: press play again in
        // 1.5 s, not counted, never "deliberate", even with auto-resume off (the music was meant to be on).
        // At most MAX_BOUNCES per BOUNCE_WINDOW_MS, so it can't fight forever.
        forget(&mut self.bounce_times, now, BOUNCE_WINDOW_MS);
        if is_bounce(
            self.last_stop_at - self.last_playing_at,
            self.last_playing_at > 0,
            w.play_bounce_ms()?,
        ) && self.bounce_times.len() < MAX_BOUNCES
        {
            self.bounce_times.push_back(now);
            // (A tenth of a second, written as Kotlin writes a Double: "1.0".)
            let after = ((self.last_stop_at - self.last_playing_at) / 100) as f64 / 10.0;
            self.log(format!(
                "Music stopped {after:?}s after it started - pressing play again in 1.5s (not counted, {} of {MAX_BOUNCES})",
                self.bounce_times.len()
            ));
            self.replay_after_bounce();
            return Ok(());
        }
        // YouTube Music (Morphe) often stops once more ~1 s after it came back by itself (24 Nov 18:19, 18:38,
        // 18:41, 18:45): that used to wait the full 8 s. Same settling stop - back on in 1.5 s, not counted.
        if self.self_recovered_at > 0
            && (0..AFTER_RECOVERY_MS).contains(&(now - self.self_recovered_at))
        {
            self.self_recovered_at = 0;
            self.log("Music stopped again right after coming back by itself - pressing play in 1.5s (not counted)");
            return self.schedule_resume(w, Some(1_500));
        }
        // The same ~1 s stop after YouTube Music comes back by itself when our voice is done (24 Nov 12:16:
        // back at :18.0, stopped at :19.1, counted as "PAUSE #1, no clues" and 11 s of silence).
        if self.own_speech_ended_at > 0
            && (0..AFTER_VOICE_MS).contains(&(now - self.own_speech_ended_at))
        {
            self.own_speech_ended_at = 0; // once per speech: a second stop is a normal pause
            self.log("Music stopped right after our voice finished - pressing play again in 1.5s (not counted)");
            return self.schedule_resume(w, Some(1_500));
        }
        // Android Auto pauses the music once more while it settles after coming back (seen on the ASX
        // after a restart): not a real pause - put it back quickly and don't count it.
        if self.reconnected_at > 0 && now - self.reconnected_at < SETTLE_MS {
            self.reconnected_at = 0; // once per reconnect: a second stop is a normal pause
            self.log("Pause while Android Auto settles after reconnecting - resuming in 2s (not counted)");
            return self.schedule_resume(w, Some(2_000));
        }
        self.pauses_this_drive += 1;
        let clues = w.diagnose(now < self.suppress_pause_until)?;
        self.last_pause_clue = clues.join("; ");
        if self.last_pause_clue.is_empty() {
            self.last_pause_clue = "no clues (pause button / steering wheel / Hey Google?)".into();
        }
        self.log(format!(
            "!!! PAUSE #{} while driving. Clues: {}",
            self.pauses_this_drive, self.last_pause_clue
        ));
        // A voice heard at the stop (Waze) still lets a self-recovery uncount it - it's not you pausing.
        self.unexplained_pause_at =
            if clues.is_empty() || clues.iter().all(|c| c.ends_with(VOICE_CLUE)) {
                now
            } else {
                0
            };
        // The steering wheel or the music app's own button: nothing tells us, but by itself YouTube Music only ever STOPS or
        // is back within about a second (76 stops in the drives of 8-22 Dec 2026), except right after a play (a bounce).
        if self.last_stop_state == STATE_PAUSED
            && clues.is_empty()
            && self.auto_resume_now(w)?
            && !w.radio_on()?
            && !is_bounce(
                self.last_stop_at - self.last_playing_at,
                self.last_playing_at > 0,
                w.play_bounce_ms()?,
            )
        {
            self.user_paused_via_ui = true;
            self.log("You paused the music - leaving it paused until you press play");
            return Ok(());
        }
        self.schedule_resume(w, None)
    }

    /// Play again after YouTube Music undid a play - not an auto-resume (no resume settings, not counted).
    fn replay_after_bounce(&mut self) {
        self.cancel_resume();
        self.bounce_replay_pending = true;
        let generation = self.connect_gen;
        self.also_after(
            Tm::BounceReplay {
                generation,
                waits: 0,
            },
            1_500,
        );
    }

    fn auto_resume_now(&mut self, w: &mut impl World) -> Ask<bool> {
        let setting = w.auto_resume()?;
        Ok(self.resume_this_drive.unwrap_or(setting))
    }

    fn schedule_resume(&mut self, w: &mut impl World, delay_override_ms: Option<i64>) -> Ask<()> {
        if w.radio_on()? {
            self.log("The radio is on - leaving YouTube Music paused");
            return Ok(());
        }
        if !self.auto_resume_now(w)? {
            self.log(if self.resume_this_drive == Some(false) {
                "Auto-resume paused for this drive - leaving it paused"
            } else {
                "Auto-resume is off - leaving it paused"
            });
            return Ok(());
        }
        self.cancel_resume();
        let delay = match delay_override_ms {
            Some(ms) => ms,
            None => i64::from(w.resume_delay_sec()?.clamp(2, 120)) * 1000,
        };
        self.resume_waits = 0;
        self.resume_pending = true;
        // One decimal, halves up, as Java's "%.1f" does.
        let secs = if delay % 1000 == 0 {
            format!("{}", delay / 1000)
        } else {
            let tenths = (delay + 50) / 100;
            format!("{}.{}", tenths / 10, tenths % 10)
        };
        self.log(format!(
            "RESUME: will try to resume in {secs}s if still paused"
        ));
        self.after(Tm::Resume, delay);
        Ok(())
    }

    fn resume_timer(&mut self, w: &mut impl World) -> Ask<()> {
        if !self.car_connected || !self.auto_resume_now(w)? {
            self.resume_pending = false;
            return Ok(());
        }
        if w.fresh_ytm_state()? == Some(STATE_PLAYING) {
            self.resume_pending = false;
            return Ok(());
        }

        if let Some(blocker) = w.resume_blocker()? {
            // Never resume over a call / Assistant / another app. Wait up to ~15 min, then give up.
            self.resume_waits += 1;
            if self.resume_waits > 300 {
                self.log(format!("RESUME: gave up - {blocker} for too long"));
                self.resume_pending = false;
                return Ok(());
            }
            if self.resume_waits == 1 || self.resume_waits % 20 == 0 {
                self.log(format!("RESUME: waiting - {blocker}"));
            }
            self.after(Tm::Resume, 3000);
            return Ok(());
        }
        forget(&mut self.resume_times, self.now, RESUME_WINDOW_MS);
        if self.resume_times.len() >= RESUME_MAX_IN_WINDOW {
            self.log(format!(
                "RESUME: skipped - already auto-resumed {RESUME_MAX_IN_WINDOW} times in 10 min (maybe you paused on purpose?)"
            ));
            self.resume_pending = false;
            return Ok(());
        }
        self.resume_times.push_back(self.now);
        self.last_auto_resume_at = self.now;
        self.resumes_this_drive += 1;
        self.resume_pending = false;
        self.log("RESUME: auto-resuming YouTube Music");
        self.start_music(w, "auto-resume after pause", 0, true)
    }

    // -------------------------------------------------------------------------- car health (OBD)

    /// Something about the car worth saying. Never over a call or the Assistant; urgent ones
    /// (overheating, check-engine light) retry every 15 s, others every 2 min, for a while.
    fn on_alert(
        &mut self,
        w: &mut impl World,
        alert: i32,
        generation: i32,
        attempt: i32,
    ) -> Ask<()> {
        if generation != self.connect_gen {
            return Ok(());
        }
        let retry = Tm::AlertRetry {
            alert,
            generation,
            attempt: attempt.wrapping_add(1),
        };
        if !self.car_connected {
            // Android Auto dropped out for a moment (restart / radio reboot): keep it until it's back.
            if self.holding_since > 0 && attempt < 40 {
                self.also_after(retry, 3_000);
            } else {
                let kind = w.alert_kind(alert)?;
                self.log(format!("OBD: '{kind}' not said - the drive ended"));
            }
            return Ok(());
        }
        match w.alert_gate(alert)? {
            AlertGate::Go => {}
            AlertGate::Skip => return Ok(()),
            AlertGate::SkipWithLog(text) => {
                self.log(text);
                return Ok(());
            }
        }
        let blocker = match w.resume_blocker()? {
            Some(blocker) => Some(blocker),
            None => w
                .other_speaking()?
                .then(|| "something else is speaking".into()),
        };
        // "Ready to drive" waits for the greeting to finish (a few seconds), then says it - or, if the
        // moment has passed (~45 s of waiting), not at all.
        if blocker.is_some() {
            // "Ready to drive" stays useful until you drive off - even after a long greeting (the butler's
            // can take ~50 s): say it right after, unless the car is already moving.
            let moving = w.obd_speed_kmh()? > 5;
            let timely = w.alert_timely(alert)?;
            if timely && moving {
                let kind = w.alert_kind(alert)?;
                self.log(format!("OBD: '{kind}' skipped - you're already driving"));
            } else if timely && attempt < 60 {
                self.also_after(retry, 3_000);
            } else if timely {
                let kind = w.alert_kind(alert)?;
                self.log(format!("OBD: '{kind}' no longer useful - skipped"));
            } else if attempt < 20 {
                let ms = if w.alert_urgent(alert)? {
                    15_000
                } else {
                    120_000
                };
                self.also_after(retry, ms);
            }
            return Ok(());
        }
        let text = w.alert_text(alert)?;
        self.log(format!("OBD: \"{text}\""));
        self.own_speech_starts(w)?;
        self.suppress_pause_until = self.now + 60_000;
        let urgent = w.alert_urgent(alert)?;
        self.emit(Command::SpeakAlert { text, urgent });
        Ok(())
    }

    // ---------------------------------------------------------------- updates during the drive

    /// Delivers an update over the (ducked) music - never over a call, the Assistant or the greeting.
    /// Butler-polite: asks first ("I do apologise, sir, but there is an update"), with green / red
    /// buttons; red = skip it, green or no answer = read it.
    fn deliver_update(
        &mut self,
        w: &mut impl World,
        found: i32,
        generation: i32,
        attempt: i32,
    ) -> Ask<()> {
        if !self.car_connected || generation != self.connect_gen {
            return Ok(());
        }
        let blocker = match w.resume_blocker()? {
            Some(blocker) => Some(blocker),
            None => w
                .other_speaking()?
                .then(|| "something else is speaking".into()),
        };
        if let Some(blocker) = blocker {
            if attempt < 5 {
                self.log(format!("UPDATE: waiting - {blocker}"));
                self.also_after(
                    Tm::DeliverUpdate {
                        found,
                        generation,
                        attempt: attempt + 1,
                    },
                    2 * 60 * 1000,
                );
            } else {
                self.log(format!("UPDATE: dropped - {blocker} for too long"));
            }
            return Ok(());
        }
        self.own_speech_starts(w)?;
        self.suppress_pause_until = self.now + 90_000; // a brief duck/pause isn't "a pause"
        let c = if !w.ask_before_updates()? {
            Command::SpeakUpdate {
                found,
                with_intro: true,
            }
        } else {
            Command::AskUpdate { found, generation }
        };
        self.emit(c);
        Ok(())
    }

    /// Something you asked for after the music started (the weather forecast): said over the music,
    /// which dips while it talks - not counted as a pause, and put back if the music app stopped for it.
    /// Waits its turn if the voice is busy (e.g. "Now playing").
    fn say_over_music(
        &mut self,
        w: &mut impl World,
        text: String,
        title: String,
        what: String,
        waited: i32,
    ) -> Ask<()> {
        if !self.car_connected {
            return Ok(());
        }
        if w.voice_speaking()? && waited < 40 {
            self.also_after(
                Tm::SayOverMusic {
                    text,
                    title,
                    what,
                    waited: waited + 1,
                },
                500,
            );
            return Ok(());
        }
        self.own_speech_starts(w)?;
        // Just after the start YouTube Music may be in one of its own brief stops: it was meant to be
        // playing, so put it back after the forecast all the same.
        if self.first_start_at > 0 && self.now - self.first_start_at < SETTLE_WINDOW_MS {
            self.playing_before_own_speech = true;
        }
        self.suppress_pause_until = self.now + 90_000;
        self.emit(Command::SpeakOverMusic { text, title, what });
        Ok(())
    }

    // -------------------------------------------------------------------------- our own speech

    /// The music was playing when we started talking - only then may `check_after_own_speech` put it back.
    fn own_speech_starts(&mut self, w: &mut impl World) -> Ask<()> {
        self.playing_before_own_speech = w.ytm_state()? == Some(STATE_PLAYING);
        Ok(())
    }

    /// Our own speech is over. While it ran, stops were ignored (a duck or a short pause is ours, not an
    /// interruption) - but the music app sometimes stays stopped afterwards (seen on real drives right
    /// after "Now playing" and "Ready to drive"). So look once more: if the music the app started is
    /// still not playing, treat that like any other stop (grace, then auto-resume).
    fn own_speech_done(&mut self, what: &str) {
        self.suppress_pause_until = 0;
        self.own_speech_ended_at = if self.playing_before_own_speech {
            self.now
        } else {
            0
        };
        self.post_own_speech_check(what, 1_500);
    }

    /// One pending check at a time, and it can be cancelled: three speeches in a drive used to leave
    /// three timers behind, and nothing could take them away when the drive ended.
    fn post_own_speech_check(&mut self, what: &str, delay_ms: i64) {
        self.own_speech_what = what.into();
        self.own_speech_gen = self.connect_gen;
        self.cancel(Tm::OwnSpeechCheck);
        self.after(Tm::OwnSpeechCheck, delay_ms);
    }

    fn check_after_own_speech(
        &mut self,
        w: &mut impl World,
        what: &str,
        generation: i32,
    ) -> Ask<()> {
        if !self.car_connected
            || generation != self.connect_gen
            || !self.music_started_this_drive
            || self.user_paused_via_ui
        {
            return Ok(());
        }
        // Paused (by you, or never playing) before we started talking: not ours to restart.
        if !self.playing_before_own_speech {
            return Ok(());
        }
        if self.now < self.suppress_pause_until {
            return Ok(()); // something else is speaking now
        }
        if self.pending_pause || self.resume_pending || self.start_active {
            return Ok(());
        }
        let Some(state) = w.ytm_state()? else {
            return Ok(());
        };
        if state == STATE_PAUSED || state == STATE_STOPPED || state == STATE_ERROR {
            // It stopped while the app itself was talking - almost always the stop YouTube Music makes
            // ~1 s after every start (normally caught by the start bounce, but stops are ignored while
            // we speak). That is never you pausing: back on in 1.5 s, not counted. Real drive (11:17):
            // counted as "PAUSE #1, no clues" and 28 s of silence before it came back.
            self.log(format!(
                "Music stopped while we were speaking ({what}) - putting it back on (not counted)"
            ));
            self.schedule_resume(w, Some(1_500))?;
        }
        Ok(())
    }
}

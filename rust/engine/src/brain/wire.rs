//! The brain's bytes (`RustBrain.kt` has the other end): the state and an event in, the commands and the state out.

use std::collections::VecDeque;

use super::{AlertGate, Ask, Brain, Command, Event, Failed, Song, Tm, World};
use crate::car::wire::In;
use crate::wire::Out;

impl In<'_> {
    fn maybe<T>(&mut self, each: impl FnOnce(&mut Self) -> T) -> Option<T> {
        self.yes().then(|| each(self))
    }
    fn times(&mut self) -> VecDeque<i64> {
        self.all(Self::long).into()
    }
}

impl Out {
    fn long(&mut self, v: i64) {
        self.0.extend(v.to_le_bytes());
    }
    fn maybe<T>(&mut self, v: Option<T>, each: impl FnOnce(&mut Out, T)) {
        self.yes(v.is_some());
        if let Some(v) = v {
            each(self, v);
        }
    }
    fn times(&mut self, times: &VecDeque<i64>) {
        self.int(times.len() as i32);
        for t in times {
            self.long(*t);
        }
    }
}

fn answer<T>(bytes: Ask<Vec<u8>>, read: impl FnOnce(&mut In) -> T) -> Ask<T> {
    bytes.map(|b| read(&mut In(&b)))
}
pub(super) fn yes(b: Ask<Vec<u8>>) -> Ask<bool> {
    answer(b, |q| q.yes())
}
pub(super) fn int(b: Ask<Vec<u8>>) -> Ask<i32> {
    answer(b, |q| q.int())
}
pub(super) fn long(b: Ask<Vec<u8>>) -> Ask<i64> {
    answer(b, |q| q.long())
}
pub(super) fn text(b: Ask<Vec<u8>>) -> Ask<String> {
    answer(b, |q| q.text())
}
pub(super) fn texts(b: Ask<Vec<u8>>) -> Ask<Vec<String>> {
    answer(b, |q| q.list())
}
pub(super) fn maybe_int(b: Ask<Vec<u8>>) -> Ask<Option<i32>> {
    answer(b, |q| q.maybe(In::int))
}
pub(super) fn maybe_text(b: Ask<Vec<u8>>) -> Ask<Option<String>> {
    answer(b, |q| q.maybe(In::text))
}
pub(super) fn song(b: Ask<Vec<u8>>) -> Ask<Option<Song>> {
    answer(b, |q| {
        q.maybe(|q| Song {
            label: q.text(),
            handle: q.int(),
        })
    })
}
pub(super) fn gate(b: Ask<Vec<u8>>) -> Ask<AlertGate> {
    answer(b, |q| match q.int() {
        0 => AlertGate::Go,
        1 => AlertGate::Skip,
        _ => AlertGate::SkipWithLog(q.text()),
    })
}

/// A world that is only a way to ask, and the one thing that comes along with the event.
struct Asked<F> {
    ask: F,
    hold_without_obd_ms: i64,
}

impl<F: FnMut(i32, i32) -> Option<Vec<u8>>> World for Asked<F> {
    fn ask(&mut self, what: i32, arg: i32) -> Ask<Vec<u8>> {
        (self.ask)(what, arg).ok_or(Failed)
    }
    fn hold_without_obd_ms(&self) -> i64 {
        self.hold_without_obd_ms
    }
}

/// `state` (empty: a new brain) takes `event`; `ask` answers what it wants to know, None when that failed.
/// The commands, then the state it is left in.
pub fn on(
    state: &[u8],
    event: &[u8],
    ask: impl FnMut(i32, i32) -> Option<Vec<u8>>,
) -> Result<Vec<u8>, Failed> {
    let mut brain = if state.is_empty() {
        Brain::default()
    } else {
        read_state(&mut In(state))
    };
    let mut q = In(event);
    let now = q.long();
    let mut world = Asked {
        ask,
        hold_without_obd_ms: q.long(),
    };
    let commands = brain.on(&mut world, read_event(&mut q), now)?;
    let mut o = Out::default();
    o.all(&commands, write_command);
    write_state(&mut o, &brain);
    Ok(o.0)
}

/// In `BrainCompared`'s order.
fn read_state(q: &mut In) -> Brain {
    Brain {
        car_connected: q.yes(),
        connect_gen: q.int(),
        first_car_event: q.yes(),
        car_connected_at: q.long(),
        holding_since: q.long(),
        drive_ended: q.yes(),
        reconnected_at: q.long(),
        paused_at_drop: q.yes(),
        music_started_this_drive: q.yes(),
        car_off_logged: q.yes(),
        car_check_since: q.long(),
        drive_mode_offered: q.yes(),
        last_drive_mode_post_at: q.long(),
        drive_mode_retries: q.int(),
        drive_mode_offered_at: q.long(),
        drive_mode_shown: q.yes(),
        announce_song_after_start: q.yes(),
        suppress_pause_until: q.long(),
        last_started_at: q.long(),
        bounce_retried: q.yes(),
        first_start_at: q.long(),
        quick_restarts: q.int(),
        bounce_retry_pending: q.yes(),
        pauses_this_drive: q.int(),
        resumes_this_drive: q.int(),
        brief_interruptions: q.int(),
        last_pause_clue: q.text(),
        unexplained_pause_at: q.long(),
        last_auto_resume_at: q.long(),
        user_paused_via_ui: q.yes(),
        resume_this_drive: q.maybe(In::yes),
        resume_times: q.times(),
        self_recovered_at: q.long(),
        premium_hint_given: q.yes(),
        premium_reset_tried: q.yes(),
        last_playing_at: q.long(),
        last_stop_at: q.long(),
        last_stop_state: q.int(),
        bounce_times: q.times(),
        watch_silent_looks: q.int(),
        watch_plays: q.times(),
        watch_gave_up_told: q.yes(),
        start_active: q.yes(),
        pending_pause: q.yes(),
        resume_pending: q.yes(),
        resume_waits: q.int(),
        bounce_replay_pending: q.yes(),
        playing_before_own_speech: q.yes(),
        own_speech_ended_at: q.long(),
        own_speech_what: q.text(),
        own_speech_gen: q.int(),
        ..Brain::default()
    }
}

fn write_state(o: &mut Out, b: &Brain) {
    o.yes(b.car_connected);
    o.int(b.connect_gen);
    o.yes(b.first_car_event);
    o.long(b.car_connected_at);
    o.long(b.holding_since);
    o.yes(b.drive_ended);
    o.long(b.reconnected_at);
    o.yes(b.paused_at_drop);
    o.yes(b.music_started_this_drive);
    o.yes(b.car_off_logged);
    o.long(b.car_check_since);
    o.yes(b.drive_mode_offered);
    o.long(b.last_drive_mode_post_at);
    o.int(b.drive_mode_retries);
    o.long(b.drive_mode_offered_at);
    o.yes(b.drive_mode_shown);
    o.yes(b.announce_song_after_start);
    o.long(b.suppress_pause_until);
    o.long(b.last_started_at);
    o.yes(b.bounce_retried);
    o.long(b.first_start_at);
    o.int(b.quick_restarts);
    o.yes(b.bounce_retry_pending);
    o.int(b.pauses_this_drive);
    o.int(b.resumes_this_drive);
    o.int(b.brief_interruptions);
    o.text(&b.last_pause_clue);
    o.long(b.unexplained_pause_at);
    o.long(b.last_auto_resume_at);
    o.yes(b.user_paused_via_ui);
    o.maybe(b.resume_this_drive, Out::yes);
    o.times(&b.resume_times);
    o.long(b.self_recovered_at);
    o.yes(b.premium_hint_given);
    o.yes(b.premium_reset_tried);
    o.long(b.last_playing_at);
    o.long(b.last_stop_at);
    o.int(b.last_stop_state);
    o.times(&b.bounce_times);
    o.int(b.watch_silent_looks);
    o.times(&b.watch_plays);
    o.yes(b.watch_gave_up_told);
    o.yes(b.start_active);
    o.yes(b.pending_pause);
    o.yes(b.resume_pending);
    o.int(b.resume_waits);
    o.yes(b.bounce_replay_pending);
    o.yes(b.playing_before_own_speech);
    o.long(b.own_speech_ended_at);
    o.text(&b.own_speech_what);
    o.int(b.own_speech_gen);
}

fn read_tm(q: &mut In) -> Tm {
    match q.int() {
        0 => Tm::MusicMinute,
        1 => Tm::MusicWatch,
        2 => Tm::DriveUpdate,
        3 => Tm::IgnitionCheck,
        4 => Tm::HoldCheck,
        5 => Tm::CarCheck,
        6 => Tm::HeldPlay,
        7 => Tm::HeldRadio,
        8 => Tm::HeldStart,
        9 => Tm::Greet {
            generation: q.int(),
            other: q.maybe(In::text),
        },
        10 => Tm::StartAction {
            generation: q.int(),
            other: q.maybe(In::text),
        },
        11 => Tm::DriveModeCheck {
            generation: q.int(),
            opened: q.yes(),
        },
        12 => Tm::PendingPause,
        13 => Tm::Resume,
        14 => Tm::BounceReplay {
            generation: q.int(),
            waits: q.int(),
        },
        15 => Tm::OwnSpeechCheck,
        16 => Tm::AlertRetry {
            alert: q.int(),
            generation: q.int(),
            attempt: q.int(),
        },
        17 => Tm::DeliverUpdate {
            found: q.int(),
            generation: q.int(),
            attempt: q.int(),
        },
        18 => Tm::SayOverMusic {
            text: q.text(),
            title: q.text(),
            what: q.text(),
            waited: q.int(),
        },
        19 => Tm::SongAnnounce {
            generation: q.int(),
            waits: q.int(),
        },
        n => panic!("no timer {n}"),
    }
}

fn write_tm(o: &mut Out, t: &Tm) {
    match t {
        Tm::MusicMinute => o.int(0),
        Tm::MusicWatch => o.int(1),
        Tm::DriveUpdate => o.int(2),
        Tm::IgnitionCheck => o.int(3),
        Tm::HoldCheck => o.int(4),
        Tm::CarCheck => o.int(5),
        Tm::HeldPlay => o.int(6),
        Tm::HeldRadio => o.int(7),
        Tm::HeldStart => o.int(8),
        Tm::Greet { generation, other } => {
            o.int(9);
            o.int(*generation);
            o.maybe(other.as_deref(), Out::text);
        }
        Tm::StartAction { generation, other } => {
            o.int(10);
            o.int(*generation);
            o.maybe(other.as_deref(), Out::text);
        }
        Tm::DriveModeCheck { generation, opened } => {
            o.int(11);
            o.int(*generation);
            o.yes(*opened);
        }
        Tm::PendingPause => o.int(12),
        Tm::Resume => o.int(13),
        Tm::BounceReplay { generation, waits } => {
            o.int(14);
            o.int(*generation);
            o.int(*waits);
        }
        Tm::OwnSpeechCheck => o.int(15),
        Tm::AlertRetry {
            alert,
            generation,
            attempt,
        } => {
            o.int(16);
            o.int(*alert);
            o.int(*generation);
            o.int(*attempt);
        }
        Tm::DeliverUpdate {
            found,
            generation,
            attempt,
        } => {
            o.int(17);
            o.int(*found);
            o.int(*generation);
            o.int(*attempt);
        }
        Tm::SayOverMusic {
            text,
            title,
            what,
            waited,
        } => {
            o.int(18);
            o.text(text);
            o.text(title);
            o.text(what);
            o.int(*waited);
        }
        Tm::SongAnnounce { generation, waits } => {
            o.int(19);
            o.int(*generation);
            o.int(*waits);
        }
    }
}

fn read_event(q: &mut In) -> Event {
    match q.int() {
        0 => Event::CarState {
            connected: q.yes(),
            name: q.text(),
            first_override: q.maybe(In::yes),
        },
        1 => Event::Timer(read_tm(q)),
        2 => Event::IgnitionOff {
            silent_ms: q.long(),
        },
        3 => Event::EndDrive { reason: q.text() },
        4 => Event::DriveModeOnScreen,
        5 => Event::ScreenOff,
        6 => Event::AdapterLinked,
        7 => Event::CarCheckAnswer {
            connected: q.yes(),
            name: q.text(),
        },
        8 => Event::WelcomeDone {
            generation: q.int(),
            paused_for_welcome: q.yes(),
            other: q.maybe(In::text),
        },
        9 => Event::YtmState {
            prev: q.int(),
            s: q.int(),
            error_message: q.maybe(In::text),
        },
        10 => Event::StartLoopSucceeded,
        11 => Event::StartLoopEnded,
        12 => Event::UserPause,
        13 => Event::UserPlay,
        14 => Event::Alert {
            alert: q.int(),
            generation: q.int(),
        },
        15 => Event::UpdateFound {
            found: q.int(),
            generation: q.int(),
        },
        16 => Event::UpdateAnswered {
            found: q.int(),
            generation: q.int(),
            yes: q.yes(),
        },
        17 => Event::SayOverMusic {
            text: q.text(),
            title: q.text(),
            what: q.text(),
        },
        18 => Event::OwnSpeechDone {
            what: q.text(),
            generation: q.maybe(In::int),
        },
        19 => Event::StartMusic {
            reason: q.text(),
            delay_ms: q.long(),
            require_car: q.yes(),
        },
        n => panic!("no event {n}"),
    }
}

fn write_command(o: &mut Out, c: &Command) {
    match c {
        Command::Log(text) => {
            o.int(0);
            o.text(text);
        }
        Command::After { timer, ms, replace } => {
            o.int(1);
            write_tm(o, timer);
            o.long(*ms);
            o.yes(*replace);
        }
        Command::Cancel(timer) => {
            o.int(2);
            write_tm(o, timer);
        }
        Command::SetLastCarState(value) => {
            o.int(3);
            o.text(value);
        }
        Command::ObdCarScreen(connected) => {
            o.int(4);
            o.yes(*connected);
        }
        Command::ClearUpdateMidDrive => o.int(5),
        Command::RadioWasOnOff => o.int(6),
        Command::RadioWasOnFromPlayer => o.int(7),
        Command::RadioWasOnIfPlaying => o.int(8),
        Command::RadioStop(why) => {
            o.int(9);
            o.text(why);
        }
        Command::RadioPlayLast => o.int(10),
        Command::ResetDiagnostics => o.int(11),
        Command::LogEnvironment => o.int(12),
        Command::ParkingClear => o.int(13),
        Command::ParkingRememberDropSpot => o.int(14),
        Command::ParkingForgetDropSpot => o.int(15),
        Command::NewDriveUpdates => o.int(16),
        Command::MarkDataStart => o.int(17),
        Command::ClearAdapterReminder => o.int(18),
        Command::StartObd => o.int(19),
        Command::ApplyConnectVolume => o.int(20),
        Command::AskCarState => o.int(21),
        Command::OpenDriveMode {
            after_screen_off,
            generation,
        } => {
            o.int(22);
            o.yes(*after_screen_off);
            o.int(*generation);
        }
        Command::PostDriveModeNotification => o.int(23),
        Command::CancelDriveModeNotification => o.int(24),
        Command::CloseDriveMode => o.int(25),
        Command::BriefingEnd => o.int(26),
        Command::UpdatePromptCancel => o.int(27),
        Command::DisconnectMusicBrowser => o.int(28),
        Command::WrapUp {
            mins,
            pauses,
            resumes,
            last_pause_clue,
        } => {
            o.int(29);
            o.long(*mins);
            o.int(*pauses);
            o.int(*resumes);
            o.text(last_pause_clue);
        }
        Command::VoiceStop(why) => {
            o.int(30);
            o.text(why);
        }
        Command::WelcomeCancel(why) => {
            o.int(31);
            o.text(why);
        }
        Command::Welcome {
            song,
            generation,
            paused_for_welcome,
            other,
        } => {
            o.int(32);
            o.maybe(*song, Out::int);
            o.int(*generation);
            o.yes(*paused_for_welcome);
            o.maybe(other.as_deref(), Out::text);
        }
        Command::PauseMusic => o.int(33),
        Command::PauseMusicFresh => o.int(34),
        Command::PlayMusicController => o.int(35),
        Command::BeginStart {
            reason,
            delay_ms,
            require_car,
        } => {
            o.int(36);
            o.text(reason);
            o.long(*delay_ms);
            o.yes(*require_car);
        }
        Command::CancelStart => o.int(37),
        Command::LogOtherSound => o.int(38),
        Command::PlayFreshAfterBounce => o.int(39),
        Command::AnnounceSong { song, generation } => {
            o.int(40);
            o.int(*song);
            o.int(*generation);
        }
        Command::CheckDriveUpdates => o.int(41),
        Command::LogMusicStatus => o.int(42),
        Command::SpeakAlert { text, urgent } => {
            o.int(43);
            o.text(text);
            o.yes(*urgent);
        }
        Command::SpeakUpdate { found, with_intro } => {
            o.int(44);
            o.int(*found);
            o.yes(*with_intro);
        }
        Command::AskUpdate { found, generation } => {
            o.int(45);
            o.int(*found);
            o.int(*generation);
        }
        Command::DeclineUpdate => o.int(46),
        Command::SpeakOverMusic { text, title, what } => {
            o.int(47);
            o.text(text);
            o.text(title);
            o.text(what);
        }
    }
}

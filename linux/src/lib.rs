//! Pure desktop presentation model. No network I/O, subprocesses, permissions or OS settings.
//! A real runtime must supply observations; callers must never treat fixture events
//! or an attempt request as proof that a connection actually works.

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct ProfileId(pub u32);

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Attempt {
    generation: u64,
    profile: ProfileId,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct Probe {
    attempt: Attempt,
    sequence: u64,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Failure {
    StartFailed,
    UnexpectedExit,
    CheckFailed,
    CounterExhausted,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Phase {
    Idle,
    Starting,
    ReadyUnverified,
    Verified,
    Stopping,
    Failed,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Event {
    RuntimeReady(Attempt),
    RuntimeEnded(Attempt),
    StartFailed(Attempt),
    CheckFinished(Probe, bool),
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Request {
    Select(Option<ProfileId>),
    Begin,
    Stop,
    Check,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum Effect {
    None,
    Begin(Attempt),
    Stop(Attempt),
    Check(Probe),
}

/// Lightweight, secret-free state. An attempt in progress retains its original
/// selection until runtime termination is observed. No effect is executed here.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct DesktopState {
    selected: Option<ProfileId>,
    active: Option<Attempt>,
    current_probe: Option<Probe>,
    generation: u64,
    probe_sequence: u64,
    phase: Phase,
    failure: Option<Failure>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Presentation {
    pub phase: Phase,
    pub selected: Option<ProfileId>,
    pub active: Option<ProfileId>,
    pub can_begin: bool,
    pub can_stop: bool,
    pub can_check: bool,
    pub check_pending: bool,
    pub failure: Option<Failure>,
}

impl DesktopState {
    pub const fn new() -> Self {
        Self {
            selected: None,
            active: None,
            current_probe: None,
            generation: 0,
            probe_sequence: 0,
            phase: Phase::Idle,
            failure: None,
        }
    }

    pub fn presentation(&self) -> Presentation {
        Presentation {
            phase: self.phase,
            selected: self.selected,
            active: self.active.map(|attempt| attempt.profile),
            can_begin: self.selected.is_some()
                && self.active.is_none()
                && matches!(self.phase, Phase::Idle | Phase::Failed),
            can_stop: matches!(self.phase, Phase::Starting | Phase::ReadyUnverified | Phase::Verified),
            can_check: matches!(self.phase, Phase::ReadyUnverified | Phase::Verified)
                && self.active.is_some(),
            check_pending: self.current_probe.is_some(),
            failure: self.failure,
        }
    }

    fn stop(&mut self) -> Effect {
        if !self.presentation().can_stop {
            return Effect::None;
        }
        self.phase = Phase::Stopping;
        self.current_probe = None;
        self.failure = None;
        match self.active {
            Some(attempt) => Effect::Stop(attempt),
            None => Effect::None,
        }
    }

    pub fn request(&mut self, request: Request) -> Effect {
        match request {
            Request::Select(selection) => {
                if selection == self.selected {
                    return Effect::None;
                }
                self.selected = selection;
                if self.active.is_some() {
                    self.stop()
                } else {
                    self.phase = Phase::Idle;
                    self.failure = None;
                    Effect::None
                }
            }
            Request::Begin if self.presentation().can_begin => {
                let Some(profile) = self.selected else {
                    return Effect::None;
                };
                let Some(generation) = self.generation.checked_add(1) else {
                    self.phase = Phase::Failed;
                    self.failure = Some(Failure::CounterExhausted);
                    return Effect::None;
                };
                self.generation = generation;
                self.probe_sequence = 0;
                let attempt = Attempt { generation, profile };
                self.active = Some(attempt);
                self.phase = Phase::Starting;
                self.failure = None;
                Effect::Begin(attempt)
            }
            Request::Stop => self.stop(),
            Request::Check if self.presentation().can_check => {
                let Some(attempt) = self.active else {
                    return Effect::None;
                };
                let Some(sequence) = self.probe_sequence.checked_add(1) else {
                    self.current_probe = None;
                    self.phase = Phase::ReadyUnverified;
                    self.failure = Some(Failure::CounterExhausted);
                    return Effect::None;
                };
                self.probe_sequence = sequence;
                let probe = Probe { attempt, sequence };
                self.current_probe = Some(probe);
                // The visible state must not silently retain a stale successful assessment
                // during a new explicit check.
                self.phase = Phase::ReadyUnverified;
                self.failure = None;
                Effect::Check(probe)
            }
            _ => Effect::None,
        }
    }

    pub fn observe(&mut self, event: Event) {
        match event {
            Event::RuntimeReady(attempt)
                if self.active == Some(attempt) && self.phase == Phase::Starting =>
            {
                self.phase = Phase::ReadyUnverified;
                self.failure = None;
            }
            Event::RuntimeEnded(attempt) if self.active == Some(attempt) => {
                self.active = None;
                self.current_probe = None;
                if self.phase == Phase::Stopping {
                    self.phase = Phase::Idle;
                    self.failure = None;
                } else {
                    self.phase = Phase::Failed;
                    self.failure = Some(Failure::UnexpectedExit);
                }
            }
            Event::StartFailed(attempt)
                if self.active == Some(attempt)
                    && matches!(self.phase, Phase::Starting | Phase::Stopping) =>
            {
                let cancelled = self.phase == Phase::Stopping;
                self.active = None;
                self.current_probe = None;
                self.phase = if cancelled { Phase::Idle } else { Phase::Failed };
                self.failure = if cancelled { None } else { Some(Failure::StartFailed) };
            }
            Event::CheckFinished(probe, success)
                if self.current_probe == Some(probe)
                    && self.active == Some(probe.attempt)
                    && self.phase == Phase::ReadyUnverified =>
            {
                self.current_probe = None;
                self.phase = if success { Phase::Verified } else { Phase::ReadyUnverified };
                self.failure = if success { None } else { Some(Failure::CheckFailed) };
            }
            _ => {}
        }
    }
}

impl Default for DesktopState {
    fn default() -> Self {
        Self::new()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashSet;

    const A: ProfileId = ProfileId(1);
    const B: ProfileId = ProfileId(2);

    fn begin(s: &mut DesktopState) -> Attempt {
        match s.request(Request::Begin) {
            Effect::Begin(attempt) => attempt,
            other => panic!("expected Begin, got {other:?}"),
        }
    }

    fn check(s: &mut DesktopState) -> Probe {
        match s.request(Request::Check) {
            Effect::Check(probe) => probe,
            other => panic!("expected Check, got {other:?}"),
        }
    }

    fn start() -> (DesktopState, Attempt) {
        let mut s = DesktopState::new();
        s.request(Request::Select(Some(A)));
        let a = begin(&mut s);
        (s, a)
    }

    #[test]
    fn idle_requires_selection_and_never_checks() {
        let mut s = DesktopState::default();
        assert_eq!(s.request(Request::Begin), Effect::None);
        assert_eq!(s.request(Request::Check), Effect::None);
        assert_eq!(s.presentation().phase, Phase::Idle);
        assert!(!s.presentation().can_begin);
    }

    #[test]
    fn ready_and_check_are_separate_observations() {
        let (mut s, a) = start();
        assert_eq!(s.request(Request::Begin), Effect::None);
        assert_eq!(s.request(Request::Check), Effect::None);
        s.observe(Event::RuntimeReady(a));
        assert_eq!(s.presentation().phase, Phase::ReadyUnverified);
        let p = check(&mut s);
        assert!(s.presentation().check_pending);
        s.observe(Event::CheckFinished(p, true));
        assert_eq!(s.presentation().phase, Phase::Verified);
        assert!(!s.presentation().check_pending);
    }

    #[test]
    fn same_attempt_stale_check_cannot_restore_verified() {
        let (mut s, a) = start();
        s.observe(Event::RuntimeReady(a));
        let old = check(&mut s);
        let current = check(&mut s);
        s.observe(Event::CheckFinished(current, false));
        s.observe(Event::CheckFinished(old, true));
        assert_eq!(s.presentation().phase, Phase::ReadyUnverified);
        assert_eq!(s.presentation().failure, Some(Failure::CheckFailed));
        let latest = check(&mut s);
        s.observe(Event::CheckFinished(latest, true));
        assert_eq!(s.presentation().phase, Phase::Verified);
        assert_eq!(s.presentation().failure, None);
        assert_eq!(s.request(Request::Select(Some(A))), Effect::None);
    }

    #[test]
    fn cancellation_rejects_delayed_ready_and_check_results() {
        let (mut s, a) = start();
        s.observe(Event::RuntimeReady(a));
        let p = check(&mut s);
        assert_eq!(s.request(Request::Stop), Effect::Stop(a));
        assert_eq!(s.request(Request::Stop), Effect::None);
        s.observe(Event::RuntimeReady(a));
        s.observe(Event::CheckFinished(p, true));
        assert_eq!(s.presentation().phase, Phase::Stopping);
        s.observe(Event::RuntimeEnded(a));
        assert_eq!(s.presentation().phase, Phase::Idle);
        assert_eq!(s.presentation().active, None);
    }

    #[test]
    fn selection_change_preserves_active_identity_until_stop() {
        let (mut s, a) = start();
        assert_eq!(s.request(Request::Select(Some(B))), Effect::Stop(a));
        assert_eq!(s.presentation().active, Some(A));
        assert_eq!(s.presentation().selected, Some(B));
        assert_eq!(s.request(Request::Begin), Effect::None);
        s.observe(Event::RuntimeEnded(a));
        let b = begin(&mut s);
        s.observe(Event::RuntimeReady(a));
        assert_eq!(s.presentation().phase, Phase::Starting);
        assert_eq!(s.presentation().active, Some(B));
        assert_ne!(a, b);
    }

    #[test]
    fn runtime_exit_and_start_failure_are_not_success() {
        let (mut s, a) = start();
        s.observe(Event::StartFailed(a));
        assert_eq!(s.presentation().failure, Some(Failure::StartFailed));
        let b = begin(&mut s);
        s.observe(Event::RuntimeReady(b));
        let p = check(&mut s);
        s.observe(Event::CheckFinished(p, true));
        s.observe(Event::RuntimeEnded(b));
        assert_eq!(s.presentation().phase, Phase::Failed);
        assert_eq!(s.presentation().failure, Some(Failure::UnexpectedExit));
        assert!(s.presentation().can_begin);
    }

    #[test]
    fn counter_exhaustion_never_reuses_identity() {
        let mut s = DesktopState::new();
        s.generation = u64::MAX;
        s.request(Request::Select(Some(A)));
        assert_eq!(s.request(Request::Begin), Effect::None);
        assert_eq!(s.presentation().failure, Some(Failure::CounterExhausted));
        let (mut s, a) = start();
        s.observe(Event::RuntimeReady(a));
        s.probe_sequence = u64::MAX;
        assert_eq!(s.request(Request::Check), Effect::None);
        assert_eq!(s.presentation().failure, Some(Failure::CounterExhausted));
    }

    #[test]
    fn bounded_reachable_states_keep_presentation_invariants() {
        let mut frontier = HashSet::from([DesktopState::new()]);
        let mut transitions = 0;
        for _ in 0..8 {
            let mut next = HashSet::new();
            for s in frontier {
                let stale = Attempt { generation: 0, profile: A };
                let mut observations = vec![Event::RuntimeReady(stale), Event::RuntimeEnded(stale)];
                if let Some(a) = s.active {
                    observations.extend([Event::RuntimeReady(a), Event::RuntimeEnded(a), Event::StartFailed(a)]);
                    observations.push(Event::CheckFinished(Probe { attempt: a, sequence: 0 }, true));
                }
                if let Some(p) = s.current_probe {
                    observations.extend([Event::CheckFinished(p, true), Event::CheckFinished(p, false)]);
                }
                let actions = [
                    Request::Select(None), Request::Select(Some(A)), Request::Select(Some(B)),
                    Request::Begin, Request::Stop, Request::Check,
                ];
                let mut successors = Vec::new();
                for action in actions {
                    let mut state = s;
                    state.request(action);
                    successors.push(state);
                }
                for observation in observations {
                    let mut state = s;
                    state.observe(observation);
                    successors.push(state);
                }
                for state in successors {
                    transitions += 1;
                    let view = state.presentation();
                    assert_eq!(view.active.is_none(), matches!(view.phase, Phase::Idle | Phase::Failed));
                    if view.phase == Phase::Verified {
                        assert!(view.active.is_some());
                        assert_eq!(view.active, view.selected);
                        assert!(!view.check_pending);
                        assert_eq!(view.failure, None);
                    }
                    if view.check_pending {
                        assert_eq!(view.phase, Phase::ReadyUnverified);
                    }
                    next.insert(state);
                }
            }
            frontier = next;
        }
        assert!(transitions > 100);
        eprintln!("checked {transitions} transitions; {} final states", frontier.len());
    }
}


pub mod local_workspace;
pub mod diagnostics;
pub mod motion;

pub mod core_identity;
pub mod fixture_config;

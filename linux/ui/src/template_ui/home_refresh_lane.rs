//! Main-context-only read-only Home refresh admission. One active async
//! owner and at most one newest pending generation. Explicit manual actions
//! retain their existing separate exact-review lane.
use std::cell::Cell;

#[derive(Default)]
pub(super) struct HomeRefreshLane {
    active: Cell<bool>,
    latest: Cell<Option<u64>>,
}

impl HomeRefreshLane {
    /// Return true only to the one caller that must start the async loop.
    pub(super) fn request(&self, generation: u64) -> bool {
        self.latest.set(Some(generation));
        !self.active.replace(true)
    }

    /// Read-only observations used by the existing owned GTK fixture.
    pub(super) fn is_active(&self) -> bool { self.active.get() }
    pub(super) fn pending_generation(&self) -> Option<u64> { self.latest.get() }

    /// Called only by that loop, before a blocking read or after completion.
    /// Releasing an empty lane is synchronous on the GTK main context.
    pub(super) fn next(&self) -> Option<u64> {
        let next = self.latest.take();
        if next.is_none() {
            self.active.set(false);
        }
        next
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum RefreshDisposition {
    Superseded,
    Busy,
    Current,
}

/// Do not publish or clear a newer/manual selection. If a current queued
/// read meets a separate busy operation, retire only its own unverified
/// status; the explicit action retains the stronger exact acceptance.
pub(super) fn disposition(ticket: u64, current: u64, blocked: bool) -> RefreshDisposition {
    if ticket != current {
        RefreshDisposition::Superseded
    } else if blocked {
        RefreshDisposition::Busy
    } else {
        RefreshDisposition::Current
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn burst_before_worker_starts_keeps_only_latest() {
        let lane = HomeRefreshLane::default();
        assert!(lane.request(1));
        for generation in 2..=128 {
            assert!(!lane.request(generation));
        }
        assert!(lane.is_active());
        assert_eq!(lane.pending_generation(), Some(128));
        assert_eq!(lane.next(), Some(128));
        assert_eq!(lane.next(), None);
        assert!(!lane.is_active());
        assert_eq!(lane.pending_generation(), None);
        assert!(lane.request(129));
        assert_eq!(lane.next(), Some(129));
        assert_eq!(lane.next(), None);
    }

    #[test]
    fn in_flight_burst_has_one_fresh_followup_not_a_backlog() {
        let lane = HomeRefreshLane::default();
        assert!(lane.request(1));
        assert_eq!(lane.next(), Some(1));
        for generation in 2..=1024 {
            assert!(!lane.request(generation));
        }
        assert_eq!(disposition(1, 1024, false), RefreshDisposition::Superseded);
        assert_eq!(lane.next(), Some(1024));
        assert_eq!(disposition(1024, 1024, false), RefreshDisposition::Current);
        assert_eq!(lane.next(), None);
    }

    #[test]
    fn newest_manual_or_busy_operation_cannot_be_replaced_by_old_read() {
        let lane = HomeRefreshLane::default();
        assert!(lane.request(10));
        assert_eq!(lane.next(), Some(10));
        assert!(!lane.request(11));
        assert_eq!(disposition(10, 12, true), RefreshDisposition::Superseded);
        assert_eq!(lane.next(), Some(11));
        assert_eq!(disposition(11, 12, false), RefreshDisposition::Superseded);
        assert_eq!(lane.next(), None);
        assert_eq!(disposition(12, 12, true), RefreshDisposition::Busy);
        assert!(lane.request(13));
        assert_eq!(lane.next(), Some(13));
        assert_eq!(disposition(13, 13, false), RefreshDisposition::Current);
        assert_eq!(lane.next(), None);
    }

    #[test]
    fn another_burst_during_followup_is_served_after_latest_only() {
        let lane = HomeRefreshLane::default();
        assert!(lane.request(1));
        assert_eq!(lane.next(), Some(1));
        assert!(!lane.request(2));
        assert!(!lane.request(3));
        assert_eq!(lane.next(), Some(3));
        assert!(!lane.request(4));
        assert!(!lane.request(5));
        assert_eq!(lane.next(), Some(5));
        assert_eq!(lane.next(), None);
    }
}

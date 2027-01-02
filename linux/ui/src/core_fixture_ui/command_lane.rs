//! Ownership of asynchronous UI receipts in the isolated-only core fixture.
//! No network, process access, configuration or product authority.
const CLOSE_TICKET: u64 = u64::MAX;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(super) enum Source {
    Initial,
    Observation,
    Reply(u64),
    Closed(Option<u64>),
}

#[derive(Debug)]
pub(super) struct Lane {
    next: u64,
    initializing: bool,
    pending: Option<u64>,
    closing: bool,
    closed: bool,
}
impl Lane {
    pub(super) fn new() -> Self {
        Self { next: 1, initializing: true, pending: None, closing: false, closed: false }
    }
    pub(super) fn busy(&self) -> bool {
        !self.closed && (self.initializing || self.pending.is_some() || self.closing)
    }
    pub(super) fn closed(&self) -> bool { self.closed }
    pub(super) fn closing(&self) -> bool { self.closing }
    pub(super) fn pending(&self) -> Option<u64> { self.pending }
    pub(super) fn can_submit(&self) -> bool {
        !self.closed && !self.busy() && self.next < CLOSE_TICKET
    }
    pub(super) fn begin(&mut self) -> Option<u64> {
        if !self.can_submit() { return None; }
        let ticket = self.next;
        self.next += 1;
        self.pending = Some(ticket);
        Some(ticket)
    }
    pub(super) fn begin_close(&mut self) -> Option<u64> {
        if self.closed || self.closing { return None; }
        self.closing = true;
        // Closing must remain possible even if ordinary ticket space ran out.
        Some(CLOSE_TICKET)
    }
    // Returns whether this receipt may affect the visible UI. Unsolicited
    // observations update actual authority state but never retire a pending
    // command; exact matching terminal replies alone retire their operation.
    // When closing, no ordinary reply or observation may replace the closing
    // feedback. Only the actual worker terminal moves this lane to closed.
    pub(super) fn observe(&mut self, source: Source) -> bool {
        if self.closed { return false; }
        match source {
            Source::Initial => {
                if !self.initializing { return false; }
                self.initializing = false;
                !self.closing
            }
            Source::Observation => !self.closing,
            Source::Reply(ticket) => {
                if self.pending != Some(ticket) { return false; }
                self.pending = None;
                !self.closing
            }
            Source::Closed(ticket) => {
                if ticket.is_some() && !(self.closing && ticket == Some(CLOSE_TICKET)) {
                    return false;
                }
                self.initializing = false;
                self.pending = None;
                self.closed = true;
                true
            }
        }
    }
    pub(super) fn terminated_without_receipt(&mut self) -> bool {
        // Called only after the worker-owned notice sender disconnects.
        // It is a terminal *failure/unknown cleanup*, never graceful success.
        self.observe(Source::Closed(None))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn unsolicited_exit_observation_cannot_complete_newer_command() {
        let mut lane=Lane::new();
        assert!(lane.observe(Source::Initial));
        let request=lane.begin().unwrap();
        // Old native callback unconditionally assigned busy=false for *any*
        // event; with the same queued exit/start ordering, it reopened UI.
        assert!(lane.observe(Source::Observation));
        assert!(lane.busy() && lane.pending()==Some(request));
        assert_eq!(lane.begin(),None);
        assert!(lane.observe(Source::Reply(request)));
        assert!(!lane.busy());
    }
    #[test]
    fn stale_or_duplicate_reply_cannot_release_next_ticket() {
        let mut l=Lane::new();assert!(l.observe(Source::Initial));
        let a=l.begin().unwrap();assert!(l.observe(Source::Reply(a)));
        let b=l.begin().unwrap();assert_ne!(a,b);
        assert!(!l.observe(Source::Reply(a)));
        assert!(!l.observe(Source::Initial));
        assert!(l.busy());assert_eq!(l.pending(),Some(b));
        assert!(l.observe(Source::Reply(b)));assert!(!l.busy());
        assert!(!l.observe(Source::Reply(b)));
    }
    #[test]
    fn closing_pending_command_preserves_close_until_owned_worker_terminal() {
        let mut l=Lane::new();assert!(l.observe(Source::Initial));
        let a=l.begin().unwrap();let close=l.begin_close().unwrap();
        assert_eq!(l.begin_close(),None);
        assert!(l.closing() && l.busy());
        assert!(!l.observe(Source::Observation));
        assert!(!l.observe(Source::Reply(a)));
        assert!(l.closing() && l.busy() && l.pending().is_none());
        assert!(!l.observe(Source::Closed(Some(a))));
        assert!(!l.closed());assert_eq!(l.begin(),None);
        assert!(l.observe(Source::Closed(Some(close))));
        assert!(l.closed() && !l.busy());assert!(!l.observe(Source::Reply(a)));
    }
    #[test]
    fn close_during_initialization_and_worker_failure_are_terminal() {
        let mut l=Lane::new();assert_eq!(l.begin(),None);
        assert!(l.begin_close().is_some());
        assert!(!l.observe(Source::Initial));assert!(l.busy());
        assert!(l.terminated_without_receipt());
        assert!(l.closed() && l.closing());assert!(!l.terminated_without_receipt());
    }
    #[test]
    fn counter_exhaustion_never_reuses_ticket_and_close_remains_possible() {
        let mut l=Lane::new();assert!(l.observe(Source::Initial));l.next=CLOSE_TICKET-1;
        let last=l.begin().unwrap();assert_eq!(last,CLOSE_TICKET-1);
        assert!(l.observe(Source::Reply(last)));assert_eq!(l.begin(),None);
        let close=l.begin_close().unwrap();assert_eq!(close,CLOSE_TICKET);
        assert!(l.observe(Source::Closed(Some(close))));
    }
}

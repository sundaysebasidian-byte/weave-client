//! The client TCP leg terminates at the adapter. The independent outbound
//! socket supplies its own congestion control, retransmissions and routing.
mod table;
use super::{
    names::{Dns, Response},
    packet::{Flow, Sack, Segment, ACK, FIN, PSH, RST, SYN},
    reorder::Ahead,
    sack::Score,
    Output,
};
use crate::ready::{Interest, Ready};
use std::collections::VecDeque;
use std::io::{self, ErrorKind, Read, Write};
use std::net::{Shutdown, TcpStream};
use std::time::{Duration, Instant};
pub(super) use table::Table;

const WINDOW: usize = u16::MAX as usize;
// Wintun and utun have dedicated queues. Leave room on smaller TUN
// queues for simultaneous download ACKs as well as uploads.
pub(super) const UPLOAD_SEGMENTS: usize = if cfg!(windows) {
    1024
} else if cfg!(target_os = "macos") {
    512
} else {
    256
};
const WRITE_BATCH: usize = 16 * 1024;
const MAX_BURST: usize = 32 * 1024;
const IDLE: Duration = Duration::from_secs(2 * 3600);
const RECLAIM: Duration = Duration::from_secs(2);
const CLOSING: Duration = Duration::from_secs(120);

pub(super) enum Backend {
    Remote(TcpStream, Vec<u8>),
    Dns,
}

pub(super) struct Session {
    flow: Flow,
    remote: Option<TcpStream>,
    interest: Interest,
    #[cfg(unix)]
    queued: Option<u16>,
    #[cfg(unix)]
    notified: bool,
    established: bool,
    dns_ticket: Option<u64>,
    next_in: u32,
    oldest: u32,
    peer_window: usize,
    duplicate_acks: u8,
    repair_left: u16,
    ack_pending: bool,
    batched: bool,
    burst: usize,
    local_mss: u16,
    credit: u16,
    target: u16,
    mss: usize,
    sack_permitted: bool,
    score: Score,
    ahead: Option<Box<Ahead>>,
    upload: VecDeque<u8>,
    download: VecDeque<u8>,
    sent: usize,
    input_fin: bool,
    upload_closed: bool,
    eof: bool,
    fin_sent: bool,
    fin_acked: bool,
    detached: bool,
    retry: Option<Instant>,
    retries: u8,
    idle: Instant,
    reclaim: Option<Instant>,
}

impl Session {
    pub fn new(
        flow: Flow,
        syn: Segment<'_>,
        backend: Backend,
        mtu: usize,
        now: Instant,
        output: &mut Output<'_>,
    ) -> io::Result<Self> {
        let local_mss = (mtu - flow.ip_len() - 20) as u16;
        let mss = syn
            .mss
            .unwrap_or(if flow.client.is_ipv4() { 536 } else { 1220 })
            .min(local_mss);
        let mss = usize::from(mss);
        let (remote, download) = match backend {
            Backend::Remote(socket, prefix) => (Some(socket), VecDeque::from(prefix)),
            Backend::Dns => (None, VecDeque::new()),
        };
        // Start small so a burst across many idle streams fits the adapter.
        // DNS framing needs the whole request before any bytes can drain.
        let credit = if remote.is_some() {
            2 * local_mss
        } else {
            u16::MAX
        };
        let mut session = Self {
            flow,
            remote,
            interest: Interest::default(),
            #[cfg(unix)]
            queued: None,
            #[cfg(unix)]
            notified: false,
            established: false,
            dns_ticket: None,
            next_in: syn.seq.wrapping_add(1),
            oldest: u32::from_be_bytes(crate::random::bytes()?),
            peer_window: usize::from(syn.window),
            duplicate_acks: 0,
            repair_left: 0,
            ack_pending: false,
            batched: false,
            burst: (10 * mss).min(14600.max(2 * mss)),
            local_mss,
            credit,
            target: credit,
            mss,
            sack_permitted: syn.sack == Sack::Permitted,
            score: Score::default(),
            ahead: None,
            upload: VecDeque::new(),
            download,
            sent: 0,
            input_fin: false,
            upload_closed: false,
            eof: false,
            fin_sent: false,
            fin_acked: false,
            detached: false,
            retry: None,
            retries: 0,
            idle: now + IDLE,
            reclaim: None,
        };
        session.syn_ack(output);
        session.arm(now);
        Ok(session)
    }

    pub fn awaiting_final_ack(&self) -> bool {
        self.fin_sent && self.upload_closed && self.download.is_empty() && self.remote.is_some()
    }

    pub fn buffer_bytes(&self) -> usize {
        self.upload.capacity()
            + self.download.capacity()
            + self.ahead.as_deref().map_or(0, Ahead::bytes)
    }

    pub fn trim_memory(&mut self) {
        self.upload.shrink_to_fit();
        self.download.shrink_to_fit();
        self.reclaim = None;
    }

    fn in_flight(&self) -> usize {
        self.sent + usize::from(self.fin_sent)
    }
    fn next_out(&self) -> u32 {
        self.oldest.wrapping_add(self.in_flight() as u32)
    }
    fn window(&self) -> u16 {
        self.credit - self.upload.len() as u16
    }
    fn sack(&self) -> Sack<'_> {
        self.ahead
            .as_ref()
            .map_or(Sack::Off, |ahead| ahead.report.option())
    }

    fn send(&self, seq: u32, flags: u8, [data, tail]: [&[u8]; 2], out: &mut Output<'_>) {
        self.flow.tcp_parts(
            out.frame,
            Segment {
                seq,
                ack: self.next_in,
                flags: ACK | flags,
                window: self.window(),
                mss: (flags & SYN != 0).then_some(self.local_mss),
                sack: if flags & SYN != 0 && self.sack_permitted {
                    Sack::Permitted
                } else if data.is_empty() || self.sack().len() < self.mss {
                    self.sack()
                } else {
                    Sack::Off
                },
                data,
            },
            tail,
        );
        out.send();
    }
    fn control(&self, seq: u32, flags: u8, out: &mut Output<'_>) {
        self.send(seq, flags, [&[], &[]], out);
    }
    fn syn_ack(&self, out: &mut Output<'_>) {
        self.control(self.oldest.wrapping_sub(1), SYN, out);
    }
    fn ack(&mut self, out: &mut Output<'_>) {
        self.ack_pending = false;
        self.control(self.next_out(), 0, out);
    }

    pub fn reset(&self, out: &mut Output<'_>) {
        self.control(self.next_out(), RST, out);
    }

    fn arm(&mut self, now: Instant) {
        if self.retry.is_none() {
            let max_shift = if self.established && self.peer_window == 0 {
                6
            } else {
                4
            };
            self.retry = Some(now + Duration::from_secs(1 << self.retries.min(max_shift)));
        }
    }

    fn segment(&self, offset: usize, limit: usize, out: &mut Output<'_>) -> usize {
        let (a, b) = self.download.as_slices();
        // Fill one MSS even when its data crosses the end of the ring.
        // Copy each part straight to the packet and checksum it once.
        let option_len = self.sack().len();
        let payload = if self.mss > option_len {
            self.mss - option_len
        } else {
            self.mss
        };
        let n = limit.min(payload);
        let parts = if offset < a.len() {
            let head = n.min(a.len() - offset);
            [&a[offset..offset + head], &b[..n - head]]
        } else {
            let start = offset - a.len();
            [&b[start..start + n], &[][..]]
        };
        self.send(
            self.oldest.wrapping_add(offset as u32),
            if offset + n == self.download.len() {
                PSH
            } else {
                0
            },
            parts,
            out,
        );
        n
    }

    fn transmit(&mut self, now: Instant, out: &mut Output<'_>) {
        // Reuse queues during a burst. Reclaim surplus capacity only once idle.
        if self.buffer_bytes() > 4096 {
            self.reclaim = Some(now + RECLAIM);
        }
        let end = self.download.len().min(self.peer_window).min(self.burst);
        if self.sent < end {
            self.ack_pending = false;
        }
        while self.sent < end {
            self.sent += self.segment(self.sent, end - self.sent, out);
        }
        if self.eof
            && !self.fin_sent
            && !self.fin_acked
            && self.sent == self.download.len()
            && self.peer_window > self.sent
        {
            self.control(self.next_out(), FIN, out);
            self.ack_pending = false;
            self.fin_sent = true;
        }
        let blocked =
            self.peer_window == 0 && (!self.download.is_empty() || self.eof && !self.fin_acked);
        if self.in_flight() > 0 || blocked {
            self.arm(now);
        } else {
            self.retry = None;
        }
    }

    fn flush(&mut self, names: &mut Dns<'_>, now: Instant, out: &mut Output<'_>) -> io::Result<()> {
        self.batched = false;
        if self.upload_closed {
            return Ok(());
        }
        if let Some(socket) = &mut self.remote {
            while !self.upload.is_empty() {
                match socket.write(self.upload.as_slices().0) {
                    Ok(0) => return Err(ErrorKind::WriteZero.into()),
                    Ok(n) => {
                        self.upload.drain(..n);
                        self.credit = (self.credit - n as u16).max(self.target);
                    }
                    Err(e) if e.kind() == ErrorKind::WouldBlock => break,
                    Err(e) => return Err(e),
                }
            }
            if self.input_fin && self.upload.is_empty() {
                socket.shutdown(Shutdown::Write)?;
                self.upload_closed = true;
            }
        } else {
            // Reserve enough space for the largest virtual answer before
            // consuming a pipelined DNS question.
            while self.dns_ticket.is_none()
                && self.upload.len() >= 2
                && self.download.len() <= WINDOW - 4096
            {
                let n = usize::from(u16::from_be_bytes([self.upload[0], self.upload[1]]));
                if !(12..=WINDOW - 2).contains(&n) {
                    return Err(ErrorKind::InvalidData.into());
                }
                if self.upload.len() < n + 2 {
                    break;
                }
                let reply = names
                    .request(
                        self.flow,
                        crate::Network::Tcp,
                        &self.upload.make_contiguous()[2..n + 2],
                        now,
                    )
                    .ok_or(ErrorKind::InvalidData)?;
                self.upload.drain(..n + 2);
                match reply {
                    Response::Ready(data) => self.dns_reply(data, out),
                    Response::Waiting(ticket) => self.dns_ticket = Some(ticket),
                }
            }
            if self.dns_ticket.is_none() && self.input_fin && self.download.len() <= WINDOW - 4096 {
                if !self.upload.is_empty() {
                    return Err(ErrorKind::UnexpectedEof.into());
                }
                self.upload_closed = true;
                self.eof = true;
            }
        }
        Ok(())
    }

    fn dns_reply(&mut self, data: Vec<u8>, out: &mut Output<'_>) {
        self.download.extend((data.len() as u16).to_be_bytes());
        self.download.extend(data);
        out.stats.dns_questions += 1;
    }

    pub fn complete_dns(
        &mut self,
        ticket: u64,
        data: Vec<u8>,
        dns: &mut Dns<'_>,
        now: Instant,
        out: &mut Output<'_>,
    ) -> io::Result<()> {
        if self.dns_ticket == Some(ticket) {
            self.dns_ticket = None;
            self.dns_reply(data, out);
            self.flush(dns, now, out)?;
            self.transmit(now, out);
        }
        Ok(())
    }

    fn repair(&self, out: &mut Output<'_>) {
        let limit = self.sent.min(self.peer_window);
        self.segment(
            0,
            self.score.first_gap().map_or(limit, |n| n.min(limit)),
            out,
        );
        out.stats.tcp_retransmits += 1;
    }

    fn begin_repair(&mut self, now: Instant, out: &mut Output<'_>) {
        // Record the current flight only. New writes do not extend recovery.
        self.repair_left = self.sent as u16;
        self.burst = (self.sent / 2).max(2 * self.mss);
        self.repair(out);
        self.retry = Some(now + Duration::from_secs(1));
    }

    fn accept_ack(&mut self, seg: Segment<'_>, n: usize, now: Instant, out: &mut Output<'_>) {
        let old_window = self.peer_window;
        self.peer_window = usize::from(seg.window);
        if (old_window == 0) != (self.peer_window == 0) {
            self.duplicate_acks = 0;
            self.repair_left = 0;
            self.retry = None;
            self.retries = 0;
            if n == 0 && self.peer_window != 0 {
                // A window update need not acknowledge the probe. Do not
                // wait for the backed-off timer before resuming the stream.
                if self.sent > 0 {
                    self.segment(0, self.sent.min(self.peer_window), out);
                    out.stats.tcp_retransmits += 1;
                } else if self.fin_sent {
                    self.control(self.oldest, FIN, out);
                    out.stats.tcp_retransmits += 1;
                }
            }
        }
        let mut fresh = false;
        if self.sack_permitted {
            if n >= self.sent || self.peer_window == 0 {
                self.score = Score::default();
            } else {
                if n > 0 {
                    self.score.advance(n);
                }
                if let Sack::Blocks(blocks) = seg.sack {
                    fresh = self.score.update(blocks, seg.ack, self.sent - n);
                }
            }
        }
        if n == 0 {
            let duplicate = old_window == self.peer_window
                && seg.data.is_empty()
                && seg.flags == ACK
                && (!self.sack_permitted || seg.sack == Sack::Off);
            if self.sent != 0 && self.peer_window != 0 && (fresh || duplicate) {
                self.duplicate_acks = self.duplicate_acks.saturating_add(1);
                if (self.duplicate_acks == 3 || fresh && self.score.lost(self.mss))
                    && self.retries == 0
                    && self.repair_left == 0
                {
                    self.begin_repair(now, out);
                }
            }
            return;
        }
        self.duplicate_acks = 0;
        let bytes = n.min(self.sent);
        self.download.drain(..bytes);
        self.sent -= bytes;
        self.oldest = seg.ack;
        // An advancing ACK can itself reveal an isolated gap before the
        // reported ranges, even if no more ACKs will arrive.
        if self.repair_left == 0 && fresh && self.retries == 0 && self.score.lost(self.mss) {
            self.begin_repair(now, out);
            return;
        }
        if self.repair_left == 0 {
            self.burst = (self.burst + bytes.min(self.mss)).min((self.mss * 32).min(MAX_BURST));
        } else {
            self.repair_left = self.repair_left.saturating_sub(bytes as u16);
            if self.repair_left > 0 {
                // NewReno partial ACK (RFC 6582 §3). The next gap can be at
                // the tail of the burst, with no more duplicate ACKs coming.
                self.repair(out);
            }
        }
        if n > bytes {
            self.fin_sent = false;
            self.fin_acked = true;
        }
        self.retry = None;
        self.retries = 0;
    }

    pub fn input(
        &mut self,
        seg: Segment<'_>,
        segments: u16,
        names: &mut Dns<'_>,
        now: Instant,
        out: &mut Output<'_>,
    ) -> io::Result<bool> {
        if seg.flags & RST != 0 {
            if seg.seq != self.next_in {
                self.ack(out);
                return Ok(true);
            }
            return Ok(false);
        }
        if seg.flags & SYN != 0 && !self.established && seg.seq.wrapping_add(1) == self.next_in {
            self.syn_ack(out);
            return Ok(true);
        }
        let skipped = self.next_in.wrapping_sub(seg.seq) as usize;
        let ahead = seg.seq.wrapping_sub(self.next_in) as usize;
        let window = usize::from(self.window());
        // A delayed ACK may accompany new, in-order data. Do not apply its
        // stale window or discard the new payload when sequence numbers wrap.
        let advance = seg.ack.wrapping_sub(self.oldest) as i32;
        // A repeated FIN consumes its sequence number only once. In particular,
        // Darwin can attach fresh cumulative ACKs to the already consumed FIN.
        let repeated_fin = self.input_fin && seg.flags & FIN != 0 && skipped == seg.data.len() + 1;
        if seg.flags & ACK == 0
            || seg.flags & SYN != 0
            || advance > self.in_flight() as i32
            || advance < -(WINDOW as i32)
            || !self.established && advance != 0
        {
            if self.established {
                self.ack(out);
            }
            return Ok(true);
        }
        if skipped > seg.data.len() && !repeated_fin {
            if self.established
                && !self.input_fin
                && ahead < window
                && (!seg.data.is_empty() || seg.flags & FIN != 0)
            {
                let buffer = self.ahead.get_or_insert_with(Box::default);
                buffer.save(self.next_in, window, seg);
                if self.sack_permitted {
                    buffer.report_held(self.next_in, Some(seg.seq));
                }
                if advance > 0 {
                    self.accept_ack(seg, advance as usize, now, out);
                }
            }
            if self.established {
                self.ack(out);
            }
            return Ok(true);
        }
        if !self.established {
            self.established = true;
            self.retry = None;
            self.retries = 0;
        }
        if advance >= 0 {
            self.accept_ack(seg, advance as usize, now, out);
        }
        let data = if repeated_fin {
            &[]
        } else {
            &seg.data[skipped..]
        };
        let mut n = data.len().min(window);
        if let Some(ahead) = &self.ahead {
            n = n.min(ahead.until_fin(self.next_in));
        }
        let full = seg.flags == ACK
            && skipped == 0
            && self.ahead.is_none()
            && n == usize::from(self.local_mss)
            && n == data.len()
            && !self.input_fin;
        // Under one-segment credit, holding the last writable segment for a
        // batch would advertise zero on every send, then reopen on every poll.
        let batch = full
            && (segments > 1 || n < window)
            && self.remote.is_some()
            && self.upload.len() + n < WRITE_BATCH;
        if !self.input_fin {
            if n > 0 {
                let written = match &mut self.remote {
                    Some(socket) if self.upload.is_empty() && !batch => {
                        match socket.write(&data[..n]) {
                            Ok(0) => return Err(ErrorKind::WriteZero.into()),
                            Ok(size) => size,
                            Err(e) if e.kind() == ErrorKind::WouldBlock => 0,
                            Err(e) => return Err(e),
                        }
                    }
                    _ => 0,
                };
                if written < n {
                    self.upload.extend(&data[written..n]);
                }
                if self.remote.is_some() {
                    if n >= usize::from(self.local_mss / 2) {
                        self.target = self.local_mss.saturating_mul(segments);
                    }
                    // Only retire credit for bytes already forwarded. The right
                    // edge advertised to the sender must never move backwards.
                    self.credit = (self.credit - written as u16).max(self.target);
                }
                self.next_in = self.next_in.wrapping_add(n as u32);
                out.stats.tcp_uploaded += n as u64;
            }
            self.input_fin = seg.flags & FIN != 0 && n == data.len() && n < window;
            if let Some(ahead) = &mut self.ahead {
                if !self.input_fin {
                    let before = self.next_in;
                    ahead.drain(&mut self.next_in, &mut self.upload);
                    out.stats.tcp_uploaded += u64::from(self.next_in.wrapping_sub(before));
                    self.input_fin = ahead.until_fin(self.next_in) == 0;
                }
                if self.input_fin || ahead.empty() {
                    self.ahead = None;
                } else if self.sack_permitted && n > 0 {
                    ahead.report_held(self.next_in, None);
                }
            }
            if self.input_fin {
                self.next_in = self.next_in.wrapping_add(1);
            }
        }
        if batch {
            self.batched = true;
        } else {
            self.flush(names, now, out)?;
        }
        self.idle = now
            + if self.input_fin || self.eof {
                CLOSING
            } else {
                IDLE
            };
        let seq = self.next_out();
        self.transmit(now, out);
        if self.next_out() == seq && (!seg.data.is_empty() || seg.flags & FIN != 0) {
            // Pair full in-order segments within this input batch only. The
            // owner flushes a lone ACK before sleeping, even with no socket I/O.
            if !self.ack_pending && full && self.window() >= self.local_mss {
                self.ack_pending = true;
            } else {
                self.ack(out);
            }
        }
        Ok(!(self.fin_acked && self.upload_closed))
    }

    fn read_budget(&self) -> usize {
        if self.eof {
            return 0;
        }
        // Keep only a bounded unacknowledged burst on the virtual leg.
        // Reserve a single byte for a probe when the peer has paused reads.
        self.peer_window
            .max(1)
            .min(self.burst)
            .saturating_sub(self.download.len())
    }

    fn watch(&mut self, ready: &mut Ready) -> io::Result<()> {
        if self.established {
            if let Some(socket) = &self.remote {
                ready.stream(
                    socket,
                    self.read_budget() > 0,
                    !self.batched && !self.upload.is_empty(),
                    &mut self.interest,
                )?;
            }
        }
        Ok(())
    }

    fn immediate(&self) -> bool {
        self.ack_pending || self.batched
    }

    fn deadline(&self) -> Instant {
        self.idle
            .min(self.retry.unwrap_or(self.idle))
            .min(self.reclaim.unwrap_or(self.idle))
    }

    fn poll(
        &mut self,
        signaled: bool,
        buf: &mut [u8],
        names: &mut Dns<'_>,
        now: Instant,
        out: &mut Output<'_>,
    ) -> io::Result<bool> {
        if now >= self.idle {
            return Err(ErrorKind::TimedOut.into());
        }
        // A full frame was held only for coalescing. Attempt one nonblocking
        // flush before asking the OS to watch for actual write backpressure.
        if self.batched || signaled {
            let before = self.window();
            self.flush(names, now, out)?;
            let mut read = 0;
            let budget = self.read_budget();
            if signaled && budget > 0 {
                match self.remote.as_mut().unwrap().read(&mut buf[..budget]) {
                    Ok(0) => {
                        self.eof = true;
                        self.idle = now + CLOSING;
                    }
                    Ok(n) => {
                        if self.download.len() + n > self.download.capacity()
                            && self.download.capacity() > MAX_BURST / 2
                        {
                            // Avoid growing a nearly full burst to twice its bound.
                            self.download.reserve_exact(MAX_BURST - self.download.len());
                        }
                        self.download.extend(&buf[..n]);
                        read = n;
                        out.stats.tcp_downloaded += n as u64;
                        self.idle = now + if self.input_fin { CLOSING } else { IDLE };
                        // Winsock can coalesce the last FD_READ and FD_CLOSE.
                        // A consumed close notification will not be raised again.
                        #[cfg(windows)]
                        match self.remote.as_ref().unwrap().peek(&mut [0]) {
                            Ok(0) => {
                                self.eof = true;
                                self.idle = now + CLOSING;
                            }
                            Ok(_) => (),
                            Err(e) if e.kind() == ErrorKind::WouldBlock => (),
                            Err(e) => return Err(e),
                        }
                    }
                    Err(e) if e.kind() == ErrorKind::WouldBlock => (),
                    Err(e) => return Err(e),
                }
            }
            if read == 0 && self.window() > before && (before < self.credit / 2 || self.ack_pending)
            {
                self.ack(out);
            }
            self.transmit(now, out);
        }
        if self.ack_pending {
            self.ack(out);
        }
        if self.reclaim.is_some_and(|t| now >= t) {
            self.reclaim = None;
            for queue in [&mut self.upload, &mut self.download] {
                if queue.len() <= queue.capacity() / 4 {
                    queue.shrink_to_fit();
                }
            }
        }
        if self.retry.is_some_and(|t| now >= t) {
            self.retry = None;
            if self.established && self.peer_window == 0 {
                // RFC 9293 §3.8.6.1. A peer answering probes is not a lost
                // connection. Keep the byte queued until it is acknowledged.
                if self.download.is_empty() {
                    self.control(self.oldest.wrapping_sub(1), 0, out);
                } else {
                    self.segment(0, 1, out);
                    self.sent = self.sent.max(1);
                }
                self.retries = self.retries.saturating_add(1);
            } else {
                if self.retries == 5 {
                    return Err(ErrorKind::TimedOut.into());
                }
                if !self.established {
                    self.syn_ack(out);
                } else if self.sent != 0 {
                    self.repair_left = 0;
                    self.score = Score::default();
                    self.burst = self.mss;
                    self.segment(0, self.sent.min(self.peer_window), out);
                } else {
                    self.control(self.oldest, FIN, out);
                }
                out.stats.tcp_retransmits += 1;
                self.retries += 1;
            }
            self.arm(now);
        }
        Ok(!(self.fin_acked && self.upload_closed))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tun::packet::{parse, Transport};

    #[test]
    fn zero_window_probes_back_off_preserve_bytes_and_resume_after_a_long_pause() {
        use crate::{Policy, Tun};
        let mut tun = Tun::new(Policy::compile("MATCH,REJECT").unwrap(), 1500, 4).unwrap();
        let mut dns = Dns {
            names: &mut tun.engine.names,
            shared: &tun.engine.shared,
            workers: &mut tun.engine.dialers,
        };
        let flow = Flow {
            client: "10.0.0.10:9001".parse().unwrap(),
            remote: "192.0.2.1:53".parse().unwrap(),
        };
        for initial in [0, 8] {
            let mut now = Instant::now();
            let mut peer = Segment {
                seq: 32,
                ack: 0,
                flags: SYN,
                window: initial,
                mss: Some(1200),
                sack: Default::default(),
                data: &[],
            };
            let mut frame = Vec::new();
            let mut stats = Default::default();
            let mut ignore = |_: &[u8]| ();
            let mut out = Output {
                frame: &mut frame,
                stats: &mut stats,
                emit: &mut ignore,
            };
            let mut s = Session::new(flow, peer, Backend::Dns, 1500, now, &mut out).unwrap();
            peer.seq += 1;
            s.oldest = u32::MAX;
            peer.ack = s.oldest;
            peer.flags = ACK;
            s.input(peer, 2, &mut dns, now, &mut out).unwrap();
            s.download.extend(b"abcdefgh");
            s.transmit(now, &mut out);
            peer.window = 0;
            s.input(peer, 2, &mut dns, now, &mut out).unwrap();
            for interval in [1, 2, 4, 8, 16, 32, 64, 64] {
                now += Duration::from_secs(interval);
                assert_eq!(s.retry, Some(now));
                out.frame.clear();
                assert!(s.poll(false, &mut [], &mut dns, now, &mut out).unwrap());
                let (_, Transport::Tcp(probe)) = parse(out.frame).unwrap() else {
                    panic!()
                };
                assert_eq!((probe.seq, probe.data), (u32::MAX, b"a".as_slice()));
                assert!(s.input(peer, 2, &mut dns, now, &mut out).unwrap());
            }
            // The window update may acknowledge the probe or only open space.
            peer.window = 8;
            if initial == 0 {
                peer.ack = 0;
            }
            out.frame.clear();
            s.input(peer, 2, &mut dns, now, &mut out).unwrap();
            let (_, Transport::Tcp(resumed)) = parse(out.frame).unwrap() else {
                panic!()
            };
            assert_eq!(resumed.seq, peer.ack);
            assert_eq!(
                resumed.data,
                if initial == 0 {
                    b"bcdefgh".as_slice()
                } else {
                    b"abcdefgh".as_slice()
                }
            );
            peer.ack = 7;
            s.input(peer, 2, &mut dns, now, &mut out).unwrap();
            assert_eq!(s.in_flight(), 0);
            assert!(s.download.is_empty() && s.retry.is_none());
        }
    }

    #[test]
    fn ring_wrap_is_not_a_tcp_segment_boundary() {
        let mut frames = Vec::new();
        let mut out = Output {
            frame: &mut Vec::new(),
            stats: &mut Default::default(),
            emit: &mut |frame| frames.push(frame.to_vec()),
        };
        let flow = Flow {
            client: "10.0.0.10:9001".parse().unwrap(),
            remote: "192.0.2.1:9000".parse().unwrap(),
        };
        let syn = Segment {
            seq: 5,
            ack: 0,
            flags: SYN,
            window: 65535,
            mss: Some(1200),
            sack: Default::default(),
            data: &[],
        };
        let now = Instant::now();
        let mut s = Session::new(flow, syn, Backend::Dns, 1500, now, &mut out).unwrap();
        s.oldest = u32::MAX - 500;
        s.download = VecDeque::from(vec![7; 2048]);
        s.download.drain(..1984);
        s.download.extend([1; 1400]);
        assert_eq!(s.download.as_slices().0.len(), 64);
        s.transmit(now, &mut out);
        s.segment(0, s.sent, &mut out);
        assert_eq!(frames.len(), 4);
        assert_eq!(frames[1], frames[3]);
        let (_, Transport::Tcp(first)) = parse(&frames[1]).unwrap() else {
            panic!()
        };
        let (_, Transport::Tcp(second)) = parse(&frames[2]).unwrap() else {
            panic!()
        };
        assert_eq!(
            (first.flags, first.seq, first.data.len()),
            (ACK, u32::MAX - 500, 1200)
        );
        assert_eq!(
            (second.flags, second.seq, second.data.len()),
            (ACK | PSH, 699, 264)
        );
        assert_eq!([first.data, second.data].concat(), Vec::from(s.download));
    }
}

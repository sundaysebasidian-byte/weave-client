//! Never block the packet owner on resolution or a proxy handshake.
use super::{
    names::{Real, Resolved},
    packet::Flow,
};
use crate::{
    policy::{Exit, Host},
    udp,
    wire::{self, Target},
    Network, Policy, Shared,
};
use std::io::{self, ErrorKind};
use std::net::{Ipv4Addr, TcpStream, UdpSocket};
use std::sync::{mpsc, Arc, Mutex};
use std::thread::{self, JoinHandle};
use std::time::Instant;

pub(super) enum Work {
    Dial(Target),
    Refresh(Box<super::Datagram>),
    Resolve(Real),
}

pub(super) struct Job {
    pub key: (Flow, Network),
    pub ticket: u64,
    pub policy: Arc<Policy>,
    pub work: Work,
    pub until: Instant,
}

pub(super) enum Connected {
    Dns(Resolved),
    Stream(TcpStream, Vec<u8>),
    Datagram(udp::Path, Target, Vec<u8>),
}

struct Requests {
    rx: mpsc::Receiver<Job>,
    deferred: Option<Job>,
}

impl Requests {
    fn next(&mut self) -> Option<(Job, Vec<Job>)> {
        let first = self.deferred.take().or_else(|| self.rx.recv().ok())?;
        let mut more = Vec::new();
        if let Work::Resolve(q) = &first.work {
            let resolver = first.policy.resolver().unwrap();
            if let Some(group) = resolver.group(&q.name) {
                while more.len() + 1 < group.1 {
                    let Ok(job) = self.rx.try_recv() else { break };
                    if Arc::ptr_eq(&first.policy, &job.policy)
                        && resolver.group(job.name()) == Some(group)
                    {
                        more.push(job);
                    } else {
                        self.deferred = Some(job);
                        break;
                    }
                }
            }
        }
        Some((first, more))
    }
}

impl Job {
    fn name(&self) -> &str {
        let Work::Resolve(query) = &self.work else {
            unreachable!()
        };
        &query.name
    }

    fn process(
        self,
        more: Vec<Job>,
        shared: &Shared,
        done: &mpsc::Sender<Completion>,
        notify: &UdpSocket,
    ) -> bool {
        let mut batch =
            if !more.is_empty() && Arc::ptr_eq(&self.policy, &shared.policy.read().unwrap()) {
                let names: Vec<_> = std::iter::once(&self).chain(&more).map(Job::name).collect();
                // Successive arrivals have nondecreasing absolute deadlines.
                self.policy
                    .resolver()
                    .unwrap()
                    .lookup_group(&names, self.until)
                    .map(Vec::into_iter)
            } else {
                None
            };
        let mut jobs = std::iter::once(self).chain(more).peekable();
        while let Some(job) = jobs.next() {
            let (key, ticket) = (job.key, job.ticket);
            let result = if let Some(results) = &mut batch {
                let Work::Resolve(query) = job.work else {
                    unreachable!()
                };
                Ok(Connected::Dns(Resolved {
                    query,
                    answer: results.next().unwrap(),
                    generation: Arc::downgrade(&job.policy),
                }))
            } else {
                job.connect(shared)
            };
            if done
                .send(Completion {
                    key,
                    ticket,
                    result,
                })
                .is_err()
            {
                return false;
            }
            // An unbatched lookup can block on another request. Publish
            // completed work immediately. A full socket already signals it.
            if batch.is_none() || jobs.peek().is_none() {
                let _ = notify.send(&[1]);
            }
        }
        true
    }

    fn connect(self, shared: &Shared) -> io::Result<Connected> {
        let valid = Instant::now() < self.until
            && Arc::ptr_eq(&self.policy, &shared.policy.read().unwrap());
        let target = match self.work {
            Work::Resolve(query) => {
                let answer = if valid {
                    self.policy
                        .resolver()
                        .unwrap()
                        .lookup_before(&query.name, self.until)
                        .ok()
                } else {
                    None
                };
                return Ok(Connected::Dns(Resolved {
                    query,
                    answer,
                    generation: Arc::downgrade(&self.policy),
                }));
            }
            Work::Refresh(udp) if valid => {
                let super::Datagram {
                    mut path,
                    target,
                    header,
                    ..
                } = *udp;
                path.refresh(&self.policy)?;
                return Ok(Connected::Datagram(path, target, header));
            }
            Work::Dial(target) if valid => target,
            _ => return Err(ErrorKind::Interrupted.into()),
        };
        let protocol = self.key.1;
        let (label, exit) = self.policy.lookup(&target.host, target.port, protocol);
        match protocol {
            Network::Tcp => {
                let remote = wire::dial(exit, &target, shared, &self.policy)?;
                let prefix = wire::upstream(exit, &target, &remote, shared)?;
                remote.set_nonblocking(true)?;
                Ok(Connected::Stream(remote, prefix))
            }
            Network::Udp => {
                let mut header = Vec::new();
                if matches!(exit, Exit::Socks(..)) {
                    header.extend([0; 3]);
                    wire::encode(&mut header, &target.host, target.port);
                }
                let path =
                    udp::Path::open(shared, None, target.clone(), label, exit, &self.policy)?;
                Ok(Connected::Datagram(path, target, header))
            }
        }
    }
}

pub(super) fn allowed(policy: &Policy, target: &Target, network: Network) -> bool {
    match policy.lookup(&target.host, target.port, network).1 {
        Exit::Reject => false,
        Exit::Http(_) => network == Network::Tcp,
        // Avoid re-entering the virtual adapter via the system resolver.
        Exit::Direct => matches!(target.host, Host::Ip(_)) || policy.resolver().is_some(),
        Exit::Socks(..) => true,
    }
}

pub(super) struct Completion {
    pub key: (Flow, Network),
    pub ticket: u64,
    pub result: io::Result<Connected>,
}

// Keep hostname lookups responsive even if every proxy handshake stalls.
// A job counts toward its queue limit until the owner consumes its result.
struct Workers {
    submit: Option<mpsc::Sender<Job>>,
    requests: Arc<Mutex<Requests>>,
    threads: Vec<JoinHandle<()>>,
    in_flight: usize,
}

impl Workers {
    fn new() -> Self {
        let (submit, rx) = mpsc::channel();
        let requests = Requests { rx, deferred: None };
        Self {
            submit: Some(submit),
            requests: Arc::new(Mutex::new(requests)),
            threads: Vec::new(),
            in_flight: 0,
        }
    }

    fn grow(
        &mut self,
        name: &str,
        shared: Arc<Shared>,
        notify: Arc<UdpSocket>,
        done: mpsc::Sender<Completion>,
    ) -> io::Result<()> {
        let requests = self.requests.clone();
        self.threads.push(
            thread::Builder::new()
                .name(name.into())
                .stack_size(256 * 1024)
                .spawn(move || loop {
                    let next = requests.lock().unwrap().next();
                    let Some((job, more)) = next else { break };
                    if shared.state.lock().unwrap().stopping
                        || !job.process(more, &shared, &done, &notify)
                    {
                        break;
                    }
                })?,
        );
        Ok(())
    }
}

impl Drop for Workers {
    fn drop(&mut self) {
        self.submit.take();
        for t in self.threads.drain(..) {
            t.join().unwrap();
        }
    }
}

pub(super) struct Dialers {
    shared: Arc<Shared>,
    dial: Workers,
    dns: Workers,
    done: mpsc::Sender<Completion>,
    results: mpsc::Receiver<Completion>,
    pub signal: UdpSocket,
    pub notify: Arc<UdpSocket>,
    limit: usize,
}

impl Dialers {
    pub fn start(shared: &Arc<Shared>, limit: usize) -> io::Result<Self> {
        let (done, results) = mpsc::channel();
        let signal = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0))?;
        let notify = Arc::new(UdpSocket::bind((Ipv4Addr::LOCALHOST, 0))?);
        notify.connect(signal.local_addr()?)?;
        signal.connect(notify.local_addr()?)?;
        signal.set_nonblocking(true)?;
        notify.set_nonblocking(true)?;
        Ok(Self {
            shared: shared.clone(),
            dial: Workers::new(),
            dns: Workers::new(),
            done,
            results,
            signal,
            notify,
            limit,
        })
    }

    pub fn submit(&mut self, job: Job) -> Result<(), Work> {
        let (queue, name) = if matches!(job.work, Work::Resolve(_)) {
            (&mut self.dns, "weave-tun-dns")
        } else {
            (&mut self.dial, "weave-tun-dial")
        };
        if queue.in_flight == self.limit {
            return Err(job.work);
        }
        if queue.threads.len() <= queue.in_flight
            && queue.threads.len() < 4
            && queue
                .grow(
                    name,
                    self.shared.clone(),
                    self.notify.clone(),
                    self.done.clone(),
                )
                .is_err()
        {
            return Err(job.work);
        }
        queue
            .submit
            .as_ref()
            .unwrap()
            .send(job)
            .map_err(|e| e.0.work)?;
        queue.in_flight += 1;
        Ok(())
    }

    pub fn trim_memory(&mut self) {
        for queue in [&mut self.dial, &mut self.dns] {
            if queue.in_flight == 0 && !queue.threads.is_empty() {
                *queue = Workers::new();
            }
        }
    }

    #[cfg(test)]
    pub fn counts(&self) -> (usize, usize) {
        (self.dial.threads.len(), self.dns.threads.len())
    }

    pub fn drain_signal(&self) -> io::Result<()> {
        loop {
            match self.signal.recv(&mut [0; 1]) {
                Ok(_) => (),
                Err(e) if e.kind() == ErrorKind::WouldBlock => return Ok(()),
                Err(e) => return Err(e),
            }
        }
    }

    pub fn next(&mut self) -> Option<Completion> {
        let value = self.results.try_recv().ok()?;
        if matches!(value.result, Ok(Connected::Dns(_))) {
            self.dns.in_flight -= 1;
        } else {
            self.dial.in_flight -= 1;
        }
        Some(value)
    }
}

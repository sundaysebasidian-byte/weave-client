//! Never block the packet owner on resolution or a proxy handshake.
use super::{
    names::{Real, Resolved},
    packet::Flow,
    TunWaker,
};
use crate::{
    policy::{Exit, Host},
    udp,
    wire::{self, Target},
    Network, Policy, Shared,
};
use std::collections::VecDeque;
use std::io::{self, ErrorKind};
use std::net::TcpStream;
#[cfg(windows)]
pub(super) use std::net::UdpSocket as Signal;
#[cfg(unix)]
pub(super) use std::os::unix::net::UnixStream as Signal;
use std::sync::{mpsc, Arc, Condvar, Mutex};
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

#[derive(Default)]
struct Queue {
    jobs: VecDeque<Job>,
    live: usize,
    closed: bool,
}

#[derive(Default)]
struct Requests {
    queue: Mutex<Queue>,
    ready: Condvar,
}

impl Requests {
    fn next(&self, shared: &Shared, check: &mut Option<Instant>) -> Option<(Job, Vec<Job>)> {
        let retire = Instant::now() + crate::dns::IDLE;
        let mut queue = self.queue.lock().unwrap();
        while !queue.closed {
            let now = Instant::now();
            if check.is_some_and(|at| now >= at) {
                // Closing a TLS stream can call back into the host.
                drop(queue);
                *check = shared.expire_dns(now);
                queue = self.queue.lock().unwrap();
                continue;
            }
            let jobs = &mut queue.jobs;
            if let Some(first) = jobs.pop_front() {
                let mut more = Vec::new();
                if let Work::Resolve(_) = &first.work {
                    let resolver = first.policy.resolver().unwrap();
                    if let Some(group) = first.group(resolver) {
                        while more.len() + 1 < group.1
                            && jobs.front().is_some_and(|job| {
                                Arc::ptr_eq(&first.policy, &job.policy)
                                    && job.group(resolver) == Some(group)
                            })
                        {
                            more.push(jobs.pop_front().unwrap());
                        }
                    }
                }
                return Some((first, more));
            }
            if now >= retire {
                // Serialize retirement with enqueue so the final worker can
                // never exit between checking the queue and publishing a job.
                queue.live -= 1;
                if queue.live == 0 {
                    queue.jobs = VecDeque::new();
                }
                break;
            }
            let wake = check.map_or(retire, |at| at.min(retire));
            queue = self.ready.wait_timeout(queue, wake - now).unwrap().0;
        }
        None
    }
}

impl Job {
    fn group(&self, resolver: &crate::Resolver) -> Option<(usize, usize)> {
        let Work::Resolve(query) = &self.work else {
            unreachable!()
        };
        if query.key.record.is_some() {
            return None;
        }
        resolver.group(&query.key.name)
    }

    fn name(&self) -> &str {
        let Work::Resolve(query) = &self.work else {
            unreachable!()
        };
        &query.key.name
    }

    fn process(
        self,
        more: Vec<Job>,
        shared: &Shared,
        done: &mpsc::Sender<Completion>,
        notify: &TunWaker,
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
                    answer: results
                        .next()
                        .unwrap()
                        .map(crate::dns::LocalAnswer::Addresses),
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
                let _ = notify.wake();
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
                        .local(&query.key, self.until)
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
                let header = if matches!(exit, Exit::Socks(..)) {
                    wire::socks_header([0; 3], &target.host, target.port)
                } else {
                    Vec::new()
                };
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
    requests: Arc<Requests>,
    threads: Vec<JoinHandle<()>>,
    in_flight: usize,
}

impl Workers {
    fn new() -> Self {
        Self {
            requests: Arc::default(),
            threads: Vec::new(),
            in_flight: 0,
        }
    }

    fn grow(
        &mut self,
        name: &str,
        shared: Arc<Shared>,
        notify: TunWaker,
        done: mpsc::Sender<Completion>,
    ) -> io::Result<()> {
        let requests = self.requests.clone();
        while let Some(i) = self.threads.iter().position(JoinHandle::is_finished) {
            self.threads.swap_remove(i).join().unwrap();
        }
        self.threads.push(
            thread::Builder::new()
                .name(name.into())
                .stack_size(256 * 1024)
                .spawn(move || {
                    let mut check = None;
                    while let Some((job, more)) = requests.next(&shared, &mut check) {
                        let streams = check.is_none()
                            && job
                                .policy
                                .resolver()
                                .is_some_and(crate::Resolver::has_streams);
                        if shared.state.lock().unwrap().stopping
                            || !job.process(more, &shared, &done, &notify)
                        {
                            break;
                        }
                        if streams {
                            check = Some(Instant::now() + crate::dns::IDLE);
                        }
                    }
                })?,
        );
        Ok(())
    }
}

impl Drop for Workers {
    fn drop(&mut self) {
        self.requests.queue.lock().unwrap().closed = true;
        self.requests.ready.notify_all();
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
    pub signal: Signal,
    pub notify: TunWaker,
    limit: usize,
}

impl Dialers {
    pub fn start(shared: &Arc<Shared>, limit: usize) -> io::Result<Self> {
        let (done, results) = mpsc::channel();
        #[cfg(unix)]
        let (signal, notify) = Signal::pair()?;
        #[cfg(windows)]
        let (signal, notify) = {
            let local = (std::net::Ipv4Addr::LOCALHOST, 0);
            let signal = Signal::bind(local)?;
            let notify = Signal::bind(local)?;
            signal.connect(notify.local_addr()?)?;
            notify.connect(signal.local_addr()?)?;
            (signal, notify)
        };
        signal.set_nonblocking(true)?;
        notify.set_nonblocking(true)?;
        Ok(Self {
            shared: shared.clone(),
            dial: Workers::new(),
            dns: Workers::new(),
            done,
            results,
            signal,
            notify: TunWaker(Arc::new(notify)),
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
        let requests = queue.requests.clone();
        let mut state = requests.queue.lock().unwrap();
        if state.live <= queue.in_flight && state.live < 4 {
            if queue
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
            state.live += 1;
        }
        state.jobs.push_back(job);
        drop(state);
        requests.ready.notify_one();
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
        (
            self.dial.requests.queue.lock().unwrap().live,
            self.dns.requests.queue.lock().unwrap().live,
        )
    }

    pub fn drain_signal(&self) -> io::Result<()> {
        loop {
            #[cfg(unix)]
            let read = std::io::Read::read(&mut &self.signal, &mut [0; 256]);
            #[cfg(windows)]
            let read = self.signal.recv(&mut [0; 1]);
            match read {
                Ok(0) => return Err(ErrorKind::UnexpectedEof.into()),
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

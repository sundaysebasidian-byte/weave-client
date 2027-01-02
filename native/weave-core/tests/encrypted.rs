use std::io::{self, Cursor, ErrorKind, Read};
use std::net::{Ipv4Addr, Ipv6Addr, SocketAddr};
use std::sync::{mpsc, Arc, Condvar, Mutex};
use std::time::{Duration, Instant};
use weave_core::{DnsTls, Policy, TlsStream};

struct Fixture(&'static str);

impl DnsTls for Fixture {
    fn request(
        &self,
        endpoint: SocketAddr,
        host: &str,
        request: &[u8],
        deadline: Instant,
    ) -> io::Result<Box<dyn TlsStream>> {
        assert_eq!(endpoint, "127.0.0.1:9443".parse().unwrap());
        assert_eq!(host, "resolver.test");
        assert!(deadline > Instant::now());
        if self.0 == "error" {
            return Err(ErrorKind::PermissionDenied.into());
        }
        Ok(Box::new(Reply {
            mode: self.0,
            body: Cursor::new(self.response(request)),
        }))
    }
}
struct Reply {
    mode: &'static str,
    body: Cursor<Vec<u8>>,
}
impl Read for Reply {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.mode == "hints" {
            let n = buf.len().min(1);
            return self.body.read(&mut buf[..n]);
        }
        self.body.read(buf)
    }
}
impl TlsStream for Reply {
    fn send_next(&mut self, req: &[u8], _: Instant) -> io::Result<()> {
        self.body = Cursor::new(match self.mode {
            "stale-peer" => vec![],
            "aborted-idle" => return Err(ErrorKind::ConnectionAborted.into()),
            "bad-on-reuse" => Fixture("mismatch").response(req),
            mode => Fixture(mode).response(req),
        });
        Ok(())
    }
}
impl Fixture {
    fn http_size(request: &[u8]) -> (usize, usize) {
        let n = request.windows(4).position(|w| w == b"\r\n\r\n").unwrap() + 4;
        let length = std::str::from_utf8(&request[..n])
            .unwrap()
            .lines()
            .find_map(|line| line.strip_prefix("Content-Length: "))
            .unwrap()
            .parse::<usize>()
            .unwrap();
        (n, length)
    }

    fn response(&self, request: &[u8]) -> Vec<u8> {
        let dot = !request.starts_with(b"POST ");
        if !dot && self.0.starts_with("combined") {
            let mut rest = request;
            let mut items = Vec::new();
            while !rest.is_empty() {
                let (n, len) = Self::http_size(rest);
                let (current, next) = rest.split_at(n + len);
                let label = current[n + 13];
                let mode = if self.0 == "combined-close" && label == b'x' {
                    "close"
                } else {
                    ""
                };
                let mut response = Fixture(mode).response(current);
                if matches!(label, b'x'..=b'z') {
                    *response.last_mut().unwrap() = label;
                }
                items.push(response);
                rest = next;
            }
            if items.len() > 1 {
                match self.0 {
                    "combined-close" | "combined-eof" => items.truncate(1),
                    "combined-reversed" => items.reverse(),
                    "combined-duplicate" => items[1] = items[0].clone(),
                    "combined-short" => {
                        items.last_mut().unwrap().pop();
                    }
                    "combined-extra" => items.push(items[0].clone()),
                    _ => (),
                }
            }
            return items.concat();
        }
        if dot && self.0.starts_with("combined") {
            let mut rest = request;
            let mut items = Vec::new();
            let mut ids = std::collections::HashSet::new();
            while !rest.is_empty() {
                let n = u16::from_be_bytes(rest[..2].try_into().unwrap()) as usize;
                let (current, next) = rest.split_at(n + 2);
                assert!(ids.insert(&current[2..4]));
                let mut response = Fixture("").response(current);
                if matches!(current[15], b'x'..=b'z') {
                    *response.last_mut().unwrap() = current[15];
                }
                items.push(response);
                rest = next;
            }
            assert!(items.len() <= 16);
            items.reverse();
            if items.len() > 1 {
                match self.0 {
                    "combined-duplicate" => items[1] = items[0].clone(),
                    "combined-kind" => {
                        let kind = 2 + 12 + b"\x01z\x04test\0".len();
                        items[0][kind + 1] ^= 1;
                    }
                    "combined-unknown" => items[0][2] ^= 128,
                    "combined-extra" => items.push(items[0].clone()),
                    "combined-short" => {
                        items.pop();
                    }
                    _ => (),
                }
            }
            return items.concat();
        }
        let q = if dot {
            let split = 2 + u16::from_be_bytes(request[..2].try_into().unwrap()) as usize;
            if split < request.len() {
                let (first, second) = request.split_at(split);
                assert_eq!((first[split - 3], second[second.len() - 3]), (1, 28));
                assert_ne!(&first[2..4], &second[2..4]);
                let a = self.response(first);
                let mut b = self.response(second);
                match self.0 {
                    "duplicate-id" => b[2..4].copy_from_slice(&a[2..4]),
                    "wrong-kind" => b[split - 3] = 1,
                    "missing" => return a,
                    "extra" => return [a.clone(), b, a].concat(),
                    "servfail6" => {
                        b[5] = 0x82;
                        b[9] = 0;
                        b.truncate(split);
                        b[..2].copy_from_slice(&second[..2]);
                    }
                    "in-order" => return [a, b].concat(),
                    _ => (),
                }
                // Deliver AAAA first to check matching by ID and question.
                return [b, a].concat();
            }
            assert_eq!(split, request.len());
            &request[2..]
        } else {
            let (n, length) = Self::http_size(request);
            if request.len() > n + length {
                let (first, second) = request.split_at(n + length);
                let a = self.response(first);
                let mut b = self.response(second);
                assert_eq!((first[first.len() - 3], second[second.len() - 3]), (1, 28));
                return match self.0 {
                    "close-between" => Fixture("close").response(first),
                    "eof-between" => a,
                    "reversed" => [b, a].concat(),
                    "second-short" => {
                        b.pop();
                        [a, b].concat()
                    }
                    "second-extra" => [a.clone(), b, a].concat(),
                    "second-wrong" => [a, Fixture("mismatch").response(second)].concat(),
                    "second-close" => [a, Fixture("close").response(second)].concat(),
                    _ => [a, b].concat(),
                };
            }
            assert_eq!(std::str::from_utf8(&request[..n]).unwrap(),
                format!("POST /dns-query HTTP/1.1\r\nHost: resolver.test:9443\r\nAccept: application/dns-message\r\nContent-Type: application/dns-message\r\nContent-Length: {}\r\n\r\n",request.len()-n));
            assert_eq!(&request[n..n + 2], &[0, 0]);
            &request[n..]
        };
        let mut answer = q.to_vec();
        answer[2] = 0x81;
        answer[3] = 0x80;
        answer[7] = 1;
        answer.extend([192, 12, 0, q[q.len() - 3], 0, 1, 0, 0, 0, 60]);
        if q[q.len() - 3] == 1 {
            answer.extend([0, 4, 127, 0, 0, 1]);
        } else if q[q.len() - 3] == 16 {
            answer.extend([0, 2, 1, b'x']);
        } else {
            answer.extend([0, 16]);
            answer.extend(Ipv6Addr::LOCALHOST.octets());
        }
        if self.0 == "mismatch" {
            answer[0] ^= 1;
        }
        if self.0 == "truncated" {
            answer[2] |= 2;
        }
        let n = answer.len();
        let mut response = if dot {
            (n as u16).to_be_bytes().to_vec()
        } else {
            let headers = match self.0 {
                "close" => format!("Connection: keep-alive, Close\r\nContent-Length: {n}"),
                "chunked" | "hints" | "invalid-ext" | "bad-trailer" | "huge-trailer"
                | "bad-quote" | "trailer-cache" | "trailer-close" => {
                    "Transfer-Encoding: chunked".to_string()
                }
                "control" => format!("X: 1\r2\r\nContent-Length: {n}"),
                "bad-token" => format!("x name: 1\r\nContent-Length: {n}"),
                "origin" => format!("Foo_Bar: 1\r\nContent-Length: {n}"),
                "one-second" => format!("Cache-Control: max-age=1\r\nContent-Length: {n}"),
                "stale" => format!("Age: 61\r\nContent-Length: {n}"),
                "max-age" => {
                    format!("Age: 10\r\nCache-Control: private, max-age=10\r\nContent-Length: {n}")
                }
                "max-quoted" => {
                    format!("Age: 10\r\nCache-Control: MAX-AGE=\"5\"\r\nContent-Length: {n}")
                }
                "uncacheable" => format!("Cache-Control: no-store\r\nContent-Length: {n}"),
                "duplicate" => format!("Content-Length: {n}\r\nContent-Length: {n}"),
                "ambiguous" => format!("Content-Length: {n}\r\nTransfer-Encoding: chunked"),
                "large" => "Content-Length: 65536".into(),
                "headers" => format!("X-Data: {}\r\nContent-Length: {n}", "A".repeat(17000)),
                _ => format!("Content-Length: {n}"),
            };
            let code = match self.0 {
                "redirect" => "302 Found",
                "origin" => "203 Non-Authoritative Information",
                "switch" => "101 Switching Protocols\r\n\r\nHTTP/1.1 200 OK",
                "range" => "206 Partial Content",
                "hints" => "100 Continue\r\n\r\nHTTP/1.1 103 Early Hints\r\nX_Trace: 42\r\n\r\nHTTP/1.1 200 OK",
                "bad-hint" => "103 Early Hints\r\nContent-Length: 0\r\n\r\nHTTP/1.1 200 OK",
                _ => "200 OK",
            };
            let mime = if self.0 == "html" {
                "text/html"
            } else {
                "application/dns-message"
            };
            format!("HTTP/1.1 {code}\r\nContent-Type: {mime}\r\n{headers}\r\n\r\n").into_bytes()
        };
        if matches!(
            self.0,
            "hints"
                | "invalid-ext"
                | "bad-trailer"
                | "huge-trailer"
                | "bad-quote"
                | "trailer-cache"
                | "trailer-close"
        ) {
            let ext = match self.0 {
                "invalid-ext" => ";=4",
                "bad-quote" => ";q=\"ends\\\"",
                _ => "; ext ; key = \"k;=\\\"\";id=xy",
            };
            response.extend(format!("{n:X}{ext}\r\n").as_bytes());
            response.extend(answer);
            response.extend(b"\r\n0;fin\r\n");
            match self.0 {
                "bad-trailer" => response.extend(b"Content-Length: 1\r\n"),
                "trailer-cache" => response.extend(b"cAche-Control: no-store\r\n"),
                "trailer-close" => response.extend(b"Connection: close\r\n"),
                "huge-trailer" => {
                    response.extend(format!("X: {}\r\n", "a".repeat(16300)).as_bytes())
                }
                _ => response.extend(b"Server-Timing: resolve;dur=12\r\nX_Trace: 1\r\n"),
            }
            response.extend(b"\r\n");
        } else if self.0 == "chunked" {
            response.extend(b"1\r\n");
            response.push(answer[0]);
            response.extend(format!("\r\n{:x}\r\n", n - 1).as_bytes());
            response.extend(&answer[1..]);
            response.extend(b"\r\n0\r\n\r\n");
        } else {
            response.extend(answer);
        }
        if self.0 == "short" {
            response.pop();
        }
        response
    }
}

const DOT: &str = "DOT,Resolver.test";
const DOH: &str = "DOH,Resolver.test,/dns-query";

fn policy(kind: &str, response: &'static str) -> Policy {
    Policy::compile_with_tls(
        &format!("DNS,127.0.0.1:9443,DUAL,{kind}\nMATCH,DIRECT"),
        Some(Arc::new(Fixture(response))),
    )
    .unwrap()
}

#[test]
fn secure_configuration_requires_provider_and_explicit_identity() {
    let s = "DNS,[::1]:853,A,DOT,resolver.test\nMATCH,DIRECT";
    assert!(Policy::compile(s).is_err());
    assert!(Policy::compile_with_tls(s, Some(Arc::new(Fixture("")))).is_ok());
    for id in ["127.0.0.1", "::1", "2001:db8::2"] {
        for option in [format!("DOT,{id}"), format!("DOH,{id},/dns-query")] {
            let cfg = format!("DNS,127.0.0.1:443,A,{option}\nMATCH,DIRECT");
            assert!(
                Policy::compile_with_tls(&cfg, Some(Arc::new(Fixture("")))).is_ok(),
                "{cfg}"
            );
        }
    }
    for kind in [
        "DOT",
        "DOT,127.1",
        "DOT,127.0.0.1.",
        "DOT,::g",
        "DOT,[::1]",
        "DOT,bad_host.test",
        "DOH,resolver.test",
        "DOH,resolver.test,//x",
        "DOH,resolver.test,/x y",
        "DOH,resolver.test,/x#invalid",
        "DOH,resolver.test,/\rHost:x",
        "DOT,resolver.test,/path",
        "foo",
    ] {
        let s = format!("DNS,127.0.0.1:443,A,{kind}\nMATCH,DIRECT");
        assert!(
            Policy::compile_with_tls(&s, Some(Arc::new(Fixture("")))).is_err(),
            "{s}"
        );
    }
}

#[test]
fn encrypted_families_share_the_cache() {
    for (kind, reply) in [(DOT, ""), (DOH, ""), (DOH, "chunked")] {
        let p = policy(kind, reply);
        let resolver = p.resolver().unwrap();
        for _ in 0..2 {
            let answer = resolver.resolve("item.test").unwrap();
            assert_eq!(
                &*answer,
                &[
                    std::net::IpAddr::V4(Ipv4Addr::LOCALHOST),
                    Ipv6Addr::LOCALHOST.into()
                ]
            );
        }
        let s = resolver.stats();
        assert_eq!(
            (s.doh_queries, s.dot_queries, s.hits, s.entries),
            if kind == DOT {
                (0, 2, 1, 1)
            } else {
                (2, 0, 1, 1)
            }
        );
    }
}

#[test]
fn dual_dot_uses_one_write_and_matches_both_reply_orders() {
    for mode in ["", "in-order", "servfail6"] {
        let p = policy(DOT, mode);
        let r = p.resolver().unwrap();
        for name in ["alpha.test", "beta.test"] {
            let ips = r.resolve(name).unwrap();
            assert_eq!(ips[0], Ipv4Addr::LOCALHOST);
            if mode == "servfail6" {
                assert_eq!(ips.len(), 1);
            } else {
                assert_eq!(ips[1], Ipv6Addr::LOCALHOST);
            }
        }
        let s = r.stats();
        assert_eq!(
            (
                s.dot_queries,
                s.dot_pipelined,
                s.tls_opened,
                s.tls_reused,
                s.tls_idle
            ),
            (4, 2, 1, 1, 1)
        );
        assert_eq!(s.entries, if mode == "servfail6" { 0 } else { 2 });
    }
}

#[test]
fn dns_failure_never_uses_cleartext_or_caches_an_error() {
    for (kind, failures) in [
        (
            DOT,
            &[
                "short",
                "truncated",
                "mismatch",
                "error",
                "duplicate-id",
                "wrong-kind",
                "missing",
                "extra",
            ][..],
        ),
        (
            DOH,
            &[
                "short",
                "truncated",
                "mismatch",
                "error",
                "headers",
                "redirect",
                "bad-trailer",
                "trailer-cache",
                "trailer-close",
                "huge-trailer",
                "bad-quote",
                "invalid-ext",
                "bad-token",
                "bad-hint",
                "switch",
                "control",
                "range",
                "html",
                "ambiguous",
                "large",
                "duplicate",
            ][..],
        ),
    ] {
        for reason in failures {
            let p = policy(kind, reason);
            let r = p.resolver().unwrap();
            assert!(r.resolve("item.test").is_err(), "{reason}");
            let s = r.stats();
            assert_eq!(
                (
                    s.errors,
                    s.entries,
                    s.udp_queries,
                    s.tcp_queries,
                    s.in_flight
                ),
                (1, 0, 0, 0, 0)
            );
        }
    }
}

#[test]
fn doh_age_and_no_store_prevent_stale_hits() {
    for reply in ["stale", "uncacheable", "max-age", "max-quoted"] {
        let p = policy(DOH, reply);
        let r = p.resolver().unwrap();
        r.resolve("item.test").unwrap();
        r.resolve("item.test").unwrap();
        assert_eq!(r.stats().doh_queries, 4);
    }
}

#[test]
fn sequential_unrelated_queries_reuse_authenticated_streams() {
    for kind in [DOT, DOH] {
        let cfg = format!("DNS,127.0.0.1:9443,A,{kind}\nMATCH,DIRECT");
        for (mode, expected) in [
            ("", (1, 3, 0)),
            ("stale-peer", (4, 0, 3)),
            ("aborted-idle", (4, 0, 3)),
            ("bad-on-reuse", (1, 1, 0)),
            ("close", if kind == DOH { (4, 0, 0) } else { (1, 3, 0) }),
        ] {
            let p = Policy::compile_with_tls(&cfg, Some(Arc::new(Fixture(mode)))).unwrap();
            let r = p.resolver().unwrap();
            for i in 0..4 {
                let result = r.resolve(&format!("host{i}.test"));
                if mode == "bad-on-reuse" && i == 1 {
                    assert_eq!(result.unwrap_err().kind(), ErrorKind::InvalidData);
                    assert_eq!(r.stats().tls_idle, 0);
                    break;
                }
                assert!(result.is_ok());
            }
            let s = r.stats();
            assert_eq!((s.tls_opened, s.tls_reused, s.tls_reconnected), expected);
        }
    }
}

struct Burst {
    live: std::sync::atomic::AtomicUsize,
    peak: std::sync::atomic::AtomicUsize,
}

impl DnsTls for Burst {
    fn request(
        &self,
        endpoint: SocketAddr,
        host: &str,
        request: &[u8],
        deadline: Instant,
    ) -> io::Result<Box<dyn TlsStream>> {
        use std::sync::atomic::Ordering::SeqCst;
        let live = self.live.fetch_add(1, SeqCst) + 1;
        self.peak.fetch_max(live, SeqCst);
        // Model a non-local handshake; the response still checks all framing.
        std::thread::sleep(std::time::Duration::from_millis(40));
        self.live.fetch_sub(1, SeqCst);
        Fixture("combined").request(endpoint, host, request, deadline)
    }
}

#[test]
fn unrelated_misses_share_a_bounded_handshake_budget() {
    const N: usize = 32;
    for mode in [DOT, DOH] {
        let provider = Arc::new(Burst {
            live: 0.into(),
            peak: 0.into(),
        });
        let p = Policy::compile_with_tls(
            &format!("DNS,127.0.0.1:9443,A,{mode}\nMATCH,DIRECT"),
            Some(provider.clone()),
        )
        .unwrap();
        let r = p.resolver().unwrap();
        let start = std::sync::Barrier::new(N);
        std::thread::scope(|s| {
            for i in 0..N {
                let start = &start;
                s.spawn(move || {
                    start.wait();
                    assert_eq!(
                        r.resolve(&format!("burst{i}.test")).unwrap().as_ref(),
                        &[Ipv4Addr::LOCALHOST]
                    );
                });
            }
        });
        let peak = provider.peak.load(std::sync::atomic::Ordering::SeqCst);
        let stats = r.stats();
        println!(
            "TLS_BURST mode={mode} queries={N} peak={peak} opened={} reused={} pipelined={} idle={}",
            stats.tls_opened, stats.tls_reused, stats.dot_pipelined + stats.doh_pipelined, stats.tls_idle
        );
        assert_eq!(
            stats.tls_opened + stats.tls_reused + stats.dot_pipelined + stats.doh_pipelined,
            N as u64
        );
        assert_eq!((stats.errors, stats.in_flight), (0, 0));
        assert!(peak <= 4 && stats.tls_peak <= 4);
        assert_eq!(stats.tls_active, 0);
        assert!(stats.tls_idle <= 4);
    }
}

#[test]
fn identical_split_dns_routes_reuse_the_authenticated_endpoint() {
    let cfg=format!("DNS,127.0.0.1:9443,DUAL,{DOT}\nDNS-POLICY,+.first.test,127.0.0.1:9443,DUAL,{DOT}\nDNS-POLICY,*.second.test,127.0.0.1:9443,DUAL,{DOT}\nDNS-POLICY,other.test,127.0.0.1:9443,A,{DOH}\nMATCH,REJECT");
    let p = Policy::compile_with_tls(&cfg, Some(Arc::new(Fixture("")))).unwrap();
    let r = p.resolver().unwrap();
    for name in [
        "base.test",
        "first.test",
        "a.second.test",
        "b.first.test",
        "other.test",
    ] {
        r.resolve(name).unwrap();
    }
    let s = r.stats();
    assert_eq!(
        (
            s.dot_queries,
            s.dot_pipelined,
            s.doh_queries,
            s.tls_opened,
            s.tls_reused,
            s.tls_idle
        ),
        (8, 4, 1, 2, 3, 2)
    );
}

#[test]
fn warm_dual_cost_includes_dns_decoding_and_cache_insertions() {
    for mode in [DOT, DOH] {
        let p = policy(mode, "");
        let r = p.resolver().unwrap();
        let mut times = Vec::new();
        for i in 0..512 {
            let name = format!("dual{i}.test");
            let start = Instant::now();
            let ips = r.resolve(&name).unwrap();
            times.push(start.elapsed().as_nanos());
            assert_eq!(ips.len(), 2);
        }
        times.sort_unstable();
        let s = r.stats();
        assert_eq!((s.entries, s.misses, s.hits, s.errors), (512, 512, 0, 0));
        assert_eq!(s.doh_queries + s.dot_queries, 1024);
        println!("TLS_DUAL fixture=in_memory protocol={mode} queries=1024 opened={} reused={} p50_ns={} p95_ns={}",s.tls_opened,s.tls_reused,times[255],times[486]);
    }
}

#[test]
fn dual_doh_reuses_a_persistent_peer_and_checks_each_response() {
    for mode in [
        "hints",
        "origin",
        "",
        "chunked",
        "close-between",
        "eof-between",
        "second-close",
        "reversed",
        "second-short",
        "second-extra",
        "second-wrong",
    ] {
        let p = policy(DOH, mode);
        let r = p.resolver().unwrap();
        assert_eq!(r.resolve("first.test").unwrap().len(), 2);
        let result = r.resolve("second.test");
        let s = r.stats();
        match mode {
            "reversed" | "second-short" | "second-extra" | "second-wrong" => {
                assert!(result.is_err(), "{mode}");
                assert_eq!(
                    (s.tls_opened, s.entries, s.tls_idle, s.errors),
                    (1, 1, 0, 1)
                );
            }
            "close-between" | "eof-between" => {
                assert_eq!(result.unwrap().len(), 2);
                assert_eq!(
                    (s.tls_opened, s.tls_reused, s.tls_idle, s.entries),
                    (2, 2, 1, 2)
                );
            }
            _ => {
                assert_eq!(result.unwrap().len(), 2);
                assert_eq!(
                    (s.tls_opened, s.tls_reused, s.tls_idle, s.entries),
                    (1, 2, usize::from(mode != "second-close"), 2)
                );
            }
        }
    }
}

#[test]
fn per_route_address_families_share_one_authenticated_connection() {
    for protocol in [DOT, DOH] {
        let cfg = format!(
            "DNS,127.0.0.1:9443,A,{protocol}\n\
            DNS-POLICY,+.v6.test,127.0.0.1:9443,AAAA,{protocol}\n\
            DNS-POLICY,dual.test,127.0.0.1:9443,DUAL,{protocol}\nMATCH,REJECT"
        );
        let p = Policy::compile_with_tls(&cfg, Some(Arc::new(Fixture("")))).unwrap();
        let r = p.resolver().unwrap();
        let v4 = std::net::IpAddr::V4(Ipv4Addr::LOCALHOST);
        let v6 = std::net::IpAddr::V6(Ipv6Addr::LOCALHOST);
        assert_eq!(&*r.resolve("a.test").unwrap(), &[v4]);
        assert_eq!(&*r.resolve("b.v6.test").unwrap(), &[v6]);
        assert_eq!(&*r.resolve("dual.test").unwrap(), &[v4, v6]);
        assert_eq!(&*r.resolve("v6.test").unwrap(), &[v6]);
        let s = r.stats();
        println!(
            "TLS_ROUTE protocol={protocol} open={} reused={} idle={}",
            s.tls_opened, s.tls_reused, s.tls_idle
        );
        assert_eq!((s.tls_opened, s.tls_reused, s.tls_idle), (1, 3, 1));
        assert_eq!(s.dot_queries + s.doh_queries, 5);
        assert_eq!(s.dot_pipelined + s.doh_pipelined, 1);
    }
}

#[test]
fn fresh_misses_do_not_keep_unrelated_expired_answers() {
    let p = policy(DOH, "one-second");
    let r = p.resolver().unwrap();
    for i in 0..32 {
        r.resolve(&format!("short-{i}.test")).unwrap();
    }
    assert_eq!(r.stats().entries, 32);
    std::thread::sleep(std::time::Duration::from_millis(1050));
    r.resolve("fresh.test").unwrap();
    let stats = r.stats();
    assert_eq!(
        (stats.entries, stats.misses, stats.evictions, stats.expired),
        (1, 33, 0, 32)
    );
}

#[test]
fn full_cache_churn_keeps_fresh_answers_and_one_stream() {
    let p = policy(DOT, "");
    let r = p.resolver().unwrap();
    let mut times = Vec::with_capacity(4096);
    for i in 0..4608 {
        let host = format!("churn-{i}.test");
        let start = Instant::now();
        let ips = r.resolve(&host).unwrap();
        if i >= 512 {
            times.push(start.elapsed().as_nanos());
        }
        assert_eq!(ips.len(), 2);
    }
    r.resolve("churn-4607.test").unwrap();
    times.sort_unstable();
    let s = r.stats();
    assert_eq!(
        (s.entries, s.misses, s.hits, s.evictions),
        (512, 4608, 1, 4096)
    );
    assert_eq!((s.tls_opened, s.tls_reused, s.tls_idle), (1, 4607, 1));
    println!(
        "TLS_CHURN names=4608 evictions={} full_p50_ns={} full_p95_ns={}",
        s.evictions, times[2047], times[3891]
    );
}

#[test]
fn rules_only_reload_preserves_matched_idle_tls_but_no_answers() {
    for mode in [DOT, DOH] {
        let initial = policy(mode, "");
        initial.resolver().unwrap().resolve("name.test").unwrap();
        let mut core = weave_core::Core::bind(0, initial, 8).unwrap();
        assert!(core.reload_rules("DNS,broken\nMATCH,REJECT").is_err());
        let s = core.dns_stats().unwrap();
        assert_eq!((s.tls_idle, s.entries), (1, 1));
        let changed = format!(
            "DNS,127.0.0.2:53,AAAA\nDNS-POLICY,+.test,127.0.0.1:9443,A,{mode}\nMATCH,REJECT"
        );
        core.reload_rules(&changed).unwrap();
        let s = core.dns_stats().unwrap();
        assert_eq!((s.tls_idle, s.entries, s.tls_opened), (1, 0, 0));
        // Full apply explicitly establishes a new trust and network context.
        core.apply_policy(policy(mode, ""));
        assert_eq!(core.dns_stats().unwrap().tls_idle, 0);
        core.stop().unwrap();

        for alternate in [
            format!("127.0.0.2:9443,A,{mode}"),
            format!("127.0.0.1:8443,A,{mode}"),
            format!("127.0.0.1:9443,A,{}", mode.replace("Resolver", "Other")),
            "127.0.0.1:9443,A,DOH,resolver.test,/other".to_string(),
            format!("127.0.0.1:9443,A,{}", if mode == DOT { DOH } else { DOT }),
            "127.0.0.1:9443,A".to_string(),
        ] {
            let p = policy(mode, "");
            p.resolver().unwrap().resolve("test.test").unwrap();
            let mut tun = weave_core::Tun::new(p, 1500, 4).unwrap();
            tun.reload_rules(&changed).unwrap();
            let s = tun.dns_stats().unwrap();
            assert_eq!((s.entries, s.tls_idle), (0, 1));
            tun.reload_rules(&format!("DNS,{alternate}\nMATCH,REJECT"))
                .unwrap();
            assert_eq!(tun.dns_stats().unwrap().tls_idle, 0, "{alternate}");
        }
    }
}

#[test]
fn memory_pressure_frees_idle_tls_and_cache_without_interrupting_a_handshake() {
    struct Holding(std::sync::Barrier);
    impl DnsTls for Holding {
        fn request(
            &self,
            endpoint: SocketAddr,
            host: &str,
            data: &[u8],
            deadline: Instant,
        ) -> io::Result<Box<dyn TlsStream>> {
            if data.starts_with(b"POST ") {
                self.0.wait();
                self.0.wait();
            }
            Fixture("").request(endpoint, host, data, deadline)
        }
    }
    let fixture = Arc::new(Holding(std::sync::Barrier::new(2)));
    let cfg = format!("DNS,127.0.0.1:9443,A,{DOT}\nDNS-POLICY,hold.test,127.0.0.1:9443,A,{DOH}\nDNS-HOST,pin.test,::1\nMATCH,DIRECT");
    let p = Policy::compile_with_tls(&cfg, Some(fixture.clone())).unwrap();
    let r = p.resolver().unwrap();
    for i in 0..512 {
        r.resolve(&format!("name{i}.test")).unwrap();
    }
    let previous = r.stats();
    assert_eq!((previous.entries, previous.tls_idle), (512, 1));
    std::thread::scope(|s| {
        let query = s.spawn(|| r.resolve("hold.test").unwrap());
        fixture.0.wait();
        r.trim_memory();
        let during = r.stats();
        fixture.0.wait();
        assert_eq!(
            (
                during.entries,
                during.tls_idle,
                during.tls_active,
                during.in_flight
            ),
            (0, 0, 1, 1)
        );
        assert_eq!(query.join().unwrap().as_ref(), &[Ipv4Addr::LOCALHOST]);
    });
    assert_eq!(
        r.resolve("pin.test").unwrap().as_ref(),
        &[Ipv6Addr::LOCALHOST]
    );
    assert_eq!(
        r.resolve("name0.test").unwrap().as_ref(),
        &[Ipv4Addr::LOCALHOST]
    );
    let after = r.stats();
    assert_eq!(
        (
            after.tls_idle,
            after.tls_opened,
            after.entries,
            after.errors
        ),
        (2, 3, 2, 0)
    );
}

#[test]
fn queued_work_uses_dot_ids_or_ordered_doh_and_never_mixes_answers() {
    use std::net::IpAddr;
    use std::sync::Barrier;
    use std::time::Duration;

    struct Gate {
        mode: &'static str,
        open: Barrier,
        release: Barrier,
        connections: std::sync::atomic::AtomicUsize,
    }
    impl DnsTls for Gate {
        fn request(
            &self,
            endpoint: SocketAddr,
            host: &str,
            data: &[u8],
            deadline: Instant,
        ) -> io::Result<Box<dyn TlsStream>> {
            if self
                .connections
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed)
                < 4
            {
                self.open.wait();
                self.release.wait();
            } else {
                assert!(matches!(self.mode, "combined-close" | "combined-eof"));
                let (n, len) = Fixture::http_size(data);
                assert_eq!(data.len(), n + len);
                assert_eq!(
                    data[n + 13],
                    b'y',
                    "must only reopen for the first unanswered question"
                );
            }
            Fixture(self.mode).request(endpoint, host, data, deadline)
        }
    }
    for (protocol, mode) in [
        (DOT, "combined"),
        (DOT, "combined-duplicate"),
        (DOT, "combined-unknown"),
        (DOT, "combined-kind"),
        (DOT, "combined-short"),
        (DOT, "combined-extra"),
        (DOH, "combined"),
        (DOH, "combined-reversed"),
        (DOH, "combined-duplicate"),
        (DOH, "combined-short"),
        (DOH, "combined-extra"),
        (DOH, "combined-close"),
        (DOH, "combined-eof"),
    ] {
        let resumed = matches!(mode, "combined-close" | "combined-eof");
        let gate = Arc::new(Gate {
            mode,
            connections: 0.into(),
            open: Barrier::new(5),
            release: Barrier::new(5),
        });
        let cfg = format!("DNS,127.0.0.1:9443,A,{protocol}\nDNS-POLICY,y.test,127.0.0.1:9443,AAAA,{protocol}\nDNS-POLICY,z.test,127.0.0.1:9443,DUAL,{protocol}\nMATCH,DIRECT");
        let policy = Policy::compile_with_tls(&cfg, Some(gate.clone())).unwrap();
        let r = policy.resolver().unwrap();
        std::thread::scope(|s| {
            for id in 0..4 {
                s.spawn(move || {
                    r.resolve(&format!("first{id}.test")).unwrap();
                });
            }
            gate.open.wait();
            let until = Instant::now() + Duration::from_secs(1);
            let mut jobs = Vec::new();
            for (i, name) in ["x.test", "y.test", "z.test"].into_iter().enumerate() {
                jobs.push(s.spawn(move || r.resolve(name)));
                while r.stats().tls_waits <= i as u64 && Instant::now() < until {
                    std::thread::yield_now();
                }
            }
            let waits = r.stats().tls_waits;
            gate.release.wait();
            assert_eq!(waits, 3);
            let answers: Vec<_> = jobs.into_iter().map(|job| job.join().unwrap()).collect();
            if mode == "combined" || resumed {
                for (i, expected) in ["127.0.0.120", "::79", "127.0.0.122,::7a"]
                    .into_iter()
                    .enumerate()
                {
                    let ips: Vec<IpAddr> =
                        expected.split(',').map(|ip| ip.parse().unwrap()).collect();
                    assert_eq!(answers[i].as_deref().unwrap(), &ips);
                }
            } else {
                assert!(answers.iter().all(Result::is_err), "{mode}: {answers:?}");
            }
        });
        let stats = r.stats();
        assert_eq!(
            (
                stats.udp_queries,
                stats.tcp_queries,
                stats.in_flight,
                stats.tls_active
            ),
            (0, 0, 0, 0)
        );
        if resumed {
            assert_eq!(
                (
                    stats.tls_opened,
                    stats.tls_reused,
                    stats.tls_reconnected,
                    stats.doh_pipelined
                ),
                (5, 3, 1, 0)
            );
            assert_eq!((stats.entries, stats.tls_idle), (7, 4));
            continue;
        }
        assert_eq!(
            (stats.tls_opened, stats.tls_reused),
            (4, 1),
            "{protocol} {mode}"
        );
        if mode == "combined" {
            assert_eq!(
                (
                    stats.dot_queries + stats.doh_queries,
                    stats.dot_pipelined + stats.doh_pipelined,
                    stats.entries,
                    stats.tls_idle
                ),
                (8, 3, 7, 4)
            );
        } else {
            assert_eq!((stats.errors, stats.entries, stats.tls_idle), (3, 4, 3));
        }
    }
}

fn tun_question(id: u8) -> Vec<u8> {
    let mut bytes = vec![
        0x45, 0, 0, 52, 0, 0, 64, 0, 64, 17, 0, 0, 10, 0, 0, 1, 198, 18, 0, 2,
    ];
    let sum = bytes
        .chunks_exact(2)
        .map(|p| u32::from(u16::from_be_bytes([p[0], p[1]])))
        .sum::<u32>();
    bytes[10..12].copy_from_slice(&(!(((sum & 65535) + (sum >> 16)) as u16)).to_be_bytes());
    bytes.extend([0x44, id, 0, 53, 0, 32, 0, 0]);
    let kind = if id == b'y' { 28 } else { 1 };
    bytes.extend([
        0, id, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, id, 4, b't', b'e', b's', b't', 0, 0, kind, 0, 1,
    ]);
    bytes
}

struct Held {
    mode: &'static str,
    opened: mpsc::Sender<()>,
    released: Mutex<bool>,
    ready: Condvar,
}
impl DnsTls for Held {
    fn request(
        &self,
        endpoint: SocketAddr,
        host: &str,
        request: &[u8],
        deadline: Instant,
    ) -> io::Result<Box<dyn TlsStream>> {
        self.opened.send(()).unwrap();
        let (released, _) = self
            .ready
            .wait_timeout_while(self.released.lock().unwrap(), Duration::from_secs(2), |v| {
                !*v
            })
            .unwrap();
        assert!(*released);
        Fixture(self.mode).request(endpoint, host, request, deadline)
    }
}

#[test]
fn rules_reload_keeps_busy_encrypted_connections_but_retires_their_answers() {
    for protocol in [DOT, DOH] {
        let (opened, started) = mpsc::channel();
        let provider = Arc::new(Held {
            mode: "combined",
            opened,
            released: Mutex::new(false),
            ready: Condvar::new(),
        });
        let cfg = format!("DNS,127.0.0.1:9443,A,{protocol}\nDNS-MODE,redir-host\nMATCH,REJECT");
        let policy = Policy::compile_with_tls(&cfg, Some(provider.clone())).unwrap();
        let mut tun = weave_core::Tun::new(policy, 1500, 16).unwrap();
        for &id in b"abcd" {
            tun.input(&tun_question(id), |_| panic!()).unwrap();
            started.recv_timeout(Duration::from_secs(1)).unwrap();
        }
        tun.reload_rules(&cfg).unwrap();
        tun.reload_rules(&format!("{cfg}\n# routing update"))
            .unwrap();
        let during = tun.dns_stats().unwrap();
        tun.input(&tun_question(b'x'), |_| panic!()).unwrap();
        *provider.released.lock().unwrap() = true;
        provider.ready.notify_all();
        let mut seen = Vec::new();
        let limit = Instant::now() + Duration::from_secs(2);
        while seen.len() < 5 {
            assert!(Instant::now() < limit, "{seen:?}");
            tun.poll(Duration::from_millis(20), |frame| {
                seen.push((frame[29], frame[31] & 15, frame[35]));
            })
            .unwrap();
        }
        seen.sort_unstable();
        assert_eq!(
            seen,
            [
                (b'a', 2, 0),
                (b'b', 2, 0),
                (b'c', 2, 0),
                (b'd', 2, 0),
                (b'x', 0, 1)
            ]
        );
        let s = tun.dns_stats().unwrap();
        assert_eq!(
            (s.tls_opened, s.tls_reused, s.tls_idle, s.entries),
            (0, 1, 4, 1)
        );
        assert_eq!((during.tls_active, during.entries), (4, 0));
        assert!(started.try_recv().is_err());
        tun.trim_memory();
        assert_eq!(tun.dns_stats().unwrap().tls_idle, 0);
    }
}

#[test]
fn tun_workers_pack_distinct_misses_without_crossing_a_split_route() {
    for (protocol, other) in [(DOT, DOH), (DOH, DOT)] {
        for mode in ["combined", "combined-duplicate"] {
            let (opened, started) = mpsc::channel();
            let provider = Arc::new(Held {
                mode,
                opened,
                released: Mutex::new(false),
                ready: Condvar::new(),
            });
            let cfg=format!("DNS,127.0.0.1:9443,A,{protocol}\nDNS-MODE,redir-host\nDNS-POLICY,y.test,127.0.0.1:9443,AAAA,{protocol}\nDNS-POLICY,z.test,127.0.0.1:9443,DUAL,{protocol}\nDNS-POLICY,w.test,127.0.0.1:9443,A,{other}\nMATCH,REJECT");
            let policy = Policy::compile_with_tls(&cfg, Some(provider.clone())).unwrap();
            let mut tun = weave_core::Tun::new(policy, 1500, 16).unwrap();
            for &id in b"abcd" {
                tun.input(&tun_question(id), |_| panic!()).unwrap();
                started.recv_timeout(Duration::from_secs(1)).unwrap();
            }
            for &id in b"xtyzw" {
                let mut q = tun_question(id);
                if id == b't' {
                    q[41] = b'x';
                    q[49] = 16;
                }
                tun.input(&q, |_| panic!()).unwrap();
            }
            *provider.released.lock().unwrap() = true;
            provider.ready.notify_all();
            let limit = Instant::now() + Duration::from_secs(2);
            let mut seen = std::collections::HashSet::new();
            while seen.len() < 9 {
                assert!(Instant::now() < limit, "{:?}", tun.dns_stats().unwrap());
                tun.poll(Duration::from_millis(25), |frame| {
                    let id = frame[29];
                    assert!(seen.insert(id));
                    let host = if id == b't' { b'x' } else { id };
                    assert_eq!(frame[41], host);
                    let grouped = b"xtyz".contains(&id);
                    if grouped && mode != "combined" {
                        assert_eq!(frame[31] & 15, 2);
                        assert_eq!(frame[35], 0);
                    } else {
                        assert_eq!(frame[31] & 15, 0);
                        assert_eq!(frame[35], 1);
                        if id == b't' {
                            assert_eq!((frame[49], frame[55]), (16, 16));
                            assert!(frame.ends_with(&[1, b'x']));
                        }
                        assert_eq!(*frame.last().unwrap(), if grouped { host } else { 1 });
                    }
                })
                .unwrap();
            }
            let s = tun.dns_stats().unwrap();
            assert_eq!(
                (s.tls_opened, s.tls_reused, s.tls_active, s.in_flight),
                (5, 1, 0, 0)
            );
            assert_eq!(
                (s.udp_queries, s.tcp_queries, s.dot_queries + s.doh_queries),
                (0, 0, 10)
            );
            if mode == "combined" {
                assert_eq!(
                    (s.entries, s.errors, s.dot_pipelined + s.doh_pipelined),
                    (9, 0, 4)
                );
            } else {
                assert_eq!((s.entries, s.errors, s.tls_idle), (5, 4, 4));
            }
        }
    }
}

#[test]
fn silent_tun_and_mixed_listener_release_idle_tls_without_flushing_answers() {
    use std::time::Duration;
    let cfg = format!("DNS,127.0.0.1:9443,A,{DOT}\nDNS-MODE,redir-host\nDNS-POLICY,b.test,127.0.0.1:9443,A,{DOH}\nMATCH,REJECT");
    let p = Policy::compile_with_tls(&cfg, Some(Arc::new(Fixture("")))).unwrap();
    let mut tun = weave_core::Tun::new(p, 1500, 4).unwrap();
    let mut count = 0;
    let mut ask = |tun: &mut weave_core::Tun, id| {
        let mut answered = false;
        tun.input(&tun_question(id), |_| panic!()).unwrap();
        let end = Instant::now() + Duration::from_secs(2);
        while !answered {
            assert!(Instant::now() < end);
            tun.poll(Duration::from_millis(20), |frame| {
                assert_eq!((frame[29], frame[35]), (id, 1));
                answered = true;
                count += 1;
            })
            .unwrap();
        }
    };
    ask(&mut tun, b'a');
    ask(&mut tun, b'b');
    let initial = tun.dns_stats().unwrap();
    assert_eq!((initial.tls_idle, initial.entries), (2, 2));
    use std::io::Write;
    use std::net::{TcpListener, TcpStream};
    let mixed = Policy::compile_with_tls(
        &cfg.replace("MATCH,REJECT", "MATCH,DIRECT"),
        Some(Arc::new(Fixture(""))),
    )
    .unwrap();
    let core = weave_core::Core::bind(0, mixed, 4).unwrap();
    let echo = TcpListener::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    let port = echo.local_addr().unwrap().port();
    for name in ["a.test", "b.test"] {
        let mut socket = TcpStream::connect(core.addr()).unwrap();
        socket
            .set_read_timeout(Some(Duration::from_secs(3)))
            .unwrap();
        write!(socket, "CONNECT {name}:{port} HTTP/1.1\r\n\r\n").unwrap();
        let mut status = [0; 12];
        socket.read_exact(&mut status).unwrap();
        assert_eq!(&status, b"HTTP/1.1 200");
        drop(echo.accept().unwrap());
    }
    assert_eq!(core.dns_stats().unwrap().tls_idle, 2);
    std::thread::sleep(Duration::from_secs(16));
    let after = core.dns_stats().unwrap();
    assert_eq!((after.tls_idle, after.entries), (0, 2));
    core.stop().unwrap();
    let after = tun.dns_stats().unwrap();
    assert_eq!((after.tls_idle, after.entries), (0, 2));
    ask(&mut tun, b'c');
    assert_eq!(count, 3);
    assert_eq!(tun.dns_stats().unwrap().tls_opened, 3);
}

#[test]
fn encrypted_urls_bootstrap_only_the_service_name_and_share_idle_streams() {
    use std::net::UdpSocket;
    use std::time::Duration;
    let server = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    server
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    let upstream = server.local_addr().unwrap();
    let text = format!(
        "DNS-BOOTSTRAP,{upstream},A\n\
         DNS,https://Resolver.Test:9443/dns-query,A\n\
         DNS-POLICY,alias.test,https://resolver.test:9443/dns-query,AAAA\n\
         DNS-POLICY,+.dot.test,tls://resolver.test:9443,A\n\
         MATCH,REJECT"
    );
    let initial = Policy::compile_with_tls(&text, Some(Arc::new(Fixture("")))).unwrap();
    let resolver = initial.resolver().unwrap();
    let answer = server.try_clone().unwrap();
    let worker = std::thread::spawn(move || {
        let mut q = [0; 512];
        let (size, source) = answer.recv_from(&mut q).unwrap();
        assert_eq!(&q[12..size], b"\x08resolver\x04test\0\0\x01\0\x01");
        let mut reply = q[..size].to_vec();
        reply[2..4].copy_from_slice(&[0x81, 0x80]);
        reply[7] = 1;
        reply.extend([192, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 127, 0, 0, 1]);
        answer.send_to(&reply, source).unwrap();
    });
    for name in [
        "content.test",
        "alias.test",
        "first.dot.test",
        "second.dot.test",
    ] {
        let ips = resolver.resolve(name).unwrap();
        assert_eq!(ips[0].is_ipv6(), name == "alias.test");
    }
    worker.join().unwrap();
    let stats = resolver.stats();
    assert_eq!(
        (
            stats.tls_opened,
            stats.tls_reused,
            stats.tls_idle,
            stats.entries
        ),
        (2, 2, 2, 4)
    );
    assert_eq!(stats.udp_queries, 0);
    let b = resolver.bootstrap_stats().unwrap();
    assert_eq!((b.udp_queries, b.hits, b.entries), (1, 1, 1));
    server.set_nonblocking(true).unwrap();
    assert_eq!(
        server.recv(&mut [0; 512]).unwrap_err().kind(),
        ErrorKind::WouldBlock
    );
    let mut core = weave_core::Core::bind(0, initial, 8).unwrap();
    core.reload_rules(&text).unwrap();
    assert_eq!(core.dns_stats().unwrap().tls_idle, 2);
    let other = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    let changed = text.replace(
        &upstream.to_string(),
        &other.local_addr().unwrap().to_string(),
    );
    core.reload_rules(&changed).unwrap();
    assert_eq!(core.dns_stats().unwrap().tls_idle, 0);
    core.stop().unwrap();
}

#[test]
fn url_identity_and_bootstrap_are_explicit() {
    let compile = |text: &str| {
        Policy::compile_with_tls(
            &format!("{text}\nMATCH,REJECT"),
            Some(Arc::new(Fixture(""))),
        )
    };
    for text in [
        "DNS,https://1.1.1.1/dns-query,DUAL",
        "DNS,tls://[2001:db8::1],A",
        "DNS,https://[::1]:8443/dns-query?profile=1,AAAA",
        "DNS-BOOTSTRAP,tls://127.0.0.1:8853,A\nDNS,tls://resolver.test,A",
        "DNS-BOOTSTRAP,127.0.0.1:5353,A,TCP\nDNS,https://dns.google/dns-query,DUAL",
    ] {
        assert!(compile(text).is_ok(), "{text}");
        assert!(Policy::compile(&format!("{text}\nMATCH,REJECT")).is_err());
    }
    for text in [
        "DNS,https://resolver.test/dns-query,A",
        "DNS-BOOTSTRAP,tls://resolver.test,A\nDNS,tls://resolver.test,A",
        "DNS-BOOTSTRAP,127.0.0.1:53,A",
        "DNS-BOOTSTRAP,127.0.0.1:53,A\nDNS-BOOTSTRAP,127.0.0.2:53,A\nDNS,tls://resolver.test,A",
        "DNS-BOOTSTRAP,127.0.0.1:53,A\nDNS,https://user@resolver.test/dns-query,A",
        "DNS,https://1.1.1.1:0/dns-query,A",
        "DNS,tls://[::1]:65536,A",
        "DNS,tls://::1,A",
        "DNS,tls://[1.1.1.1],A",
        "DNS,https://1.1.1.1:+443,A",
        "DNS,https://1.1.1.1:443:443/dns-query,A",
        "DNS-BOOTSTRAP,1.1.1.1,A\nDNS,tls://bad_name.test,A",
        "DNS,udp://1.1.1.1:53/dns-query,A",
        "DNS-BOOTSTRAP,127.0.0.1:53,A\nDNS,udp://resolver.test,A",
        "DNS,https://1.1.1.1/#x,A",
        "DNS,https://1.1.1.1//other,A",
        "DNS,tls://1.1.1.1/dns-query,A",
        "DNS,tls://0.0.0.0,A",
        "DNS,https://[ff02::1]/dns-query,A",
        "DNS,https://1.1.1.1/dns-query,A,UDP",
    ] {
        assert!(compile(text).is_err(), "{text}");
    }
}

#[test]
fn failed_bootstrap_never_resolves_client_names_in_plaintext() {
    use std::net::UdpSocket;
    use std::time::Duration;
    let server = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0)).unwrap();
    server
        .set_read_timeout(Some(Duration::from_secs(2)))
        .unwrap();
    let config = format!(
        "DNS-BOOTSTRAP,udp://{},A\nDNS,tls://resolver.test:9443,A\nMATCH,REJECT",
        server.local_addr().unwrap()
    );
    let policy = Policy::compile_with_tls(&config, Some(Arc::new(Fixture("")))).unwrap();
    let resolver = policy.resolver().unwrap();
    std::thread::scope(|scope| {
        let reply = scope.spawn(|| {
            let mut q = [0; 512];
            let (size, source) = server.recv_from(&mut q).unwrap();
            assert_eq!(&q[12..size], b"\x08resolver\x04test\0\0\x01\0\x01");
            q[2..4].copy_from_slice(&[0x81, 0x80]);
            q[7] = 1;
            q[size..size + 16]
                .copy_from_slice(&[192, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 0, 0, 0, 0]);
            server.send_to(&q[..size + 16], source).unwrap();
        });
        assert_eq!(
            resolver.resolve("content.test").unwrap_err().kind(),
            ErrorKind::NotFound
        );
        reply.join().unwrap();
    });
    let s = resolver.stats();
    assert_eq!(
        (s.entries, s.tls_opened, s.errors, s.tls_active),
        (0, 0, 1, 0)
    );
    server.set_nonblocking(true).unwrap();
    assert_eq!(
        server.recv(&mut [0; 512]).unwrap_err().kind(),
        ErrorKind::WouldBlock
    );
}

#[test]
fn selection_keeps_in_flight_tun_dns_and_its_cached_answer() {
    for protocol in [DOT, DOH] {
        let (opened, started) = mpsc::channel();
        let provider = Arc::new(Held {
            mode: "combined",
            opened,
            released: Mutex::new(false),
            ready: Condvar::new(),
        });
        let cfg = format!("DNS,127.0.0.1:9443,A,{protocol}\nDNS-MODE,redir-host\nSELECT,出口,DIRECT,REJECT\nMATCH,出口");
        let policy = Policy::compile_with_tls(&cfg, Some(provider.clone())).unwrap();
        let mut tun = weave_core::Tun::new(policy, 1500, 16).unwrap();
        let packet = tun_question(b'a');
        tun.input(&packet, |_| panic!()).unwrap();
        started.recv_timeout(Duration::from_secs(1)).unwrap();
        assert!(tun.select("出口", "REJECT").unwrap());
        assert_eq!(tun.selected("出口").as_deref(), Some("REJECT"));
        *provider.released.lock().unwrap() = true;
        provider.ready.notify_all();
        let mut answers = Vec::new();
        let until = Instant::now() + Duration::from_secs(2);
        while answers.is_empty() {
            assert!(Instant::now() < until);
            tun.poll(Duration::from_millis(20), |frame| {
                answers.push((frame[29], frame[31] & 15, frame[35]))
            })
            .unwrap();
        }
        assert_eq!(answers, [(b'a', 0, 1)]);
        assert!(tun.select("出口", "DIRECT").unwrap());
        tun.input(&packet, |frame| {
            answers.push((frame[29], frame[31] & 15, frame[35]))
        })
        .unwrap();
        assert_eq!(answers, [(b'a', 0, 1); 2]);
        let s = tun.dns_stats().unwrap();
        assert_eq!((s.tls_opened, s.tls_idle, s.entries), (1, 1, 1));
        assert!(started.try_recv().is_err());
    }
}

#[test]
fn one_use_domains_do_not_displace_frequent_answers() {
    for protocol in [DOT, DOH] {
        let p = policy(protocol, "");
        let r = p.resolver().unwrap();
        let popular: Vec<_> = (0..64).map(|i| format!("popular{i}.test")).collect();
        for _ in 0..2 {
            for name in &popular {
                r.resolve(name).unwrap();
            }
        }
        let mut samples = Vec::with_capacity(1024);
        for wave in 0..16 {
            for i in 0..256 {
                r.resolve(&format!("once{wave}-{i}.test")).unwrap();
            }
            for name in &popular {
                let start = Instant::now();
                assert_eq!(r.resolve(name).unwrap().len(), 2);
                samples.push(start.elapsed().as_nanos());
            }
        }
        samples.sort_unstable();
        let s = r.stats();
        println!("DNS_SCAN {protocol} unique=4160 popular=64 hits={} misses={} entries={} opened={} reused={} p50_ns={} p95_ns={} p99_ns={}",s.hits,s.misses,s.entries,s.tls_opened,s.tls_reused,samples[511],samples[972],samples[1013]);
        assert_eq!(
            (s.hits, s.misses, s.entries, s.evictions),
            (1088, 4160, 512, 3648)
        );
        assert_eq!((s.tls_opened, s.errors), (1, 0));
    }
}

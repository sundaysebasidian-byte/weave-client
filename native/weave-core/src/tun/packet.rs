//! Layer 3 frames. No link header, packet information prefix or checksum offload.
use super::fragment::Fragment;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};

pub(super) const FIN: u8 = 1;
pub(super) const SYN: u8 = 2;
pub(super) const RST: u8 = 4;
pub(super) const PSH: u8 = 8;
pub(super) const ACK: u8 = 16;

#[derive(Debug, Copy, Clone, Eq, PartialEq, Hash)]
pub(super) struct Flow {
    pub client: SocketAddr,
    pub remote: SocketAddr,
}

pub(super) enum Transport<'a> {
    LocalGroup,
    LinkControl,
    Echo(&'a [u8]),
    Udp(&'a [u8]),
    Fragment(Fragment<'a>),
    Tcp(Segment<'a>),
}

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub(super) enum Sack<'a> {
    #[default]
    Off,
    Permitted,
    Blocks(&'a [u8]),
}

impl Sack<'_> {
    pub fn len(self) -> usize {
        match self {
            Self::Off => 0,
            Self::Permitted => 4,
            Self::Blocks(blocks) => 4 + blocks.len(),
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub(super) struct Segment<'a> {
    pub seq: u32,
    pub ack: u32,
    pub flags: u8,
    pub window: u16,
    pub mss: Option<u16>,
    pub sack: Sack<'a>,
    pub data: &'a [u8],
}

fn word(data: &[u8], pos: usize) -> u16 {
    u16::from_be_bytes([data[pos], data[pos + 1]])
}

fn fold(mut s: u32) -> u16 {
    s = (s & 65535) + (s >> 16);
    (s + (s >> 16)) as u16
}

fn sum(bytes: &[u8]) -> u32 {
    // RFC 1071 §2. Sum native words before swapping. Even the largest IP
    // packet needs at most 46 bits for the accumulator.
    let mut chunks = bytes.chunks_exact(4);
    let total: u64 = chunks
        .by_ref()
        .map(|b| u64::from(u32::from_ne_bytes(b.try_into().unwrap())))
        .sum();
    let words = ((total & 65535) + (total >> 16)) as u32;
    let mut tail = chunks.remainder().chunks_exact(2);
    let pair = tail.next().map_or(0, |b| u32::from(word(b, 0)));
    u32::from(fold(words).to_be()) + pair + u32::from(*tail.remainder().first().unwrap_or(&0)) * 256
}

fn check(bytes: &[u8], seed: u32) -> u16 {
    !fold(seed + sum(bytes))
}

fn pseudo(ip: &[u8], proto: u8, size: usize) -> u32 {
    let addresses = if ip[0] >> 4 == 4 {
        &ip[12..20]
    } else {
        &ip[8..40]
    };
    sum(addresses) + u32::from(proto) + size as u32
}

fn options(mut data: &[u8], flags: u8) -> Option<(Option<u16>, Sack<'_>)> {
    let mut sack = Sack::Off;
    let mut mss = None;
    while let Some(&kind) = data.first() {
        match kind {
            0 => break,
            1 => data = &data[1..],
            _ => {
                let n = *data.get(1)? as usize;
                if !(2..=data.len()).contains(&n) {
                    return None;
                }
                if kind == 2 {
                    if n != 4 || mss.is_some() || word(data, 2) == 0 {
                        return None;
                    }
                    mss = Some(word(data, 2));
                } else if kind == 4 && flags & SYN != 0 {
                    if n != 2 || sack != Sack::Off {
                        return None;
                    }
                    sack = Sack::Permitted;
                } else if kind == 5 && flags & (SYN | ACK) == ACK {
                    if !(10..=34).contains(&n) || (n - 2) % 8 != 0 || sack != Sack::Off {
                        return None;
                    }
                    sack = Sack::Blocks(&data[2..n]);
                }
                data = &data[n..];
            }
        }
    }
    Some((mss, sack))
}

pub(super) fn unicast(ip: IpAddr) -> bool {
    !ip.is_unspecified()
        && !ip.is_multicast()
        && match ip {
            IpAddr::V4(v) => !v.is_broadcast(),
            IpAddr::V6(v) => v.to_ipv4_mapped().is_none(),
        }
}

// Neighbor unreachability detection also uses unicast solicitations.
// Recognize the traffic locally without synthesizing advertisements.
fn neighbor(src: IpAddr, dst: IpAddr, data: &[u8]) -> bool {
    if data.len() < 24 || data[8] == 255 {
        return false;
    }
    if data[0] == 135 && src.is_unspecified() {
        let IpAddr::V6(dst) = dst else { return false };
        if u128::from(dst) >> 24 != 0xff02_0000_0000_0000_0000_0001_ff00_0000u128 >> 24 {
            return false;
        }
    } else if !unicast(src) || (data[0] == 136 && dst.is_multicast() && data[4] & 0x40 != 0) {
        return false;
    }
    let mut options = &data[24..];
    while !options.is_empty() {
        if options.len() < 2 || options[1] == 0 || (src.is_unspecified() && options[0] == 1) {
            return false;
        }
        let Some(rest) = options.get(usize::from(options[1]) * 8..) else {
            return false;
        };
        options = rest;
    }
    true
}

pub(super) fn parse(ip: &[u8]) -> Option<(Flow, Transport<'_>)> {
    let (src, dst, proto, data) = match ip.first()? >> 4 {
        4 if ip.len() >= 20 => {
            let h = usize::from(ip[0] & 15) * 4;
            if h < 20
                || ip.len() != usize::from(word(ip, 2))
                || ip[8] == 0
                || word(ip, 6) & 0x8000 != 0
                || check(ip.get(..h)?, 0) != 0
            {
                return None;
            }
            let addr = |n| IpAddr::V4(Ipv4Addr::new(ip[n], ip[n + 1], ip[n + 2], ip[n + 3]));
            if addr(16).is_multicast() && matches!(ip[9], 2 | 17) {
                return Some((
                    Flow {
                        client: SocketAddr::new(addr(12), 0),
                        remote: SocketAddr::new(addr(16), 0),
                    },
                    Transport::LocalGroup,
                ));
            }
            if ip[20..h].iter().any(|&b| b > 1) {
                return None;
            }
            let flags = word(ip, 6);
            if flags & 0x3fff != 0 {
                if flags & 0x4000 != 0 || ip[9] != 17 || h != 20 {
                    return None;
                }
                return fragment(
                    addr(12),
                    addr(16),
                    Fragment {
                        id: u32::from(word(ip, 4)),
                        offset: usize::from(flags & 0x1fff) * 8,
                        more: flags & 0x2000 != 0,
                        data: &ip[h..],
                    },
                );
            }
            (addr(12), addr(16), ip[9], &ip[h..])
        }
        6 if ip.len() >= 40 => {
            if ip.len() != usize::from(word(ip, 4)) + 40 || ip[7] == 0 {
                return None;
            }
            let addr = |n: usize| {
                IpAddr::V6(Ipv6Addr::from(
                    <[u8; 16]>::try_from(&ip[n..n + 16]).unwrap(),
                ))
            };
            if addr(24).is_multicast() && matches!(ip[6], 0 | 17) {
                return Some((
                    Flow {
                        client: SocketAddr::new(addr(8), 0),
                        remote: SocketAddr::new(addr(24), 0),
                    },
                    Transport::LocalGroup,
                ));
            }
            let (mut next, mut data) = (ip[6], &ip[40..]);
            // Only padding in hop-by-hop or destination headers is safe to skip.
            for expected in [0, 60] {
                if next != expected {
                    continue;
                }
                let size = (usize::from(*data.get(1)?) + 1) * 8;
                let mut pad = data.get(2..size)?;
                while let Some(&kind) = pad.first() {
                    pad = match kind {
                        0 => &pad[1..],
                        1 => pad.get(2 + usize::from(*pad.get(1)?)..)?,
                        _ => return None,
                    };
                }
                next = data[0];
                data = &data[size..];
            }
            if next == 44 {
                if data.len() < 8 || data[0] != 17 || ip[6] != 44 {
                    return None;
                }
                let flags = word(data, 2);
                if flags & 0xfff9 != 0 {
                    return fragment(
                        addr(8),
                        addr(24),
                        Fragment {
                            id: u32::from_be_bytes(data[4..8].try_into().unwrap()),
                            offset: usize::from(flags & 0xfff8),
                            more: flags & 1 != 0,
                            data: &data[8..],
                        },
                    );
                }
                // An atomic fragment is independent of any group with the same ID.
                next = data[0];
                data = &data[8..];
            }
            (addr(8), addr(24), next, data)
        }
        _ => return None,
    };
    if matches!(proto, 1 | 58) && data.len() >= 8 && data[1] == 0 {
        let flow = Flow {
            client: SocketAddr::new(src, 0),
            remote: SocketAddr::new(dst, 0),
        };
        if proto == 58 && src.is_ipv6() && check(data, pseudo(ip, 58, data.len())) == 0 {
            if ip[7] == 255 {
                let local = match data[0] {
                    133 => dst.is_multicast(),
                    134 => dst.is_multicast() && data.len() >= 16,
                    135 | 136 => neighbor(src, dst, data),
                    _ => false,
                };
                if local {
                    return Some((flow, Transport::LinkControl));
                }
            }
            if data[0] == 128 && unicast(src) && unicast(dst) {
                return Some((flow, Transport::Echo(data)));
            }
        } else if proto == 1
            && src.is_ipv4()
            && unicast(src)
            && unicast(dst)
            && data[0] == 8
            && check(data, 0) == 0
        {
            return Some((flow, Transport::Echo(data)));
        }
        return None;
    }
    if !unicast(src) || !unicast(dst) {
        return None;
    }
    if proto == 17 {
        let (flow, payload) = udp_packet(ip, src, dst, data)?;
        return Some((flow, Transport::Udp(payload)));
    }
    let flow = ports(src, dst, data)?;
    match proto {
        6 if data.len() >= 20 => {
            let h = usize::from(data[12] >> 4) * 4;
            let flags = data[13];
            if flags & SYN != 0 && flags & (RST | FIN) != 0
                || check(data, pseudo(ip, 6, data.len())) != 0
            {
                return None;
            }
            let (mss, sack) = options(data.get(20..h)?, flags)?;
            Some((
                flow,
                Transport::Tcp(Segment {
                    seq: u32::from_be_bytes(data[4..8].try_into().unwrap()),
                    ack: u32::from_be_bytes(data[8..12].try_into().unwrap()),
                    flags,
                    window: word(data, 14),
                    mss,
                    sack,
                    data: &data[h..],
                }),
            ))
        }
        _ => None,
    }
}

fn fragment(src: IpAddr, dst: IpAddr, piece: Fragment<'_>) -> Option<(Flow, Transport<'_>)> {
    if !unicast(src) || !unicast(dst) {
        return None;
    }
    Some((
        Flow {
            client: SocketAddr::new(src, 0),
            remote: SocketAddr::new(dst, 0),
        },
        Transport::Fragment(piece),
    ))
}

fn ports(src: IpAddr, dst: IpAddr, data: &[u8]) -> Option<Flow> {
    if data.len() < 8 || word(data, 0) == 0 || word(data, 2) == 0 {
        return None;
    }
    Some(Flow {
        client: SocketAddr::new(src, word(data, 0)),
        remote: SocketAddr::new(dst, word(data, 2)),
    })
}

pub(super) fn udp_packet<'a>(
    ip: &[u8],
    src: IpAddr,
    dst: IpAddr,
    data: &'a [u8],
) -> Option<(Flow, &'a [u8])> {
    let flow = ports(src, dst, data)?;
    if usize::from(word(data, 4)) != data.len()
        || if word(data, 6) == 0 {
            src.is_ipv6()
        } else {
            check(data, pseudo(ip, 17, data.len())) != 0
        }
    {
        return None;
    }
    Some((flow, &data[8..]))
}

impl Flow {
    pub fn ip_len(self) -> usize {
        if self.client.is_ipv4() {
            20
        } else {
            40
        }
    }

    fn header(self, out: &mut Vec<u8>, proto: u8, size: usize) {
        let total = self.ip_len() + size;
        out.clear();
        out.reserve(if proto == 17 {
            self.ip_len() + 8
        } else {
            total
        });
        match (self.remote.ip(), self.client.ip()) {
            (IpAddr::V4(source), IpAddr::V4(dest)) => {
                out.extend([0x45, 0]);
                out.extend((total as u16).to_be_bytes());
                out.extend([0, 0, 0x40, 0, 64, proto, 0, 0]);
                out.extend(source.octets());
                out.extend(dest.octets());
                let c = check(out, 0);
                out[10..12].copy_from_slice(&c.to_be_bytes());
            }
            (IpAddr::V6(source), IpAddr::V6(dest)) => {
                out.extend([0x60, 0, 0, 0]);
                out.extend((size as u16).to_be_bytes());
                out.extend([proto, 64]);
                out.extend(source.octets());
                out.extend(dest.octets());
            }
            _ => unreachable!(),
        }
        if matches!(proto, 1 | 58) {
            return;
        }
        out.extend(self.remote.port().to_be_bytes());
        out.extend(self.client.port().to_be_bytes());
    }

    pub fn echo(self, out: &mut Vec<u8>, data: &[u8]) {
        let (proto, kind) = if self.client.is_ipv4() {
            (1, 0)
        } else {
            (58, 129)
        };
        self.header(out, proto, data.len());
        out.extend([kind, 0, 0, 0]);
        out.extend_from_slice(&data[4..]);
        let h = self.ip_len();
        let seed = if proto == 1 {
            0
        } else {
            pseudo(out, 58, data.len())
        };
        let c = check(&out[h..], seed);
        out[h + 2..h + 4].copy_from_slice(&c.to_be_bytes());
    }

    pub fn udp(self, out: &mut Vec<u8>, data: &[u8]) {
        self.udp_header(out, data);
        out.extend_from_slice(data);
    }

    fn udp_header(self, out: &mut Vec<u8>, data: &[u8]) {
        let n = data.len() + 8;
        self.header(out, 17, n);
        out.extend((n as u16).to_be_bytes());
        out.extend([0, 0]);
        let h = self.ip_len();
        let c = check(&out[h..], pseudo(out, 17, n) + sum(data));
        out[h + 6..h + 8].copy_from_slice(&if c == 0 { 65535u16 } else { c }.to_be_bytes());
    }

    pub fn split_udp(
        self,
        frame: &mut Vec<u8>,
        data: &[u8],
        mtu: usize,
        id: u32,
        mut emit: impl FnMut(&[u8]),
    ) {
        self.udp_header(frame, data);
        let h = if self.client.is_ipv4() {
            frame[4..6].copy_from_slice(&(id as u16).to_be_bytes());
            20
        } else {
            frame[6] = 44;
            frame.splice(40..40, [17, 0, 0, 0, 0, 0, 0, 0]);
            frame[44..48].copy_from_slice(&id.to_be_bytes());
            48
        };
        let step = (mtu - h) & !7;
        let len = data.len() + 8;
        for offset in (0..len).step_by(step) {
            let end = (offset + step).min(len);
            let more = u16::from(end < len);
            let n = (end - offset) as u16;
            if h == 20 {
                frame[2..4].copy_from_slice(&(n + 20).to_be_bytes());
                frame[6..8].copy_from_slice(&((offset / 8) as u16 | (more << 13)).to_be_bytes());
                frame[10..12].fill(0);
                let c = check(&frame[..20], 0);
                frame[10..12].copy_from_slice(&c.to_be_bytes());
            } else {
                frame[4..6].copy_from_slice(&(n + 8).to_be_bytes());
                frame[42..44].copy_from_slice(&(offset as u16 | more).to_be_bytes());
            }
            frame.extend_from_slice(&data[offset.saturating_sub(8)..end - 8]);
            emit(frame);
            frame.truncate(h);
        }
    }

    pub fn tcp(self, out: &mut Vec<u8>, seg: Segment<'_>) {
        self.tcp_parts(out, seg, &[]);
    }

    pub fn tcp_parts(self, out: &mut Vec<u8>, seg: Segment<'_>, tail: &[u8]) {
        let header = 20 + 4 * usize::from(seg.mss.is_some()) + seg.sack.len();
        let n = header + seg.data.len() + tail.len();
        self.header(out, 6, n);
        out.extend(seg.seq.to_be_bytes());
        out.extend(seg.ack.to_be_bytes());
        out.extend([(header as u8) << 2, seg.flags]);
        out.extend(seg.window.to_be_bytes());
        out.extend([0; 4]);
        if let Some(mss) = seg.mss {
            out.extend([2, 4]);
            out.extend(mss.to_be_bytes());
        }
        match seg.sack {
            Sack::Off => (),
            Sack::Permitted => out.extend([4, 2, 1, 1]),
            Sack::Blocks(blocks) => {
                out.extend([1, 1, 5, 2 + blocks.len() as u8]);
                out.extend_from_slice(blocks);
            }
        }
        out.extend_from_slice(seg.data);
        if !tail.is_empty() {
            out.extend_from_slice(tail);
        }
        let h = self.ip_len();
        let c = check(&out[h..], pseudo(out, 6, n));
        out[h + 16..h + 18].copy_from_slice(&c.to_be_bytes());
    }

    pub fn reset(self, out: &mut Vec<u8>, peer: Segment<'_>) {
        let advance = peer.data.len() as u32
            + u32::from(peer.flags & SYN != 0)
            + u32::from(peer.flags & FIN != 0);
        let (seq, ack, flags) = if peer.flags & ACK == 0 {
            (0, peer.seq.wrapping_add(advance), RST | ACK)
        } else {
            (peer.ack, 0, RST)
        };
        self.tcp(
            out,
            Segment {
                seq,
                ack,
                flags,
                window: 0,
                mss: None,
                sack: Default::default(),
                data: &[],
            },
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn frame(s: &str) -> Vec<u8> {
        (0..s.len())
            .step_by(2)
            .map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap())
            .collect()
    }

    const INPUTS: [&str;4] = [
        "4500002c0000400040066eca0a000001c00002019c4001bbfffffffd00000000600235e8f8420000020405b4",
        "450000210000400040116eca0a000001c00002019c4001bb000d57fa7765617665",
        "600000000018064020010db800000000000000000000000220010db80000000000000000000000019c4001bbfffffffd00000000600235e868d00000020405b4",
        "60000000000d114020010db800000000000000000000000220010db80000000000000000000000019c4001bb000dc8877765617665",
    ];

    #[test]
    fn checksum_matches_network_word_reference_for_unaligned_odd_and_full_packets() {
        fn reference(data: &[u8], seed: u32) -> u16 {
            let mut sum = seed;
            for b in data.chunks(2) {
                sum += u32::from(b[0]) * 256 + u32::from(*b.get(1).unwrap_or(&0));
            }
            while sum > 65535 {
                sum = (sum & 65535) + (sum >> 16);
            }
            !(sum as u16)
        }
        let mut data = vec![255u8; 65539];
        for pass in 0..2 {
            if pass == 1 {
                for (i, b) in data.iter_mut().enumerate() {
                    *b = ((i * 47) ^ (i >> 8)) as u8;
                }
            }
            for n in (0..=1550).chain([4095, 4096, 8999, 9000, 65532, 65533, 65534, 65535]) {
                let offset = n % 4;
                let slice = &data[offset..offset + n];
                let seed = 0x12345 + n as u32;
                assert_eq!(check(slice, seed), reference(slice, seed), "length={n}");
            }
        }
    }

    #[test]
    fn independent_checksums_and_reset_wrap() {
        for input in INPUTS {
            let raw = frame(input);
            let (flow, packet) = parse(&raw).unwrap();
            assert_eq!((flow.client.port(), flow.remote.port()), (40000, 443));
            let reverse = Flow {
                client: flow.remote,
                remote: flow.client,
            };
            let mut buf = Vec::new();
            match packet {
                Transport::LocalGroup
                | Transport::LinkControl
                | Transport::Fragment(_)
                | Transport::Echo(_) => panic!(),
                Transport::Tcp(seg) => {
                    assert_eq!(seg.mss, Some(1460));
                    reverse.tcp(&mut buf, seg);
                    assert_eq!(raw, buf);
                    flow.reset(
                        &mut buf,
                        Segment {
                            data: b"test",
                            ..seg
                        },
                    );
                    let (key, Transport::Tcp(reset)) = parse(&buf).unwrap() else {
                        panic!()
                    };
                    assert_eq!(key, reverse);
                    assert_eq!((reset.flags, reset.ack), (RST | ACK, 2));
                }
                Transport::Udp(data) => {
                    assert_eq!(data, b"weave");
                    reverse.udp(&mut buf, data);
                    assert_eq!(raw, buf);
                }
            }
        }
    }

    #[test]
    fn reject_short_corrupt_invalid_fragment_or_unframed() {
        for input in INPUTS {
            let mut data = frame(input);
            for n in 0..data.len() {
                assert!(parse(&data[..n]).is_none());
            }
            *data.last_mut().unwrap() ^= 1;
            assert!(parse(&data).is_none());
            *data.last_mut().unwrap() ^= 1;
            if data[0] >> 4 == 4 {
                data[6] = 0x60; // DF and MF cannot both be set.
                data[10..12].fill(0);
                let c = check(&data[..20], 0);
                data[10..12].copy_from_slice(&c.to_be_bytes());
            } else {
                data[6] = 44;
            }
            assert!(parse(&data).is_none());
        }
    }

    #[test]
    fn router_solicitations_are_link_local() {
        let mut solicitation=frame("6000000000083afffe800000000000001374ce4e2c0726caff020000000000000000000000000002850048a300000000");
        assert!(matches!(
            parse(&solicitation),
            Some((_, Transport::LinkControl))
        ));
        solicitation[7] = 1;
        assert!(parse(&solicitation).is_none());
    }

    #[test]
    fn unicast_neighbor_probe_is_local_and_has_a_valid_target() {
        let mut ns=frame("6000000000183afffdfe0000000000000000000000000001fdfe00000000000000000000000000028700000000000000fdfe0000000000000000000000000002");
        let checksum = |ip: &mut [u8]| {
            ip[42..44].fill(0);
            let sum = check(&ip[40..], pseudo(ip, 58, ip.len() - 40));
            ip[42..44].copy_from_slice(&sum.to_be_bytes());
        };
        checksum(&mut ns);
        assert!(matches!(parse(&ns), Some((_, Transport::LinkControl))));
        ns[7] = 254;
        assert!(parse(&ns).is_none());
        ns[7] = 255;
        ns[48] = 255;
        checksum(&mut ns);
        assert!(parse(&ns).is_none());
        ns[48] = 0xfd;
        ns.extend([1, 0, 0, 0, 0, 0, 0, 0]);
        ns[5] += 8;
        checksum(&mut ns);
        assert!(parse(&ns).is_none());
        ns[65] = 1;
        checksum(&mut ns);
        assert!(matches!(parse(&ns), Some((_, Transport::LinkControl))));
        ns[5] = 8;
        ns.truncate(48);
        checksum(&mut ns);
        assert!(parse(&ns).is_none());
    }

    #[test]
    fn udp_zero_checksum_and_extension_headers() {
        let mut v4 = frame(INPUTS[1]);
        v4[26..28].fill(0);
        assert!(parse(&v4).is_some());
        let mut v6 = frame(INPUTS[3]);
        v6[6] = 60;
        v6[5] += 8;
        v6.splice(40..40, [17, 0, 1, 4, 0, 0, 0, 0]);
        assert!(parse(&v6).is_some());
        v6[54..56].fill(0);
        assert!(parse(&v6).is_none());
    }
}

#[test]
fn sack_options_are_aligned_and_checked_on_the_wire() {
    assert_eq!(options(&[1, 1, 4, 2], SYN), Some((None, Sack::Permitted)));
    assert!(options(&[4, 3, 0, 0], SYN).is_none());
    assert!(options(&[4, 2, 4, 2], SYN).is_none());
    for len in 2..=39 {
        let mut data = [0; 40];
        data[0] = 5;
        data[1] = len;
        assert_eq!(
            options(&data, ACK).is_some(),
            matches!(len, 10 | 18 | 26 | 34)
        );
    }
    let mut two = [0; 20];
    two[..2].copy_from_slice(&[5, 10]);
    two[10..12].copy_from_slice(&[5, 10]);
    assert!(options(&two, ACK).is_none());
}

//! Benchmark-only adapter process. The parent configures the isolated interface.
#![cfg(not(test))]

use std::io;
use weave_core::{Policy, Tun};

#[path = "tun_device/pump.rs"]
mod pump;

fn main() -> io::Result<()> {
    let args: Vec<_> = std::env::args().collect();
    let port: u16 = args[1].parse().unwrap();
    let cfg=format!("SOCKS5,lab,127.0.0.1:{port}\nIP-CIDR,192.0.2.7/32,lab,no-resolve\nIP-CIDR6,2001:db8:4::7/128,lab,no-resolve\nMATCH,REJECT");
    let mtu = args.get(3).map_or(1500, |v| v.parse().unwrap());
    let mut tun = Tun::new(Policy::compile(&cfg).unwrap(), mtu, 512)?;
    let batch = args.get(4).map(|count| (mtu, count.parse().unwrap()));
    pump::drive(&mut tun, &args[2], batch)?;
    let s = tun.stats();
    println!(
        "DEVICE_UDP sent={} received={} active={}",
        s.udp_sent, s.udp_received, s.active_udp
    );
    println!("DEVICE_STATS packets={} frames={} retransmits={} invalid={} failed={} overloaded={} udp_dropped={} payload_capacity={}",s.received,s.emitted,s.tcp_retransmits,s.invalid,s.failed,s.overloaded,s.udp_dropped,tun.tcp_buffer_bytes());
    assert_eq!((s.failed, s.overloaded, s.udp_dropped), (0, 0, 0));
    Ok(())
}

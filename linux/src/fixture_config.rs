//! Exact bounded codec for the existing isolated direct-loopback fixture.
//! This is deliberately NOT an arbitrary YAML parser or a general profile importer.
//! Only the canonical generated grammar is accepted; no external data is fetched.
const PREFIX: &str = "mixed-port: ";
const SUFFIX: &str = "allow-lan: false\nbind-address: 127.0.0.1\nmode: direct\nlog-level: error\nipv6: false\ntun:\n  enable: false\ndns:\n  enable: false\n";
pub const MAX_FIXTURE_BYTES: usize = 256;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct FixtureConfig { port: u16 }
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PreviewError { Size, Shape, Port }

impl FixtureConfig {
    /// The current isolated runtime chooses a nonzero local listener port.
    pub fn from_port(port: u16) -> Result<Self, PreviewError> {
        if port == 0 { return Err(PreviewError::Port); }
        Ok(Self { port })
    }
    pub fn port(self) -> u16 { self.port }
    pub fn encode(self) -> String { format!("{PREFIX}{}\n{SUFFIX}", self.port) }

    /// Match the exact fixture representation, not general YAML syntax.
    /// No unknown fields, aliases, anchors, tags, comments, duplicates, extra
    /// documents, arbitrary scalars or whitespace normalization are admitted.
    pub fn parse(bytes: &[u8]) -> Result<Self, PreviewError> {
        if bytes.len() > MAX_FIXTURE_BYTES { return Err(PreviewError::Size); }
        let source = std::str::from_utf8(bytes).map_err(|_| PreviewError::Shape)?;
        let rest = source.strip_prefix(PREFIX).ok_or(PreviewError::Shape)?;
        let (port, suffix) = rest.split_once('\n').ok_or(PreviewError::Shape)?;
        if suffix != SUFFIX { return Err(PreviewError::Shape); }
        if port.is_empty() || port.len() > 5 || !port.bytes().all(|b| b.is_ascii_digit()) {
            return Err(PreviewError::Port);
        }
        let result = Self::from_port(port.parse().map_err(|_| PreviewError::Port)?)?;
        if result.encode().as_bytes() != bytes { return Err(PreviewError::Shape); }
        Ok(result)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn canonical_round_trip_all_nonzero_ports() {
        for port in 1..=u16::MAX {
            let value=FixtureConfig::from_port(port).unwrap();
            let raw=value.encode();
            assert!(raw.len() <= MAX_FIXTURE_BYTES);
            assert_eq!(FixtureConfig::parse(raw.as_bytes()),Ok(value));
            assert_eq!(value.port(), port);
        }
    }
    #[test]
    fn refuses_unknown_or_noncanonical_shape() {
        let good=FixtureConfig::from_port(19990).unwrap().encode();
        let cases=[
            good.replace("allow-lan: false","allow-lan: true"),
            good.replace("127.0.0.1","0.0.0.0"),
            good.replace("mode: direct","mode: rule"),
            good.replace("dns:\n  enable: false","dns:\n  enable: true"),
            good.replace("tun:\n  enable: false","tun:\n  enable: true"),
            good.replace("mixed-port: 19990","mixed-port: &port 19990"),
            good.replace("mixed-port: 19990","mixed-port: *port"),
            good.replace("mixed-port: 19990","mixed-port: !!int 19990"),
            format!("{good}mixed-port: 19991\n"),
            format!("{good}---\n"),
            format!("{good}unknown: synthetic\n"),
            format!("{good}secret: TEST_ONLY\n"),
            good.replace("mixed-port: 19990","mixed-port: 019990"),
            good.replace("mixed-port: 19990","mixed-port: 09990"),
            good.replace("mixed-port: 19990","mixed-port: 65536"),
            good.replace("mixed-port: 19990","mixed-port: 0"),
            good.replace("mixed-port: 19990","mixed-port: -1"),
            good.replace('\n',"\r\n"),
            good.trim_end().to_owned(),
        ];
        for raw in cases { assert!(FixtureConfig::parse(raw.as_bytes()).is_err()); }
        assert_eq!(FixtureConfig::parse(&[0xff]),Err(PreviewError::Shape));
        assert_eq!(FixtureConfig::parse(&[b'x'; MAX_FIXTURE_BYTES+1]),Err(PreviewError::Size));
        assert_eq!(FixtureConfig::from_port(0),Err(PreviewError::Port));
    }
}

//! Exact bounded codec for the existing isolated direct-loopback fixture.
//! This is deliberately NOT an arbitrary YAML parser or a general profile importer.
//! Runtime uses the canonical generated grammar; local import has a separate bounded grammar.
//! No external data is fetched or arbitrary YAML interpreted.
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

    /// A separate intentionally limited local import grammar. Accept only
    /// the exact required direct-loopback schema, with reordered mapping
    /// entries, spaces, blank lines and LF/CRLF. Imported bytes are never
    /// executable; the returned typed value is encoded canonically.
    pub fn parse_local_import(bytes:&[u8])->Result<Self,PreviewError>{
        if bytes.len()>MAX_FIXTURE_BYTES{return Err(PreviewError::Size);}
        // No Unicode, tabs, lone CR, comments, directives, or other control
        // characters; reject rather than interpret unsupported YAML syntax.
        if bytes.iter().enumerate().any(|(i,&b)|match b{
            b'\n'=>false,
            b'\r'=>bytes.get(i+1)!=Some(&b'\n'),
            b' '..=b'~'=>false,
            _=>true,
        }){return Err(PreviewError::Shape);}
        let source=std::str::from_utf8(bytes).map_err(|_|PreviewError::Shape)?;
        let mut seen=0u8;
        let mut pending_nested=false;
        let mut port=None;
        for raw in source.lines(){
            let line=raw.trim_end_matches(' ');
            if line.is_empty(){continue;}
            if pending_nested{
                let nested=line.strip_prefix("  ").ok_or(PreviewError::Shape)?;
                if !matches!(mapping(nested)?,("enable","false")){return Err(PreviewError::Shape);}
                pending_nested=false;
                continue;
            }
            let (key,value)=mapping(line)?;
            let bit=match (key,value){
                ("mixed-port",text)=>{
                    if text.is_empty()||text.len()>5||text.starts_with('0')||!text.bytes().all(|b|b.is_ascii_digit()){
                        return Err(PreviewError::Port);
                    }
                    port=Some(Self::from_port(text.parse().map_err(|_|PreviewError::Port)?)?);
                    1
                }
                ("allow-lan","false")=>2,
                ("bind-address","127.0.0.1")=>4,
                ("mode","direct")=>8,
                ("log-level","error")=>16,
                ("ipv6","false")=>32,
                ("tun","")=>{pending_nested=true;64},
                ("dns","")=>{pending_nested=true;128},
                _=>return Err(PreviewError::Shape),
            };
            if seen&bit!=0{return Err(PreviewError::Shape);}
            seen|=bit;
        }
        if seen!=u8::MAX||pending_nested{return Err(PreviewError::Shape);}
        port.ok_or(PreviewError::Shape)
    }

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

// No generic YAML parser: every key and value is later matched by the
// fixed schema. A nonempty scalar must have a separating ASCII space.
fn mapping(line:&str)->Result<(&str,&str),PreviewError>{
    let (key,scalar)=line.split_once(':').ok_or(PreviewError::Shape)?;
    if key.is_empty()||key.starts_with(' ')||(!scalar.is_empty()&&!scalar.starts_with(' ')){
        return Err(PreviewError::Shape);
    }
    let key=key.trim_end_matches(' ');
    let scalar=scalar.trim_matches(' ');
    Ok((key,scalar))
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
    fn local_import_required_fields_order_and_format(){
        let fields=["mixed-port: 42424","allow-lan: false","bind-address: 127.0.0.1","mode: direct","log-level: error","ipv6: false","tun:\n  enable: false","dns:\n  enable: false"];
        let expected=FixtureConfig::from_port(42424).unwrap();
        fn permutations(fields:&mut [&str],at:usize,expected:FixtureConfig){
            if at==fields.len(){
                let raw=fields.join("\n");
                assert_eq!(FixtureConfig::parse_local_import(raw.as_bytes()),Ok(expected));
                return;
            }
            for i in at..fields.len(){
                fields.swap(at,i);permutations(fields,at+1,expected);fields.swap(at,i);
            }
        }
        let mut order=fields;permutations(&mut order,0,expected);
        let sample="dns :\r\n  enable :  false  \r\n\r\nlog-level: error\r\nmode: direct\r\nbind-address: 127.0.0.1\r\nallow-lan: false\r\nipv6: false\r\ntun:\r\n  enable: false\r\nmixed-port: 42424";
        assert_eq!(FixtureConfig::parse_local_import(sample.as_bytes()),Ok(expected));
        assert!(FixtureConfig::parse(sample.as_bytes()).is_err());
        assert_eq!(FixtureConfig::parse(expected.encode().as_bytes()),Ok(expected));
    }
    #[test]
    fn local_import_refuses_ambiguous_or_unsafe_mapping(){
        let good=FixtureConfig::from_port(42424).unwrap().encode();
        for raw in [
            good.replace("mixed-port: 42424","mixed-port:42424"),
            good.replace("mixed-port: 42424","mixed-port: 042424"),
            good.replace("mixed-port: 42424","mixed-port: \"42424\""),
            good.replace("mixed-port: 42424","mixed-port: &id 42424"),
            good.replace("mixed-port: 42424","mixed-port: *id"),
            good.replace("mixed-port: 42424","mixed-port: !!int 42424"),
            good.replace("mixed-port: 42424","mixed-port: 65536"),
            good.replace("mixed-port: 42424","mixed-port: 0"),
            good.replace("mixed-port: 42424","mixed-port: 42424 # comment"),
            good.replace("allow-lan: false","allow-lan: true"),
            good.replace("bind-address: 127.0.0.1","bind-address: 0.0.0.0"),
            good.replace("mode: direct","mode: rule"),
            good.replace("ipv6: false","ipv6: False"),
            good.replace("tun:\n  enable: false","tun: {enable: false}"),
            good.replace("tun:\n  enable: false","tun:\n  enable: true"),
            good.replace("tun:\n  enable: false","tun:\n    enable: false"),
            good.replace("tun:\n  enable: false","tun:\n\tenable: false"),
            good.replace("tun:\n  enable: false","tun:\n  enable: false\n  enable: false"),
            good.replace("tun:\n  enable: false","tun:"),
            good.replace("tun:\n  enable: false","tun:\n  enable: false\n  extra: false"),
            good.replace("log-level: error\n",""),
            good.replace("mode: direct\n","mode:\n  direct: true\n"),
            format!("{good}mixed-port: 42424\n"),
            format!("{good}dns:\n  enable: false\n"),
            format!("{good}secret: TEST_ONLY\n"),
            format!("{good}---\n"),
            format!("{good}# comment\n"),
            format!("{good}\r"),
            format!("{good}\0"),
        ]{assert!(FixtureConfig::parse_local_import(raw.as_bytes()).is_err());}
        assert_eq!(FixtureConfig::parse_local_import(&[0xff]),Err(PreviewError::Shape));
        assert_eq!(FixtureConfig::parse_local_import(&[b'x';MAX_FIXTURE_BYTES+1]),Err(PreviewError::Size));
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

//! Read-only bounded local file preview. Never stores, interprets or echoes raw input.
use std::{fs::{self, Metadata, OpenOptions}, io::Read,
    os::unix::fs::{MetadataExt, OpenOptionsExt}, path::Path};
use weave_linux_foundation::fixture_config::{FixtureConfig, MAX_FIXTURE_BYTES};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum State {
    Verified(FixtureConfig),
    UnsupportedFormat,
    TooLarge,
    UnsafeFile,
    Unreadable,
}

fn regular(m: &Metadata) -> bool { m.is_file() && m.nlink()==1 }
fn same(a:&Metadata,b:&Metadata)->bool {
    a.dev()==b.dev() && a.ino()==b.ino() && a.mode()==b.mode()
        && a.uid()==b.uid() && a.gid()==b.gid() && a.nlink()==b.nlink()
        && a.len()==b.len() && a.mtime()==b.mtime() && a.mtime_nsec()==b.mtime_nsec()
        && a.ctime()==b.ctime() && a.ctime_nsec()==b.ctime_nsec()
}

/// The caller supplies a user-selected native local path. Bounded direct-loopback import grammar only,
/// never arbitrary YAML, network access, config activation or credential output.
pub fn preview_local(path: &Path) -> State {
    if !path.is_absolute() { return State::UnsafeFile; }
    let before=match fs::symlink_metadata(path) {
        Ok(m)=>m, Err(_)=>return State::Unreadable,
    };
    if !regular(&before) { return State::UnsafeFile; }
    if before.len()>MAX_FIXTURE_BYTES as u64 { return State::TooLarge; }
    let mut input=match OpenOptions::new().read(true)
        .custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK|libc::O_CLOEXEC).open(path) {
        Ok(f)=>f, Err(_)=>return State::Unreadable,
    };
    let opened=match input.metadata() { Ok(m)=>m,Err(_)=>return State::Unreadable };
    if !regular(&opened) || !same(&before,&opened) { return State::UnsafeFile; }
    // Fixed stack buffer; no dynamic allocation from the file's claimed shape.
    let mut storage=[0u8;MAX_FIXTURE_BYTES+1];
    let mut n=0;
    while n<storage.len() {
        match input.read(&mut storage[n..]) {
            Ok(0)=>break,
            Ok(count)=>n+=count,
            Err(e) if e.kind()==std::io::ErrorKind::Interrupted=>continue,
            Err(_)=>return State::Unreadable,
        }
    }
    if n>MAX_FIXTURE_BYTES { return State::TooLarge; }
    let final_fd=match input.metadata() { Ok(m)=>m,Err(_)=>return State::Unreadable };
    let final_path=match fs::symlink_metadata(path) { Ok(m)=>m,Err(_)=>return State::Unreadable };
    if !same(&opened,&final_fd) || !same(&final_fd,&final_path) || n as u64!=final_fd.len() {
        return State::UnsafeFile;
    }
    match FixtureConfig::parse_local_import(&storage[..n]) {
        Ok(config)=>State::Verified(config),
        Err(_)=>State::UnsupportedFormat,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{os::unix::fs::symlink, path::PathBuf};
    struct Root(PathBuf);
    impl Drop for Root { fn drop(&mut self) { let _=fs::remove_dir_all(&self.0); } }
    #[test]
    fn bounded_local_read_and_adverse_file_types() {
        let root=Root(std::env::temp_dir().join(format!("weave-config-preview-test-{}",std::process::id())));
        fs::create_dir(&root.0).unwrap();
        let good=root.0.join("good.yaml");
        let valid=FixtureConfig::from_port(42424).unwrap();
        fs::write(&good,valid.encode()).unwrap();
        assert_eq!(preview_local(&good),State::Verified(valid));
        assert_eq!(fs::read_to_string(&good).unwrap(),valid.encode());
        let reordered=root.0.join("reordered.yaml");
        let source="dns:\r\n  enable: false\r\ntun:\r\n  enable: false\r\nmode: direct\r\nlog-level: error\r\nallow-lan: false\r\nbind-address: 127.0.0.1\r\nipv6: false\r\nmixed-port: 42424";
        fs::write(&reordered,source).unwrap();
        assert_eq!(preview_local(&reordered),State::Verified(valid));
        assert_eq!(fs::read(&reordered).unwrap(),source.as_bytes());
        let bad=root.0.join("bad.yaml");
        fs::write(&bad,format!("{}secret: TEST_ONLY\n",valid.encode())).unwrap();
        assert_eq!(preview_local(&bad),State::UnsupportedFormat);
        fs::write(&bad,[b'x';MAX_FIXTURE_BYTES+1]).unwrap();
        assert_eq!(preview_local(&bad),State::TooLarge);
        fs::write(&bad,[0xff]).unwrap();
        assert_eq!(preview_local(&bad),State::UnsupportedFormat);
        let link=root.0.join("link.yaml");
        symlink(&good,&link).unwrap();
        assert_eq!(preview_local(&link),State::UnsafeFile);
        let hard=root.0.join("hard.yaml");
        fs::hard_link(&good,&hard).unwrap();
        assert_eq!(preview_local(&hard),State::UnsafeFile);
        assert_eq!(preview_local(&good),State::UnsafeFile);
        assert_eq!(preview_local(&root.0),State::UnsafeFile);
        assert_eq!(preview_local(&root.0.join("absent")),State::Unreadable);
        assert_eq!(preview_local(Path::new("relative")),State::UnsafeFile);
    }
}

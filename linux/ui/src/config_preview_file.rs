//! Read-only bounded local file preview. Never stores, interprets or echoes raw input.
use std::{fs::{self, Metadata, OpenOptions}, io::Read,
    os::unix::fs::{MetadataExt, OpenOptionsExt}, path::Path};
use weave_linux_foundation::{fixture_config::{FixtureConfig, MAX_FIXTURE_BYTES},local_workspace::{TemplateBackup,TEMPLATE_BACKUP_MAX_BYTES}};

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

#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum ReadFailure { UnsupportedFormat,TooLarge,UnsafeFile,Unreadable }
impl ReadFailure{
    fn config_state(self)->State{match self{
        Self::UnsupportedFormat=>State::UnsupportedFormat,Self::TooLarge=>State::TooLarge,
        Self::UnsafeFile=>State::UnsafeFile,Self::Unreadable=>State::Unreadable,
    }}
    pub fn message(self)->&'static str{match self{
        Self::UnsupportedFormat=>"不支持此备份格式或超出模板数量限制",
        Self::TooLarge=>"备份文件超过大小限制",
        Self::UnsafeFile=>"不是可安全读取的普通本机文件",
        Self::Unreadable=>"无法读取所选文件",
    }}
}
/// Fixed stack buffer chosen by the caller's exact supported grammar.
fn read_local<const N:usize>(path:&Path)->Result<([u8;N],usize),ReadFailure>{
    if !path.is_absolute() { return Err(ReadFailure::UnsafeFile); }
    let before=match fs::symlink_metadata(path) {
        Ok(m)=>m, Err(_)=>return Err(ReadFailure::Unreadable),
    };
    if !regular(&before) { return Err(ReadFailure::UnsafeFile); }
    if before.len()>(N-1) as u64 { return Err(ReadFailure::TooLarge); }
    let mut input=match OpenOptions::new().read(true)
        .custom_flags(libc::O_NOFOLLOW|libc::O_NONBLOCK|libc::O_CLOEXEC).open(path) {
        Ok(f)=>f, Err(_)=>return Err(ReadFailure::Unreadable),
    };
    let opened=match input.metadata() { Ok(m)=>m,Err(_)=>return Err(ReadFailure::Unreadable) };
    if !regular(&opened) || !same(&before,&opened) { return Err(ReadFailure::UnsafeFile); }
    // Fixed stack buffer; no dynamic allocation from the file's claimed shape.
    let mut storage=[0u8;N];
    let mut n=0;
    while n<storage.len() {
        match input.read(&mut storage[n..]) {
            Ok(0)=>break,
            Ok(count)=>n+=count,
            Err(e) if e.kind()==std::io::ErrorKind::Interrupted=>continue,
            Err(_)=>return Err(ReadFailure::Unreadable),
        }
    }
    if n>=N { return Err(ReadFailure::TooLarge); }
    let final_fd=match input.metadata() { Ok(m)=>m,Err(_)=>return Err(ReadFailure::Unreadable) };
    let final_path=match fs::symlink_metadata(path) { Ok(m)=>m,Err(_)=>return Err(ReadFailure::Unreadable) };
    if !same(&opened,&final_fd) || !same(&final_fd,&final_path) || n as u64!=final_fd.len() {
        return Err(ReadFailure::UnsafeFile);
    }
    Ok((storage,n))
}
/// Bounded local direct-loopback import grammar only; no raw echo.
pub fn preview_local(path:&Path)->State{
    match read_local::<{MAX_FIXTURE_BYTES+1}>(path){
        Ok((storage,n))=>FixtureConfig::parse_local_import(&storage[..n]).map(State::Verified).unwrap_or(State::UnsupportedFormat),
        Err(error)=>error.config_state(),
    }
}
/// Portable template backup contains only canonical sorted, unique ports.
pub fn preview_backup(path:&Path)->Result<TemplateBackup,ReadFailure>{
    let (storage,n)=read_local::<{TEMPLATE_BACKUP_MAX_BYTES+1}>(path)?;
    TemplateBackup::parse(&storage[..n]).map_err(|_|ReadFailure::UnsupportedFormat)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{os::unix::fs::symlink, path::PathBuf};
    struct Root(PathBuf);
    impl Drop for Root { fn drop(&mut self) { let _=fs::remove_dir_all(&self.0); } }
    #[test]
    fn backup_reader_bounded_and_nonsecret(){
        let root=Root(std::env::temp_dir().join(format!("weave-backup-preview-test-{}",std::process::id())));
        fs::create_dir(&root.0).unwrap();
        let good=root.0.join("backup.txt");
        let raw=b"WEAVE_LOCAL_TEMPLATES_V1\n42431\n42432\n";
        fs::write(&good,raw).unwrap();
        assert_eq!(preview_backup(&good).unwrap().ports(),&[42431,42432]);
        assert_eq!(fs::read(&good).unwrap(),raw);
        let bad=root.0.join("unsupported.txt");
        fs::write(&bad,b"WEAVE_LOCAL_TEMPLATES_V1\ncredential: TEST_ONLY\n").unwrap();
        assert_eq!(preview_backup(&bad),Err(ReadFailure::UnsupportedFormat));
        fs::write(&bad,vec![b'x';TEMPLATE_BACKUP_MAX_BYTES+1]).unwrap();
        assert_eq!(preview_backup(&bad),Err(ReadFailure::TooLarge));
        let link=root.0.join("link.txt");symlink(&good,&link).unwrap();
        assert_eq!(preview_backup(&link),Err(ReadFailure::UnsafeFile));
        let hard=root.0.join("hard.txt");fs::hard_link(&good,&hard).unwrap();
        assert_eq!(preview_backup(&hard),Err(ReadFailure::UnsafeFile));
        assert_eq!(preview_backup(&root.0),Err(ReadFailure::UnsafeFile));
    }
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

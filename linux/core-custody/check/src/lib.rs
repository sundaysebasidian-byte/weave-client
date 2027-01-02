//! Shared read-only custody of the fixed optional installed upstream ELF.
//! Ordinary UI has no execution API; private isolated validation may retain
//! and re-check the exact descriptor that was originally verified.
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File, Metadata, OpenOptions},
    io::{self, Read},
    os::unix::fs::{MetadataExt, OpenOptionsExt},
    path::Path,
};
use weave_linux_foundation::core_identity::{self, CoreIdentity};
#[cfg(feature="isolated-validation")]
use std::{io::{Seek,SeekFrom},os::fd::AsRawFd,path::PathBuf};

const INSTALLED: &str = "/usr/libexec/weave-linux-prototype/core/mihomo";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum State {
    Missing,
    Unsupported,
    UnsafeCustody,
    WrongArchitecture,
    WrongDigest,
    Unreadable,
    Verified,
}
impl State {
    pub fn text(self) -> &'static str {
        match self {
            Self::Missing => "未安装固定本机核心；连接功能尚未启用。",
            Self::Unsupported => "当前架构没有固定核心；连接功能尚未启用。",
            Self::UnsafeCustody => "核心文件的路径、归属或权限不符合要求；未执行核心。",
            Self::WrongArchitecture => "核心文件架构不匹配；未执行核心。",
            Self::WrongDigest => "核心文件尺寸或摘要不匹配；未执行核心。",
            Self::Unreadable => "无法读取并确认固定核心；未执行核心。",
            Self::Verified => "固定本机核心已校验；连接功能尚未启用。",
        }
    }
}

fn path_error(e: io::Error) -> State {
    if e.kind() == io::ErrorKind::NotFound { State::Missing } else { State::Unreadable }
}
fn trusted_parent(info: &Metadata) -> bool {
    info.is_dir() && info.uid()==0 && info.mode() & 0o022 == 0
}
fn trusted_binary(info: &Metadata) -> bool {
    info.is_file() && info.uid()==0 && info.gid()==0 && info.nlink()==1
        && info.mode() & 0o7777 == 0o755
}
fn same_snapshot(a: &Metadata, b: &Metadata) -> bool {
    a.dev()==b.dev() && a.ino()==b.ino() && a.mode()==b.mode()
        && a.uid()==b.uid() && a.gid()==b.gid() && a.nlink()==b.nlink()
        && a.len()==b.len() && a.mtime()==b.mtime() && a.mtime_nsec()==b.mtime_nsec()
        && a.ctime()==b.ctime() && a.ctime_nsec()==b.ctime_nsec()
}

fn check_payload(mut input: impl Read, bytes: u64, wanted: &str, machine: u16) -> State {
    let mut header=[0u8;64];
    if input.read_exact(&mut header).is_err() { return State::Unreadable; }
    if &header[..4]!=b"\x7fELF" || header[4]!=2 || header[5]!=1 || header[6]!=1
        || u16::from_le_bytes([header[18],header[19]])!=machine
    {
        return State::WrongArchitecture;
    }
    let mut count=header.len() as u64;
    let mut digest=Sha256::new();
    digest.update(header);
    let mut buffer=[0u8;64*1024];
    loop {
        match input.read(&mut buffer) {
            Ok(0)=>break,
            Ok(n)=>{
                let Some(total)=count.checked_add(n as u64) else {return State::WrongDigest;};
                count=total;
                if count>bytes {return State::WrongDigest;}
                digest.update(&buffer[..n]);
            }
            Err(e) if e.kind()==io::ErrorKind::Interrupted=>continue,
            Err(_)=>return State::Unreadable,
        }
    }
    if count==bytes && format!("{:x}",digest.finalize())==wanted {
        State::Verified
    } else { State::WrongDigest }
}

/// Internal verified file description, never a prior boolean permission.
pub struct VerifiedInstalled {
    file:File,
    #[cfg(feature="isolated-validation")]
    snapshot:Metadata,
    #[cfg(feature="isolated-validation")]
    identity:CoreIdentity,
}

fn check_parents(path:&Path)->Result<(),State> {
    // Fixed root-owned non-writable real directories; never accept a symlink.
    for parent in path.ancestors().skip(1) {
        match fs::symlink_metadata(parent) {
            Ok(info) if trusted_parent(&info)=>{},
            Ok(_)=>return Err(State::UnsafeCustody),
            Err(e)=>return Err(path_error(e)),
        }
    }
    Ok(())
}
fn verify_fixed_path(path:&Path,identity:CoreIdentity)->Result<VerifiedInstalled,State> {
    check_parents(path)?;
    let before=fs::symlink_metadata(path).map_err(path_error)?;
    if !trusted_binary(&before){return Err(State::UnsafeCustody);}
    if before.len()!=identity.bytes{return Err(State::WrongDigest);}
    let file=OpenOptions::new().read(true)
        .custom_flags(libc::O_NOFOLLOW|libc::O_CLOEXEC|libc::O_NONBLOCK).open(path)
        .map_err(|_|State::Unreadable)?;
    let opened=file.metadata().map_err(|_|State::Unreadable)?;
    if !trusted_binary(&opened)||!same_snapshot(&before,&opened){return Err(State::UnsafeCustody);}
    let result=check_payload(&file,identity.bytes,identity.sha256,identity.elf_machine);
    let after=file.metadata().map_err(|_|State::Unreadable)?;
    let path_after=fs::symlink_metadata(path).map_err(|_|State::UnsafeCustody)?;
    check_parents(path)?;
    if !trusted_binary(&path_after)||!same_snapshot(&before,&after)||!same_snapshot(&before,&path_after){
        return Err(State::UnsafeCustody);
    }
    if result!=State::Verified{return Err(result);}
    Ok(VerifiedInstalled{file,
        #[cfg(feature="isolated-validation")] snapshot:before,
        #[cfg(feature="isolated-validation")] identity})
}
pub fn verify_installed()->Result<VerifiedInstalled,State>{
    let identity=core_identity::for_arch(std::env::consts::ARCH).ok_or(State::Unsupported)?;
    verify_fixed_path(Path::new(INSTALLED),identity)
}
pub fn check_installed()->State {
    match verify_installed(){
        Ok(handle)=>{
            // Keep the validated actual descriptor alive until this result;
            // default UI cannot construct a command from it.
            drop(handle.file);
            State::Verified
        }
        Err(state)=>state,
    }
}

#[cfg(feature="isolated-validation")]
impl VerifiedInstalled {
    /// Reconfirm the exact retained file and current trusted install path.
    /// A same-byte replacement inode is still a changed custody decision.
    pub fn revalidate(&self)->Result<(),State>{
        let path=Path::new(INSTALLED);
        check_parents(path)?;
        let before=self.file.metadata().map_err(|_|State::Unreadable)?;
        let installed=fs::symlink_metadata(path).map_err(|_|State::UnsafeCustody)?;
        if !trusted_binary(&before)||!trusted_binary(&installed)
            ||!same_snapshot(&self.snapshot,&before)||!same_snapshot(&self.snapshot,&installed){
            return Err(State::UnsafeCustody);
        }
        let mut cursor=&self.file;
        cursor.seek(SeekFrom::Start(0)).map_err(|_|State::Unreadable)?;
        let result=check_payload(cursor,self.identity.bytes,self.identity.sha256,self.identity.elf_machine);
        let after=self.file.metadata().map_err(|_|State::Unreadable)?;
        let path_after=fs::symlink_metadata(path).map_err(|_|State::UnsafeCustody)?;
        check_parents(path)?;
        if !trusted_binary(&path_after)||!same_snapshot(&self.snapshot,&after)||!same_snapshot(&self.snapshot,&path_after){
            return Err(State::UnsafeCustody);
        }
        if result!=State::Verified{return Err(result);}
        Ok(())
    }
    /// Exact proc descriptor pathname for the guarded private validation
    /// child. The caller must retain this handle through spawn and recheck
    /// after exit. Ordinary UI does not compile this method.
    pub fn checked_descriptor_path(&self)->Result<PathBuf,State>{
        self.revalidate()?;
        let path=PathBuf::from(format!("/proc/self/fd/{}",self.file.as_raw_fd()));
        let observed=fs::metadata(&path).map_err(|_|State::Unreadable)?;
        if !trusted_binary(&observed)||!same_snapshot(&self.snapshot,&observed){return Err(State::UnsafeCustody);}
        Ok(path)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn exact_architecture_size_and_digest_required_even_for_valid_elf_header() {
        let mut bytes=vec![0u8;80];
        bytes[..4].copy_from_slice(b"\x7fELF");
        bytes[4]=2; bytes[5]=1; bytes[6]=1;
        bytes[18..20].copy_from_slice(&62u16.to_le_bytes());
        let digest=format!("{:x}",Sha256::digest(&bytes));
        assert_eq!(check_payload(&bytes[..],80,&digest,62),State::Verified);
        assert_eq!(check_payload(&bytes[..],80,&digest,183),State::WrongArchitecture);
        assert_eq!(check_payload(&bytes[..],81,&digest,62),State::WrongDigest);
        bytes[79]=1;
        assert_eq!(check_payload(&bytes[..],80,&digest,62),State::WrongDigest);
        assert_eq!(check_payload(&bytes[..63],80,&digest,62),State::Unreadable);
    }
}

//! Read-only custody check for an optional installed, fixed upstream core.
//! This module never launches a process, changes files, or configures networking.
use sha2::{Digest, Sha256};
use std::{
    fs::{self, File, Metadata, OpenOptions},
    io::{self, Read},
    os::unix::fs::{MetadataExt, OpenOptionsExt},
    path::Path,
};
use weave_linux_foundation::core_identity::{self, CoreIdentity};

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

fn check_fixed_path(path: &Path, identity: CoreIdentity) -> State {
    // The fixed package path must be beneath root-owned non-writable real
    // directories. No user-controllable filename, symlink, FIFO, or hardlink.
    let parents: Vec<_>=path.ancestors().skip(1).collect();
    for parent in parents.into_iter().rev() {
        match fs::symlink_metadata(parent) {
            Ok(info) if trusted_parent(&info)=>{},
            Ok(_)=>return State::UnsafeCustody,
            Err(e)=>return path_error(e),
        }
    }
    let before=match fs::symlink_metadata(path) {
        Ok(info)=>info,
        Err(e)=>return path_error(e),
    };
    if !trusted_binary(&before) {return State::UnsafeCustody;}
    if before.len()!=identity.bytes {return State::WrongDigest;}
    let file: File=match OpenOptions::new().read(true)
        .custom_flags(libc::O_NOFOLLOW|libc::O_CLOEXEC|libc::O_NONBLOCK).open(path)
    {
        Ok(file)=>file,
        Err(_)=>return State::Unreadable,
    };
    let opened=match file.metadata() { Ok(info)=>info, Err(_)=>return State::Unreadable };
    if !trusted_binary(&opened) || !same_snapshot(&before,&opened) {return State::UnsafeCustody;}
    let result=check_payload(&file,identity.bytes,identity.sha256,identity.elf_machine);
    let after=match file.metadata() { Ok(info)=>info, Err(_)=>return State::Unreadable };
    let path_after=match fs::symlink_metadata(path) { Ok(info)=>info, Err(_)=>return State::UnsafeCustody };
    if !trusted_binary(&path_after) || !same_snapshot(&before,&after) || !same_snapshot(&before,&path_after) {
        return State::UnsafeCustody;
    }
    result
}

pub fn check_installed() -> State {
    let Some(identity)=core_identity::for_arch(std::env::consts::ARCH) else {return State::Unsupported;};
    check_fixed_path(Path::new(INSTALLED),identity)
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

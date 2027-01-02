use std::{
    fs::{self, File, Permissions},
    os::unix::fs::PermissionsExt,
    path::PathBuf,
    process::{Command, Stdio},
    sync::{Mutex, MutexGuard},
    thread,
    time::{Duration, Instant, SystemTime, UNIX_EPOCH},
};
use weave_linux_foundation::local_workspace::{LocalError, LocalStore, RecoveryKind};

// The process-spawning tests use real kernel locks. A concurrent fork can
// transiently retain another test's open file description before exec closes
// CLOEXEC descriptors. Keep this *test process* from forking while another
// case expects immediate lock release; do not retry or relax product Busy.
static TEST_SERIAL: Mutex<()> = Mutex::new(());
fn serial() -> MutexGuard<'static, ()> { TEST_SERIAL.lock().unwrap() }

struct Fixture(PathBuf);
impl Fixture {
    fn new() -> Self {
        let dir=std::env::temp_dir().join(format!("weave-recovery-review-ipc-{}-{}",std::process::id(),
            SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos()));
        fs::create_dir(&dir).unwrap();Self(dir)
    }
    fn path(&self)->PathBuf {self.0.join("data")}
    fn store(&self)->LocalStore {LocalStore::open(self.path()).unwrap()}
    fn current(&self)->Option<Vec<u8>> {fs::read(self.path().join("catalog")).ok()}
    fn prior(&self)->Vec<u8> {fs::read(self.path().join("catalog.previous")).unwrap()}
    fn archives(&self)->Vec<PathBuf> {fs::read_dir(self.path()).unwrap().map(|e|e.unwrap().path())
        .filter(|p|p.file_name().unwrap().to_string_lossy().starts_with("catalog.corrupt-")).collect()}
}
impl Drop for Fixture {fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
fn seed(f:&Fixture)->LocalStore {
    let s=f.store();let zero=s.load().unwrap();let mut c=zero.catalog().clone();
    c.add("Original backup").unwrap();let a=s.commit(&zero,&c).unwrap();
    c.add("Lost current").unwrap();s.commit(&a,&c).unwrap();s
}
fn missing(f:&Fixture){fs::remove_file(f.path().join("catalog")).unwrap();}
fn child(f:&Fixture,mode:&str)->Command {
    let mut c=Command::new(std::env::current_exe().unwrap());
    c.args(["--exact","private_child","--ignored","--nocapture"])
      .env("WEAVE_RECOVERY_FIXTURE_ROOT",&f.0).env("WEAVE_RECOVERY_FIXTURE_MODE",mode)
      .stdin(Stdio::null());
    c
}
#[test]
#[ignore="only explicit isolated synthetic child"]
fn private_child(){
    let root=PathBuf::from(std::env::var_os("WEAVE_RECOVERY_FIXTURE_ROOT").unwrap());
    assert!(root.file_name().unwrap().to_str().unwrap().starts_with("weave-recovery-review-ipc-"));
    let path=root.join("data");
    match std::env::var("WEAVE_RECOVERY_FIXTURE_MODE").unwrap().as_str(){
        "replace-prior"=>{
            let s=LocalStore::open(path.clone()).unwrap();let r=s.review_recovery().unwrap();
            let restored=s.restore_recovery(&r).unwrap();let mut c=restored.catalog().clone();
            c.add("Other window label").unwrap();let b=s.commit(&restored,&c).unwrap();
            c.add("Other window newer label").unwrap();s.commit(&b,&c).unwrap();
            fs::remove_file(path.join("catalog")).unwrap();
        },
        "lock"=>{
            let f=File::options().read(true).write(true).open(path.join("write.lock")).unwrap();f.try_lock().unwrap();
            fs::write(root.join("ready"),b"locked").unwrap();
            let end=Instant::now()+Duration::from_secs(4);
            while Instant::now()<end {if root.join("release").is_file(){return;}thread::sleep(Duration::from_millis(10));}
            panic!("parent did not release lock");
        },
        _=>panic!("unknown synthetic child"),
    }
}
#[test]
fn missing_preview_and_cancel_are_read_only_then_exact_confirm(){
    let _serial=serial();
    let f=Fixture::new();let s=seed(&f);missing(&f);let previous=f.prior();
    let review=s.review_recovery().unwrap();
    assert_eq!(review.kind(),RecoveryKind::Missing);
    assert_eq!(review.entries().iter().map(|e|e.name()).collect::<Vec<_>>(),["Original backup"]);
    let reviewed_id=review.entries()[0].id();
    assert_eq!(f.current(),None);assert_eq!(f.prior(),previous);assert!(f.archives().is_empty());
    drop(review);assert_eq!(f.current(),None);assert_eq!(f.prior(),previous);
    let review=s.review_recovery().unwrap();let result=s.restore_recovery(&review).unwrap();
    assert_eq!(result.catalog().entries()[0].id(),reviewed_id);
    assert_eq!(f.current(),Some(previous.clone()));assert_eq!(f.prior(),previous);
    assert!(f.archives().is_empty());assert_eq!(s.review_recovery(),Err(LocalError::NotCorrupt));
}
#[test]
fn corrupt_preview_never_exposes_unreadable_bytes_and_exact_confirm_archives_them(){
    let _serial=serial();
    let f=Fixture::new();let s=seed(&f);let previous=f.prior();
    let raw=b"unreadable fixture raw\xff";
    fs::write(f.path().join("catalog"),raw).unwrap();
    let review=s.review_recovery().unwrap();assert_eq!(review.kind(),RecoveryKind::Corrupt);
    assert_eq!(review.entries()[0].name(),"Original backup");
    let debug=format!("{review:?}");
    assert!(!debug.contains("unreadable fixture"));assert!(!debug.contains("Original backup"));
    assert!(!debug.contains(&f.path().to_string_lossy().to_string()));
    assert_eq!(f.current(),Some(raw.to_vec()));assert_eq!(f.prior(),previous);assert!(f.archives().is_empty());
    s.restore_recovery(&review).unwrap();
    assert_eq!(f.current(),Some(previous.clone()));assert_eq!(f.prior(),previous);
    let archives=f.archives();assert_eq!(archives.len(),1);
    assert_eq!(fs::read(&archives[0]).unwrap(),raw);
    assert_eq!(fs::metadata(&archives[0]).unwrap().permissions().mode()&0o777,0o600);
}
#[test]
fn actual_other_process_changes_prior_stale_recovery_refused(){
    let _serial=serial();
    let f=Fixture::new();let s=seed(&f);missing(&f);
    let original=f.prior();let review=s.review_recovery().unwrap();
    assert_eq!(review.entries().len(),1);
    assert!(child(&f,"replace-prior").status().unwrap().success());
    let actual=f.prior();assert_ne!(actual,original);assert_eq!(f.current(),None);
    assert_eq!(s.restore_recovery(&review),Err(LocalError::Conflict));
    assert_eq!(f.current(),None);assert_eq!(f.prior(),actual);assert!(f.archives().is_empty());
    let fresh=s.review_recovery().unwrap();assert_eq!(fresh.entries().len(),2);
    assert!(fresh.entries().iter().any(|e|e.name()=="Other window label"));
    assert_eq!(s.restore_recovery(&fresh).unwrap().catalog().entries().len(),2);
    assert_eq!(f.current(),Some(actual.clone()));assert_eq!(f.prior(),actual);
    eprintln!("ACTUAL_REVIEWED_RECOVERY_REJECTED_FOREIGN_PRIOR true FRESH_REVIEW_COUNT 2");
}
#[test]
fn corrupt_current_changed_after_preview_no_archive_or_write(){
    let _serial=serial();
    let f=Fixture::new();let s=seed(&f);let prior=f.prior();
    fs::write(f.path().join("catalog"),b"old damaged").unwrap();
    let review=s.review_recovery().unwrap();
    fs::write(f.path().join("catalog"),b"new damaged").unwrap();
    assert_eq!(s.restore_recovery(&review),Err(LocalError::Conflict));
    assert_eq!(f.current(),Some(b"new damaged".to_vec()));assert_eq!(f.prior(),prior);assert!(f.archives().is_empty());
}
#[test]
fn valid_current_arriving_after_preview_cannot_be_overwritten(){
    let _serial=serial();
    let f=Fixture::new();let s=seed(&f);missing(&f);let p=f.prior();
    let review=s.review_recovery().unwrap();let another=f.store();
    let other=another.review_recovery().unwrap();another.restore_recovery(&other).unwrap();
    let current=f.current();assert_eq!(current,Some(p.clone()));
    assert_eq!(s.restore_recovery(&review),Err(LocalError::Conflict));
    assert_eq!(f.current(),current);assert_eq!(f.prior(),p);assert!(f.archives().is_empty());
}
#[test]
fn missing_or_invalid_prior_is_not_a_recovery_candidate(){
    let _serial=serial();
    let f=Fixture::new();let s=seed(&f);missing(&f);
    let review=s.review_recovery().unwrap();let prior=f.prior();
    fs::remove_file(f.path().join("catalog.previous")).unwrap();
    assert_eq!(s.restore_recovery(&review),Err(LocalError::Conflict));
    assert_eq!(s.review_recovery(),Err(LocalError::NotCorrupt));
    fs::write(f.path().join("catalog.previous"),b"not a backup").unwrap();
    fs::set_permissions(f.path().join("catalog.previous"),Permissions::from_mode(0o600)).unwrap();
    assert_eq!(s.review_recovery(),Err(LocalError::NoBackup));
    assert_eq!(s.restore_recovery(&review),Err(LocalError::Conflict));
    assert_eq!(f.current(),None);assert_eq!(f.prior(),b"not a backup");
    fs::write(f.path().join("catalog.previous"),&prior).unwrap();
    fs::set_permissions(f.path().join("catalog.previous"),Permissions::from_mode(0o644)).unwrap();
    assert_eq!(s.review_recovery(),Err(LocalError::UnsafePath));
    assert_eq!(s.restore_recovery(&review),Err(LocalError::UnsafePath));
    assert_eq!(f.current(),None);assert_eq!(f.prior(),prior);assert!(f.archives().is_empty());
}
#[test]
fn empty_prior_requires_explicit_zero_entry_review(){
    let _serial=serial();
    let f=Fixture::new();let s=f.store();let zero=s.load().unwrap();let mut c=zero.catalog().clone();
    c.add("Only lost current").unwrap();s.commit(&zero,&c).unwrap();missing(&f);
    let previous=f.prior();let review=s.review_recovery().unwrap();assert_eq!(review.kind(),RecoveryKind::Missing);
    assert!(review.entries().is_empty());assert_eq!(f.current(),None);
    let restored=s.restore_recovery(&review).unwrap();assert!(restored.catalog().entries().is_empty());
    assert_eq!(f.current(),Some(previous.clone()));assert_eq!(f.prior(),previous);assert!(f.archives().is_empty());
}
#[test]
fn identical_other_store_and_same_path_replaced_directory_cannot_use_review(){
    let _serial=serial();
    let f=Fixture::new();let s=seed(&f);missing(&f);let prior=f.prior();let review=s.review_recovery().unwrap();
    let other=Fixture::new();let os=seed(&other);missing(&other);assert_eq!(other.prior(),prior);
    assert_eq!(os.restore_recovery(&review),Err(LocalError::Conflict));assert_eq!(other.current(),None);
    fs::rename(f.path(),f.0.join("retired")).unwrap();
    let replacement=f.store();fs::write(f.path().join("catalog.previous"),&prior).unwrap();
    fs::set_permissions(f.path().join("catalog.previous"),Permissions::from_mode(0o600)).unwrap();
    assert_eq!(replacement.restore_recovery(&review),Err(LocalError::Conflict));
    assert_eq!(f.current(),None);assert_eq!(f.prior(),prior);
    assert_eq!(fs::read(f.0.join("retired/catalog.previous")).unwrap(),prior);
    assert!(f.archives().is_empty());
}
#[test]
fn real_independent_writer_lock_blocks_both_recovery_stages(){
    let _serial=serial();
    let f=Fixture::new();let s=seed(&f);missing(&f);let p=f.prior();let review=s.review_recovery().unwrap();
    let mut worker=child(&f,"lock").spawn().unwrap();
    let end=Instant::now()+Duration::from_secs(3);
    while !f.0.join("ready").is_file()&&Instant::now()<end{thread::sleep(Duration::from_millis(10));}
    assert_eq!(fs::read(f.0.join("ready")).unwrap(),b"locked");
    assert_eq!(s.review_recovery(),Err(LocalError::Busy));
    assert_eq!(s.restore_recovery(&review),Err(LocalError::Busy));
    assert_eq!(f.current(),None);assert_eq!(f.prior(),p);
    fs::write(f.0.join("release"),b"done").unwrap();assert!(worker.wait().unwrap().success());
    assert_eq!(s.restore_recovery(&review).unwrap().catalog().entries()[0].name(),"Original backup");
}

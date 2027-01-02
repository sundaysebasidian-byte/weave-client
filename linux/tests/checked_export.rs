mod common;
use std::{fs::{self, File, Permissions}, os::unix::fs::{PermissionsExt, symlink}, path::PathBuf};
use weave_linux_foundation::local_workspace::{LocalError, LocalStore, LabelExportError, Snapshot, IMPORT_MAGIC};
use LabelExportError::{Snapshot as Stale, Destination};

struct Fixture(PathBuf);
impl Fixture {
    fn new() -> Self {
        Self(common::unique_dir("weave-checked-export"))
    }
    fn path(&self)->PathBuf {self.0.join("data")}
    fn store(&self)->LocalStore {LocalStore::open(self.path()).unwrap()}
    fn pair(&self)->(Vec<u8>,Vec<u8>){
        (fs::read(self.path().join("catalog")).unwrap(),fs::read(self.path().join("catalog.previous")).unwrap())
    }
    fn seed(&self)->(LocalStore,Snapshot) {
        let s=self.store();let a=s.load().unwrap();let mut c=a.catalog().clone();c.add("Alpha").unwrap();c.add("测试 Label").unwrap();
        let b=s.commit(&a,&c).unwrap();(s,b)
    }
}
impl Drop for Fixture {fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}

#[test]
fn stale_actual_other_store_commit_refuses_both_outputs_then_fresh_exports_all_rows() {
    let f=Fixture::new();let (s,old)=f.seed();let other=f.store();let mut c=old.catalog().clone();
    c.add("Another window").unwrap();let current=other.commit(&old,&c).unwrap();
    let durable=f.pair();let out=f.0.join("export.txt");
    assert_eq!(s.checked_export_text(&old),Err(LocalError::Conflict));
    assert_eq!(s.checked_export_file(&old,&out),Err(Stale(LocalError::Conflict)));
    assert!(!out.exists());assert_eq!(f.pair(),durable);
    let refreshed=s.load().unwrap();assert_eq!(current,refreshed);
    let wanted=format!("{IMPORT_MAGIC}\nAlpha\n测试 Label\nAnother window\n");
    assert_eq!(s.checked_export_text(&refreshed).unwrap(),wanted);
    s.checked_export_file(&refreshed,&out).unwrap();
    assert_eq!(fs::read(&out).unwrap(),wanted.as_bytes());
    assert_eq!(fs::metadata(out).unwrap().permissions().mode()&0o777,0o600);
    assert_eq!(f.pair(),durable);
    eprintln!("ACTUAL_STALE_EXPORT_REFUSED true FRESH_FULL_EXPORT true BOTH_VERSIONS_UNCHANGED true");
}

#[test]
fn fresh_store_never_exports_into_internal_directory_or_existing_subdirectory() {
    let f=Fixture::new();let s=f.store();let empty=s.load().unwrap();let sub=f.path().join("sub");
    fs::create_dir(&sub).unwrap();
    for p in [f.path().join("catalog"),f.path().join("catalog.previous"),f.path().join("unreserved.txt"),sub.join("labels.txt")]{
        assert_eq!(s.checked_export_file(&empty,&p),Err(Destination(LocalError::UnsafePath)));
        assert!(!p.exists());
    }
    assert_eq!(s.load().unwrap(),empty);
    let outside=f.0.join("data-safe");
    fs::create_dir(&outside).unwrap();let out=outside.join("new.txt");
    s.checked_export_file(&empty,&out).unwrap();
    assert_eq!(fs::read(&out).unwrap(),format!("{IMPORT_MAGIC}\n").as_bytes());
    assert_eq!(s.load().unwrap(),empty);
    eprintln!("ACTUAL_INTERNAL_NAMESPACE_REFUSED 4 SIBLING_VALID true EMPTY_STORE_PRESERVED true");
}

#[test]
fn aliases_inside_task_store_refused_and_existing_output_preserved() {
    let f=Fixture::new();let (s,current)=f.seed();let original=f.pair();
    // Canonical directory comparison must also see an ancestor alias.
    let link=f.0.join("alias");
    symlink(&f.0,&link).unwrap();
    let indirect=link.join("data").join("new.txt");
    assert_eq!(s.checked_export_file(&current,&indirect),Err(Destination(LocalError::UnsafePath)));
    assert!(!indirect.exists());
    let direct=f.0.join("direct");
    symlink(f.path(),&direct).unwrap();
    assert_eq!(s.checked_export_file(&current,&direct.join("new.txt")),Err(Destination(LocalError::UnsafePath)));
    let out=f.0.join("existing.txt");fs::write(&out,b"original external file").unwrap();
    assert_eq!(s.checked_export_file(&current,&out),Err(Destination(LocalError::AlreadyExists)));
    assert_eq!(fs::read(&out).unwrap(),b"original external file");
    assert_eq!(f.pair(),original);
}

#[test]
fn missing_or_corrupt_current_blocks_export_without_touching_backup_or_target() {
    let f=Fixture::new();let (s,current)=f.seed();let (_,prior)=f.pair();
    fs::remove_file(f.path().join("catalog")).unwrap();
    let out=f.0.join("absent.txt");
    assert_eq!(s.checked_export_text(&current),Err(LocalError::MissingCurrent));
    assert_eq!(s.checked_export_file(&current,&out),Err(Stale(LocalError::MissingCurrent)));
    assert!(!out.exists());assert!(!f.path().join("catalog").exists());
    assert_eq!(fs::read(f.path().join("catalog.previous")).unwrap(),prior);
    let corrupt=f.path().join("catalog");fs::write(&corrupt,b"invalid private catalog").unwrap();fs::set_permissions(&corrupt,Permissions::from_mode(0o600)).unwrap();
    assert_eq!(s.checked_export_text(&current),Err(LocalError::Format));
    assert_eq!(s.checked_export_file(&current,&out),Err(Stale(LocalError::Format)));
    assert_eq!(fs::read(&corrupt).unwrap(),b"invalid private catalog");
    assert_eq!(fs::read(f.path().join("catalog.previous")).unwrap(),prior);assert!(!out.exists());
}

#[test]
fn unsafe_target_does_not_invalidate_valid_snapshot_and_lock_blocks_both_outputs() {
    let f=Fixture::new();let (s,current)=f.seed();let pair=f.pair();
    let unsafe_parent=f.0.join("not-private");fs::create_dir(&unsafe_parent).unwrap();fs::set_permissions(&unsafe_parent,Permissions::from_mode(0o777)).unwrap();
    assert_eq!(s.checked_export_file(&current,&unsafe_parent.join("file")),Err(Destination(LocalError::UnsafePath)));
    assert!(!unsafe_parent.join("file").exists());
    assert_eq!(s.checked_export_text(&current).unwrap(),current.catalog().export_labels());
    let lock=File::options().read(true).write(true).open(f.path().join("write.lock")).unwrap();
    lock.try_lock().unwrap();
    let out=f.0.join("busy.txt");
    assert_eq!(s.checked_export_text(&current),Err(LocalError::Busy));
    assert_eq!(s.checked_export_file(&current,&out),Err(Stale(LocalError::Busy)));
    assert!(!out.exists());drop(lock);
    s.checked_export_file(&current,&out).unwrap();assert!(out.exists());assert_eq!(f.pair(),pair);
}


#[test]
fn simultaneous_identical_clock_fixture_roots_are_private_and_distinct() {
    use std::sync::{Arc, Barrier};
    let barrier=Arc::new(Barrier::new(8));
    let threads:Vec<_>=(0..8).map(|_| {
        let barrier=barrier.clone();
        std::thread::spawn(move || {
            barrier.wait();
            Fixture(common::unique_dir_at("weave-checked-export-fixed-clock", 123))
        })
    }).collect();
    let roots:Vec<_>=threads.into_iter().map(|t|t.join().unwrap()).collect();
    let unique:std::collections::HashSet<_>=roots.iter().map(|d|d.0.clone()).collect();
    assert_eq!(unique.len(),8);
    for (i,d) in roots.iter().enumerate() {
        assert_eq!(fs::metadata(&d.0).unwrap().permissions().mode()&0o777,0o700);
        fs::write(d.0.join("witness"),i.to_string()).unwrap();
    }
    for (i,d) in roots.iter().enumerate() {
        assert_eq!(fs::read_to_string(d.0.join("witness")).unwrap(),i.to_string());
    }
    eprintln!("ACTUAL_SAME_CLOCK_PARALLEL_FIXTURES 8 private distinct");
}

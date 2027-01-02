use weave_linux_foundation::local_workspace::{Catalog, LocalError, LocalStore, PreviousChange, MAX_ENTRIES};
use std::{fs::{self,File,Permissions}, os::unix::fs::PermissionsExt, path::PathBuf};
struct Dir(PathBuf);
impl Dir {
    fn new()->Self{
        let p=std::env::temp_dir().join(format!("weave-reviewed-{}-{}",std::process::id(),std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
        fs::create_dir(&p).unwrap();Self(p)
    }
    fn path(&self)->PathBuf{self.0.join("data")}
    fn store(&self)->LocalStore{LocalStore::open(self.path()).unwrap()}
    fn pair(&self)->(Vec<u8>,Vec<u8>){(fs::read(self.path().join("catalog")).unwrap(),fs::read(self.path().join("catalog.previous")).unwrap())}
}
impl Drop for Dir{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}

#[test]
fn missing_valid_current_is_explicitly_recovered_without_fake_archive(){
    let d=Dir::new();let s=d.store();let zero=s.load().unwrap();
    let mut c=zero.catalog().clone();let id=c.add("保存的资料").unwrap();let first=s.commit(&zero,&c).unwrap();
    c.add("后来新增").unwrap();s.commit(&first,&c).unwrap();
    let prior=d.pair().1;fs::remove_file(d.path().join("catalog")).unwrap();
    assert_eq!(s.load(),Err(LocalError::MissingCurrent));
    assert_eq!(s.commit(&zero,&c),Err(LocalError::MissingCurrent));
    assert!(!d.path().join("catalog").exists());assert_eq!(fs::read(d.path().join("catalog.previous")).unwrap(),prior);
    let review=s.review_recovery().unwrap();
    let recovered=s.restore_recovery(&review).unwrap();
    assert_eq!(recovered,first);assert_eq!(recovered.catalog().entries()[0].id(),id);
    assert_eq!(d.pair(),(prior.clone(),prior));
    assert!(!fs::read_dir(d.path()).unwrap().any(|e|e.unwrap().file_name().to_string_lossy().starts_with("catalog.corrupt-")));
    assert_eq!(s.review_recovery(),Err(LocalError::NotCorrupt));
}
#[test]
fn first_creation_can_be_reviewed_back_to_empty_without_reusing_id(){
    let d=Dir::new();let s=d.store();let zero=s.load().unwrap();
    assert_eq!(s.review_previous(&zero),Err(LocalError::NoBackup));
    let mut c=zero.catalog().clone();let first_id=c.add("初次添加").unwrap();let first=s.commit(&zero,&c).unwrap();
    let pair=d.pair();let review=s.review_previous(&first).unwrap();
    assert_eq!(review.changes(),[PreviousChange::Remove{id:first_id,name:"初次添加".into()}]);
    assert!(!review.order_changed());assert_eq!(d.pair(),pair);
    let restored=s.restore_reviewed(&review).unwrap();
    assert!(restored.catalog().entries().is_empty());assert_eq!(d.pair().1,pair.0);
    let mut c=restored.catalog().clone();let second=c.add("后来新建").unwrap();assert!(second>first_id);
    assert_eq!(s.commit(&restored,&c).unwrap().catalog().entries()[0].id(),second);
}
#[test]
fn reviewed_valid_restore_has_exact_identity_diff_and_retains_pre_restore(){
    let d=Dir::new();let s=d.store();let zero=s.load().unwrap();let mut c=zero.catalog().clone();
    let a=c.add("原甲").unwrap();let b=c.add("原乙").unwrap();let prev=s.commit(&zero,&c).unwrap();
    c.rename(a,"甲更新").unwrap();c.remove(b).unwrap();let added=c.add("新丙").unwrap();
    let now=s.commit(&prev,&c).unwrap();let pair=d.pair();
    let review=s.review_previous(&now).unwrap();
    assert_eq!(review.changes(),[
        PreviousChange::Rename{id:a,from:"甲更新".into(),to:"原甲".into()},
        PreviousChange::Remove{id:added,name:"新丙".into()},
        PreviousChange::Restore{id:b,name:"原乙".into()}]);
    assert_eq!(d.pair(),pair); // review only
    let restored=s.restore_reviewed(&review).unwrap();
    let actual:Vec<_>=restored.catalog().entries().iter().map(|e|(e.id(),e.name())).collect();
    assert_eq!(actual,[(a,"原甲"),(b,"原乙")]);assert_eq!(d.pair().1,pair.0);
    assert_eq!(s.restore_reviewed(&review),Err(LocalError::Conflict));
    let again=s.review_previous(&restored).unwrap();let former=s.restore_reviewed(&again).unwrap();
    assert_eq!(former.catalog().entries(),now.catalog().entries());
    let mut later=former.catalog().clone();assert!(later.add("后来").unwrap()>added);
}
#[test]
fn stale_current_and_stale_previous_are_both_denied_without_writes(){
    let d=Dir::new();let s=d.store();let zero=s.load().unwrap();let mut c=zero.catalog().clone();
    let a=c.add("A").unwrap();let first=s.commit(&zero,&c).unwrap();
    c.rename(a,"B").unwrap();let second=s.commit(&first,&c).unwrap();
    let review=s.review_previous(&second).unwrap();
    c.rename(a,"C").unwrap();let third=s.commit(&second,&c).unwrap();let pair=d.pair();
    assert_eq!(s.restore_reviewed(&review),Err(LocalError::Conflict));assert_eq!(d.pair(),pair);
    let review=s.review_previous(&third).unwrap();
    // Change only the valid backup, leaving the current exact bytes intact.
    fs::write(d.path().join("catalog.previous"),b"WEAVE_LOCAL_CATALOG_V1\n1001\n1000\tX\n").unwrap();
    let changed=d.pair();assert_eq!(changed.0,pair.0);assert_ne!(changed.1,pair.1);
    assert_eq!(s.restore_reviewed(&review),Err(LocalError::Conflict));assert_eq!(d.pair(),changed);
}
#[test]
fn previous_review_respects_cooperative_writer_lock_and_rejects_insecure_backup(){
    let d=Dir::new();let s=d.store();let zero=s.load().unwrap();let mut c=zero.catalog().clone();
    c.add("A").unwrap();let first=s.commit(&zero,&c).unwrap();let pair=d.pair();
    let review=s.review_previous(&first).unwrap();
    let lock=File::options().read(true).write(true).open(d.path().join("write.lock")).unwrap();lock.try_lock().unwrap();
    assert_eq!(s.review_previous(&first),Err(LocalError::Busy));
    assert_eq!(s.restore_reviewed(&review),Err(LocalError::Busy));assert_eq!(d.pair(),pair);drop(lock);
    let previous=d.path().join("catalog.previous");fs::set_permissions(&previous,Permissions::from_mode(0o644)).unwrap();
    assert_eq!(s.review_previous(&first),Err(LocalError::UnsafePath));
    assert_eq!(s.restore_reviewed(&review),Err(LocalError::UnsafePath));assert_eq!(d.pair(),pair);
}
#[test]
fn missing_current_invalid_backup_read_only_and_even_empty_prior_requires_explicit_recovery(){
    let d=Dir::new();let s=d.store();
    let previous=d.path().join("catalog.previous");
    fs::write(&previous,b"bad prior").unwrap();fs::set_permissions(&previous,Permissions::from_mode(0o600)).unwrap();
    assert_eq!(s.load(),Err(LocalError::NoBackup));assert_eq!(s.review_recovery(),Err(LocalError::NoBackup));
    assert_eq!(fs::read(&previous).unwrap(),b"bad prior");assert!(!d.path().join("catalog").exists());
    fs::write(&previous,b"WEAVE_LOCAL_CATALOG_V1\n1000\n").unwrap();
    assert_eq!(s.load(),Err(LocalError::MissingCurrent));
    let review=s.review_recovery().unwrap();assert!(review.entries().is_empty());
    let empty=s.restore_recovery(&review).unwrap();assert!(empty.catalog().entries().is_empty());
    assert_eq!(d.pair().0,d.pair().1);
    let mut c=empty.catalog().clone();c.add("继续首次保存").unwrap();assert_eq!(s.commit(&empty,&c).unwrap().catalog(),&c);
}
#[test]
fn rollback_review_refuses_equal_previous_and_detects_real_order_change(){
    let d=Dir::new();let s=d.store();let zero=s.load().unwrap();let mut c=zero.catalog().clone();
    let a=c.add("甲").unwrap();let b=c.add("乙").unwrap();let now=s.commit(&zero,&c).unwrap();
    let current=d.pair().0;
    fs::write(d.path().join("catalog.previous"),&current).unwrap();
    let all=d.pair();assert_eq!(s.review_previous(&now),Err(LocalError::NoPreviousChange));assert_eq!(d.pair(),all);
    fs::write(d.path().join("catalog.previous"),format!("WEAVE_LOCAL_CATALOG_V1\n{}\n{}\t乙\n{}\t甲\n",b+1,b,a)).unwrap();
    let review=s.review_previous(&now).unwrap();assert!(review.order_changed());assert!(review.changes().is_empty());
    let after=s.restore_reviewed(&review).unwrap();
    assert_eq!(after.catalog().entries().iter().map(|e|e.id()).collect::<Vec<_>>(),[b,a]);
}
#[test]
fn local_name_projection_is_case_insensitive_stable_and_never_changes_export(){
    let mut c=Catalog::default();let a=c.add("Alpha 项目").unwrap();let b=c.add("Beta").unwrap();let g=c.add("项目 Γ").unwrap();
    for i in 0..MAX_ENTRIES-3{c.add(&format!("测试 {i}")).unwrap();}
    let before=c.clone();let exported=c.export_labels();
    assert_eq!(c.matching_ids("  ALPHA  "),[a]);assert_eq!(c.matching_ids("项目"),[a,g]);assert_eq!(c.matching_ids("β"),Vec::<u32>::new());assert_eq!(c.matching_ids("γ"),[g]);
    assert_eq!(c.matching_ids("   ").len(),MAX_ENTRIES);assert!(c.matching_ids("no match").is_empty());
    assert_eq!(c,before);assert_eq!(c.export_labels(),exported);
    c.rename(g,"其他").unwrap();assert_eq!(c.matching_ids("项目"),[a]);
    assert_eq!(c.matching_ids("beta"),[b]);assert_eq!(c.entries()[2].id(),g);
}

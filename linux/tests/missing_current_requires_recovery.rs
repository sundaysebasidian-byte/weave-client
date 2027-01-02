use weave_linux_foundation::local_workspace::LocalStore;
use std::{fs,path::PathBuf};
struct Dir(PathBuf);
impl Drop for Dir{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
#[test]
fn actual_missing_current_preserves_recoverable_previous_instead_of_showing_empty(){
    let base=std::env::temp_dir().join(format!("weave-missing-current-{}-{}",std::process::id(),std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
    fs::create_dir(&base).unwrap();let root=Dir(base);
    let p=root.0.join("isolated");let store=LocalStore::open(p.clone()).unwrap();
    let first=store.load().unwrap();let mut catalog=first.catalog().clone();
    catalog.add("保留的一份资料").unwrap();let a=store.commit(&first,&catalog).unwrap();
    catalog.add("新增的一份资料").unwrap();store.commit(&a,&catalog).unwrap();
    let prior=fs::read(p.join("catalog.previous")).unwrap();
    fs::remove_file(p.join("catalog")).unwrap();
    let actual=store.load();
    if let Ok(ref value)=actual {eprintln!("ACTUAL_MISSING_CURRENT_OPENED_AS_COUNT {}",value.catalog().entries().len());}
    assert!(actual.is_err(),"A missing current file with an intact prior catalog must not masquerade as a fresh empty catalog");
    assert_eq!(fs::read(p.join("catalog.previous")).unwrap(),prior);
    assert!(!p.join("catalog").exists());
}

mod common;
use weave_linux_foundation::local_workspace::{LocalError,LocalStore};
use std::{fs::{self,File},path::PathBuf,process::{self,Command},time::{Duration,Instant},thread,sync::{Mutex,MutexGuard}};
// Real independent child processes must remain independent of product policy.
 // Serializing only the parent IPC test cases avoids a sibling fork briefly
 // inheriting an unrelated open flock before CLOEXEC closes it. No Busy
 // retry/relaxation: each original assertion and real child stays intact.
static TEST_SERIAL:Mutex<()>=Mutex::new(());
fn serial()->MutexGuard<'static,()>{TEST_SERIAL.lock().unwrap()}
struct Dir(PathBuf);
impl Drop for Dir{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
impl Dir{fn new()->Self{
 Self(common::unique_dir("weave-catalog-history-ipc"))
}}
fn fixture()->(Dir,LocalStore){
 let d=Dir::new();let store=LocalStore::open(d.0.join("store")).unwrap();
 let zero=store.load().unwrap();let mut c=zero.catalog().clone();let id=c.add("Original").unwrap();
 let first=store.commit(&zero,&c).unwrap();c.rename(id,"Current").unwrap();store.commit(&first,&c).unwrap();
 (d,store)
}
fn child(d:&Dir,mode:&str)->Command{
 let mut c=Command::new(std::env::current_exe().unwrap());
 c.args(["--ignored","--exact","private_child","--nocapture"]).env("WEAVE_CATALOG_CHILD_ROOT",&d.0).env("WEAVE_CATALOG_CHILD_MODE",mode);c
}
#[test]
#[ignore = "only explicit child in owned synthetic fixture"]
fn private_child(){
 let root=PathBuf::from(std::env::var_os("WEAVE_CATALOG_CHILD_ROOT").unwrap());assert!(root.file_name().unwrap().to_str().unwrap().starts_with("weave-catalog-history-ipc-"));
 match std::env::var("WEAVE_CATALOG_CHILD_MODE").unwrap().as_str(){
  "rewrite"=>{
   let s=LocalStore::open(root.join("store")).unwrap();let cur=s.load().unwrap();
   let mut c=cur.catalog().clone();let id=c.entries()[0].id();c.rename(id,"Other process").unwrap();s.commit(&cur,&c).unwrap();
  },
  "lock"=>{
   let f=File::options().read(true).write(true).open(root.join("store/write.lock")).unwrap();f.try_lock().unwrap();
   fs::write(root.join("ready"),b"locked").unwrap();let end=Instant::now()+Duration::from_secs(4);
   while Instant::now()<end {if root.join("release").is_file(){return;}thread::sleep(Duration::from_millis(10));}
   panic!("parent did not release fixture in time");
  },
  "crash"=>{
   let f=File::options().read(true).write(true).open(root.join("store/write.lock")).unwrap();f.try_lock().unwrap();
   // Actual independent process exits without destructors. The kernel must release
   // the cooperative file lock; no data write occurs in this synthetic child.
   process::exit(17);
  },
  _=>panic!("unknown synthetic child mode")
 }
}
#[test]
fn separate_process_change_invalidates_review() {
 let _serial=serial();
 let(d,s)=fixture();let current=s.load().unwrap();let review=s.review_previous(&current).unwrap();
 assert!(child(&d,"rewrite").status().unwrap().success());
 let actual=s.load().unwrap();assert_eq!(actual.catalog().entries()[0].name(),"Other process");
 let a=fs::read(d.0.join("store/catalog")).unwrap();let b=fs::read(d.0.join("store/catalog.previous")).unwrap();
 assert_eq!(s.restore_reviewed(&review),Err(LocalError::Conflict));
 assert_eq!(fs::read(d.0.join("store/catalog")).unwrap(),a);assert_eq!(fs::read(d.0.join("store/catalog.previous")).unwrap(),b);
}
#[test]
fn real_child_lock_retires_and_review_requires_fresh_bytes(){
 let _serial=serial();
 let(d,s)=fixture();let current=s.load().unwrap();let review=s.review_previous(&current).unwrap();let mut worker=child(&d,"lock").spawn().unwrap();
 let deadline=Instant::now()+Duration::from_secs(3);
 while !d.0.join("ready").is_file() && Instant::now()<deadline {thread::sleep(Duration::from_millis(10))}
 assert_eq!(fs::read(d.0.join("ready")).unwrap(),b"locked");
 assert_eq!(s.review_previous(&current),Err(LocalError::Busy));assert_eq!(s.restore_reviewed(&review),Err(LocalError::Busy));
 fs::write(d.0.join("release"),b"done").unwrap();assert!(worker.wait().unwrap().success());
 assert_eq!(s.restore_reviewed(&review).unwrap().catalog().entries()[0].name(),"Original");
}
#[test]
fn independent_process_exit_releases_lock_without_writing_data(){
 let _serial=serial();
 let(d,s)=fixture();let current=s.load().unwrap();
 let a=fs::read(d.0.join("store/catalog")).unwrap();let b=fs::read(d.0.join("store/catalog.previous")).unwrap();
 assert_eq!(child(&d,"crash").status().unwrap().code(),Some(17));
 assert_eq!(s.load().unwrap(),current);assert_eq!(fs::read(d.0.join("store/catalog")).unwrap(),a);assert_eq!(fs::read(d.0.join("store/catalog.previous")).unwrap(),b);
 assert_eq!(s.review_previous(&current).unwrap().changes().len(),1);
}

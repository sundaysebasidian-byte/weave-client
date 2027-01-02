//! Private network-none relay acceptance only. This is not an address-
//! accepting proxy or production config parser: the stub can connect solely
//! to one locally allocated synthetic origin and one fixed HTTP path.
use super::*;

struct RelayConfig { listener:u16, upstream:u16 }
impl RelayConfig {
    fn new(listener:u16,upstream:u16)->Result<Self>{
        if listener==0||upstream==0||listener==upstream{return Err("invalid private relay fixture ports");}
        Ok(Self{listener,upstream})
    }
    fn encode(&self)->String{
        format!("mixed-port: {}\nallow-lan: false\nbind-address: 127.0.0.1\nmode: rule\nlog-level: error\nipv6: false\ntun:\n  enable: false\ndns:\n  enable: false\nproxies:\n  - name: WEAVE-LOCAL-UPSTREAM\n    type: http\n    server: 127.0.0.1\n    port: {}\nrules:\n  - MATCH,WEAVE-LOCAL-UPSTREAM\n",self.listener,self.upstream)
    }
}

struct FixedUpstream {
    port:u16,
    accepted:Arc<AtomicUsize>,
    forwarded:Arc<AtomicUsize>,
    refused:Arc<AtomicUsize>,
    wrong_target:Arc<AtomicUsize>,
    reject_all:Arc<AtomicBool>,
    stop:Arc<AtomicBool>,
    thread:Option<thread::JoinHandle<()>>,
}
fn timeouts(stream:&TcpStream)->std::io::Result<()>{
    stream.set_read_timeout(Some(Duration::from_millis(750)))?;
    stream.set_write_timeout(Some(Duration::from_millis(750)))
}
fn read_exact_head(stream:&mut TcpStream)->std::io::Result<Vec<u8>>{
    let mut head=Vec::new();
    let mut buffer=[0u8;256];
    while head.len()<2048{
        let n=stream.read(&mut buffer)?;
        if n==0{break;}
        head.extend_from_slice(&buffer[..n]);
        if let Some(end)=head.windows(4).position(|w|w==b"\r\n\r\n"){
            if end+4==head.len()&&head.len()<=2048{return Ok(head);}
            break;
        }
    }
    Err(std::io::Error::new(std::io::ErrorKind::InvalidData,"bounded header not confirmed"))
}
impl FixedUpstream {
    fn new(fixed_origin:u16)->Result<Self>{
        let listener=TcpListener::bind(endpoint(0)).map_err(fail)?;
        let port=listener.local_addr().map_err(fail)?.port();
        listener.set_nonblocking(true).map_err(fail)?;
        let accepted=Arc::new(AtomicUsize::new(0));
        let forwarded=Arc::new(AtomicUsize::new(0));
        let refused=Arc::new(AtomicUsize::new(0));
        let wrong_target=Arc::new(AtomicUsize::new(0));
        let reject_all=Arc::new(AtomicBool::new(false));
        let stop=Arc::new(AtomicBool::new(false));
        let (a,f,r,w,reject,done)=(accepted.clone(),forwarded.clone(),refused.clone(),wrong_target.clone(),reject_all.clone(),stop.clone());
        let thread=thread::spawn(move ||{
            while !done.load(Ordering::Acquire){
                let (mut peer,address)=match listener.accept(){
                    Ok(value)=>value,
                    Err(e) if e.kind()==std::io::ErrorKind::WouldBlock=>{thread::sleep(Duration::from_millis(10));continue;},
                    Err(_)=>break,
                };
                if !address.ip().is_loopback()||timeouts(&peer).is_err(){continue;}
                let result=(||->std::io::Result<()>{
                    let request=read_exact_head(&mut peer)?;
                    let target=format!("CONNECT 127.0.0.1:{fixed_origin} HTTP/1.1\r\n");
                    if !request.starts_with(target.as_bytes()){
                        w.fetch_add(1,Ordering::Release);
                        peer.write_all(b"HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")?;
                        return Ok(());
                    }
                    a.fetch_add(1,Ordering::Release);
                    if reject.load(Ordering::Acquire){
                        r.fetch_add(1,Ordering::Release);
                        peer.write_all(b"HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")?;
                        return Ok(());
                    }
                    peer.write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")?;
                    let tunneled=read_exact_head(&mut peer)?;
                    if !tunneled.starts_with(format!("GET {REQUEST_PATH} ").as_bytes()){
                        return Err(std::io::Error::new(std::io::ErrorKind::InvalidData,"unexpected fixed fixture request"));
                    }
                    // Deliberately ignore all peer-provided destination data.
                    // Forward a single known request to a fixed local origin.
                    let mut origin=TcpStream::connect_timeout(&endpoint(fixed_origin).into(),Duration::from_millis(500))?;
                    timeouts(&origin)?;
                    write!(origin,"GET {REQUEST_PATH} HTTP/1.1\r\nHost: 127.0.0.1:{fixed_origin}\r\nConnection: close\r\n\r\n")?;
                    let mut response=Vec::new();
                    origin.take(4097).read_to_end(&mut response)?;
                    if response.len()>4096||!valid_response(&response){
                        return Err(std::io::Error::new(std::io::ErrorKind::InvalidData,"invalid fixed origin response"));
                    }
                    peer.write_all(&response)?;
                    f.fetch_add(1,Ordering::Release);
                    Ok(())
                })();
                if result.is_err(){eprintln!("WEAVE_LOCAL_RELAY_FIXTURE_REQUEST_UNCONFIRMED bounded-fixed-request");}
            }
        });
        Ok(Self{port,accepted,forwarded,refused,wrong_target,reject_all,stop,thread:Some(thread)})
    }
    fn counts(&self)->(usize,usize,usize,usize){
        (self.accepted.load(Ordering::Acquire),self.forwarded.load(Ordering::Acquire),self.refused.load(Ordering::Acquire),self.wrong_target.load(Ordering::Acquire))
    }
}
impl Drop for FixedUpstream {
    fn drop(&mut self){
        self.stop.store(true,Ordering::Release);
        if let Some(thread)=self.thread.take(){let _=thread.join();}
    }
}
fn fixed_wrong_target_check(listener:u16,wrong:u16)->Result<()>{
    let mut stream=TcpStream::connect_timeout(&endpoint(listener).into(),Duration::from_millis(700)).map_err(fail)?;
    timeouts(&stream).map_err(fail)?;
    write!(stream,"GET http://127.0.0.1:{wrong}{REQUEST_PATH} HTTP/1.1\r\nHost: 127.0.0.1:{wrong}\r\nConnection: close\r\n\r\n").map_err(fail)?;
    let mut response=Vec::new();
    stream.set_read_timeout(Some(Duration::from_secs(7))).map_err(fail)?;
    stream.take(4097).read_to_end(&mut response).map_err(|_|"wrong-target probe completion unconfirmed")?;
    if response.len()>4096||valid_response(&response){return Err("wrong fixed target returned origin response");}
    Ok(())
}

pub(super) fn run()->Result<()>{
    let core=VerifiedCore::open_installed(Isolation::verify()?)?;
    let workspace=Workspace::create()?;
    let origin=Origin::new()?;
    let upstream=FixedUpstream::new(origin.port)?;
    let mut listener=reserve_port()?;
    while listener==origin.port||listener==upstream.port{listener=reserve_port()?;}
    let config=RelayConfig::new(listener,upstream.port)?;
    let configuration=workspace.0.join("relay.yaml");
    installed_private_write(&configuration,config.encode().as_bytes())?;
    let mut model=DesktopState::new();
    model.request(Request::Select(Some(LocalTestProfile::A.id())));
    let Some((attempt,mut child))=launch(&mut model,&core,&workspace.0,ConfigInput::Workspace(&configuration),listener,&StartControl::new(),StartPolicy::Normal)?
        else{return Err("private installed relay startup cancelled");};
    if model.presentation().phase!=Phase::ReadyUnverified{return Err("relay readiness misrepresented");}
    let before=origin.requests();let initial=upstream.counts();
    check(&mut model,&core,&mut child,listener,&origin)?;
    let after=upstream.counts();
    if origin.requests()!=before+1||after!=(initial.0+1,initial.1+1,initial.2,initial.3){
        return Err("positive relay path not proven by exact upstream and origin counters");
    }
    println!("WEAVE_INSTALLED_RELAY_PATH_OK actual-fixed-connect actual-origin-response same-owned-listener");
    // The pinned upstream retries the same proxy dial at most ten times
    // within a five-second TCP context. A single 503 is not an outage.
    // Hold the refusal until the actual client has observed terminal EOF.
    upstream.reject_all.store(true,Ordering::Release);
    let before=origin.requests();let initial=upstream.counts();
    let outcome=check_observed(&mut model,&core,&mut child,listener,&origin,Duration::from_secs(7),true);
    let after=upstream.counts();
    let attempts=after.0.saturating_sub(initial.0);
    let refusals=after.2.saturating_sub(initial.2);
    if outcome!=Err("local fixture response did not verify")||origin.requests()!=before
        ||!(1..=10).contains(&attempts)||attempts!=refusals||after.1!=initial.1||after.3!=initial.3
        ||model.presentation().phase!=Phase::ReadyUnverified||child.poll()?.is_some(){
        eprintln!("WEAVE_INSTALLED_RELAY_REFUSAL_UNCONFIRMED attempts={attempts} refusals={refusals} origin_delta={} forwarded_delta={} outcome={outcome:?}",origin.requests().saturating_sub(before),after.1.saturating_sub(initial.1));
        return Err("upstream refusal bypassed or misrepresented");
    }
    upstream.reject_all.store(false,Ordering::Release);
    println!("WEAVE_INSTALLED_RELAY_REFUSAL_OK actual-upstream-503 no-direct-origin-request same-owned-child attempts={attempts}");
    let inert=TcpListener::bind(endpoint(0)).map_err(fail)?;
    inert.set_nonblocking(true).map_err(fail)?;
    let wrong=inert.local_addr().map_err(fail)?.port();
    let before=origin.requests();let initial=upstream.counts();
    let inode=child.owned_listener(listener)?.filter(|inode|child.ready_inode==Some(*inode)).ok_or("wrong-target owned listener unconfirmed")?;
    fixed_wrong_target_check(listener,wrong)?;
    let after=upstream.counts();let attempts=after.3.saturating_sub(initial.3);
    if !(1..=10).contains(&attempts)||after.0!=initial.0||after.1!=initial.1||after.2!=initial.2||origin.requests()!=before
        ||child.owned_listener(listener)?!=Some(inode)
        ||!matches!(inert.accept(),Err(e) if e.kind()==std::io::ErrorKind::WouldBlock){
        eprintln!("WEAVE_INSTALLED_RELAY_TARGET_UNCONFIRMED wrong_attempts={attempts} origin_delta={}",origin.requests().saturating_sub(before));
        return Err("wrong target was not refused by fixed upstream before any direct request");
    }
    drop(inert);
    println!("WEAVE_INSTALLED_RELAY_TARGET_REFUSED fixed-upstream-rejected inert-listener-uncontacted");
    let before=origin.requests();let initial=upstream.counts();
    check(&mut model,&core,&mut child,listener,&origin)?;
    if origin.requests()!=before+1||upstream.counts()!=(initial.0+1,initial.1+1,initial.2,initial.3)
        ||model.presentation().phase!=Phase::Verified{return Err("same-owned relay did not recover");}
    if model.request(Request::Stop)!=Effect::Stop(attempt){return Err("relay stop identity changed");}
    child.stop()?;
    if child.poll()?.is_none()||!listener_closed(listener){return Err("relay child/listener cleanup unconfirmed");}
    model.observe(Event::RuntimeEnded(attempt));
    if model.presentation().phase!=Phase::Idle{return Err("relay model remained active");}
    core.revalidate()?;
    require_port_free(listener)?;
    let upstream_port=upstream.port;let origin_port=origin.port;
    drop(upstream);drop(origin);
    if !listener_closed(upstream_port)||!listener_closed(origin_port){return Err("synthetic relay listener remained");}
    println!("WEAVE_INSTALLED_RELAY_NATIVE_GREEN fixed-loopback-upstream no-direct-fallback wrong-target-refused same-child-recovery all-listeners-closed");
    Ok(())
}

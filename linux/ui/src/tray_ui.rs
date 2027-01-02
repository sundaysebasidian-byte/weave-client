//! Opt-in local desktop tray. No background hiding before an actual registered
//! StatusNotifierHost and item are observed. No network, credentials or core control.
use gtk::{gio, glib, prelude::*};
use glib::variant::ToVariant;
use std::{cell::{Cell,RefCell},fs,io,path::{Path,PathBuf},rc::{Rc, Weak}, time::{Duration, Instant}};
use super::Preferences;

const WATCHER: &str = "org.kde.StatusNotifierWatcher";
const WATCHER_PATH: &str = "/StatusNotifierWatcher";
const ITEM_PATH: &str = "/StatusNotifierItem";
const ITEM: &str = "org.kde.StatusNotifierItem";
const XML: &str = r#"<node><interface name="org.kde.StatusNotifierItem">
  <method name="Activate"><arg name="x" type="i" direction="in"/><arg name="y" type="i" direction="in"/></method>
  <method name="SecondaryActivate"><arg name="x" type="i" direction="in"/><arg name="y" type="i" direction="in"/></method>
  <method name="ContextMenu"><arg name="x" type="i" direction="in"/><arg name="y" type="i" direction="in"/></method>
  <method name="Scroll"><arg name="delta" type="i" direction="in"/><arg name="orientation" type="s" direction="in"/></method>
  <property name="Category" type="s" access="read"/>
  <property name="Id" type="s" access="read"/>
  <property name="Title" type="s" access="read"/>
  <property name="Status" type="s" access="read"/>
  <property name="WindowId" type="i" access="read"/>
  <property name="IconName" type="s" access="read"/>
  <property name="IconPixmap" type="a(iiay)" access="read"/>
  <property name="OverlayIconName" type="s" access="read"/>
  <property name="OverlayIconPixmap" type="a(iiay)" access="read"/>
  <property name="AttentionIconName" type="s" access="read"/>
  <property name="AttentionIconPixmap" type="a(iiay)" access="read"/>
  <property name="AttentionMovieName" type="s" access="read"/>
  <property name="ToolTip" type="(sa(iiay)ss)" access="read"/>
  <property name="ItemIsMenu" type="b" access="read"/>
  <signal name="NewTitle"/><signal name="NewIcon"/><signal name="NewAttentionIcon"/>
  <signal name="NewOverlayIcon"/><signal name="NewToolTip"/><signal name="NewStatus"><arg name="status" type="s"/></signal>
</interface></node>"#;

type Pixmaps = Vec<(i32, i32, Vec<u8>)>;

// Same original project geometry as prototype-icon.svg, in the specified ARGB32
// network byte order. Small deterministic raster avoids an additional icon loader.
fn icon(size: i32) -> (i32, i32, Vec<u8>) {
    let mut points = vec![(20.0_f64, 76.0_f64), (52.0, 76.0)];
    for (a,b,c,d) in [
        ((52.0,76.0),(65.0,76.0),(79.0,66.0),(79.0,51.0)),
        ((79.0,51.0),(79.0,39.0),(67.0,34.0),(58.0,40.0)),
        ((58.0,40.0),(43.0,49.0),(48.0,76.0),(76.0,76.0)),
    ] {
        for n in 1..=20 {
            let t = n as f64 / 20.0;
            let u = 1.0 - t;
            points.push((u*u*u*a.0+3.0*u*u*t*b.0+3.0*u*t*t*c.0+t*t*t*d.0,
                         u*u*u*a.1+3.0*u*u*t*b.1+3.0*u*t*t*c.1+t*t*t*d.1));
        }
    }
    points.push((108.0,76.0));
    let mut argb = Vec::with_capacity((size*size*4) as usize);
    for y in 0..size {
        for x in 0..size {
            let (mut samples, mut gray) = (0_u32, 0_u32);
            for sy in 0..2 { for sx in 0..2 {
                let px = (x as f64 + (sx as f64+0.5)/2.0)*128.0/size as f64;
                let py = (y as f64 + (sy as f64+0.5)/2.0)*128.0/size as f64;
                let dx = (px-64.0).abs();
                let dy = (py-64.0).abs();
                if (dx-34.0).max(0.0).powi(2)+(dy-34.0).max(0.0).powi(2)>26.0*26.0 { continue; }
                samples += 1;
                let ink = points.windows(2).any(|p| {
                    let (ax,ay)=p[0]; let (bx,by)=p[1];
                    let (vx,vy)=(bx-ax,by-ay);
                    let t=(((px-ax)*vx+(py-ay)*vy)/(vx*vx+vy*vy).max(1e-12)).clamp(0.0,1.0);
                    (px-ax-t*vx).powi(2)+(py-ay-t*vy).powi(2)<=2.5*2.5
                });
                gray += if ink { 250 } else { 23 };
            }}
            let alpha = (samples*255/4) as u8;
            let rgb = if samples == 0 { 0 } else { (gray/samples) as u8 };
            argb.extend_from_slice(&[alpha,rgb,rgb,rgb]);
        }
    }
    (size,size,argb)
}

// Separate versioned local preference; old application builds ignore this
// file and keep their original exit behavior. Unknown/unsafe bytes never hide.
const CLOSE_HIDE:&[u8]=b"WEAVE_TRAY_CLOSE_V1\nhide\n";
const CLOSE_EXIT:&[u8]=b"WEAVE_TRAY_CLOSE_V1\nexit\n";
fn read_close_policy(path:&Path)->io::Result<Option<bool>>{
    match Preferences::read_private_bytes(path)?{
        None=>Ok(None),
        Some(raw) if raw==CLOSE_HIDE=>Ok(Some(true)),
        Some(raw) if raw==CLOSE_EXIT=>Ok(Some(false)),
        _=>Err(io::Error::new(io::ErrorKind::InvalidData,"invalid tray close preference")),
    }
}
fn save_close_policy(path:&Path,hide:bool)->io::Result<()>{
    let parent=Preferences::prepare_parent(path)?;
    let _lock=Preferences::acquire_lock(parent)?;
    let current=read_close_policy(path)?;
    if current==Some(hide){return Ok(());}
    let temp=parent.join(format!(".tray-close-{}-{}.tmp",std::process::id(),Preferences::unique()?));
    Preferences::write_new(&temp,if hide{CLOSE_HIDE}else{CLOSE_EXIT})?;
    let result=fs::rename(&temp,path).and_then(|_|fs::File::open(parent)?.sync_all());
    if result.is_err(){let _=fs::remove_file(temp);}
    result?;
    if read_close_policy(path)?!=Some(hide){return Err(io::Error::new(io::ErrorKind::InvalidData,"tray close preference not confirmed"));}
    Ok(())
}

struct State {
    connection: Option<gio::DBusConnection>,
    watcher_cleanup: Option<Box<dyn FnOnce()>>,
    pending: bool,
    hidden: bool,
    generation: u64,
    hide_epoch: u64,
    window: glib::WeakRef<gtk::ApplicationWindow>,
}
struct Inner {
    state: RefCell<State>,
    status: gtk::Label,
    enable: gtk::Button,
    hide: gtk::Button,
    disable: gtk::Button,
    policy:gtk::CheckButton,
    policy_status:gtk::Label,
    policy_path:Option<PathBuf>,
    close_to_tray:Cell<bool>,
    policy_sync:Cell<bool>,
    policy_valid:Cell<bool>,
    quit_requested:Cell<bool>,
}
#[derive(Clone)]
pub struct Tray(Rc<Inner>);
fn log(message: &str) {
    if std::env::var("WEAVE_UI_SMOKE").ok().is_some_and(|s| s.starts_with("tray-")) {
        eprintln!("WEAVE_TRAY_{message}");
    }
}
impl Inner {
    fn buttons(&self) {
        let s=self.state.borrow();
        let active=s.connection.is_some();
        self.enable.set_sensitive(!active && !s.pending);
        self.hide.set_sensitive(active && !s.pending && !s.hidden);
        self.disable.set_sensitive(active && !s.pending);
        self.policy.set_sensitive(self.policy_valid.get());
    }
    fn policy_feedback(&self){
        self.policy_status.set_text(if self.close_to_tray.get(){
            "已记住：窗口启动时可见；仅托盘宿主已确认时关闭窗口才收起。Ctrl+Q 始终退出。"
        }else{"关闭窗口退出；也可主动启用并收起本次托盘。"});
    }
    fn policy_changed(&self,hide:bool){
        if self.policy_sync.get(){return;}
        let result=self.policy_path.as_deref().ok_or_else(||io::Error::new(io::ErrorKind::NotFound,"no preferences path"))
            .and_then(|path|save_close_policy(path,hide));
        match result{
            Ok(())=>{
                self.close_to_tray.set(hide);self.policy_feedback();
                if hide&&self.enable.is_sensitive(){self.enable.emit_clicked();}
            }
            Err(_)=>{
                self.close_to_tray.set(false);
                self.policy_sync.set(true);self.policy.set_active(false);self.policy_sync.set(false);
                self.policy_status.set_text("关闭偏好未确认，本次关闭将退出。未覆盖无法读取的资料；下次启动重新核验。");
            }
        }
    }
    fn may_close_to_tray(&self)->bool{
        self.close_to_tray.get()&&self.policy_path.as_deref()
            .is_some_and(|path|matches!(read_close_policy(path),Ok(Some(true))))&&self.state.borrow().connection.is_some()
    }
    fn show(&self) {
        let window = {
            let mut s=self.state.borrow_mut();
            s.hidden=false;
            s.hide_epoch=s.hide_epoch.wrapping_add(1);
            if s.connection.is_some() && s.pending {s.pending=false;}
            s.window.upgrade()
        };
        if let Some(window)=window { window.present(); }
        self.buttons();
        log("WINDOW_PRESENTED");
    }
    fn disconnect(&self, reason: &str, restore: bool) {
        let (connection,watcher) = {
            let mut s=self.state.borrow_mut();
            s.generation=s.generation.wrapping_add(1);
            s.pending=false;
            s.hidden=false;
            (s.connection.take(),s.watcher_cleanup.take())
        };
        if let Some(cleanup)=watcher { cleanup(); }
        if restore { self.show(); }
        self.status.set_text(reason);
        self.buttons();
        if let Some(c)=connection {
            glib::MainContext::default().spawn_local(async move { let _=c.close_future().await; });
        }
    }
    fn hide(&self) {
        let window = {
            let mut s=self.state.borrow_mut();
            if s.connection.is_none() || s.pending { return; }
            s.hidden=true;
            s.hide_epoch=s.hide_epoch.wrapping_add(1);
            s.window.upgrade()
        };
        if let Some(window)=window { window.set_visible(false); }
        self.buttons();
        log("WINDOW_HIDDEN");
    }
}
async fn watcher_owner(c: &gio::DBusConnection) -> Option<String> {
    c.call_future(Some("org.freedesktop.DBus"), "/org/freedesktop/DBus", "org.freedesktop.DBus",
        "GetNameOwner", Some(&(WATCHER,).to_variant()), None, gio::DBusCallFlags::NO_AUTO_START, 1200)
        .await.ok()?.get::<(String,)>().map(|x| x.0)
}
async fn watcher_prop(c: &gio::DBusConnection, owner: &str, name: &str) -> Option<glib::Variant> {
    c.call_future(Some(owner),WATCHER_PATH,"org.freedesktop.DBus.Properties","Get",
        Some(&(WATCHER,name).to_variant()), None, gio::DBusCallFlags::NO_AUTO_START, 1200)
        .await.ok()?.get::<(glib::Variant,)>().map(|x| x.0)
}
async fn host_present(c: &gio::DBusConnection, owner: &str) -> bool {
    watcher_prop(c,owner,"IsStatusNotifierHostRegistered").await.and_then(|v| v.get::<bool>())==Some(true)
}
async fn item_present(c: &gio::DBusConnection, owner: &str) -> bool {
    let Some(unique)=c.unique_name() else { return false; };
    let Some(items)=watcher_prop(c,owner,"RegisteredStatusNotifierItems").await.and_then(|v| v.get::<Vec<String>>()) else { return false; };
    let path=format!("{unique}{ITEM_PATH}");
    items.iter().any(|s| s==&path || s.as_str()==unique.as_str())
}
fn fail_if_current(inner: &Inner, generation: u64, message: &str) {
    if inner.state.borrow().generation==generation {
        inner.disconnect(message,true);
        log("UNAVAILABLE");
    }
}
fn lost_if_current(weak: &Weak<Inner>, generation: u64) {
    let Some(inner)=weak.upgrade() else { return; };
    if inner.state.borrow().generation==generation {
        inner.disconnect("桌面托盘宿主已失去，原窗口已恢复。",true);
        log("HOST_LOST_RESTORED");
    }
}
async fn register(weak: Weak<Inner>, generation: u64) {
    let Some(inner)=weak.upgrade() else { return; };
    // Only an existing local Unix session bus, never network transports or autolaunch.
    let Some(address)=std::env::var("DBUS_SESSION_BUS_ADDRESS").ok()
        .filter(|s| s.starts_with("unix:") && !s.contains(';')) else {
        fail_if_current(&inner,generation,"没有可用的本地桌面会话。窗口保持可见。");
        return;
    };
    let flags=gio::DBusConnectionFlags::AUTHENTICATION_CLIENT | gio::DBusConnectionFlags::MESSAGE_BUS_CONNECTION;
    let Ok(c)=gio::DBusConnection::for_address_future(&address,flags,None).await else {
        fail_if_current(&inner,generation,"无法访问本地桌面会话。窗口保持可见。"); return;
    };
    c.set_exit_on_close(false);
    let Some(owner)=watcher_owner(&c).await else {
        let _=c.close_future().await;
        fail_if_current(&inner,generation,"未检测到托盘宿主。窗口保持可见。"); return;
    };
    if !host_present(&c,&owner).await {
        let _=c.close_future().await;
        fail_if_current(&inner,generation,"桌面没有可用托盘宿主。窗口保持可见。"); return;
    }
    let info=gio::DBusNodeInfo::for_xml(XML).expect("static tray schema").lookup_interface(ITEM).expect("tray interface");
    let pixmaps: Pixmaps=vec![icon(16),icon(32)];
    let icon_variant=pixmaps.to_variant();
    let empty_variant=Pixmaps::new().to_variant();
    let tooltip=("".to_owned(),pixmaps,"Weave Linux".to_owned(),"仅本地原型".to_owned()).to_variant();
    let item_weak=weak.clone();
    let reg=c.register_object(ITEM_PATH,&info)
        .property(move |_,_,_,_,name| match name {
            "Category"=>"ApplicationStatus".to_variant(),
            "Id"=>"weave-linux-prototype".to_variant(),
            "Title"=>"Weave Linux (本地原型)".to_variant(),
            "Status"=>"Active".to_variant(),
            "WindowId"=>0_i32.to_variant(),
            "IconPixmap"=>icon_variant.clone(),
            "OverlayIconPixmap"|"AttentionIconPixmap"=>empty_variant.clone(),
            "ToolTip"=>tooltip.clone(),
            "ItemIsMenu"=>false.to_variant(),
            _=>"".to_variant(),
        })
        .method_call(move |_,_,_,_,method,_,invocation| {
            if matches!(method,"Activate"|"SecondaryActivate"|"ContextMenu") {
                if let Some(inner)=item_weak.upgrade() {
                    if inner.state.borrow().generation==generation { inner.show(); }
                }
            }
            invocation.return_value(None);
        }).build();
    if reg.is_err() {
        let _=c.close_future().await;
        fail_if_current(&inner,generation,"本地托盘图标注册失败。窗口保持可见。"); return;
    }
    let registered=c.call_future(Some(&owner),WATCHER_PATH,WATCHER,"RegisterStatusNotifierItem",
        Some(&(ITEM_PATH,).to_variant()),None,gio::DBusCallFlags::NO_AUTO_START,1200).await.is_ok();
    if !registered || !host_present(&c,&owner).await || !item_present(&c,&owner).await {
        let _=c.close_future().await;
        fail_if_current(&inner,generation,"托盘宿主未确认图标。窗口保持可见。"); return;
    }
    if inner.state.borrow().generation!=generation {
        let _=c.close_future().await; return;
    }
    // Name watch includes bus closure; the hidden-only bounded fallback below
    // also checks host registration in case a desktop omits its change signal.
    let appear_weak=weak.clone();
    let old_owner=owner.clone();
    let vanish_weak=weak.clone();
    let watcher=gio::bus_watch_name_on_connection(&c,WATCHER,gio::BusNameWatcherFlags::NONE,
        move |_,_,new_owner| { if new_owner!=old_owner { lost_if_current(&appear_weak,generation); } },
        move |_,_| lost_if_current(&vanish_weak,generation));
    let host_weak=weak.clone();
    let subscription=c.subscribe_to_signal(Some(&owner),Some(WATCHER),Some("StatusNotifierHostUnregistered"),
        Some(WATCHER_PATH),None,gio::DBusSignalFlags::NONE,
        move |_| lost_if_current(&host_weak,generation));
    // gio 0.21 exposes two different WatcherId types; keep the actual
    // inferred watcher token in a one-shot cleanup closure.
    let cleanup: Box<dyn FnOnce()>=Box::new(move || { gio::bus_unwatch_name(watcher); drop(subscription); });
    // One final owner check closes the subscription-registration race.
    if watcher_owner(&c).await.as_deref()!=Some(owner.as_str()) || !host_present(&c,&owner).await {
        cleanup();
        let _=c.close_future().await;
        fail_if_current(&inner,generation,"托盘宿主已离开。窗口保持可见。"); return;
    }
    {
        let mut s=inner.state.borrow_mut();
        if s.generation!=generation { drop(s); cleanup(); let _=c.close_future().await; return; }
        s.connection=Some(c);
        s.watcher_cleanup=Some(cleanup);
        s.pending=false;
    }
    inner.status.set_text("已确认桌面托盘图标。可以主动收起；关闭行为见下方设置。");
    inner.buttons();
    log("REGISTERED_REAL_HOST");
}
impl Tray {
    pub fn build() -> (gtk::Box,Self) {
        let card=super::card(10);
        card.append(&super::section_title("桌面托盘"));
        card.append(&super::label("仅用于显示和恢复本地原型窗口，不会运行网络服务或改变系统设置。", "muted"));
        let status=super::label("未启用托盘。正常关闭窗口将退出。","muted");
        card.append(&status);
        let enable=gtk::Button::with_label("启用本次托盘");
        enable.update_property(&[gtk::accessible::Property::KeyShortcuts("Alt+T")]);
        let controls=gtk::Box::new(gtk::Orientation::Horizontal,8);
        controls.set_homogeneous(true);
        let hide=gtk::Button::with_label("收起到托盘");
        let disable=gtk::Button::with_label("关闭托盘");
        hide.update_property(&[gtk::accessible::Property::KeyShortcuts("Alt+H")]);
        disable.update_property(&[gtk::accessible::Property::KeyShortcuts("Alt+D")]);
        controls.append(&hide); controls.append(&disable);
        card.append(&enable); card.append(&controls);
        let policy_path=super::preferences_path().map(|path|path.with_file_name("tray-close-behavior"));
        let saved=policy_path.as_deref().map(read_close_policy);
        let close_to_tray=matches!(&saved,Some(Ok(Some(true))));
        let policy_valid=matches!(&saved,Some(Ok(_)));
        let policy=gtk::CheckButton::with_label("关闭窗口时收起到托盘（记住选择）");
        policy.update_property(&[gtk::accessible::Property::KeyShortcuts("Alt+Shift+T")]);
        policy.set_active(close_to_tray);
        let policy_status=super::label("关闭窗口退出。","muted");
        card.append(&policy);card.append(&policy_status);
        let rc=Rc::new(Inner { state:RefCell::new(State{connection:None,watcher_cleanup:None,pending:false,hidden:false,generation:0,hide_epoch:0,window:glib::WeakRef::new()}),status,enable,hide,disable,
            policy,policy_status,policy_path,close_to_tray:Cell::new(close_to_tray),policy_sync:Cell::new(false),policy_valid:Cell::new(policy_valid),quit_requested:Cell::new(false) });
        if policy_valid{rc.policy_feedback();}
        else{rc.policy_status.set_text("关闭偏好无法读取，默认退出；未覆盖已有资料。");}
        let w=Rc::downgrade(&rc);
        rc.policy.connect_toggled(move |control|{if let Some(inner)=w.upgrade(){inner.policy_changed(control.is_active());}});
        let w=Rc::downgrade(&rc);
        rc.enable.connect_clicked(move |_| {
            let Some(i)=w.upgrade() else { return; };
            let generation={
                let mut s=i.state.borrow_mut();
                if s.pending||s.connection.is_some(){return;}
                s.generation=s.generation.wrapping_add(1); s.pending=true; s.generation
            };
            i.status.set_text("正在检查本地托盘宿主…");
            i.buttons();
            glib::MainContext::default().spawn_local(register(Rc::downgrade(&i),generation));
        });
        let w=Rc::downgrade(&rc);
        rc.hide.connect_clicked(move |_| {
            let Some(i)=w.upgrade() else { return; };
            let (connection,generation,requested)={
                let mut s=i.state.borrow_mut();
                if s.hidden||s.pending{return;}
                let Some(connection)=s.connection.clone() else{return;};
                s.pending=true;
                s.hide_epoch=s.hide_epoch.wrapping_add(1);
                (connection,s.generation,s.hide_epoch)
            };
            i.buttons();
            let weak=Rc::downgrade(&i);
            glib::MainContext::default().spawn_local(async move {
                let valid=if let Some(owner)=watcher_owner(&connection).await {
                    host_present(&connection,&owner).await && item_present(&connection,&owner).await
                } else {false};
                let Some(i)=weak.upgrade() else{return;};
                {
                    let s=i.state.borrow();
                    if s.generation!=generation||s.hide_epoch!=requested{return;}
                }
                if !valid { lost_if_current(&weak,generation); return; }
                i.state.borrow_mut().pending=false;
                i.hide();
                let cycle=i.state.borrow().hide_epoch;
                drop(i);
                // Safety backstop only while deliberately hidden. Normally D-Bus
                // watcher/host change notifications restore the window immediately.
                loop {
                    glib::timeout_future(Duration::from_secs(3)).await;
                    let Some(i)=weak.upgrade() else{return;};
                    let current={
                        let s=i.state.borrow();
                        s.hidden&&s.generation==generation&&s.hide_epoch==cycle
                    };
                    if !current{return;}
                    drop(i);
                    let valid=if let Some(owner)=watcher_owner(&connection).await {
                        host_present(&connection,&owner).await && item_present(&connection,&owner).await
                    } else {false};
                    let still_hidden=weak.upgrade().is_some_and(|i|{
                        let s=i.state.borrow();
                        s.hidden&&s.generation==generation&&s.hide_epoch==cycle
                    });
                    if !still_hidden{return;}
                    if !valid { lost_if_current(&weak,generation); return; }
                }
            });
        });
        let w=Rc::downgrade(&rc);
        rc.disable.connect_clicked(move |_| { if let Some(i)=w.upgrade(){i.disconnect("本次托盘已关闭。当前关闭窗口将退出。",true);} });
        rc.buttons();
        (card,Self(rc))
    }
    pub fn attach(&self,window:&gtk::ApplicationWindow,app:&gtk::Application,deferred_close:impl Fn()->bool+'static) {
        self.0.state.borrow().window.set(Some(window));
        // A normal second application activation presents the same hidden
        // window, so synchronize the tray state rather than leaving a hidden
        // monitor or disabled hide button behind.
        let visible_weak=Rc::downgrade(&self.0);
        window.connect_visible_notify(move |window| {
            if !window.is_visible(){return;}
            if let Some(inner)=visible_weak.upgrade() {
                let was_hidden={
                    let mut s=inner.state.borrow_mut();
                    let value=s.hidden;
                    s.hidden=false;
                    if value {s.hide_epoch=s.hide_epoch.wrapping_add(1);}
                    value
                };
                if was_hidden {inner.buttons();}
            }
        });
        let show_weak=Rc::downgrade(&self.0);
        let show=gio::SimpleAction::new("tray-show",None);
        show.connect_activate(move |_,_|{if let Some(inner)=show_weak.upgrade(){inner.show();}});
        app.add_action(&show);
        let keep=self.clone();
        window.connect_close_request(move |_| {
            // Existing earlier catalog/template guards run first. They may
            // defer until an actual durable write succeeds. Explicit Quit
            // remains distinct from the normal window-close policy.
            let exit=keep.0.quit_requested.replace(false);
            if !exit&&keep.0.may_close_to_tray(){
                let pending=keep.0.state.borrow().pending;
                if !pending&&keep.0.hide.is_sensitive(){keep.0.hide.emit_clicked();}
                return glib::Propagation::Stop;
            }
            keep.0.disconnect("窗口关闭，托盘退出。",false);
            glib::Propagation::Proceed
        });
        let weak=window.downgrade();
        let inner=Rc::downgrade(&self.0);
        let deferred_close:Rc<dyn Fn()->bool>=Rc::new(deferred_close);
        let quit=gio::SimpleAction::new("prototype-quit",None);
        quit.connect_activate(move |_,_| {
            let (Some(window),Some(i))=(weak.upgrade(),inner.upgrade())else{return;};
            i.quit_requested.set(true);
            window.close();
            // A deferred durable write owns the pending close. Its exact
            // success reissues close; its refusal directly cancels Quit
            // via the guard callback. No polling or stale next-close flag.
            if i.quit_requested.get()&&!deferred_close(){i.quit_requested.set(false);}
        });
        app.add_action(&quit);
        app.set_accels_for_action("app.prototype-quit",&["<Control>q"]);
        let policy=self.0.policy.clone();
        let change=gio::SimpleAction::new("tray-close-policy",None);
        change.connect_activate(move |_,_|{if policy.is_sensitive(){policy.set_active(!policy.is_active());}});
        app.add_action(&change);app.set_accels_for_action("app.tray-close-policy",&["<Alt><Shift>t"]);
        for (name, key, button) in [
            ("tray-enable","<Alt>t",self.0.enable.clone()),
            ("tray-hide","<Alt>h",self.0.hide.clone()),
            ("tray-disable","<Alt>d",self.0.disable.clone()),
        ] {
            let action=gio::SimpleAction::new(name,None);
            action.connect_activate(move |_,_| { if button.is_sensitive(){button.emit_clicked();} });
            app.add_action(&action);
            app.set_accels_for_action(&format!("app.{name}"),&[key]);
        }
        // Explicit persisted opt-in registers on startup but NEVER hides
        // before the user's normal close request and a true current host.
        if self.0.close_to_tray.get()&&self.0.enable.is_sensitive(){self.0.enable.emit_clicked();}
    }
    // Exact test-only observations of the real host and deferred Quit intent.
    pub fn policy_host_ready(&self)->bool{
        self.0.close_to_tray.get()&&self.0.state.borrow().connection.is_some()&&!self.0.state.borrow().pending
    }
    pub fn quit_pending(&self)->bool{self.0.quit_requested.get()}
    pub fn cancel_pending_quit(&self){self.0.quit_requested.set(false);}
    pub fn smoke(&self,expected_host:bool) {
        let tray=self.clone();
        glib::MainContext::default().spawn_local(async move {
            tray.0.enable.emit_clicked();
            let limit=Instant::now();
            while tray.0.state.borrow().pending {
                assert!(limit.elapsed()<Duration::from_secs(10));
                glib::timeout_future(Duration::from_millis(40)).await;
            }
            if expected_host {
                assert!(tray.0.state.borrow().connection.is_some());
                assert!(tray.0.hide.is_sensitive());
                tray.0.hide.emit_clicked();
                let limit=Instant::now();
                while tray.0.state.borrow().pending {
                    assert!(limit.elapsed()<Duration::from_secs(10));
                    glib::timeout_future(Duration::from_millis(40)).await;
                }
                assert!(tray.0.state.borrow().hidden);
                assert!(!tray.0.state.borrow().window.upgrade().unwrap().is_visible());
                log("SMOKE_READY_HIDDEN");
            } else {
                assert!(tray.0.state.borrow().connection.is_none());
                assert!(!tray.0.hide.is_sensitive());
                assert!(tray.0.state.borrow().window.upgrade().unwrap().is_visible());
                log("NO_HOST_VISIBLE_OK");
            }
        });
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn close_policy_is_private_explicit_and_rejects_unknown_bytes(){
        use std::os::unix::fs::{MetadataExt,PermissionsExt,symlink};
        struct Fixture(PathBuf);
        impl Drop for Fixture{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}
        let root=Fixture(std::env::temp_dir().join(format!("weave-tray-policy-{}-{}",std::process::id(),Preferences::unique().unwrap())));
        fs::create_dir(&root.0).unwrap();
        fs::set_permissions(&root.0,fs::Permissions::from_mode(0o700)).unwrap();
        let path=root.0.join("app").join("tray-close-behavior");
        assert_eq!(read_close_policy(&path).unwrap(),None);
        assert!(!path.parent().unwrap().exists());
        save_close_policy(&path,true).unwrap();
        assert_eq!(read_close_policy(&path).unwrap(),Some(true));
        assert_eq!(fs::metadata(&path).unwrap().mode()&0o777,0o600);
        let inode=fs::metadata(&path).unwrap().ino();
        save_close_policy(&path,true).unwrap();
        assert_eq!(fs::metadata(&path).unwrap().ino(),inode);
        save_close_policy(&path,false).unwrap();
        assert_eq!(read_close_policy(&path).unwrap(),Some(false));
        fs::write(&path,b"invalid synthetic tray preference").unwrap();
        assert!(read_close_policy(&path).is_err());
        assert!(save_close_policy(&path,true).is_err());
        assert_eq!(fs::read(&path).unwrap(),b"invalid synthetic tray preference");
        fs::remove_file(&path).unwrap();
        let outside=root.0.join("outside");
        fs::write(&outside,CLOSE_HIDE).unwrap();fs::set_permissions(&outside,fs::Permissions::from_mode(0o600)).unwrap();
        symlink(&outside,&path).unwrap();
        assert!(read_close_policy(&path).is_err()&&save_close_policy(&path,false).is_err());
        assert_eq!(fs::read(outside).unwrap(),CLOSE_HIDE);
    }
    #[test] fn fixed_icon_has_correct_argb_shape() {
        for size in [16,32] {
            let (w,h,bytes)=icon(size);
            assert_eq!((w,h),(size,size));
            assert_eq!(bytes.len(),(size*size*4) as usize);
            assert_eq!(bytes[0],0);
            assert!(bytes.chunks_exact(4).any(|p|p[0]==255&&p[1]<50));
            assert!(bytes.chunks_exact(4).any(|p|p[0]>0&&p[1]>120));
        }
    }
}

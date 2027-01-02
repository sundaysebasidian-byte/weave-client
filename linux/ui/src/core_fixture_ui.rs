//! GTK integration with the actual constrained Rust fixture. This module is
//! compiled only with isolated-core-fixture and shown only in guarded CI mode.
use gtk::{glib, prelude::*};
use futures_util::StreamExt;
use std::{cell::RefCell, rc::Rc, sync::mpsc, thread, time::{Duration, Instant}};
use weave_linux_core_runtime_check::{FixtureSession, FixtureResult, LocalTestProfile, StartControl, StartOutcome, StartPolicy, RestartOutcome};
use weave_linux_foundation::{Phase, Presentation, ProfileId};
mod command_lane;
use command_lane::{Lane, Source};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Action { SelectProfile(LocalTestProfile), Start, StartHeld, Restart, RestartHeld, PortCollision, Verify, RejectResponse, RejectOwnership, Reject, Crash, Stop, Shutdown }
struct Command { ticket: u64, action: Action, control:Option<StartControl> }
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Kind { Initial, Selected, Started, Cancelled, Restarted, RestartCancelledBefore, RestartCancelledAfter, PortConflict, Verified, Unconfirmed, OwnershipUnconfirmed, Rejected, Failed, Stopped, Error, Closed }

struct Notice {
    source: Source,
    kind: Kind,
    view: Option<Presentation>,
    text: &'static str,
    graceful: Option<bool>,
}
fn send_notice(tx: &futures_channel::mpsc::UnboundedSender<Notice>, session: &FixtureSession,
               kind: Kind, source: Source, text: &'static str, graceful: Option<bool>) -> bool {
    tx.unbounded_send(Notice { source, kind, view: Some(session.presentation()), text, graceful }).is_ok()
}

fn worker(commands: mpsc::Receiver<Command>, notices: futures_channel::mpsc::UnboundedSender<Notice>, installed:bool) {
    #[cfg(feature="isolated-installed-core-fixture")]
    let opened=if installed{FixtureSession::new_installed_for_acceptance()}else{FixtureSession::new()};
    #[cfg(not(feature="isolated-installed-core-fixture"))]
    let opened=if installed{Err("installed acceptance feature unavailable")}else{FixtureSession::new()};
    let mut session = match opened {
        Ok(session) => session,
        Err(_) => {
            let _ = notices.unbounded_send(Notice { source: Source::Observation, kind: Kind::Error, view: None,
                text: "隔离环境或固定核心校验未通过；没有启动核心。", graceful: None });
            let _ = notices.unbounded_send(Notice { source: Source::Closed(None), kind: Kind::Closed, view: None,
                text: "隔离验证未运行", graceful: None });
            return;
        }
    };
    if installed{eprintln!("WEAVE_CORE_UI_INSTALLED_SOURCE_OK actual-installed-descriptor exact-saved-two-profiles");}
    if !send_notice(&notices, &session, Kind::Initial, Source::Initial,
        if installed{"已核验安装组件及两个已保存直连模板；仅允许本机合成请求。"}else{"固定官方组件已校验；仅允许本机合成请求。"}, None) {
        return;
    }
    loop {
        let request = if session.presentation().active.is_some() {
            match commands.recv_timeout(Duration::from_millis(140)) {
                Ok(action) => action,
                Err(mpsc::RecvTimeoutError::Timeout) => {
                    match session.poll_exit() {
                        Ok(true) => { if !send_notice(&notices, &session, Kind::Failed, Source::Observation, "真实拥有的本地核心已退出。", None) { break; } }
                        Ok(false) => {}
                        Err(_) => { if !send_notice(&notices, &session, Kind::Error, Source::Observation, "无法确认拥有的核心退出状态。", None) { break; } }
                    }
                    continue;
                }
                Err(mpsc::RecvTimeoutError::Disconnected) => break,
            }
        } else {
            match commands.recv() { Ok(action) => action, Err(_) => break }
        };
        let result: FixtureResult<(Kind, &'static str, Option<bool>)> = match request.action {
            Action::SelectProfile(profile) => session.select_profile(profile).map(|_| (Kind::Selected, "固定项目已选择、配置已校验；请明确启动新项目，尚未检测连接。", None)),
            Action::Start | Action::StartHeld => match request.control.as_ref() {
                Some(control)=>session.start_cancellable(control,if request.action==Action::StartHeld {StartPolicy::HoldReadyForAcceptance}else{StartPolicy::Normal})
                    .map(|outcome|match outcome {
                        StartOutcome::Ready=>(Kind::Started,"真实核心就绪；仍须独立核验本机响应。",None),
                        StartOutcome::Cancelled=>(Kind::Cancelled,"启动已取消；拥有的本地子进程已清理，未公布就绪。",None),
                    }),
                None=>Err("missing start cancellation ownership"),
            },
            Action::Restart|Action::RestartHeld=>match request.control.as_ref(){
                Some(control)=>session.restart_cancellable(control,if request.action==Action::RestartHeld{StartPolicy::HoldReadyForAcceptance}else{StartPolicy::Normal})
                    .map(|outcome|match outcome{
                        RestartOutcome::Ready=>(Kind::Restarted,"旧拥有子进程已退出；同一项目新核心就绪，仍须独立核验本机响应。",None),
                        RestartOutcome::CancelledBeforeRetirement=>(Kind::RestartCancelledBefore,"重新启动已取消，原拥有会话保留。",None),
                        RestartOutcome::CancelledAfterRetirement=>(Kind::RestartCancelledAfter,"旧会话已退出，新启动已取消；当前没有运行核心。",None),
                    }),
                None=>Err("missing restart cancellation ownership"),
            },
            Action::PortCollision=>session.reject_port_collision_acceptance().map(|_|(Kind::PortConflict,"受控端口占用已拒绝启动；独立本机监听仍可接受连接，演练已清理。可重新启动。",None)),
            Action::Verify => session.verify().map(|_| (Kind::Verified, "实际本机合成响应匹配。未检测真实外部网络。", None)),
            Action::RejectOwnership=>session.reject_unowned_probe_acceptance().map(|_|(Kind::OwnershipUnconfirmed,"受控非拥有监听核验已拒绝；没有发送请求，原拥有的核心仍运行，须重新核验。",None)),
            Action::RejectResponse => session.reject_response_acceptance().map(|_| (Kind::Unconfirmed, "实际本机响应未验证；拥有的核心仍运行，可重新核验，无需重启。", None)),
            Action::Reject => session.reject_invalid_candidate().map(|_| (Kind::Rejected, "无效配置已拒绝，旧本地会话仍验证通过。", None)),
            Action::Crash => session.crash_acceptance_child().map(|_| (Kind::Failed, "受控故障演练中，真实拥有的子进程退出。可重新启动。", None)),
            Action::Stop => session.stop().map(|graceful| (Kind::Stopped, "已确认拥有的核心子进程退出，监听已关闭。", Some(graceful))),
            Action::Shutdown => {
                let mut graceful = if session.presentation().active.is_some() {
                    match session.stop() {
                        Ok(value) => Some(value),
                        Err(_) => {
                            // Drop still stops the owned child. Never signal an unrelated process.
                            let _ = send_notice(&notices, &session, Kind::Error, Source::Observation, "关闭时无法确认常规停止；执行本进程的拥有子进程清理。", None);
                            None
                        }
                    }
                } else { Some(true) };
                #[cfg(feature="isolated-installed-core-fixture")]
                if installed{
                    match session.confirm_installed_fixture_cleanup(){
                        Ok(())=>eprintln!("WEAVE_CORE_UI_INSTALLED_CLEANUP_OK exact-saved-profiles unchanged both-ports-free no-active-child"),
                        Err(_)=>{graceful=None;let _=send_notice(&notices,&session,Kind::Error,Source::Observation,"安装组件清理或资料状态未确认。",None);}
                    }
                }
                drop(session);
                let _ = notices.unbounded_send(Notice { source: Source::Closed(Some(request.ticket)), kind: Kind::Closed, view: None,
                    text: "隔离验证已关闭", graceful });
                return;
            }
        };
        let (kind,text,graceful) = result.unwrap_or((Kind::Error,
            "受控操作未确认完成；不会显示真实连接成功。", None));
        // This marker is emitted by the actual fixed-purpose worker after
        // its operation returns, even when the window is already closing.
        eprintln!("WEAVE_CORE_UI_COMMAND_TERMINAL ticket={} kind={:?}", request.ticket, kind);
        let keep=send_notice(&notices,&session,kind,Source::Reply(request.ticket),text,graceful);
        if !keep { break; }
    }
    // Session owns the direct child and its private fixture. Drop stops it.
}

#[derive(Clone)]
struct Controls {
    title: gtk::Label,
    summary: gtk::Label,
    profile_state: gtk::Label,
    select_a: gtk::Button,
    select_b: gtk::Button,
    start: gtk::Button,
    start_held: gtk::Button,
    restart:gtk::Button,
    restart_held:gtk::Button,
    collision: gtk::Button,
    cancel: gtk::Button,
    verify: gtk::Button,
    reject_response: gtk::Button,
    reject_ownership:gtk::Button,
    invalid: gtk::Button,
    crash: gtk::Button,
    stop: gtk::Button,
}
struct State {
    view: Option<Presentation>,
    lane: Lane,
    last: Option<Kind>,
    pending_start:Option<StartControl>,
    window: glib::WeakRef<gtk::ApplicationWindow>,
}

#[derive(Clone)]
pub struct Harness {
    state: Rc<RefCell<State>>,
    controls: Controls,
    commands: mpsc::Sender<Command>,
}

fn profile_name(profile: Option<ProfileId>) -> &'static str {
    match profile {
        Some(id) if id==LocalTestProfile::A.id() => "本机测试 A",
        Some(id) if id==LocalTestProfile::B.id() => "本机测试 B",
        Some(_) => "未知固定项目",
        None => "未运行",
    }
}

fn display(state: &Rc<RefCell<State>>, controls: &Controls) {
    let state = state.borrow();
    let (mut start, mut verify, mut stop, mut active) = (false, false, false, false);
    let (mut select_a,mut select_b)=(false,false);
    if let Some(view) = state.view {
        let title = match view.phase {
            Phase::Idle => "隔离核心未运行",
            Phase::Starting => "真实核心启动中",
            Phase::ReadyUnverified => "核心就绪，尚未核实",
            Phase::Verified => "真实本机响应已验证",
            Phase::Stopping => "等待拥有的核心停止",
            Phase::Failed => "隔离核心已退出或失败",
        };
        if !state.lane.busy() { controls.title.set_text(title); }
        start = view.can_begin;
        verify = view.can_check;
        stop = view.can_stop;
        active = view.phase == Phase::Verified;
        controls.profile_state.set_text(&format!("已选择：{}　｜　运行中：{}",profile_name(view.selected),profile_name(view.active)));
        select_a=view.selected!=Some(LocalTestProfile::A.id()) && view.phase!=Phase::Stopping;
        select_b=view.selected!=Some(LocalTestProfile::B.id()) && view.phase!=Phase::Stopping;
    } else if !state.lane.busy() {
        controls.title.set_text("隔离环境未就绪");
    }
    let enabled = state.lane.can_submit();
    controls.select_a.set_sensitive(enabled && select_a);
    controls.select_b.set_sensitive(enabled && select_b);
    controls.start.set_sensitive(enabled && start);
    controls.start_held.set_sensitive(enabled && start);
    controls.collision.set_sensitive(enabled && start);
    controls.cancel.set_sensitive(!state.lane.closing()&&!state.lane.closed()&&state.pending_start.as_ref().is_some_and(StartControl::can_cancel));
    controls.verify.set_sensitive(enabled && verify);
    controls.stop.set_sensitive(enabled && stop);
    controls.restart.set_sensitive(enabled&&verify&&stop);
    controls.restart_held.set_sensitive(enabled&&verify&&stop);
    controls.reject_response.set_sensitive(enabled && active);
    controls.reject_ownership.set_sensitive(enabled && active);
    controls.invalid.set_sensitive(enabled && active);
    controls.crash.set_sensitive(enabled && active);
}

fn submit(state: &Rc<RefCell<State>>, controls: &Controls, commands: &mpsc::Sender<Command>, action: Action) {
    let (ticket,control)={
        let mut state=state.borrow_mut();
        let Some(ticket)=state.lane.begin() else {return;};
        state.last=None;
        let control=matches!(action,Action::Start|Action::StartHeld|Action::Restart|Action::RestartHeld).then(StartControl::new);
        state.pending_start=control.clone();
        (ticket,control)
    };
    controls.title.set_text(match action {
        Action::SelectProfile(_) => "正在校验新项目，确认旧核心停止…",
        Action::Start => "正在启动拥有的本地核心…",
        Action::StartHeld => "正在执行受控启动等待…",
        Action::Restart | Action::RestartHeld => "正在核验同一项目，等待旧拥有会话退出并重新启动…",
        Action::PortCollision => "正在执行独立本机监听占用演练…",
        Action::Verify => "正在核验真实本机响应…",
        Action::RejectResponse => "正在验证本机响应被拒绝…",
        Action::RejectOwnership => "正在执行非拥有监听核验…",
        Action::Reject => "正在验证无效候选…",
        Action::Crash => "正在执行受控退出演练…",
        Action::Stop => "正在停止拥有的核心…",
        Action::Shutdown => "正在关闭隔离验证…",
    });
    if commands.send(Command {ticket,action,control}).is_err() {
        let mut state = state.borrow_mut();
        state.lane.terminated_without_receipt();
        state.pending_start=None;
        controls.summary.set_text("隔离工作进程已关闭。");
    }
    display(state, controls);
}

fn cancel_start(state:&Rc<RefCell<State>>,controls:&Controls){
    let accepted={
        let s=state.borrow();
        if s.lane.closing()||s.lane.closed(){return;}
        s.pending_start.as_ref().is_some_and(StartControl::request_cancel)
    };
    if accepted{
        controls.title.set_text("正在取消本次启动或重启，等待操作确认…");
        eprintln!("WEAVE_CORE_UI_CANCEL_REQUEST_ACCEPTED");
    }
    display(state,controls);
}

pub fn build(installed:bool) -> (gtk::Box, Harness) {
    let page = gtk::Box::new(gtk::Orientation::Vertical, 16);
    page.add_css_class("content");
    page.append(&super::label(if installed{"安装组件隔离实测"}else{"隔离核心实测"}, "page-title"));
    page.append(&super::label("仅在专用无外网测试环境运行。没有用户订阅、系统代理、TUN 或真实外部连接。", "muted"));
    let card = super::card(12);
    let title = super::label("正在校验隔离环境…", "status-title");
    card.append(&title);
    let summary = super::label("验证固定官方组件和本机合成环境", "muted");
    card.append(&summary);
    let profile_state=super::label("正在校验固定本机项目…","muted");
    card.append(&profile_state);
    let profiles=gtk::Box::new(gtk::Orientation::Horizontal,8);
    profiles.set_homogeneous(true);
    let select_a=gtk::Button::with_label(if installed{"选择已保存直连 A · 42424"}else{"选择本机测试 A"});
    let select_b=gtk::Button::with_label(if installed{"选择已保存直连 B · 42425"}else{"选择本机测试 B"});
    profiles.append(&select_a); profiles.append(&select_b);
    card.append(&profiles);
    let primary = gtk::Box::new(gtk::Orientation::Horizontal, 8);
    primary.set_homogeneous(true);
    let start = gtk::Button::with_label("启动本地核心");
    start.add_css_class("primary");
    let cancel = gtk::Button::with_label("取消启动/重启");
    let verify = gtk::Button::with_label("核验本机响应");
    let stop = gtk::Button::with_label("停止核心");
    let restart=gtk::Button::with_label("重新启动当前本地会话");
    restart.update_property(&[gtk::accessible::Property::KeyShortcuts("Ctrl+Shift+R")]);
    primary.append(&start);
    primary.append(&cancel);
    primary.append(&verify);
    primary.append(&stop);
    card.append(&primary);
    card.append(&restart);
    card.append(&super::label("重新启动前核验同一项目，退旧后新会话需重新核验；取消后可能没有运行核心。","muted"));
    page.append(&card);
    let recovery = super::card(10);
    recovery.append(&super::section_title("受控失败与恢复"));
    recovery.append(&super::label("区分实际响应未核实、无效候选与拥有的子进程退出。", "muted"));
    let start_held=gtk::Button::with_label("受控启动等待演练");
    recovery.append(&start_held);
    let restart_held=gtk::Button::with_label("受控重启等待演练");
    recovery.append(&restart_held);
    let collision=gtk::Button::with_label("受控端口占用演练");
    recovery.append(&collision);
    let reject_response = gtk::Button::with_label("受控响应未确认演练");
    let reject_ownership=gtk::Button::with_label("受控非拥有监听核验");
    let verification_adverse=gtk::Box::new(gtk::Orientation::Horizontal,8);
    verification_adverse.set_homogeneous(true);
    verification_adverse.append(&reject_response);verification_adverse.append(&reject_ownership);
    recovery.append(&verification_adverse);
    let negative = gtk::Box::new(gtk::Orientation::Horizontal, 8);
    negative.set_homogeneous(true);
    let invalid = gtk::Button::with_label("验证无效候选");
    let crash = gtk::Button::with_label("受控退出演练");
    negative.append(&invalid);
    negative.append(&crash);
    recovery.append(&negative);
    page.append(&recovery);

    let controls = Controls { title, summary, profile_state, select_a, select_b, start, start_held,restart,restart_held,collision,cancel,verify, reject_response,reject_ownership, invalid, crash, stop };
    let state = Rc::new(RefCell::new(State { view: None, lane: Lane::new(), last: None,pending_start:None,
        window: glib::WeakRef::new() }));
    let (commands, requests) = mpsc::channel();
    let (notices_tx, mut notices_rx) = futures_channel::mpsc::unbounded();
    thread::spawn(move || worker(requests, notices_tx, installed));

    for (button, action) in [(&controls.select_a,Action::SelectProfile(LocalTestProfile::A)),
        (&controls.select_b,Action::SelectProfile(LocalTestProfile::B)),
        (&controls.start, Action::Start), (&controls.start_held,Action::StartHeld), (&controls.restart,Action::Restart), (&controls.restart_held,Action::RestartHeld), (&controls.collision,Action::PortCollision), (&controls.verify, Action::Verify),
        (&controls.reject_response, Action::RejectResponse), (&controls.reject_ownership,Action::RejectOwnership), (&controls.invalid, Action::Reject),
        (&controls.crash, Action::Crash), (&controls.stop, Action::Stop)] {
        let state = state.clone();
        let controls = controls.clone();
        let commands = commands.clone();
        button.connect_clicked(move |_| submit(&state, &controls, &commands, action));
    }
    {
        let state=state.clone();
        let controls2=controls.clone();
        controls.cancel.connect_clicked(move |_|cancel_start(&state,&controls2));
    }
    {
        let state = state.clone();
        let controls = controls.clone();
        glib::MainContext::default().spawn_local(async move {
            while let Some(notice) = notices_rx.next().await {
                let (should_close, window) = {
                    let mut state = state.borrow_mut();
                    let retires_start=matches!(notice.source,Source::Reply(ticket) if state.lane.pending()==Some(ticket));
                    let accepted=state.lane.observe(notice.source);
                    if retires_start || state.lane.closed(){state.pending_start=None;}
                    if !accepted {
                        eprintln!("WEAVE_CORE_UI_STALE_OR_CLOSING_NOTICE_IGNORED kind={:?}",notice.kind);
                        continue;
                    }
                    state.view = notice.view;
                    state.last = Some(notice.kind);
                    (state.lane.closed() && state.lane.closing(), state.window.upgrade())
                };
                controls.summary.set_text(notice.text);
                eprintln!("WEAVE_CORE_UI_EVENT {:?} graceful={:?}", notice.kind, notice.graceful);
                if notice.kind == Kind::Stopped {
                    eprintln!("WEAVE_CORE_UI_STOP_OK graceful={}", notice.graceful == Some(true));
                }
                if notice.kind == Kind::Closed {
                    eprintln!("WEAVE_CORE_UI_CLOSED graceful={}", notice.graceful == Some(true));
                }
                display(&state, &controls);
                if notice.kind==Kind::Cancelled {
                    let view=state.borrow().view.expect("cancelled fixture presentation");
                    assert!(view.phase==Phase::Idle && view.active.is_none() && view.failure.is_none());
                    assert!(controls.start.is_sensitive()&&!controls.cancel.is_sensitive()&&!controls.verify.is_sensitive());
                    eprintln!("WEAVE_CORE_UI_START_CANCELLED no-ready-published idle restart-enabled");
                }
                if notice.kind==Kind::Started{
                    let view=state.borrow().view.expect("started fixture presentation");
                    assert!(view.phase==Phase::ReadyUnverified&&view.active.is_some()&&controls.verify.is_sensitive());
                    eprintln!("WEAVE_CORE_UI_START_DISPLAY_READY actual-new-ready-unverified");
                }
                if notice.kind==Kind::Restarted{
                    let view=state.borrow().view.expect("new restart presentation");
                    assert!(view.phase==Phase::ReadyUnverified&&view.active.is_some()&&view.active==view.selected);
                    assert!(controls.verify.is_sensitive()&&controls.stop.is_sensitive()&&!controls.start.is_sensitive());
                    eprintln!("WEAVE_CORE_UI_SAME_RESTART_READY new-attempt unverified explicit-recheck");
                }
                if notice.kind==Kind::RestartCancelledBefore{
                    let view=state.borrow().view.expect("preserved restart presentation");
                    assert!(matches!(view.phase,Phase::ReadyUnverified|Phase::Verified)&&view.active.is_some());
                    eprintln!("WEAVE_CORE_UI_SAME_RESTART_CANCELLED_BEFORE old-attempt-preserved");
                }
                if notice.kind==Kind::RestartCancelledAfter{
                    let view=state.borrow().view.expect("cancelled restart presentation");
                    assert!(view.phase==Phase::Idle&&view.active.is_none()&&controls.start.is_sensitive()&&!controls.verify.is_sensitive());
                    eprintln!("WEAVE_CORE_UI_SAME_RESTART_CANCELLED_AFTER idle no-ready-published restart-enabled");
                }
                if notice.kind==Kind::PortConflict {
                    let view=state.borrow().view.expect("occupied fixture presentation");
                    assert!(view.phase==Phase::Failed && view.active.is_none() && view.failure==Some(weave_linux_foundation::Failure::StartFailed));
                    assert!(controls.start.is_sensitive()&&!controls.verify.is_sensitive()&&!controls.cancel.is_sensitive());
                    eprintln!("WEAVE_CORE_UI_PORT_COLLISION_REFUSED no-ready no-owned-child restart-enabled");
                }
                if notice.kind == Kind::Selected {
                    let view=state.borrow().view.expect("selected fixed fixture view");
                    assert!(view.active.is_none() && view.phase==Phase::Idle && controls.start.is_sensitive() && !controls.verify.is_sensitive());
                    eprintln!("WEAVE_CORE_UI_PROFILE_SELECTED {:?} validated idle no-active-child",view.selected);
                }
                if notice.kind == Kind::Verified {
                    let view=state.borrow().view.expect("verified fixed fixture view");
                    assert!(view.phase==Phase::Verified && view.active.is_some() && view.active==view.selected);
                    eprintln!("WEAVE_CORE_UI_PROFILE_VERIFIED {:?} actual-selected-owned-child",view.active);
                }
                if notice.kind==Kind::OwnershipUnconfirmed {
                    let view=state.borrow().view.expect("unowned verification refusal view");
                    assert!(view.phase==Phase::ReadyUnverified && view.active.is_some() && view.active==view.selected && view.failure==Some(weave_linux_foundation::Failure::CheckFailed));
                    assert!(controls.verify.is_sensitive()&&controls.stop.is_sensitive()&&!controls.start.is_sensitive());
                    eprintln!("WEAVE_CORE_UI_VERIFY_UNOWNED_UNCONFIRMED no-probe same-owned-child recheck-enabled");
                }
                if notice.kind == Kind::Unconfirmed {
                    assert!(controls.verify.is_sensitive() && controls.stop.is_sensitive() && !controls.start.is_sensitive());
                    eprintln!("WEAVE_CORE_UI_RESPONSE_UNCONFIRMED actual-http503 same-owned-child recheck-enabled direct-start-disabled");
                }
                if should_close {
                    if let Some(window) = window { window.close(); }
                }
            }
            // If the worker sender disappears without an explicit close
            // receipt, its owned session has retired (or unwound). This is
            // not proof of graceful cleanup, but the UI must not deadlock.
            let (terminal, should_close, window)={
                let mut st=state.borrow_mut();
                let terminal=st.lane.terminated_without_receipt();
                if terminal {st.view=None;st.last=Some(Kind::Error);st.pending_start=None;}
                (terminal,st.lane.closing(),st.window.upgrade())
            };
            if terminal {
                controls.summary.set_text("隔离工作进程已退出；常规清理状态未确认。");
                eprintln!("WEAVE_CORE_UI_WORKER_DISCONNECTED cleanup-unconfirmed");
                display(&state,&controls);
                if should_close {if let Some(window)=window {window.close();}}
            }
        });
    }
    display(&state, &controls);
    (page, Harness { state, controls, commands })
}

impl Harness {
    pub fn attach(&self, window: &gtk::ApplicationWindow, app: &gtk::Application) {
        self.state.borrow().window.set(Some(window));
        for (name, shortcut, button) in [("fixture-select-a", "<Alt>j", self.controls.select_a.clone()),
                                        ("fixture-select-b", "<Alt>k", self.controls.select_b.clone()),
                                        ("fixture-start", "<Alt>b", self.controls.start.clone()),
                                        ("fixture-response-failure", "<Alt>f", self.controls.reject_response.clone()),
                                        ("fixture-verify", "<Alt>v", self.controls.verify.clone())] {
            let action = gtk::gio::SimpleAction::new(name, None);
            action.connect_activate(move |_, _| {
                if button.is_sensitive() { button.emit_clicked(); }
            });
            app.add_action(&action);
            app.set_accels_for_action(&format!("app.{name}"), &[shortcut]);
        }
        // Fixture lifecycle owns these keys before a focused widget or the
        // ordinary template-save accelerator can consume the same Alt+S.
        let lifecycle_keys=gtk::EventControllerKey::new();
        lifecycle_keys.set_propagation_phase(gtk::PropagationPhase::Capture);
        {
            let held=self.controls.start_held.clone();
            let cancel=self.controls.cancel.clone();
            let collision=self.controls.collision.clone();
            let ownership=self.controls.reject_ownership.clone();
            let stop=self.controls.stop.clone();
            let restart=self.controls.restart.clone();
            let restart_held=self.controls.restart_held.clone();
            lifecycle_keys.connect_key_pressed(move |_,key,_,state|{
                use gtk::gdk::{Key,ModifierType};
                let restart_chord=state.contains(ModifierType::CONTROL_MASK|ModifierType::SHIFT_MASK)
                    && !state.intersects(ModifierType::ALT_MASK|ModifierType::SUPER_MASK);
                if restart_chord{
                    let (button,label)=match key{Key::r|Key::R=>(&restart,"restart"),Key::h|Key::H=>(&restart_held,"restart-held"),_=>return glib::Propagation::Proceed};
                    eprintln!("WEAVE_CORE_UI_LIFECYCLE_KEY {label} sensitive={}",button.is_sensitive());
                    if button.is_sensitive(){button.emit_clicked();}
                    return glib::Propagation::Stop;
                }
                let alt=state.contains(ModifierType::ALT_MASK)
                    && !state.intersects(ModifierType::CONTROL_MASK|ModifierType::SHIFT_MASK|ModifierType::SUPER_MASK);
                if !alt{return glib::Propagation::Proceed;}
                let (button,label)=match key {
                    Key::h|Key::H=>(&held,"held"),
                    Key::c|Key::C=>(&cancel,"cancel"),
                    Key::i|Key::I=>(&collision,"collision"),
                    Key::n|Key::N=>(&ownership,"ownership"),
                    Key::s|Key::S=>(&stop,"stop"),
                    _=>return glib::Propagation::Proceed,
                };
                eprintln!("WEAVE_CORE_UI_LIFECYCLE_KEY {label} sensitive={}",button.is_sensitive());
                if button.is_sensitive(){button.emit_clicked();}
                glib::Propagation::Stop
            });
        }
        window.add_controller(lifecycle_keys);
        let quit = gtk::gio::SimpleAction::new("fixture-close", None);
        let weak = window.downgrade();
        quit.connect_activate(move |_, _| {
            if let Some(window) = weak.upgrade() { window.close(); }
        });
        app.add_action(&quit);
        app.set_accels_for_action("app.fixture-close", &["<Alt>q"]);
        let state = self.state.clone();
        let commands = self.commands.clone();
        let controls = self.controls.clone();
        window.connect_close_request(move |_| {
            let mut s = state.borrow_mut();
            if s.lane.closed() { return glib::Propagation::Proceed; }
            if let Some(ticket)=s.lane.begin_close() {
                controls.title.set_text("正在确认拥有的核心已停止…");
                if s.pending_start.as_ref().is_some_and(StartControl::request_cancel){
                    eprintln!("WEAVE_CORE_UI_CLOSE_CANCEL_ACCEPTED");
                }
                if commands.send(Command {ticket,action:Action::Shutdown,control:None}).is_err() {
                    s.lane.terminated_without_receipt();
                    return glib::Propagation::Proceed;
                }
            }
            drop(s);
            display(&state, &controls);
            glib::Propagation::Stop
        });
    }

    async fn wait_kind(&self, expected: Kind, phase: Phase) {
        let start = Instant::now();
        loop {
            {
                let state = self.state.borrow();
                if state.last == Some(expected) && !state.lane.busy()
                    && state.view.is_some_and(|view| view.phase == phase)
                { return; }
                if state.last == Some(Kind::Error) || state.lane.closed() {
                    panic!("isolated GTK fixture returned an unexpected error");
                }
            }
            assert!(start.elapsed() < Duration::from_secs(14), "isolated GTK fixture timed out");
            glib::timeout_future(Duration::from_millis(30)).await;
        }
    }

    pub fn run_smoke(&self) {
        let h = self.clone();
        glib::MainContext::default().spawn_local(async move {
            h.wait_kind(Kind::Initial, Phase::Idle).await;
            let pending_close=std::env::var("WEAVE_UI_CORE_PENDING_CLOSE_TEST").ok().as_deref()==Some("1");
            if pending_close {h.controls.start_held.emit_clicked();}else{h.controls.start.emit_clicked();}
            assert!(h.state.borrow().lane.busy());
            // Close during a held start deterministically before any ready
            // result can be published, while preserving ordinary active close.
            if pending_close {
                let window={
                    let s=h.state.borrow();
                    assert!(s.lane.pending().is_some());
                    s.window.upgrade().expect("actual fixture window")
                };
                window.close();
                assert!(h.state.borrow().lane.closing() && !h.state.borrow().lane.closed());
                eprintln!("WEAVE_CORE_UI_PENDING_CLOSE_OWNERSHIP_OK real-gtk-close-request-during-pending-start");
                return;
            }
            h.wait_kind(Kind::Started, Phase::ReadyUnverified).await;
            h.controls.verify.emit_clicked();
            h.wait_kind(Kind::Verified, Phase::Verified).await;
            h.controls.reject_response.emit_clicked();
            h.wait_kind(Kind::Unconfirmed, Phase::ReadyUnverified).await;
            assert!(h.controls.verify.is_sensitive() && h.controls.stop.is_sensitive() && !h.controls.start.is_sensitive());
            h.controls.verify.emit_clicked();
            h.wait_kind(Kind::Verified, Phase::Verified).await;
            eprintln!("WEAVE_CORE_UI_RESPONSE_RECOVERY_OK actual-local-response-reverified");
            h.controls.invalid.emit_clicked();
            h.wait_kind(Kind::Rejected, Phase::Verified).await;
            h.controls.crash.emit_clicked();
            h.wait_kind(Kind::Failed, Phase::Failed).await;
            h.controls.start.emit_clicked();
            h.wait_kind(Kind::Started, Phase::ReadyUnverified).await;
            h.controls.verify.emit_clicked();
            h.wait_kind(Kind::Verified, Phase::Verified).await;
            eprintln!("WEAVE_CORE_UI_READY_FOR_CAPTURE actual-local-verified invalid-preserved real-child-exit recovered");
        });
    }
}

//! Native local diagnostic panel. Reports are generated from fixed enums only.
use gtk::{gdk, gio, glib, prelude::*};
use crate::{core_custody, config_preview_file, template_ui};
use std::{cell::{Cell, RefCell}, rc::Rc};
use weave_linux_foundation::diagnostics::{DiagnosticEvent, DisplayKind, Journal, PreferenceHealth, RendererKind};
use weave_linux_foundation::local_workspace::WorkspaceHealth;

#[derive(Clone)]
pub struct Diagnostics {
    data: Rc<RefCell<Data>>,
    environment: gtk::Label,
    recent: gtk::Label,
    feedback: gtk::Label,
    copy: gtk::Button,
    clear: gtk::Button,
    core_state: Rc<Cell<Option<core_custody::State>>>,
    core_status: gtk::Label,
    core_check: gtk::Button,
    open_configuration:gtk::Button,
    workspace_catalog:Option<std::path::PathBuf>,
    workspace_templates:Option<std::path::PathBuf>,
    workspace_health:Rc<Cell<Option<WorkspaceHealth>>>,
    workspace_status:gtk::Label,
    workspace_check:gtk::Button,
    workspace_open_catalog:gtk::Button,
    workspace_open_configuration:gtk::Button,
    workspace_open_home:gtk::Button,
    preview_status: gtk::Label,
    preview_button: gtk::Button,
    file_button: gtk::Button,
    file_dialog: Rc<RefCell<Option<gtk::FileChooserNative>>>,
    templates: template_ui::Templates,
}
struct Data {
    journal: Journal,
    display: DisplayKind,
    renderer: RendererKind,
    prefs: PreferenceHealth,
}
impl Diagnostics {
    pub fn build(prefs: PreferenceHealth, template_directory: Option<std::path::PathBuf>, catalog_directory:Option<std::path::PathBuf>) -> (gtk::Box, gtk::Box, gtk::Box, Self) {
        let mut journal = Journal::default();
        journal.record(DiagnosticEvent::SessionOpened);
        match prefs {
            PreferenceHealth::Readable => journal.record(DiagnosticEvent::PreferencesLoaded),
            PreferenceHealth::Invalid => journal.record(DiagnosticEvent::PreferencesInvalid),
            PreferenceHealth::Unconfigured => {}
        }
        let data = Rc::new(RefCell::new(Data {
            journal, display: DisplayKind::Other, renderer: RendererKind::Other, prefs,
        }));
        let page = gtk::Box::new(gtk::Orientation::Vertical, 16);
        page.add_css_class("content");
        page.append(&super::label("诊断", "page-title"));
        page.append(&super::label("了解本地界面状态。没有网络检测，不会上传任何数据。", "muted"));
        let overview = super::card(10);
        overview.append(&super::section_title("当前环境"));
        let environment = super::label("", "muted");
        overview.append(&environment);
        page.append(&overview);
        let workspace=super::card(10);
        workspace.append(&super::section_title("本地资料健康检查"));
        workspace.append(&super::label("检查已保存的展示名称、直连模板和记住项。仅显示状态，不创建资料、不自动恢复或选用；最近结果可能随文件变化。","muted"));
        let workspace_status=super::label("尚未检查。","muted");
        workspace_status.set_selectable(true);
        let workspace_check=gtk::Button::with_label("重新检查本地资料 (Alt+Shift+H)");
        workspace_check.update_property(&[gtk::accessible::Property::KeyShortcuts("Alt+Shift+H")]);
        workspace.append(&workspace_status);workspace.append(&workspace_check);
        let workspace_open_catalog=gtk::Button::with_label("查看展示名称 (Alt+4)");
        let workspace_open_configuration=gtk::Button::with_label("管理直连模板 (Alt+6)");
        let workspace_open_home=gtk::Button::with_label("查看记住的选用 (Alt+1)");
        let workspace_actions=gtk::Box::new(gtk::Orientation::Vertical,6);
        workspace_actions.append(&workspace_open_catalog);workspace_actions.append(&workspace_open_configuration);workspace_actions.append(&workspace_open_home);
        workspace.append(&workspace_actions);page.append(&workspace);

        let custody=super::card(10);
        custody.append(&super::section_title("本机核心"));
        custody.append(&super::label(&format!("检查可选的固定本机核心 {}。不会运行核心、检测网络或更改系统设置。", weave_linux_foundation::core_identity::VERSION),"muted"));
        let core_status=super::label("尚未检查；连接功能尚未启用。","muted");
        core_status.set_selectable(true);
        let core_check=gtk::Button::with_label("检查本机核心");
        custody.append(&core_status);
        custody.append(&core_check);
        let open_configuration=gtk::Button::with_label("管理本地配置 (Alt+6)");
        custody.append(&super::label("保存、导入、编辑及导出直连模板位于独立配置页。","muted"));
        custody.append(&open_configuration);
        page.append(&custody);
        let configuration=gtk::Box::new(gtk::Orientation::Vertical,16);
        configuration.add_css_class("content");
        configuration.append(&super::label("本地配置", "page-title"));
        configuration.append(&super::label("管理明确的本地直连模板。配置和本机核心检查不代表已连接；常规外部连接尚未启用。","muted"));
        let preview=super::card(10);
        preview.append(&super::section_title("离线配置预览"));
        preview.append(&super::label("仅支持内置示例或明确禁用扩展功能的本地直连模板（不超过 256 字节）。可调整字段顺序、空行和 LF/CRLF；不支持订阅、节点、凭据或通用 YAML。预览不会保存或启用配置；系统文件选择器可能保留最近访问记录。", "muted"));
        let preview_status=super::label("尚未预览。", "muted");
        preview_status.set_selectable(true);
        let preview_button=gtk::Button::with_label("预览内置配置 (Alt+P)");
        let file_button=gtk::Button::with_label("选择本地配置 (Alt+O)");
        let preview_actions=gtk::Box::new(gtk::Orientation::Horizontal,8);
        preview_actions.set_homogeneous(true);
        preview_actions.append(&preview_button);
        preview_actions.append(&file_button);
        preview.append(&preview_actions);
        preview.append(&preview_status);
        let (template_controls,home_configuration,templates)=template_ui::Templates::build(template_directory.clone(),{
            let status=preview_status.clone();let builtin=preview_button.clone();let file=file_button.clone();
            move |state| {
                use template_ui::SavedPreview;
                match state {
                    SavedPreview::Loading=>{
                        status.set_text("正在核验已保存模板…");
                        builtin.set_sensitive(false);file.set_sensitive(false);
                    }
                    SavedPreview::Applied(config)=>{
                        let text=format!("已选用保存的直连模板（离线预览）\n监听：127.0.0.1:{}\n模式：直连；局域网、IPv6、TUN、DNS 均关闭。\n未运行核心，未连接网络。",config.port());
                        status.set_text(&text);
                        builtin.set_sensitive(true);file.set_sensitive(true);
                        if std::env::var("WEAVE_UI_SMOKE").ok().as_deref()==Some("config-preview"){
                            assert_eq!(status.text().as_str(),text);
                            eprintln!("WEAVE_TEMPLATE_APPLY_RENDER_OK port={}",config.port());
                        }
                    }
                    SavedPreview::Rejected=>{
                        status.set_text("所选已保存模板无法确认；离线预览未启用。");
                        builtin.set_sensitive(true);file.set_sensitive(true);
                    }
                    SavedPreview::Cleared=>{
                        status.set_text("此前所选模板已删除或无法确认；离线预览已清除。未连接网络。");
                        builtin.set_sensitive(true);file.set_sensitive(true);
                        if std::env::var("WEAVE_UI_SMOKE").ok().as_deref()==Some("config-preview"){
                            assert!(!status.text().contains("127.0.0.1:"));
                            eprintln!("WEAVE_TEMPLATE_APPLY_RENDER_CLEARED");
                        }
                    }
                }
            }
        });
        preview.append(&template_controls);
        configuration.append(&preview);
        let history = super::card(10);
        history.append(&super::section_title("本次操作记录"));
        history.append(&super::label("最近 6 条。仅当前会话，最多保留 16 条固定类型事件。", "muted"));
        let recent = super::label("", "diagnostic-history");
        recent.set_selectable(true);
        let privacy = super::label("复制报告仅包含固定状态，不含路径、账号、订阅、节点、日志原文或用户输入。", "muted");
        let row = gtk::Box::new(gtk::Orientation::Horizontal, 8);
        row.set_homogeneous(true);
        let copy = gtk::Button::with_label("复制完整报告");
        let clear = gtk::Button::with_label("清空本次记录");
        row.append(&copy);
        row.append(&clear);
        history.append(&row);
        history.append(&privacy);
        history.append(&recent);
        let feedback = super::label("报告仅复制到剪贴板，由你决定是否分享。", "muted");
        history.append(&feedback);
        page.append(&history);
        let handle = Self { data, environment, recent, feedback, copy, clear,
            core_state: Rc::new(Cell::new(None)), core_status, core_check, open_configuration,
            workspace_catalog:catalog_directory,workspace_templates:template_directory,workspace_health:Rc::new(Cell::new(None)),workspace_status,workspace_check,workspace_open_catalog,workspace_open_configuration,workspace_open_home,
            preview_status, preview_button,
            file_button,file_dialog:Rc::new(RefCell::new(None)),templates };
        {
            let h=handle.clone();
            handle.core_check.connect_clicked(move |_| h.check_core());
        }
        {
            let h=handle.clone();
            handle.preview_button.connect_clicked(move |_| h.preview_fixture());
        }
        {
            let h=handle.clone();
            handle.file_button.connect_clicked(move |_| h.choose_local_preview());
        }
        {
            let h = handle.clone();
            handle.copy.connect_clicked(move |_| {
                // The clipboard is only changed by this explicit user action.
                if let Some(display) = gdk::Display::default() {
                    display.clipboard().set_text(&h.report());
                    h.feedback.set_text("完整报告已复制。未上传或发送。");
                } else {
                    h.feedback.set_text("无法访问当前剪贴板。没有发送报告。");
                }
            });
        }
        {
            let h = handle.clone();
            handle.clear.connect_clicked(move |_| {
                h.data.borrow_mut().journal.clear();
                h.refresh();
                h.feedback.set_text("本次操作记录已清空；当前环境仍可查看。");
            });
        }
        {
            let h=handle.clone();handle.workspace_check.connect_clicked(move |_|h.check_workspace());
        }
        handle.refresh();
        (page, configuration, home_configuration, handle)
    }
    pub fn connect_configuration_navigation(&self,action:impl Fn()+'static){
        self.open_configuration.connect_clicked(move |_|action());
    }
    pub fn connect_workspace_navigation(&self,action:impl Fn(&'static str)+'static){
        let action=Rc::new(action);
        for (button,page) in [(&self.workspace_open_catalog,"catalog"),(&self.workspace_open_configuration,"configuration"),(&self.workspace_open_home,"home")]{
            let action=action.clone();button.connect_clicked(move |_|action(page));
        }
    }
    pub fn activate_workspace_check(&self){self.workspace_check.emit_clicked();}
    pub fn verify_workspace_navigation(&self,current:impl Fn()->String,show_diagnostics:impl Fn()){
        for (button,page) in [(&self.workspace_open_catalog,"catalog"),(&self.workspace_open_configuration,"configuration"),(&self.workspace_open_home,"home")]{
            button.emit_clicked();assert_eq!(current(),page);show_diagnostics();
            assert_eq!(current(),"diagnostics");
        }
        eprintln!("WEAVE_WORKSPACE_HEALTH_NAV_GREEN catalog configuration remembered-home");
    }
    fn check_workspace(&self){
        if !self.workspace_check.is_sensitive(){return;}
        self.workspace_check.set_sensitive(false);
        self.workspace_health.set(None);self.workspace_status.set_text("正在检查本地资料…");
        let h=self.clone();let catalog=h.workspace_catalog.clone();let templates=h.workspace_templates.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move||WorkspaceHealth::inspect(catalog,templates)).await
                .unwrap_or_else(|_|WorkspaceHealth::inspect(None,None));
            h.workspace_health.set(Some(result));
            h.workspace_status.set_text(&result.summary());
            h.workspace_check.set_sensitive(true);
            if std::env::var("WEAVE_UI_SMOKE").ok().as_deref()==Some("workspace-health"){
                assert_eq!(h.workspace_status.text().as_str(),result.summary());
                assert!(h.report().contains(&result.summary()));
                for forbidden in ["SYNTHETIC_ONLY","42431","42432","/tmp/","/home/"]{assert!(!h.report().contains(forbidden));}
                eprintln!("WEAVE_WORKSPACE_HEALTH_RESULT {:?} {:?} {:?}",result.catalog,result.templates,result.remembered);
            }
        });
    }
    pub fn report(&self) -> String {
        let s = self.data.borrow();
        let base=s.journal.report(s.display, s.renderer, s.prefs);
        let custody=self.core_state.get().map(core_custody::State::text).unwrap_or("尚未检查；连接功能尚未启用。");
        let workspace=self.workspace_health.get().map(WorkspaceHealth::summary).unwrap_or_else(||"尚未检查或正在检查。".into());
        format!("{base}\n本机核心（最近检查）：{custody}\n本地资料（最近检查）：\n{workspace}")
    }
    fn check_core(&self) {
        if !self.core_check.is_sensitive() {return;}
        self.templates.clear_preflight();
        self.templates.invalidate_home_readiness();
        self.core_state.set(None);
        self.core_status.set_text("正在校验固定本机核心…");
        self.core_check.set_sensitive(false);
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move {
            let result=gio::spawn_blocking(core_custody::check_installed).await
                .unwrap_or(core_custody::State::Unreadable);
            h.core_state.set(Some(result));
            h.core_status.set_text(result.text());
            h.core_check.set_sensitive(true);
        });
    }
    /// Guarded native smoke, exercising the same visible default GTK action.
    pub fn verify_custody(&self, expected: core_custody::State, show_configuration:impl Fn(),show_home:impl FnOnce(), show_diagnostics:impl FnOnce()) {
        self.core_check.emit_clicked();
        assert!(!self.core_check.is_sensitive());
        let end=std::time::Instant::now()+std::time::Duration::from_secs(8);
        while !self.core_check.is_sensitive() && std::time::Instant::now()<end {
            glib::MainContext::default().iteration(false);
            std::thread::sleep(std::time::Duration::from_millis(5));
        }
        assert!(self.core_check.is_sensitive());
        assert_eq!(self.core_state.get(),Some(expected));
        assert_eq!(self.core_status.text().as_str(),expected.text());
        assert!(self.report().contains(expected.text()));
        show_configuration();
        self.templates.verify_readiness(expected,show_home,show_configuration);
        show_diagnostics();
        eprintln!("WEAVE_CORE_CUSTODY_NATIVE_UI_OK {:?} read-only-no-execution",expected);
    }
    fn render_fixture_preview(&self, bytes: &[u8]) -> bool {
        self.templates.set_preview(None);
        use weave_linux_foundation::fixture_config::FixtureConfig;
        match FixtureConfig::parse(bytes) {
            Ok(value) => {
                self.preview_status.set_text(&format!("内置示例格式已核验\n监听：127.0.0.1:{}（示例端口）\n模式：直连；局域网、IPv6、TUN、DNS 均关闭。\n未运行、未保存、未检测网络。", value.port()));
                true
            }
            Err(_) => {
                self.preview_status.set_text("示例格式不受支持；未运行、未保存。");
                false
            }
        }
    }
    fn preview_fixture(&self) {
        if !self.preview_button.is_sensitive() { return; }
        use weave_linux_foundation::fixture_config::FixtureConfig;
        let raw=FixtureConfig::from_port(19990).expect("fixed example port").encode();
        let valid=self.render_fixture_preview(raw.as_bytes());
        if std::env::var_os("WEAVE_UI_SMOKE").is_some() {
            assert!(valid);
            assert!(self.preview_status.text().contains("127.0.0.1:19990"));
            eprintln!("WEAVE_CONFIG_PREVIEW_NATIVE_OK typed-canonical-encoding read-only-no-execution");
        }
    }
    pub fn activate_preview(&self) { self.preview_button.emit_clicked(); }
    pub fn activate_file_preview(&self) { self.file_button.emit_clicked(); }
    pub fn activate_template_save(&self){self.templates.activate_save();}
    pub fn activate_template_list(&self){self.templates.activate_list();}
    pub fn activate_template_delete(&self){self.templates.activate_delete();}
    pub fn activate_template_apply(&self){self.templates.activate_apply();}
    pub fn activate_template_export(&self){self.templates.activate_export();}
    pub fn activate_home_template_check(&self){self.templates.activate_home_check();}
    pub fn refresh_home_selection(&self){self.templates.refresh_home_selection();}
    pub fn activate_home_remember(&self){self.templates.activate_home_remember();}
    pub fn activate_home_forget(&self){self.templates.activate_home_forget();}
    pub fn focus_template_manual(&self){self.templates.focus_manual();}
    pub fn review_template_create(&self){self.templates.activate_manual_create();}
    pub fn review_template_replace(&self){self.templates.activate_manual_replace();}
    pub fn review_template_undo(&self){self.templates.activate_undo_review();}
    pub fn activate_template_backup_import(&self){self.templates.activate_backup_import();}
    pub fn activate_template_backup_export(&self){self.templates.activate_backup_export();}
    pub fn activate_template_recovery(&self){self.templates.activate_recovery_review();}
    pub fn leave_configuration(&self){self.templates.leave_configuration();}
    pub fn verify_deferred_remember_close(&self,window:&gtk::ApplicationWindow,quit:impl Fn(),quit_pending:impl Fn()->bool){self.templates.verify_deferred_remember_close(window,quit,quit_pending);}
    pub fn has_deferred_template_close(&self)->bool{self.templates.has_deferred_close()}
    pub fn attach_template_close_guard(&self,window:&gtk::ApplicationWindow,refused:impl Fn()+'static){self.templates.attach_close_guard(window,refused);}
    fn finish_file_preview(&self, result: config_preview_file::State) {
        use config_preview_file::State;
        self.templates.set_preview(if let State::Verified(value)=result {Some(value)}else{None});
        self.templates.set_external_preview_busy(false);
        let (message, marker)=match result {
            State::Verified(value)=>(format!("本地直连模板格式已核验（按规范格式预览）\n监听：127.0.0.1:{}\n模式：直连；局域网、IPv6、TUN、DNS 均关闭。\n未运行、未保存、未检测网络。",value.port()),"verified"),
            State::UnsupportedFormat=>("不支持此配置格式；仅接受明确完整、不含凭据的直连模板。未运行、未保存。".into(),"unsupported"),
            State::TooLarge=>("文件超过 256 字节；未预览、未运行、未保存。".into(),"too-large"),
            State::UnsafeFile=>("无法确认安全的本地普通文件；未预览、未运行、未保存。".into(),"unsafe-file"),
            State::Unreadable=>("无法读取本地文件；未预览、未运行、未保存。".into(),"unreadable"),
        };
        self.preview_status.set_text(&message);
        self.preview_button.set_sensitive(true);
        self.file_button.set_sensitive(true);
        if std::env::var_os("WEAVE_UI_SMOKE").is_some() {
            assert_eq!(self.preview_status.text().as_str(),message);
            assert!(!self.report().contains("TEST_ONLY"));
            eprintln!("WEAVE_CONFIG_FILE_PREVIEW_RESULT {marker}");
        }
    }
    fn choose_local_preview(&self) {
        if !self.file_button.is_sensitive() || self.file_dialog.borrow().is_some() {return;}
        self.templates.set_preview(None);
        self.templates.set_external_preview_busy(true);
        let parent=self.file_button.root().and_then(|root| root.downcast::<gtk::Window>().ok());
        let dialog=gtk::FileChooserNative::new(Some("选择本地配置文件"),parent.as_ref(),gtk::FileChooserAction::Open,Some("预览"),Some("取消"));
        dialog.set_modal(true);
        dialog.set_select_multiple(false);
        self.file_button.set_sensitive(false);
        self.preview_button.set_sensitive(false);
        self.preview_status.set_text("请选择支持的本地直连模板。");
        let h=self.clone();
        dialog.connect_response(move |chooser,response| {
            let selected=if response==gtk::ResponseType::Accept { chooser.file() } else {None};
            chooser.hide();
            h.file_dialog.borrow_mut().take();
            if response!=gtk::ResponseType::Accept {
                h.preview_status.set_text("已取消；未读取、未运行、未保存。");
                h.templates.set_external_preview_busy(false);
                h.preview_button.set_sensitive(true);
                h.file_button.set_sensitive(true);
                if std::env::var_os("WEAVE_UI_SMOKE").is_some() {
                    eprintln!("WEAVE_CONFIG_FILE_PREVIEW_RESULT cancelled");
                }
                return;
            }
            // No GIO content access, URI fetch, directory traversal or raw path display.
            let Some(path)=selected.filter(|file| file.is_native()).and_then(|file|file.path()) else {
                h.finish_file_preview(config_preview_file::State::UnsafeFile);
                return;
            };
            if std::env::var("WEAVE_UI_SMOKE").ok().as_deref()==Some("config-preview") {
                let test_root=std::path::PathBuf::from(std::env::var_os("WEAVE_SMOKE_ROOT").expect("guarded synthetic root"));
                let marker=if path==test_root.join("weave-valid-template.yaml") { "verified" }
                    else if path==test_root.join("weave-reordered-template.yaml") { "verified-reordered" }
                    else if path==test_root.join("home/weave-local-direct.yaml") { "verified-exported" }
                    else if path==test_root.join("weave-unsupported-template.yaml") { "unsupported" }
                    else if path==test_root.join("weave-oversize-template.yaml") { "too-large" }
                    else { "other" };
                eprintln!("WEAVE_CONFIG_FILE_SELECTION {marker}");
            }
            h.preview_status.set_text("正在读取有限的本地模板…");
            let task=h.clone();
            glib::MainContext::default().spawn_local(async move {
                let result=gio::spawn_blocking(move || config_preview_file::preview_local(&path)).await
                    .unwrap_or(config_preview_file::State::Unreadable);
                task.finish_file_preview(result);
            });
        });
        *self.file_dialog.borrow_mut()=Some(dialog.clone());
        dialog.show();
    }
    pub fn verify_preview_adverse(&self) {
        use weave_linux_foundation::fixture_config::FixtureConfig;
        let good=FixtureConfig::from_port(19990).unwrap().encode();
        let malformed=[good.replace("allow-lan: false","allow-lan: true"),format!("{good}secret: SYNTHETIC_ONLY\n"),"x".repeat(257)];
        for raw in malformed {
            assert!(!self.render_fixture_preview(raw.as_bytes()));
            assert_eq!(self.preview_status.text().as_str(),"示例格式不受支持；未运行、未保存。");
            assert!(!self.report().contains("SYNTHETIC_ONLY"));
        }
        eprintln!("WEAVE_CONFIG_PREVIEW_ADVERSE_OK unsupported-field restricted-value oversize no-input-echo");
        self.activate_preview();
    }
    fn refresh(&self) {
        let s = self.data.borrow();
        self.environment.set_text(&format!("桌面显示：{}\n实际渲染：{}\n本地设置：{}", s.display.text(), s.renderer.text(), s.prefs.text()));
        let mut tail: Vec<_> = s.journal.events().rev().take(6).collect();
        tail.reverse();
        self.recent.set_text(&if tail.is_empty() {
            "暂无本次记录".into()
        } else {
            tail.into_iter().map(DiagnosticEvent::text).collect::<Vec<_>>().join("\n")
        });
        self.clear.set_sensitive(s.journal.events().next().is_some());
    }
    pub fn record(&self, event: DiagnosticEvent) {
        self.data.borrow_mut().journal.record(event);
        self.refresh();
    }
    pub fn preference_result(&self, success: bool, health: PreferenceHealth) {
        let mut s = self.data.borrow_mut();
        s.prefs = health;
        s.journal.record(if success { DiagnosticEvent::PreferencesSaved } else { DiagnosticEvent::PreferencesSaveFailed });
        drop(s);
        self.refresh();
    }
    pub fn preference_recovered(&self) {
        let mut s = self.data.borrow_mut();
        s.prefs = PreferenceHealth::Readable;
        s.journal.record(DiagnosticEvent::PreferencesRecovered);
        drop(s);
        self.refresh();
    }
    pub fn set_native_environment(&self, window: &gtk::ApplicationWindow) {
        let display = gtk::prelude::WidgetExt::display(window).type_().name().to_owned();
        let renderer = window.renderer().map(|r| r.type_().name().to_owned()).unwrap_or_default();
        let mut s = self.data.borrow_mut();
        s.display = match display.as_str() {
            "GdkX11Display" => DisplayKind::X11,
            "GdkWaylandDisplay" => DisplayKind::Wayland,
            _ => DisplayKind::Other,
        };
        s.renderer = match renderer.as_str() {
            "GskCairoRenderer" => RendererKind::Cairo,
            "GskGLRenderer" | "GskNglRenderer" | "GskGlRenderer" => RendererKind::Gl,
            "GskVulkanRenderer" => RendererKind::Vulkan,
            _ => RendererKind::Other,
        };
        drop(s);
        self.refresh();
    }
    pub fn validate_before_clear(&self, expect_display: DisplayKind) {
        let report = self.report();
        assert!(report.contains("仅本地演示，不检测真实网络"));
        assert!(report.contains("模拟核验未通过"));
        assert!(report.contains("模拟核验通过"));
        assert!(report.find("模拟核验未通过") < report.find("模拟核验通过"));
        assert!(report.contains(&format!("桌面显示：{}", expect_display.text())));
        assert!(report.contains("外观设置保存成功"));
        assert!(report.contains("演示已停止"));
        for forbidden in ["/home/", "/tmp/", "https://", "demo-a", "demo-b", "@", "token"] {
            assert!(!report.contains(forbidden));
        }
        eprintln!("WEAVE_DIAGNOSTIC_REPORT_OK display={} bounded-typed-no-user-data failure-and-recovery", expect_display.text());
    }
    // A real X11 clipboard retrieval is performed after the GTK clicked signal.
    pub fn verify_clipboard_and_clear(&self) {
        let expected = self.report();
        self.copy.emit_clicked();
        let h = self.clone();
        glib::MainContext::default().spawn_local(async move {
            let clipboard = gdk::Display::default().expect("native display").clipboard();
            let actual = clipboard.read_text_future().await.expect("clipboard retrieval").expect("clipboard text");
            assert_eq!(actual.as_str(), expected.as_str());
            h.clear.emit_clicked();
            assert!(h.report().contains("暂无本次记录"));
            assert!(!h.report().contains("模拟核验通过"));
            assert!(!h.clear.is_sensitive());
            eprintln!("WEAVE_DIAGNOSTIC_CLIPBOARD_CLEAR_OK exact-native-report cleared");
        });
    }
}

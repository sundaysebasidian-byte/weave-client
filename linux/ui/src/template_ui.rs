//! Explicit non-secret template save/list/delete. The separate typed store
//! never stores imported file paths, original bytes, endpoints or credentials.
use gtk::{gio,glib,prelude::*};
mod home_refresh_lane;
use home_refresh_lane::{HomeRefreshLane, RefreshDisposition, disposition};
use std::{cell::{Cell,RefCell},path::PathBuf,rc::Rc};
use weave_linux_foundation::{fixture_config::FixtureConfig,
    local_workspace::{LocalError,TemplateMutation,TemplateSnapshot,TemplateStore,TemplateExportError,RememberedTemplate,TemplateBackupReview,TemplateRecoveryReview,TemplatePreviousReview,RecoveryKind}};

#[derive(Clone, Copy)]
pub enum SavedPreview { Loading, Applied(FixtureConfig), Rejected, Cleared }

#[derive(Clone)]
enum RestoreReview { Damage(TemplateRecoveryReview), Previous(TemplatePreviousReview) }
impl RestoreReview {
    fn is_previous(&self)->bool{matches!(self,Self::Previous(_))}
}

#[derive(Clone)]
struct UndoCandidate {
    after:TemplateSnapshot,
    inverse:TemplateMutation,
}

#[derive(Clone)]
pub struct Templates {
    store:Option<TemplateStore>,
    preview:Rc<Cell<Option<FixtureConfig>>>,
    external_preview_busy:Rc<Cell<bool>>,
    applied_port:Rc<Cell<Option<u16>>>,
    applied_review:Rc<RefCell<Option<(TemplateSnapshot,u16)>>>,
    home_generation:Rc<Cell<u64>>,
    home_refresh:Rc<HomeRefreshLane>,
    home_status:gtk::Label,
    home_check:gtk::Button,
    remembered:Rc<RefCell<Option<RememberedTemplate>>>,
    remember_status:gtk::Label,
    home_remember:gtk::Button,
    home_forget:gtk::Button,
    on_preview:Rc<dyn Fn(SavedPreview)>,
    busy:Rc<Cell<bool>>,
    writing:Rc<Cell<bool>>,
    close_after:Rc<Cell<bool>>,
    close_refused:Rc<RefCell<Option<Rc<dyn Fn()>>>>,
    window:Rc<glib::WeakRef<gtk::ApplicationWindow>>,
    snapshot:Rc<RefCell<Option<TemplateSnapshot>>>,
    delete_review:Rc<Cell<Option<u16>>>,
    save:gtk::Button,
    manage:gtk::Button,
    panel:gtk::Box,
    list:gtk::ComboBoxText,
    delete:gtk::Button,
    apply:gtk::Button,
    export:gtk::Button,
    export_status:gtk::Label,
    export_dialog:Rc<RefCell<Option<gtk::FileChooserNative>>>,
    preflight:gtk::Button,
    preflight_status:gtk::Label,
    manual_panel:gtk::Expander,
    manual_input:gtk::Entry,
    manual_create:gtk::Button,
    manual_replace:gtk::Button,
    manual_confirm:gtk::Button,
    manual_status:gtk::Label,
    manual_review:Rc<RefCell<Option<(TemplateSnapshot,TemplateMutation)>>>,
    preflight_generation:Rc<Cell<u64>>,
    status:gtk::Label,
    undo:Rc<RefCell<Option<UndoCandidate>>>,
    undo_reviewed:Rc<Cell<bool>>,
    undo_focus_generation:Rc<Cell<u64>>,
    undo_panel:gtk::Box,
    undo_review:gtk::Button,
    undo_confirm:gtk::Button,
    undo_cancel:gtk::Button,
    undo_status:gtk::Label,
    backup_import:gtk::Button,
    backup_export:gtk::Button,
    backup_cancel:gtk::Button,
    backup_confirm:gtk::Button,
    backup_status:gtk::Label,
    backup_review:Rc<RefCell<Option<TemplateBackupReview>>>,
    backup_generation:Rc<Cell<u64>>,
    recovery_panel:gtk::Box,
    recovery_open:gtk::Button,
    recovery_confirm:gtk::Button,
    recovery_cancel:gtk::Button,
    recovery_status:gtk::Label,
    recovery_review:Rc<RefCell<Option<RestoreReview>>>,
    recovery_generation:Rc<Cell<u64>>,
}
impl Templates {
    pub fn build(directory:Option<PathBuf>,on_preview:impl Fn(SavedPreview)+'static)->(gtk::Box,gtk::Box,Self) {
        let store=directory.and_then(|p|TemplateStore::new(p).ok());
        let home=super::card(10);
        home.append(&super::section_title("本地配置准备"));
        let home_status=super::label("尚未选用已保存的直连模板。","muted");
        home_status.set_selectable(true);
        let home_check=gtk::Button::with_label("核验选用模板 (Alt+J)");
        let home_row=gtk::Box::new(gtk::Orientation::Horizontal,10);
        home_status.set_hexpand(true);
        home_row.append(&home_status);home_row.append(&home_check);home.append(&home_row);
        let remember_status=super::label("正在读取上次明确记住的选用…","muted");
        let home_remember=gtk::Button::with_label("记住选用 (Alt+Y)");
        let home_forget=gtk::Button::with_label("忘记选用 (Alt+G)");
        let remember_actions=gtk::Box::new(gtk::Orientation::Horizontal,8);
        remember_actions.set_homogeneous(true);remember_actions.append(&home_remember);remember_actions.append(&home_forget);
        home.append(&remember_actions);home.append(&remember_status);
        home.append(&super::label("仅检查本地保存的格式和固定本机核心，不运行核心或连接网络。","muted"));
        let body=gtk::Box::new(gtk::Orientation::Vertical,8);
        body.append(&super::label("仅可明确保存已核验的本地直连模板端口。不会保存源文件、路径或启用连接。","muted"));
        let row=gtk::Box::new(gtk::Orientation::Horizontal,8);
        row.set_homogeneous(true);
        let save=gtk::Button::with_label("保存已核验模板 (Alt+S)");
        let manage=gtk::Button::with_label("查看已保存模板 (Alt+M)");
        row.append(&save);row.append(&manage);body.append(&row);
        let panel=gtk::Box::new(gtk::Orientation::Vertical,8);
        let list=gtk::ComboBoxText::new();
        list.update_property(&[gtk::accessible::Property::Label("已保存的直连端口模板")]);
        let delete=gtk::Button::with_label("删除选中模板 (Alt+D)");
        let apply=gtk::Button::with_label("用于离线预览 (Alt+U)");
        let actions=gtk::Box::new(gtk::Orientation::Horizontal,8);
        actions.set_homogeneous(true);
        actions.append(&apply);actions.append(&delete);
        panel.append(&list);panel.append(&actions);
        let recovery_panel=gtk::Box::new(gtk::Orientation::Vertical,8);
        let recovery_open=gtk::Button::with_label("审阅上一份模板 (Alt+Shift+R)");
        let recovery_status=super::label("仅恢复已验证的上一份端口列表；可能丢失更新的修改。","muted");
        recovery_status.set_selectable(true);
        let recovery_confirm=gtk::Button::with_label("确认恢复（点击或空格）");
        let recovery_cancel=gtk::Button::with_label("取消恢复审阅");
        let recovery_actions=gtk::Box::new(gtk::Orientation::Horizontal,8);
        recovery_actions.set_homogeneous(true);recovery_actions.append(&recovery_cancel);recovery_actions.append(&recovery_confirm);
        recovery_panel.append(&recovery_open);recovery_panel.append(&recovery_status);recovery_panel.append(&recovery_actions);
        recovery_panel.set_visible(false);panel.append(&recovery_panel);
        let export=gtk::Button::with_label("导出选中模板 (Alt+X)");
        let export_status=super::label("仅导出直连端口的规范配置，保存为新文件，不覆盖任何文件。","muted");
        panel.append(&export);panel.append(&export_status);
        let backup_actions=gtk::Box::new(gtk::Orientation::Horizontal,8);backup_actions.set_homogeneous(true);
        let backup_export=gtk::Button::with_label("导出全部模板 (Alt+Shift+B)");
        let backup_import=gtk::Button::with_label("审阅备份 (Alt+Shift+I)");
        backup_actions.append(&backup_export);backup_actions.append(&backup_import);panel.append(&backup_actions);
        let backup_status=super::label("仅备份本地端口，不含路径、凭据或连接。导入只合并缺少项。","muted");
        let backup_confirm=gtk::Button::with_label("确认合并备份（点击或空格）");
        let backup_cancel=gtk::Button::with_label("取消备份审阅");
        let backup_review_actions=gtk::Box::new(gtk::Orientation::Horizontal,8);backup_review_actions.set_homogeneous(true);
        backup_review_actions.append(&backup_cancel);backup_review_actions.append(&backup_confirm);
        panel.append(&backup_status);panel.append(&backup_review_actions);
        let preflight=gtk::Button::with_label("检查选中模板与本机核心");
        let preflight_status=super::label("尚未联合检查。","muted");
        panel.append(&preflight);panel.append(&preflight_status);
        let manual_panel=gtk::Expander::new(Some("手动新建或修改直连端口"));
        let manual_body=gtk::Box::new(gtk::Orientation::Vertical,8);
        manual_body.append(&super::label("端口 1–65535，不会运行或启用连接。","muted"));
        let manual_input=gtk::Entry::new();
        manual_input.set_input_purpose(gtk::InputPurpose::Digits);
        manual_input.set_max_length(5);
        manual_input.set_placeholder_text(Some("端口 (Alt+N)"));
        manual_input.update_property(&[gtk::accessible::Property::Label("本地直连模板端口")]);
        let manual_create=gtk::Button::with_label("审阅新建 (Alt+R)");
        let manual_replace=gtk::Button::with_label("审阅替换选中 (Alt+E)");
        let manual_actions=gtk::Box::new(gtk::Orientation::Horizontal,8);
        manual_actions.set_homogeneous(true);manual_actions.append(&manual_create);manual_actions.append(&manual_replace);
        let manual_confirm=gtk::Button::with_label("确认修改（点击或空格）");
        let manual_status=super::label("输入端口后审阅；确认前不会保存。","muted");
        manual_body.append(&manual_input);manual_body.append(&manual_actions);manual_body.append(&manual_confirm);manual_body.append(&manual_status);
        manual_panel.set_child(Some(&manual_body));
        manual_panel.set_expanded(false);
        panel.append(&manual_panel);
        let undo_panel=gtk::Box::new(gtk::Orientation::Vertical,8);
        let undo_review=gtk::Button::with_label("审阅撤销 (Alt+Z)");
        let undo_confirm=gtk::Button::with_label("确认恢复（点击或空格）");
        let undo_cancel=gtk::Button::with_label("取消审阅");
        let undo_status=super::label("仅本次会话可恢复上次修改；刷新或下一次保存后失效。","muted");
        let undo_actions=gtk::Box::new(gtk::Orientation::Horizontal,8);
        undo_actions.set_homogeneous(true);undo_actions.append(&undo_cancel);undo_actions.append(&undo_confirm);
        undo_panel.append(&undo_status);undo_panel.append(&undo_review);undo_panel.append(&undo_actions);
        undo_panel.set_visible(false);panel.append(&undo_panel);
        panel.set_visible(false);body.append(&panel);
        let status=super::label("尚未保存；查看列表不会创建资料。","muted");
        body.append(&status);
        let h=Self{store,preview:Rc::new(Cell::new(None)),external_preview_busy:Rc::new(Cell::new(false)),
            applied_port:Rc::new(Cell::new(None)),applied_review:Rc::new(RefCell::new(None)),home_generation:Rc::new(Cell::new(0)),home_refresh:Rc::new(HomeRefreshLane::default()),home_status,home_check,remembered:Rc::new(RefCell::new(None)),remember_status,home_remember,home_forget,on_preview:Rc::new(on_preview),busy:Rc::new(Cell::new(false)),
            writing:Rc::new(Cell::new(false)),close_after:Rc::new(Cell::new(false)),close_refused:Rc::new(RefCell::new(None)),window:Rc::new(glib::WeakRef::new()),
            snapshot:Rc::new(RefCell::new(None)),delete_review:Rc::new(Cell::new(None)),save,manage,panel,list,delete,apply,export,export_status,export_dialog:Rc::new(RefCell::new(None)),preflight,preflight_status,manual_panel,manual_input,manual_create,manual_replace,manual_confirm,manual_status,manual_review:Rc::new(RefCell::new(None)),preflight_generation:Rc::new(Cell::new(0)),status,
            undo:Rc::new(RefCell::new(None)),undo_reviewed:Rc::new(Cell::new(false)),undo_focus_generation:Rc::new(Cell::new(0)),undo_panel,undo_review,undo_confirm,undo_cancel,undo_status,backup_import,backup_export,backup_cancel,backup_confirm,backup_status,backup_review:Rc::new(RefCell::new(None)),backup_generation:Rc::new(Cell::new(0)),
            recovery_panel,recovery_open,recovery_confirm,recovery_cancel,recovery_status,
            recovery_review:Rc::new(RefCell::new(None)),recovery_generation:Rc::new(Cell::new(0))};
        {
            let this=h.clone();h.home_check.connect_clicked(move |_|this.check_home());
        }
        {
            let this=h.clone();h.home_remember.connect_clicked(move |_|this.remember_opt_in(false));
        }
        {
            let this=h.clone();h.home_forget.connect_clicked(move |_|this.remember_opt_in(true));
        }
        {
            let this=h.clone();h.save.connect_clicked(move |_|this.save());
        }
        {
            let this=h.clone();h.manage.connect_clicked(move |_|this.list());
        }
        {
            let this=h.clone();h.delete.connect_clicked(move |_|this.delete());
        }
        {
            let this=h.clone();h.apply.connect_clicked(move |_|this.apply());
        }
        {
            let this=h.clone();h.export.connect_clicked(move |_|this.export_selected());
        }
        {
            let this=h.clone();h.preflight.connect_clicked(move |_|this.preflight());
        }
        {
            let this=h.clone();h.manual_panel.connect_expanded_notify(move |panel|{if !panel.is_expanded(){this.clear_manual();}this.controls();});
        }
        {
            let this=h.clone();h.manual_input.connect_changed(move |_|{this.clear_manual();this.controls();});
        }
        {
            let this=h.clone();h.manual_create.connect_clicked(move |_|this.review_manual(false));
        }
        {
            let this=h.clone();h.manual_replace.connect_clicked(move |_|this.review_manual(true));
        }
        {
            let this=h.clone();h.manual_confirm.connect_clicked(move |_|this.confirm_manual());
        }
        {
            let this=h.clone();h.list.connect_changed(move |_|{
                this.clear_recovery();this.clear_manual();
                this.export_status.set_text("仅导出直连端口的规范配置，保存为新文件，不覆盖任何文件。");
                this.clear_preflight();
                this.delete_review.set(None);
                this.delete.set_label("删除选中模板 (Alt+D)");
                this.controls();
                if Self::smoke() {
                    eprintln!("WEAVE_TEMPLATE_COMBO_SELECTION selected={}",this.selected().map(|port|port.to_string()).unwrap_or_else(||"none".to_string()));
                }
            });
        }
        {
            let this=h.clone();h.undo_review.connect_clicked(move |_|this.review_undo());
        }
        {
            let this=h.clone();h.undo_confirm.connect_clicked(move |_|this.confirm_undo());
        }
        {
            let this=h.clone();h.undo_cancel.connect_clicked(move |_|this.cancel_undo_review());
        }
        {
            let this=h.clone();h.backup_import.connect_clicked(move |_|this.open_backup(false));
        }
        {
            let this=h.clone();h.backup_export.connect_clicked(move |_|this.open_backup(true));
        }
        {
            let this=h.clone();h.backup_cancel.connect_clicked(move |_|{
                if !this.backup_cancel.is_sensitive(){return;}
                this.clear_backup_review();this.controls();
                this.backup_status.set_text("已取消备份审阅；未保存。");
                this.backup_import.grab_focus();
                if Self::smoke(){eprintln!("WEAVE_TEMPLATE_BACKUP_REVIEW_CANCELLED");}
            });
        }
        {
            let this=h.clone();h.backup_confirm.connect_clicked(move |_|this.confirm_backup());
        }
        {
            let this=h.clone();h.recovery_open.connect_clicked(move |_|this.review_recovery());
        }
        {
            let this=h.clone();h.recovery_cancel.connect_clicked(move |_|{
                if !this.recovery_cancel.is_sensitive(){return;}
                let previous=this.recovery_review.borrow().as_ref().is_some_and(RestoreReview::is_previous);
                this.clear_recovery();this.controls();
                this.recovery_status.set_text("已取消审阅；未修改模板或记住的选用。");
                this.recovery_open.grab_focus();
                if Self::smoke(){eprintln!("WEAVE_TEMPLATE_{}_CANCELLED",if previous{"PREVIOUS"}else{"RECOVERY"});}
            });
        }
        {
            let this=h.clone();h.recovery_confirm.connect_clicked(move |_|this.confirm_recovery());
        }
        h.controls();
        h.restore_remembered();
        (body,home,h)
    }
    fn smoke()->bool { matches!(std::env::var("WEAVE_UI_SMOKE").ok().as_deref(),Some("config-preview"|"template-remembered"|"template-close-refusal")) }
    fn focus_in_subtree(widget:&impl IsA<gtk::Widget>)->bool{
        let widget:&gtk::Widget=widget.as_ref();
        widget.is_mapped()&&widget.root().and_then(|root|root.focus())
            .is_some_and(|focus|focus.eq(widget)||focus.is_ancestor(widget))
    }
    fn selected(&self)->Option<u16> {
        let port=self.list.active_id()?.parse::<u16>().ok()?;
        self.snapshot.borrow().as_ref()?.ports().contains(&port).then_some(port)
    }
    fn controls(&self) {
        let ready=!self.busy.get() && self.store.is_some();
        self.home_check.set_sensitive(ready&&!self.external_preview_busy.get()&&self.applied_review.borrow().is_some());
        let can_remember=ready&&!self.external_preview_busy.get();
        self.home_remember.set_sensitive(can_remember&&self.applied_review.borrow().is_some()&&self.remembered.borrow().is_some());
        self.home_forget.set_sensitive(can_remember&&self.remembered.borrow().as_ref().and_then(RememberedTemplate::port).is_some());
        self.save.set_sensitive(ready&&self.preview.get().is_some());
        self.manage.set_sensitive(ready);
        self.delete.set_sensitive(ready&&self.panel.is_visible()&&self.selected().is_some());
        self.apply.set_sensitive(ready&&!self.external_preview_busy.get()&&self.panel.is_visible()&&self.selected().is_some());
        self.preflight.set_sensitive(ready&&!self.external_preview_busy.get()&&self.panel.is_visible()&&self.selected().is_some());
        self.export.set_sensitive(ready&&!self.external_preview_busy.get()&&self.panel.is_visible()&&self.selected().is_some());
        let manual_available=ready&&!self.external_preview_busy.get()&&self.panel.is_visible()&&self.snapshot.borrow().is_some();
        self.manual_panel.set_sensitive(manual_available);
        let manual=manual_available&&self.manual_panel.is_expanded();
        self.manual_input.set_sensitive(manual);
        self.manual_create.set_sensitive(manual);
        self.manual_replace.set_sensitive(manual&&self.selected().is_some());
        self.manual_confirm.set_sensitive(manual&&self.manual_review.borrow().is_some());
        self.list.set_sensitive(ready);
        let undo_available=self.undo.borrow().is_some();
        self.undo_panel.set_visible(undo_available);
        self.undo_review.set_sensitive(ready&&!self.external_preview_busy.get()&&undo_available);
        self.undo_confirm.set_sensitive(ready&&!self.external_preview_busy.get()&&undo_available&&self.undo_reviewed.get());
        self.undo_cancel.set_sensitive(ready&&undo_available&&self.undo_reviewed.get());
        let backup_available=ready&&!self.external_preview_busy.get()&&self.panel.is_visible()&&self.snapshot.borrow().is_some();
        self.backup_import.set_sensitive(backup_available);
        self.backup_export.set_sensitive(backup_available&&self.snapshot.borrow().as_ref().is_some_and(|s|!s.ports().is_empty()));
        let review=self.backup_review.borrow();
        self.backup_cancel.set_visible(review.is_some());self.backup_confirm.set_visible(review.is_some());
        self.backup_cancel.set_sensitive(backup_available&&review.is_some());
        self.backup_confirm.set_sensitive(backup_available&&review.as_ref().is_some_and(|r|!r.additions().is_empty()));
        let recovery_available=ready&&!self.external_preview_busy.get()&&self.recovery_panel.is_visible();
        let recovering=self.recovery_review.borrow().is_some();
        self.recovery_open.set_sensitive(recovery_available);
        self.recovery_cancel.set_visible(recovering);self.recovery_confirm.set_visible(recovering);
        self.recovery_cancel.set_sensitive(recovery_available&&recovering);
        self.recovery_confirm.set_sensitive(recovery_available&&recovering);
    }
    pub fn set_preview(&self,value:Option<FixtureConfig>) {
        self.clear_recovery();
        self.clear_backup_review();
        self.clear_manual();
        self.clear_preflight();
        self.preview.set(value);
        self.applied_port.set(None);
        self.clear_home();
        self.controls();
    }
    pub fn activate_save(&self){ self.save.emit_clicked(); }
    pub fn activate_list(&self){ self.manage.emit_clicked(); }
    pub fn activate_delete(&self){
        if Self::smoke(){eprintln!("WEAVE_TEMPLATE_DELETE_ACTION ready={} selected={}",self.delete.is_sensitive(),self.selected().is_some());}
        // Alt+D can only request/re-focus review. A held/repeated shortcut
        // must never act as the distinct destructive confirmation.
        if self.delete_review.get().is_some(){self.delete.grab_focus();return;}
        self.delete.emit_clicked();
    }
    pub fn activate_apply(&self){ self.apply.emit_clicked(); }
    pub fn activate_export(&self){ self.export.emit_clicked(); }
    pub fn activate_home_check(&self){self.home_check.emit_clicked();}
    pub fn activate_home_remember(&self){self.home_remember.emit_clicked();}
    pub fn activate_home_forget(&self){self.home_forget.emit_clicked();}
    pub fn focus_manual(&self){
        if !self.manual_panel.is_sensitive(){return;}
        self.manual_panel.set_expanded(true);
        let h=self.clone();
        let mut attempts=0;
        glib::timeout_add_local(std::time::Duration::from_millis(50),move ||{
            if !h.manual_input.is_sensitive()||!h.manual_panel.is_expanded(){return glib::ControlFlow::Break;}
            attempts+=1;
            if h.manual_input.is_mapped(){
                h.manual_input.grab_focus();
                // GtkEntry may delegate actual focus to its internal editable
                // GtkText. Verify the exact focus subtree, not Entry::has_focus.
                let focused=Self::focus_in_subtree(&h.manual_input);
                if focused{
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_MANUAL_ENTRY_FOCUSED");}
                    return glib::ControlFlow::Break;
                }
            }
            if attempts>=12{
                if Self::smoke(){panic!("manual entry focus subtree unconfirmed mapped={}",h.manual_input.is_mapped());}
                return glib::ControlFlow::Break;
            }
            glib::ControlFlow::Continue
        });
    }
    pub fn activate_manual_create(&self){self.manual_create.emit_clicked();}
    pub fn activate_manual_replace(&self){self.manual_replace.emit_clicked();}
    pub fn activate_undo_review(&self){self.undo_review.emit_clicked();}
    pub fn activate_backup_import(&self){self.backup_import.emit_clicked();}
    pub fn activate_backup_export(&self){self.backup_export.emit_clicked();}
    pub fn activate_recovery_review(&self){self.recovery_open.emit_clicked();}
    pub fn set_external_preview_busy(&self,busy:bool){self.external_preview_busy.set(busy);self.controls();}
    fn clear_applied(&self){
        self.clear_home();
        if self.applied_port.take().is_some(){
            (self.on_preview)(SavedPreview::Cleared);
            if Self::smoke(){eprintln!("WEAVE_TEMPLATE_APPLY_CLEARED");}
        }
    }
    fn update_list(&self,snapshot:TemplateSnapshot) {
        self.update_list_with_selection(snapshot,None);
    }
    fn update_list_with_selection(&self,snapshot:TemplateSnapshot,previous_selection:Option<Option<u16>>) {
        self.clear_recovery();self.recovery_panel.set_visible(true);
        self.recovery_open.set_label("审阅上一次有效版本 (Alt+Shift+R)");
        self.recovery_status.set_text("可审阅上一次有效版本；确认后保留当前版本作为新的上一份。");
        self.clear_backup_review();
        self.clear_manual();
        self.clear_preflight();
        let ports=snapshot.ports().to_vec();
        let changed=self.applied_review.borrow().as_ref().is_some_and(|(expected,_)|expected!=&snapshot);
        if changed||self.applied_port.get().is_some_and(|port|!ports.contains(&port)){self.clear_applied();}
        if self.remembered.borrow().as_ref().is_some_and(|record|record.port().is_some()&&!record.matches_saved(&snapshot)){
            self.remember_status.set_text("记住的选用与当前保存列表不再一致；重启不会恢复旧选用。可以明确忘记或重新记住。");
        }
        *self.snapshot.borrow_mut()=Some(snapshot);
        self.list.remove_all();
        for port in &ports {
            self.list.append(Some(&port.to_string()),&format!("直连模板，端口 {port}"));
        }
        self.delete_review.set(None);
        self.delete.set_label("删除选中模板 (Alt+D)");
        let selected=refreshed_selection(&ports,previous_selection,self.applied_port.get());
        if let Some(port)=selected{self.list.set_active_id(Some(&port.to_string()));}
        else{self.list.set_active(None);}
        self.controls();
        if Self::smoke() {
            assert_eq!(self.list.active_id().as_deref().and_then(|id|id.parse::<u16>().ok()),selected);
            eprintln!("WEAVE_TEMPLATE_LIST_READY count={}",ports.len());
            eprintln!("WEAVE_TEMPLATE_REFRESH_SELECTION selected={} apply={} delete={} export={} replace={} preflight={}",
                selected.map(|port|port.to_string()).unwrap_or_else(||"none".to_string()),
                self.apply.is_sensitive(),self.delete.is_sensitive(),self.export.is_sensitive(),
                self.manual_replace.is_sensitive(),self.preflight.is_sensitive());
        }
    }
    fn invalidate_list(&self){
        self.clear_recovery();self.recovery_panel.set_visible(false);
        self.clear_backup_review();
        self.clear_undo();
        self.clear_manual();
        self.clear_preflight();
        self.snapshot.borrow_mut().take();
        self.list.remove_all();
        self.delete_review.set(None);
        self.delete.set_label("删除选中模板 (Alt+D)");
        self.controls();
    }
    fn reveal_manager(&self) {
        let panel=self.panel.clone();
        let list=self.list.clone();
        // GTK may not have allocated a newly shown panel on the response
        // callback. Scroll the real containing viewport after one layout.
        glib::timeout_add_local_once(std::time::Duration::from_millis(80),move ||{
            if !panel.is_mapped() {return;}
            list.grab_focus();
            let Some(scroll)=panel.ancestor(gtk::ScrolledWindow::static_type())
                .and_then(|widget|widget.downcast::<gtk::ScrolledWindow>().ok()) else{return;};
            let Some(viewport)=scroll.child() else{return;};
            let Some(bounds)=panel.compute_bounds(&viewport) else{return;};
            let adjustment=scroll.vadjustment();
            let offset=adjustment.value();
            let top=offset+f64::from(bounds.y());
            let bottom=top+f64::from(bounds.height())+48.0;
            let target=if bottom>offset+adjustment.page_size(){
                bottom-adjustment.page_size()
            }else if top<offset {top}else{offset};
            adjustment.set_value(target.clamp(adjustment.lower(),(adjustment.upper()-adjustment.page_size()).max(adjustment.lower())));
        });
    }
    fn list(&self) {
        if self.busy.get() {return;}
        let Some(store)=self.store.clone() else {return;};
        // Capture the exact selected port before the loading path clears the combo.
        let previous_selection=self.snapshot.borrow().as_ref().map(|_|self.selected());
        self.panel.set_visible(true);
        self.manage.set_label("刷新已保存模板 (Alt+M)");
        self.busy.set(true);
        self.invalidate_list();
        self.status.set_text("正在读取已保存模板…");
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move {
            let result=gio::spawn_blocking(move ||store.load()).await.unwrap_or(Err(LocalError::Io));
            h.busy.set(false);
            match result {
                Ok(snapshot)=>{
                    let count=snapshot.ports().len();
                    let removed=previous_selection.flatten().is_some_and(|port|!snapshot.ports().contains(&port));
                    h.update_list_with_selection(snapshot,previous_selection);
                    let message=if removed {
                        format!("已保存 {count} 项直连端口模板；原选中模板已不存在，请重新选择。未启用连接。")
                    }else{format!("已保存 {count} 项直连端口模板。未启用连接。")};
                    h.status.set_text(&message);
                    h.reveal_manager();
                }
                Err(error)=>{
                    h.invalidate_list();
                    h.clear_applied();
                    h.status.set_text(&format!("读取未确认：{}。未覆盖已有资料。",error.message()));
                    if matches!(error,LocalError::MissingCurrent|LocalError::Format|LocalError::Capacity|LocalError::NoBackup){
                        h.recovery_panel.set_visible(true);
                        h.recovery_open.set_label("审阅上一份模板恢复 (Alt+Shift+R)");
                        h.controls();
                        h.recovery_open.grab_focus();
                        if Self::smoke(){eprintln!("WEAVE_TEMPLATE_RECOVERY_AVAILABLE {:?}",error);}
                    }
                }
            }
        });
    }
    fn apply(&self) {
        self.clear_preflight();
        if self.busy.get() || self.external_preview_busy.get() || !self.apply.is_sensitive(){return;}
        let Some(port)=self.selected() else{return;};
        let Some(store)=self.store.clone() else{return;};
        let Some(expected)=self.snapshot.borrow().clone() else{return;};
        self.preview.set(None);
        self.applied_port.set(None);
        self.clear_home();
        self.delete_review.set(None);
        self.delete.set_label("删除选中模板 (Alt+D)");
        self.busy.set(true);
        self.controls();
        (self.on_preview)(SavedPreview::Loading);
        self.status.set_text("正在重新核验选中的本地模板…");
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move {
            let exact=expected.clone();
            let result=gio::spawn_blocking(move ||store.reviewed_template(&exact,port)).await
                .unwrap_or(Err(LocalError::Io));
            h.busy.set(false);
            let applied=match result {
                Ok(config)=>{
                    h.applied_port.set(Some(config.port()));
                    *h.applied_review.borrow_mut()=Some((expected,config.port()));
                    h.invalidate_home_readiness();
                    if Self::smoke(){eprintln!("WEAVE_HOME_TEMPLATE_SELECTED port={}",config.port());}
                    (h.on_preview)(SavedPreview::Applied(config));
                    h.status.set_text("所选模板已用于离线预览；没有启用连接。");
                    Some(config.port())
                }
                Err(error)=>{
                    h.invalidate_list();
                    (h.on_preview)(SavedPreview::Rejected);
                    h.status.set_text(&format!("无法确认所选模板：{}。请刷新。",error.message()));
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_APPLY_REJECTED {:?}",error);}
                    None
                }
            };
            h.controls();
            if let Some(port)=applied {
                // The selected action was temporarily insensitive while the
                // exact snapshot was read. Restore its real keyboard focus.
                if h.apply.is_mapped() {h.apply.grab_focus();}
                if Self::smoke(){
                    assert_eq!(h.selected(),Some(port));
                    assert!(h.delete.is_sensitive()&&h.apply.is_sensitive());
                    assert!(Self::focus_in_subtree(&h.apply));
                    eprintln!("WEAVE_TEMPLATE_APPLY_OK port={port}");
                    eprintln!("WEAVE_TEMPLATE_APPLY_READY");
                }
            }
        });
    }
    fn restore_remembered(&self){
        let Some(store)=self.store.clone()else{self.remember_status.set_text("本地选用资料不可使用。");return;};
        self.busy.set(true);self.controls();
        let generation=self.home_generation.get();let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move ||{
                let record=store.load_remembered()?;
                let restored=store.restore_remembered(&record);
                Ok::<_,LocalError>((record,restored))
            }).await.unwrap_or(Err(LocalError::Io));
            h.busy.set(false);
            match result{
                Ok((record,restored))=>{
                    *h.remembered.borrow_mut()=Some(record.clone());
                    match restored{
                        Ok(Some((expected,config))) if h.home_generation.get()==generation=>{
                            h.applied_port.set(Some(config.port()));
                            *h.applied_review.borrow_mut()=Some((expected,config.port()));
                            h.invalidate_home_readiness();
                            (h.on_preview)(SavedPreview::Applied(config));
                            h.remember_status.set_text(&format!("已恢复明确记住的直连端口 {}；仅恢复预览，没有运行核心。",config.port()));
                            if Self::smoke(){eprintln!("WEAVE_HOME_REMEMBER_RESTORED port={} preview-only",config.port());}
                        }
                        Ok(Some(_))=>{
                            h.remember_status.set_text("已有记住项；本次操作已改变选用，未恢复旧预览。");
                        }
                        Ok(None)=>{
                            h.remember_status.set_text("未记住选用；重启不会自动恢复。");
                            if Self::smoke(){eprintln!("WEAVE_HOME_REMEMBER_ABSENT");}
                        }
                        Err(_)=>{
                            h.remember_status.set_text("记住项与当前保存资料不再一致或无法读取；未恢复。请重新选用或明确忘记。");
                            if Self::smoke(){eprintln!("WEAVE_HOME_REMEMBER_STALE no-restore");}
                        }
                    }
                }
                Err(_)=>h.remember_status.set_text("记住资料不可读取；不会覆盖。"),
            }
            h.controls();
        });
    }
    fn remember_opt_in(&self,forget:bool){
        if self.busy.get()||!(if forget{self.home_forget.is_sensitive()}else{self.home_remember.is_sensitive()}){return;}
        let Some(store)=self.store.clone()else{return;};
        let Some(previous)=self.remembered.borrow().clone()else{return;};
        let current=self.applied_review.borrow().clone();
        if !forget&&current.is_none(){return;}
        self.begin_write();self.remember_status.set_text(if forget{"正在忘记上次选用…"}else{"正在记住已选用的准确保存模板…"});
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move ||{
                let operation=if forget{store.forget_remembered(&previous)}else{
                    let Some((expected,port))=current else{return (Err(LocalError::MissingEntry),Err(LocalError::Io));};
                    store.remember_template(&previous,&expected,port)
                };
                let observed=store.load_remembered();
                (operation,observed)
            }).await.unwrap_or((Err(LocalError::Io),Err(LocalError::Io)));
            h.busy.set(false);h.writing.set(false);
            let close=h.close_after.replace(false);
            let (operation,observed)=result;
            let success=operation.as_ref().is_ok_and(|record|observed.as_ref()==Ok(record));
            match operation{
                Ok(record) if observed.as_ref()==Ok(&record)=>{
                    *h.remembered.borrow_mut()=Some(record.clone());
                    if forget{
                        h.remember_status.set_text("已忘记；当前仅预览，下次启动不会恢复该选用。");
                        if Self::smoke(){eprintln!("WEAVE_HOME_REMEMBER_FORGOTTEN");}
                    }else{
                        if let Some(port)=record.port(){
                            h.remember_status.set_text(&format!("已记住直连端口 {port}；重启仅恢复准确保存的预览，不会运行核心。"));
                            if Self::smoke(){eprintln!("WEAVE_HOME_REMEMBER_COMMITTED port={port} preview-only");}
                        }else{h.remember_status.set_text("记住选用的修改未确认。");}
                    }
                }
                _=>{
                    *h.remembered.borrow_mut()=observed.ok();
                    if !forget{h.invalidate_list();h.clear_applied();}
                    h.remember_status.set_text("记住选用的修改未确认；不会自动恢复或运行核心。");
                    if Self::smoke(){eprintln!("WEAVE_HOME_REMEMBER_WRITE_UNCONFIRMED");}
                }
            }
            h.controls();
            h.finish_deferred_close(close,success);
        });
    }
    fn clear_home(&self){
        let existed=self.applied_review.borrow_mut().take().is_some();
        self.invalidate_home_readiness();
        if existed&&Self::smoke(){eprintln!("WEAVE_HOME_TEMPLATE_CLEARED");}
    }
    pub fn invalidate_home_readiness(&self){
        self.home_generation.set(self.home_generation.get().wrapping_add(1));
        let port=self.applied_review.borrow().as_ref().map(|(_,port)|*port);
        if let Some(port)=port{
            self.home_status.set_text(&format!("已选用保存的直连模板 {port}；尚未核验本次准备状态。未启用连接。"));
        }else{
            self.home_status.set_text("尚未选用已保存的直连模板。");
        }
    }
    /// On an ordinary Home re-entry, retire a stale selected snapshot
    /// without checking/executing the core or writing any local record.
    /// Explicit operations still own their stronger exact acceptance;
    /// this observation cannot overwrite a newer selection or manual check.
    pub fn refresh_home_selection(&self){
        if self.busy.get()||self.external_preview_busy.get()||self.store.is_none(){return;}
        let Some(port)=self.applied_review.borrow().as_ref().map(|(_,port)|*port)else{return;};
        self.invalidate_home_readiness();
        let generation=self.home_generation.get();
        self.home_status.set_text(&format!("正在重新确认选用的保存模板 {port}…未启用连接。"));
        // Navigation may repeat before disk I/O finishes. Keep only the newest
        // requested generation; do not queue one blocking job per entry.
        if !self.home_refresh.request(generation){return;}
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            while let Some(generation)=h.home_refresh.next(){
                match disposition(generation,h.home_generation.get(),h.busy.get()||h.external_preview_busy.get()){
                    RefreshDisposition::Superseded=>continue,
                    RefreshDisposition::Busy=>{h.invalidate_home_readiness();continue;}
                    RefreshDisposition::Current=>{}
                }
                let Some(store)=h.store.clone()else{h.invalidate_home_readiness();continue;};
                let Some((expected,port))=h.applied_review.borrow().clone()else{h.invalidate_home_readiness();continue;};
                let exact=expected.clone();
                // At most one read-only Home refresh is outstanding. A newer
                // admitted request will re-read, rather than reuse this result.
                let result=gio::spawn_blocking(move ||store.reviewed_template(&exact,port)).await.unwrap_or(Err(LocalError::Io));
                if h.applied_review.borrow().as_ref()!=Some(&(expected,port)){continue;}
                match disposition(generation,h.home_generation.get(),h.busy.get()||h.external_preview_busy.get()){
                    RefreshDisposition::Superseded=>continue,
                    RefreshDisposition::Busy=>{h.invalidate_home_readiness();continue;}
                    RefreshDisposition::Current=>{}
                }
                match result{
                    Ok(_)=>{
                        h.home_status.set_text(&format!("保存的直连模板 {port} 仍一致；本机核心须手动核验。未启用连接。"));
                        if Self::smoke(){eprintln!("WEAVE_HOME_SELECTION_REFRESH_CURRENT port={port} exact-read-only");}
                    }
                    Err(_)=>{
                        h.invalidate_list();h.clear_applied();
                        h.home_status.set_text("选用的保存模板已变化或不可读；请到本地配置重新选用。");
                        if h.remembered.borrow().as_ref().and_then(RememberedTemplate::port).is_some(){h.remember_status.set_text("记住项可能已变化；重启仍须准确核验资料，不会直接恢复。");}
                        if Self::smoke(){eprintln!("WEAVE_HOME_SELECTION_REFRESH_STALE exact-read-only");}
                    }
                }
                h.controls();
            }
        });
    }
    fn check_exact_template(store:&TemplateStore,expected:&TemplateSnapshot,port:u16)->Result<crate::core_custody::State,LocalError>{
        let template=store.reviewed_template(expected,port)?;
        let state=crate::core_custody::check_installed();
        if store.reviewed_template(expected,port)?!=template{return Err(LocalError::Io);}
        Ok(state)
    }
    fn check_home(&self){
        if self.busy.get()||self.external_preview_busy.get()||!self.home_check.is_sensitive(){return;}
        let Some(store)=self.store.clone() else{return;};
        let Some((expected,port))=self.applied_review.borrow().clone() else{return;};
        self.invalidate_home_readiness(); // supersede a pending read-only navigation refresh
        self.busy.set(true);self.controls();
        self.home_status.set_text("正在核验选用的保存模板与固定本机核心…");
        let generation=self.home_generation.get();
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move ||Self::check_exact_template(&store,&expected,port)).await.unwrap_or(Err(LocalError::Io));
            h.busy.set(false);
            if h.home_generation.get()!=generation{h.controls();return;}
            match result{
                Ok(state)=>{
                    h.home_status.set_text(&format!("本次检查：选用的直连模板 {port} 格式已核验。\n本机核心：{}\n未运行核心，未验证实际连接。",state.text()));
                    if Self::smoke(){eprintln!("WEAVE_HOME_TEMPLATE_READY port={port} core={state:?} read-only-no-execution");}
                }
                Err(_)=>{
                    h.invalidate_list();h.clear_applied();
                    h.home_status.set_text("选用的保存模板已变化或不可读；请到本地配置重新选用。");
                    if h.remembered.borrow().as_ref().and_then(RememberedTemplate::port).is_some(){h.remember_status.set_text("记住项可能已变化；重启仍须准确核验资料，不会直接恢复。");}
                    if Self::smoke(){eprintln!("WEAVE_HOME_TEMPLATE_STALE_REFUSED");}
                }
            }
            h.controls();
        });
    }
    pub fn clear_preflight(&self){
        self.preflight_generation.set(self.preflight_generation.get().wrapping_add(1));
        self.preflight_status.set_text("尚未联合检查。");
    }
    fn preflight(&self){
        if self.busy.get()||self.external_preview_busy.get()||!self.preflight.is_sensitive(){return;}
        let Some(port)=self.selected() else{return;};
        let Some(store)=self.store.clone() else{return;};
        let Some(expected)=self.snapshot.borrow().clone() else{return;};
        self.busy.set(true);
        self.controls();
        self.preflight_status.set_text("正在重新读取模板并检查固定本机核心…");
        let generation=self.preflight_generation.get();
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move {
            let result=gio::spawn_blocking(move ||Self::check_exact_template(&store,&expected,port)).await.unwrap_or(Err(LocalError::Io));
            h.busy.set(false);
            if h.preflight_generation.get()!=generation {
                h.controls();return;
            }
            match result {
                Ok(state)=>{
                    h.preflight_status.set_text(&format!("本次检查：保存的直连模板 {port} 格式已核验。\n本机核心：{}\n未运行核心，未验证实际连接；模板或核心变化后须重新检查。",state.text()));
                }
                Err(error)=>{
                    h.invalidate_list();
                    h.clear_applied();
                    h.preflight_status.set_text(&format!("所选模板无法确认：{}。请刷新列表；未运行核心。",error.message()));
                }
            }
            h.controls();
        });
    }
    // Guarded package smoke uses the same visible manager actions. The
    // caller has already established a private, synthetic smoke root.
    pub fn verify_readiness(&self,expected_core:crate::core_custody::State,show_home:impl FnOnce(),show_configuration:impl FnOnce()){
        let store=self.store.clone().expect("isolated template store");
        let empty=store.load().expect("isolated template snapshot");
        assert!(empty.ports().is_empty());
        let value=FixtureConfig::from_port(42424).unwrap();
        let saved=store.mutate(&empty,TemplateMutation::Save(value)).unwrap();
        let settle=|h:&Self|{
            let deadline=std::time::Instant::now()+std::time::Duration::from_secs(10);
            while h.busy.get()&&std::time::Instant::now()<deadline{
                glib::MainContext::default().iteration(false);
                std::thread::sleep(std::time::Duration::from_millis(5));
            }
            assert!(!h.busy.get());
        };
        self.manage.emit_clicked();settle(self);
        assert_eq!(self.selected(),Some(42424));
        assert!(self.preflight.is_sensitive());
        self.preflight.emit_clicked();settle(self);
        let status=self.preflight_status.text();
        assert!(status.contains("保存的直连模板 42424 格式已核验"));
        assert!(status.contains(expected_core.text()));
        assert!(status.contains("未运行核心"));
        assert_eq!(store.load().unwrap(),saved);
        eprintln!("WEAVE_SAVED_READINESS_NATIVE_OK {:?} exact-template read-only-no-execution",expected_core);
        self.apply.emit_clicked();settle(self);
        show_home();
        let mapped_deadline=std::time::Instant::now()+std::time::Duration::from_secs(2);
        while !self.home_check.is_mapped()&&std::time::Instant::now()<mapped_deadline{
            glib::MainContext::default().iteration(false);
            std::thread::sleep(std::time::Duration::from_millis(5));
        }
        assert!(self.home_check.is_mapped()&&self.home_check.is_sensitive());
        // Exercise the actual Home refresh path in this owned GTK fixture. The
        // same main-context turn admits a burst without inventing a disk delay.
        for _ in 0..128 {self.refresh_home_selection();}
        let latest=self.home_generation.get();
        assert!(self.home_refresh.is_active());
        assert_eq!(self.home_refresh.pending_generation(),Some(latest));
        let settle_refresh=|h:&Self|{
            let deadline=std::time::Instant::now()+std::time::Duration::from_secs(10);
            while h.home_refresh.is_active()&&std::time::Instant::now()<deadline{
                glib::MainContext::default().iteration(false);
                std::thread::sleep(std::time::Duration::from_millis(5));
            }
            assert!(!h.home_refresh.is_active());
            assert_eq!(h.home_refresh.pending_generation(),None);
        };
        settle_refresh(self);
        assert_eq!(self.home_generation.get(),latest);
        assert!(self.home_status.text().contains("仍一致"));
        assert_eq!(store.load().unwrap(),saved);
        // An explicit foreground check supersedes a pending navigation read.
        // Its stronger real core/template verdict must remain after both settle.
        self.refresh_home_selection();
        self.home_check.emit_clicked();settle(self);settle_refresh(self);
        eprintln!("WEAVE_HOME_REFRESH_LANE_NATIVE_OK latest-only no-write explicit-check-owns-status");
        assert!(self.home_status.text().contains("选用的直连模板 42424 格式已核验"));
        assert!(self.home_status.text().contains(expected_core.text()));
        assert!(self.home_status.text().contains("未运行核心"));
        assert_eq!(store.load().unwrap(),saved);
        eprintln!("WEAVE_HOME_TEMPLATE_NATIVE_CUSTODY_OK {:?} visible-home actual-saved-template read-only-no-execution",expected_core);
        let additional=FixtureConfig::from_port(42425).unwrap();
        let outside=store.mutate(&saved,TemplateMutation::Save(additional)).unwrap();
        self.home_check.emit_clicked();settle(self);
        assert!(self.home_status.text().contains("已变化或不可读"));
        assert!(self.applied_review.borrow().is_none()&&!self.home_check.is_sensitive());
        assert_eq!(store.load().unwrap(),outside);
        eprintln!("WEAVE_HOME_TEMPLATE_NATIVE_STALE_OK exact-outside-change no-write reapply-required");
        show_configuration();
        self.manage.emit_clicked();settle(self);
        assert_eq!(self.preflight_status.text().as_str(),"尚未联合检查。");
        let changed=store.mutate(&outside,TemplateMutation::Save(FixtureConfig::from_port(42426).unwrap())).unwrap();
        self.preflight.emit_clicked();settle(self);
        assert!(self.preflight_status.text().contains("所选模板无法确认"));
        assert!(!self.preflight.is_sensitive());
        assert!(self.applied_review.borrow().is_none()&&!self.home_check.is_sensitive());
        assert_eq!(store.load().unwrap(),changed);
        self.manage.emit_clicked();settle(self);
        self.preflight.emit_clicked();settle(self);
        assert!(self.preflight_status.text().contains("42424"));
        self.list.set_active_id(Some("42425"));
        assert_eq!(self.selected(),Some(42425));
        assert_eq!(self.preflight_status.text().as_str(),"尚未联合检查。");
        self.preflight.emit_clicked();
        assert!(self.busy.get());
        self.set_preview(None); // External preview invalidates the in-flight read.
        settle(self);
        assert_eq!(self.preflight_status.text().as_str(),"尚未联合检查。");
        assert_eq!(store.load().unwrap(),changed);
        let remaining=store.mutate(&changed,TemplateMutation::Delete(42426)).unwrap();
        let remaining=store.mutate(&remaining,TemplateMutation::Delete(42425)).unwrap();
        let empty=store.mutate(&remaining,TemplateMutation::Delete(42424)).unwrap();
        assert!(empty.ports().is_empty());
        self.manage.emit_clicked();settle(self);
        assert_eq!(self.preflight_status.text().as_str(),"尚未联合检查。");
        assert!(!self.preflight.is_sensitive());
        eprintln!("WEAVE_SAVED_READINESS_STALE_CLEARED exact-snapshot unchanged-by-check");
    }
    fn export_selected(&self){
        if self.busy.get()||!self.export.is_sensitive()||self.export_dialog.borrow().is_some(){return;}
        let Some(port)=self.selected() else{return;};
        let Some(store)=self.store.clone() else{return;};
        let Some(expected)=self.snapshot.borrow().clone() else{return;};
        let Some(parent)=self.export.root().and_then(|root|root.downcast::<gtk::Window>().ok()) else{return;};
        self.clear_recovery();self.clear_manual();
        let dialog=gtk::FileChooserNative::new(Some("保存本地直连模板"),Some(&parent),gtk::FileChooserAction::Save,Some("保存新文件"),Some("取消"));
        dialog.set_modal(true);
        dialog.set_select_multiple(false);
        let filter=gtk::FileFilter::new();
        filter.set_name(Some("直连模板（.yaml）"));filter.add_pattern("*.yaml");dialog.add_filter(&filter);
        if let Some(folder)=std::env::var_os("HOME").map(PathBuf::from).filter(|p|p.is_absolute()){
            let _=dialog.set_current_folder(Some(&gio::File::for_path(folder)));
        }
        dialog.set_current_name("weave-local-direct.yaml");
        self.export_status.set_text(&format!("将端口 {port} 导出为规范配置。只能创建新文件。"));
        self.busy.set(true);self.controls();
        *self.export_dialog.borrow_mut()=Some(dialog.clone());
        let h=self.clone();
        dialog.connect_response(move |dialog,response|{
            let path=if response==gtk::ResponseType::Accept{
                dialog.file().filter(|file|file.is_native()).and_then(|file|file.path())
            }else{None};
            dialog.hide();h.export_dialog.borrow_mut().take();
            let Some(path)=path else{
                h.busy.set(false);h.controls();
                if h.export.is_mapped()&&h.export.is_sensitive(){h.export.grab_focus();}
                h.export_status.set_text(if response==gtk::ResponseType::Accept{"只接受明确选择的本机文件；未导出。"}else{"已取消；未创建任何文件。"});
                if Self::smoke(){eprintln!("WEAVE_TEMPLATE_EXPORT_CANCELLED");}
                return;
            };
            if Self::smoke(){
                let root=PathBuf::from(std::env::var_os("WEAVE_SMOKE_ROOT").expect("guarded synthetic smoke root"));
                assert_eq!(path,root.join("home/weave-local-direct.yaml"));
                eprintln!("WEAVE_TEMPLATE_EXPORT_DESTINATION exact-synthetic-file");
            }
            h.begin_write();
            h.export_status.set_text("正在核对所选模板并创建新文件…");
            let task=h.clone();let store=store.clone();let expected=expected.clone();
            glib::MainContext::default().spawn_local(async move{
                let result=gio::spawn_blocking(move ||store.checked_export_template(&expected,port,&path)).await
                    .unwrap_or(Err(TemplateExportError::Snapshot(LocalError::Io)));
                task.busy.set(false);task.writing.set(false);
                let close=task.close_after.replace(false);
                let success=result.is_ok();
                match result{
                    Ok(())=>{
                        task.export_status.set_text("已创建并核对规范直连模板文件；未覆盖原有文件。");
                    }
                    Err(TemplateExportError::Snapshot(error))=>{
                        task.invalidate_list();task.clear_applied();
                        task.export_status.set_text(&format!("模板无法确认：{}。请刷新。",error.message()));
                    }
                    Err(TemplateExportError::Destination(error))=>{
                        task.export_status.set_text(&format!("导出未确认：{}。",error.message()));
                    }
                }
                task.controls();
                if !close&&task.export.is_mapped()&&task.export.is_sensitive(){task.export.grab_focus();}
                if success&&Self::smoke(){eprintln!("WEAVE_TEMPLATE_EXPORT_NATIVE_OK port={port} exact-private-new-file");}
                task.finish_deferred_close(close,success);
            });
        });
        dialog.show();
    }
    fn clear_backup_review(&self){
        self.backup_generation.set(self.backup_generation.get().wrapping_add(1));
        self.backup_review.borrow_mut().take();
        self.backup_status.set_text("仅备份本地端口，不含路径、凭据或连接。导入只合并缺少项。");
    }
    pub fn leave_configuration(&self){
        self.clear_recovery();self.clear_backup_review();self.controls();
    }
    fn clear_recovery(&self){
        self.recovery_generation.set(self.recovery_generation.get().wrapping_add(1));
        self.recovery_review.borrow_mut().take();
        self.recovery_status.set_text(if self.snapshot.borrow().is_some(){
            "可审阅上一次有效版本；确认后保留当前版本作为新的上一份。"
        }else{"仅恢复已验证的上一份端口列表；可能丢失更新的修改。"});
    }
    fn review_recovery(&self){
        if !self.recovery_open.is_sensitive()||!self.recovery_panel.is_visible(){return;}
        let Some(store)=self.store.clone()else{return;};
        self.clear_recovery();self.clear_backup_review();self.clear_manual();self.clear_preflight();
        self.delete_review.set(None);self.delete.set_label("删除选中模板 (Alt+D)");
        if self.undo_reviewed.get(){
            let candidate=self.undo.borrow().clone();
            if let Some(candidate)=candidate{self.offer_undo(candidate.after,candidate.inverse);}
        }
        self.busy.set(true);self.controls();
        self.recovery_status.set_text("正在核验上一份模板与当前资料…未恢复。");
        let expected=self.snapshot.borrow().clone();
        let previous=expected.is_some();
        let generation=self.recovery_generation.get();let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move ||match expected{
                Some(expected)=>store.review_previous(&expected).map(RestoreReview::Previous),
                None=>store.review_recovery().map(RestoreReview::Damage),
            }).await.unwrap_or(Err(LocalError::Io));
            h.busy.set(false);
            if h.recovery_generation.get()!=generation{h.controls();return;}
            match result{
                Ok(review)=>{
                    let format_ports=|ports:&[u16]|{
                        if ports.is_empty(){"（无）".to_owned()}else{ports.iter().map(u16::to_string).collect::<Vec<_>>().join("、")}
                    };
                    let (count,added,removed)=match &review{
                        RestoreReview::Damage(review)=>{
                            let kind=if review.kind()==RecoveryKind::Missing{"当前模板缺失"}else{"当前模板损坏"};
                            let count=review.ports().len();
                            h.recovery_status.set_text(&format!("{kind}。上一份有效列表含 {count} 项：{}。确认恢复后忘记之前记住的选用，不会自动选用或运行核心。未知的新修改无法恢复。",format_ports(review.ports())));
                            (count,0,0)
                        }
                        RestoreReview::Previous(review)=>{
                            let count=review.ports().len();
                            let added=review.added().len();let removed=review.removed().len();
                            h.recovery_status.set_text(&format!("恢复上一次有效版本后共 {count} 项。新增 {added}：{}；移除 {removed}：{}。当前版本会成为新的上一份。确认后忘记之前记住的选用，不会自动选用或运行核心。",format_ports(review.added()),format_ports(review.removed())));
                            (count,added,removed)
                        }
                    };
                    *h.recovery_review.borrow_mut()=Some(review);
                    h.controls();
                    let focus=h.clone();
                    glib::timeout_add_local_once(std::time::Duration::from_millis(100),move ||{
                        if focus.recovery_generation.get()!=generation||!focus.recovery_confirm.is_sensitive(){return;}
                        focus.recovery_confirm.grab_focus();
                        if Self::smoke()&&Self::focus_in_subtree(&focus.recovery_confirm){
                            if previous{eprintln!("WEAVE_TEMPLATE_PREVIOUS_REVIEW count={count} added={added} removed={removed}");}
                            else{eprintln!("WEAVE_TEMPLATE_RECOVERY_REVIEW count={count}");}
                        }
                    });
                }
                Err(error)=>{
                    h.recovery_status.set_text(&format!("不能恢复：{}。未覆盖已有资料或选用。",error.message()));
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_{}_REFUSED {:?}",if previous{"PREVIOUS"}else{"RECOVERY"},error);}
                }
            }
            h.controls();
        });
    }
    fn confirm_recovery(&self){
        if !self.recovery_confirm.is_sensitive(){return;}
        let Some(store)=self.store.clone()else{return;};
        let Some(review)=self.recovery_review.borrow_mut().take()else{return;};
        let previous=review.is_previous();
        self.begin_write();self.clear_recovery();
        self.recovery_status.set_text("正在按已审阅的准确字节恢复…");
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move ||match review{
                RestoreReview::Damage(review)=>store.restore_recovery(&review),
                RestoreReview::Previous(review)=>store.restore_previous(&review),
            }).await.unwrap_or(Err(LocalError::Io));
            h.writing.set(false);h.busy.set(false);
            let close=h.close_after.replace(false);
            let success=result.is_ok();
            match result{
                Ok((snapshot,remembered))=>{
                    let count=snapshot.ports().len();
                    h.clear_applied();*h.remembered.borrow_mut()=Some(remembered);
                    h.remember_status.set_text("恢复后未记住选用；请明确重新选用。");
                    h.update_list(snapshot);
                    h.status.set_text(&format!("{}已确认，{count} 项。未选用、未运行核心。",if previous{"上一次有效版本回退"}else{"上一份模板恢复"}));
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_{}_COMMITTED count={count}",if previous{"PREVIOUS"}else{"RECOVERY"});}
                }
                Err(error)=>{
                    h.invalidate_list();h.clear_applied();
                    h.remembered.borrow_mut().take();
                    h.remember_status.set_text("恢复未确认；记住的选用可能已清除。重新启动后再核验。");
                    if previous{
                        h.status.set_text(&format!("回退未确认：{}。请刷新后重新审阅。",error.message()));
                    }else{
                        h.recovery_panel.set_visible(true);
                        h.recovery_open.set_label("审阅上一份模板恢复 (Alt+Shift+R)");
                        h.recovery_status.set_text(&format!("恢复未确认：{}。请重新审阅。",error.message()));
                    }
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_{}_REJECTED {:?}",if previous{"PREVIOUS"}else{"RECOVERY"},error);}
                }
            }
            h.controls();
            h.finish_deferred_close(close,success);
        });
    }
    fn open_backup(&self,export:bool){
        if self.busy.get()||self.export_dialog.borrow().is_some()||
            !(if export{self.backup_export.is_sensitive()}else{self.backup_import.is_sensitive()}){return;}
        let Some(store)=self.store.clone()else{return;};
        let Some(expected)=self.snapshot.borrow().clone()else{return;};
        let Some(parent)=self.backup_import.root().and_then(|root|root.downcast::<gtk::Window>().ok())else{return;};
        self.clear_recovery();self.clear_backup_review();self.clear_manual();
        let title=if export{"保存全部直连模板备份"}else{"选择直连模板备份"};
        let action=if export{gtk::FileChooserAction::Save}else{gtk::FileChooserAction::Open};
        let accept=if export{"保存新文件"}else{"审阅备份"};
        let dialog=gtk::FileChooserNative::new(Some(title),Some(&parent),action,Some(accept),Some("取消"));
        dialog.set_modal(true);dialog.set_select_multiple(false);
        let filter=gtk::FileFilter::new();filter.set_name(Some("直连模板备份（.txt）"));filter.add_pattern("*.txt");dialog.add_filter(&filter);
        if let Some(folder)=std::env::var_os("HOME").map(PathBuf::from).filter(|p|p.is_absolute()){
            let _=dialog.set_current_folder(Some(&gio::File::for_path(folder)));
        }
        if export{dialog.set_current_name("weave-local-templates.txt");}
        self.backup_status.set_text(if export{"保存当前准确列表为新备份。"}else{"选择本机备份，先审阅，未保存。"});
        self.busy.set(true);self.controls();
        *self.export_dialog.borrow_mut()=Some(dialog.clone());
        let generation=self.backup_generation.get();let h=self.clone();
        dialog.connect_response(move |dialog,response|{
            let path=if response==gtk::ResponseType::Accept{dialog.file().filter(|file|file.is_native()).and_then(|file|file.path())}else{None};
            dialog.hide();h.export_dialog.borrow_mut().take();
            let Some(path)=path else{
                h.busy.set(false);h.controls();h.backup_status.set_text("已取消或未选择本机文件；未写入。");
                if Self::smoke(){eprintln!("WEAVE_TEMPLATE_BACKUP_FILE_CANCELLED");}
                return;
            };
            if h.backup_generation.get()!=generation{h.busy.set(false);h.controls();return;}
            if export{
                h.begin_write();h.backup_status.set_text("正在核对完整保存列表并创建新备份…");
                let task=h.clone();let store=store.clone();let expected=expected.clone();
                glib::MainContext::default().spawn_local(async move{
                    let result=gio::spawn_blocking(move ||store.checked_export_backup(&expected,&path)).await
                        .unwrap_or(Err(TemplateExportError::Snapshot(LocalError::Io)));
                    task.busy.set(false);task.writing.set(false);
                    let close=task.close_after.replace(false);
                    let success=result.is_ok();
                    match result{
                        Ok(())=>{
                            task.backup_status.set_text("已创建并核对完整端口备份；未覆盖原有文件。");
                            if Self::smoke(){eprintln!("WEAVE_TEMPLATE_BACKUP_EXPORTED");}
                        }
                        Err(TemplateExportError::Snapshot(error))=>{
                            task.invalidate_list();task.clear_applied();
                            task.backup_status.set_text(&format!("保存列表无法确认：{}。请刷新。",error.message()));
                        }
                        Err(TemplateExportError::Destination(error))=>task.backup_status.set_text(&format!("备份导出未确认：{}。",error.message())),
                    }
                    task.controls();task.finish_deferred_close(close,success);
                });
            }else{
                h.backup_status.set_text("正在读取有界端口备份…");
                let task=h.clone();let store=store.clone();let expected=expected.clone();
                glib::MainContext::default().spawn_local(async move{
                    let result=gio::spawn_blocking(move ||{
                        let backup=crate::config_preview_file::preview_backup(&path).map_err(|e|(e.message(),false))?;
                        store.review_backup(&expected,backup).map_err(|e|(e.message(),e!=LocalError::Capacity))
                    }).await.unwrap_or(Err(("无法读取备份",false)));
                    task.busy.set(false);
                    if task.backup_generation.get()!=generation{task.controls();return;}
                    match result{
                        Ok(review)=>{
                            let additions=review.additions().iter().map(|port|port.to_string()).collect::<Vec<_>>().join("、");
                            let count=review.additions().len();let existing=review.duplicates();
                            let detail=if additions.is_empty(){"没有新增端口。".to_owned()}else{format!("新增端口：{additions}。")};
                            task.backup_status.set_text(&format!("将新增 {count} 项，已存在 {existing} 项。{detail} 保留原有模板；未保存。"));
                            *task.backup_review.borrow_mut()=Some(review);
                            if Self::smoke(){eprintln!("WEAVE_TEMPLATE_BACKUP_REVIEW added={count} existing={existing}");}
                        }
                        Err((error,source_changed))=>{
                            if source_changed{task.invalidate_list();task.clear_applied();}
                            task.backup_status.set_text(&format!("备份审阅未确认：{error}。未保存。"));
                            if Self::smoke(){eprintln!("WEAVE_TEMPLATE_BACKUP_REVIEW_REFUSED");}
                        }
                    }
                    task.controls();
                    if Self::smoke(){
                        let reviewed=task.backup_review.borrow();
                        assert_eq!(task.backup_confirm.is_sensitive(),reviewed.as_ref().is_some_and(|r|!r.additions().is_empty()));
                    }
                    if task.backup_confirm.is_sensitive(){
                        let generation=task.backup_generation.get();let focus=task.clone();let mut attempts=0;
                        glib::timeout_add_local(std::time::Duration::from_millis(50),move ||{
                            if focus.backup_generation.get()!=generation||!focus.backup_confirm.is_sensitive()||!focus.panel.is_mapped(){return glib::ControlFlow::Break;}
                            attempts+=1;
                            if focus.backup_confirm.is_mapped(){
                                focus.backup_confirm.grab_focus();
                                if Self::focus_in_subtree(&focus.backup_confirm){
                                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_BACKUP_REVIEW_READY");}
                                    return glib::ControlFlow::Break;
                                }
                            }
                            if attempts>=12{return glib::ControlFlow::Break;}
                            glib::ControlFlow::Continue
                        });
                    }
                });
            }
        });
        dialog.show();
    }
    fn confirm_backup(&self){
        if self.busy.get()||!self.backup_confirm.is_sensitive(){return;}
        let Some(store)=self.store.clone()else{return;};
        let Some(review)=self.backup_review.borrow_mut().take()else{return;};
        self.begin_write();self.backup_status.set_text("正在确认合并已审阅的缺少端口…");
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move ||store.merge_backup(&review)).await.unwrap_or(Err(LocalError::Io));
            h.busy.set(false);h.writing.set(false);
            let close=h.close_after.replace(false);
            let success=result.is_ok();
            match result{
                Ok(snapshot)=>{
                    let count=snapshot.ports().len();h.update_list(snapshot);
                    h.backup_status.set_text(&format!("已合并确认，现有 {count} 项；未自动选用或连接。"));
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_BACKUP_MERGED count={count}");}
                }
                Err(error)=>{
                    h.invalidate_list();h.clear_applied();
                    h.backup_status.set_text(&format!("合并未确认：{}。请刷新核对实际列表。",error.message()));
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_BACKUP_MERGE_REJECTED {:?}",error);}
                }
            }
            h.controls();h.finish_deferred_close(close,success);
        });
    }
    fn clear_manual(&self){
        self.manual_review.borrow_mut().take();
        self.manual_confirm.set_sensitive(false);
        self.manual_status.set_text("输入端口后审阅；确认前不会保存。");
    }
    fn review_manual(&self,replacing:bool){
        if self.busy.get()||!(if replacing{self.manual_replace.is_sensitive()}else{self.manual_create.is_sensitive()}){return;}
        self.clear_recovery();self.clear_manual();self.controls();
        let text=self.manual_input.text();
        let value=text.parse::<u16>().ok().filter(|p|p.to_string()==text.as_str())
            .and_then(|p|FixtureConfig::from_port(p).ok());
        let Some(value)=value else{
            self.manual_status.set_text("端口必须是 1–65535 的整数；未保存。");
            if Self::smoke(){eprintln!("WEAVE_TEMPLATE_MANUAL_INVALID");}
            return;
        };
        let Some(expected)=self.snapshot.borrow().clone() else{return;};
        let old=if replacing{self.selected()}else{None};
        if replacing&&old.is_none(){return;}
        if expected.ports().contains(&value.port()){
            self.manual_status.set_text("该端口已存在或未变化；未修改。");
            if Self::smoke(){eprintln!("WEAVE_TEMPLATE_MANUAL_DUPLICATE");}
            return;
        }
        let mutation=if let Some(old)=old{
            self.manual_status.set_text(&format!("将直连端口 {old} 替换为 {}；旧端口仅在确认时移除。未运行核心。",value.port()));
            TemplateMutation::Replace{old,new:value}
        }else{
            self.manual_status.set_text(&format!("将新建直连端口 {}；未保存或运行核心。",value.port()));
            TemplateMutation::Save(value)
        };
        *self.manual_review.borrow_mut()=Some((expected,mutation));
        self.controls();
        self.manual_confirm.grab_focus();
        if Self::smoke(){
            assert!(Self::focus_in_subtree(&self.manual_confirm));
            eprintln!("WEAVE_TEMPLATE_MANUAL_REVIEW {}",if replacing{"replace"}else{"create"});
        }
    }
    fn confirm_manual(&self){
        if self.busy.get()||!self.manual_confirm.is_sensitive(){return;}
        let Some(store)=self.store.clone() else{return;};
        let Some((expected,mutation))=self.manual_review.borrow_mut().take() else{return;};
        let replacing=matches!(mutation,TemplateMutation::Replace{..});
        let inverse=match mutation{TemplateMutation::Replace{old,new}=>FixtureConfig::from_port(old).ok().map(|value|TemplateMutation::Replace{old:new.port(),new:value}),_=>None};
        self.begin_write();
        self.manual_status.set_text("正在提交已审阅的端口修改…");
        if Self::smoke(){eprintln!("WEAVE_TEMPLATE_MANUAL_DISPATCH {}",if replacing{"replace"}else{"create"});}
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move ||store.mutate(&expected,mutation)).await.unwrap_or(Err(LocalError::Io));
            let outcome=result.as_ref().map(|_|()).map_err(|e|*e);
            h.finish_write(result,true,inverse);
            match outcome{
                Ok(())=>{
                    h.manual_input.set_text("");
                    h.manual_status.set_text(if replacing{"端口替换已确认。未运行核心。"}else{"端口新建已确认。未运行核心。"});
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_MANUAL_COMMITTED {}",if replacing{"replace"}else{"create"});}
                }
                Err(error)=>h.manual_status.set_text(&format!("端口修改未确认：{}。请刷新后重试。",error.message())),
            }
        });
    }
    fn save(&self) {
        if self.busy.get() || !self.save.is_sensitive() {return;}
        let Some(store)=self.store.clone() else {return;};
        let Some(value)=self.preview.get() else {return;};
        self.begin_write();
        self.status.set_text("正在保存已核验的端口模板…");
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move {
            let result=gio::spawn_blocking(move ||{
                let current=store.load()?;
                store.mutate(&current,TemplateMutation::Save(value))
            }).await.unwrap_or(Err(LocalError::Io));
            h.finish_write(result,true,None);
        });
    }
    fn delete(&self) {
        if self.busy.get() || !self.delete.is_sensitive() {return;}
        let Some(port)=self.selected() else {return;};
        self.clear_recovery();self.controls();
        if self.delete_review.get()!=Some(port) {
            self.delete_review.set(Some(port));
            self.delete.set_label(&format!("确认删除端口 {port}（点击或空格）"));
            self.status.set_text("点击确认或按空格，仅删除选中的本地模板。");
            self.delete.grab_focus();
            if Self::smoke() {assert!(Self::focus_in_subtree(&self.delete));eprintln!("WEAVE_TEMPLATE_DELETE_REVIEW_OK");}
            return;
        }
        let Some(store)=self.store.clone() else {return;};
        let Some(expected)=self.snapshot.borrow().clone() else {return;};
        self.begin_write();
        self.status.set_text("正在确认模板删除…");
        if Self::smoke(){eprintln!("WEAVE_TEMPLATE_DELETE_DISPATCH");}
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move {
            let result=gio::spawn_blocking(move ||store.mutate(&expected,TemplateMutation::Delete(port)))
                .await.unwrap_or(Err(LocalError::Io));
            h.finish_write(result,false,FixtureConfig::from_port(port).ok().map(TemplateMutation::Save));
        });
    }
    fn clear_undo(&self){
        self.undo.borrow_mut().take();
        self.undo_focus_generation.set(self.undo_focus_generation.get().wrapping_add(1));
        self.undo_reviewed.set(false);
        self.undo_panel.set_visible(false);
    }
    fn undo_description(inverse:TemplateMutation)->Option<String>{
        match inverse{
            TemplateMutation::Save(value)=>Some(format!("恢复刚删除的直连端口 {}。",value.port())),
            TemplateMutation::Replace{old,new}=>Some(format!("将直连端口 {old} 恢复为原来的 {}。",new.port())),
            TemplateMutation::Delete(_)=>None,
        }
    }
    fn offer_undo(&self,after:TemplateSnapshot,inverse:TemplateMutation){
        let Some(text)=Self::undo_description(inverse)else{return;};
        *self.undo.borrow_mut()=Some(UndoCandidate{after,inverse});
        self.undo_focus_generation.set(self.undo_focus_generation.get().wrapping_add(1));
        self.undo_reviewed.set(false);
        self.undo_status.set_text(&format!("可{text} 仅本次会话；刷新或下一次保存后失效。"));
        self.controls();
    }
    fn review_undo(&self){
        if self.busy.get()||!self.undo_review.is_sensitive(){return;}
        let Some(candidate)=self.undo.borrow().clone()else{return;};
        let Some(text)=Self::undo_description(candidate.inverse)else{return;};
        self.clear_recovery();
        self.undo_reviewed.set(true);
        self.undo_status.set_text(&format!("{text} 确认前不写入；不会选用、连接或运行核心。"));
        self.controls();
        let generation=self.undo_focus_generation.get().wrapping_add(1);
        self.undo_focus_generation.set(generation);
        self.undo_confirm.grab_focus();
        if Self::focus_in_subtree(&self.undo_confirm){
            if Self::smoke(){eprintln!("WEAVE_TEMPLATE_UNDO_REVIEW");}
            return;
        }
        // A real GTK focus target is required; the row may still be laid
        // out after the preceding asynchronous commit exposed it.
        let h=self.clone();let mut attempts=0;
        glib::timeout_add_local(std::time::Duration::from_millis(50),move ||{
            if h.undo_focus_generation.get()!=generation||!h.undo_panel.is_mapped()||!h.undo_confirm.is_sensitive()||!h.undo_reviewed.get(){return glib::ControlFlow::Break;}
            attempts+=1;
            if h.undo_confirm.is_mapped(){
                h.undo_confirm.grab_focus();
                if Self::focus_in_subtree(&h.undo_confirm){
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_UNDO_REVIEW");}
                    return glib::ControlFlow::Break;
                }
            }
            if attempts>=12{return glib::ControlFlow::Break;}
            glib::ControlFlow::Continue
        });
    }
    fn cancel_undo_review(&self){
        if !self.undo_cancel.is_sensitive(){return;}
        let Some(candidate)=self.undo.borrow().clone()else{return;};
        self.offer_undo(candidate.after,candidate.inverse);
        self.undo_review.grab_focus();
        if Self::smoke(){eprintln!("WEAVE_TEMPLATE_UNDO_CANCELLED");}
    }
    fn confirm_undo(&self){
        if self.busy.get()||!self.undo_confirm.is_sensitive(){return;}
        let Some(store)=self.store.clone()else{return;};
        let Some(candidate)=self.undo.borrow_mut().take()else{return;};
        self.begin_write();
        self.status.set_text("正在确认恢复上次模板修改…");
        if Self::smoke(){eprintln!("WEAVE_TEMPLATE_UNDO_DISPATCH");}
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move{
            let result=gio::spawn_blocking(move ||store.mutate(&candidate.after,candidate.inverse)).await.unwrap_or(Err(LocalError::Io));
            h.busy.set(false);h.writing.set(false);
            let close=h.close_after.replace(false);
            let success=result.is_ok();
            match result{
                Ok(snapshot)=>{
                    let count=snapshot.ports().len();
                    h.update_list(snapshot.clone());
                    if h.remembered.borrow().as_ref().is_some_and(|record|record.port().is_some()&&record.matches_saved(&snapshot)){
                        h.remember_status.set_text("原有记住项与恢复后的保存列表一致；仍按原明确记住的规则，当前未自动选用。");
                    }
                    h.status.set_text(&format!("已恢复上次修改，现有 {count} 项。未启用连接。"));
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_UNDO_COMMITTED count={count}");}
                }
                Err(error)=>{
                    h.invalidate_list();h.clear_applied();
                    h.status.set_text(&format!("恢复未确认：{}。请刷新核对实际保存列表。",error.message()));
                    if Self::smoke(){eprintln!("WEAVE_TEMPLATE_UNDO_REJECTED {:?}",error);}
                }
            }
            h.controls();
            h.finish_deferred_close(close,success);
        });
    }
    fn begin_write(&self){
        self.clear_recovery();
        self.clear_backup_review();
        self.clear_undo();
        self.invalidate_home_readiness();
        self.clear_manual();
        self.clear_preflight();
        self.busy.set(true);self.writing.set(true);
        self.close_after.set(false);
        self.controls();
    }
    fn finish_write(&self,result:Result<TemplateSnapshot,LocalError>,saving:bool,inverse:Option<TemplateMutation>) {
        self.writing.set(false);self.busy.set(false);
        let close=self.close_after.replace(false);
        let success=result.is_ok();
        match result {
            Ok(snapshot)=>{
                let count=snapshot.ports().len();
                self.update_list(snapshot.clone());
                if !close{if let Some(inverse)=inverse{self.offer_undo(snapshot,inverse);}}
                self.status.set_text(&format!("{}已确认，现有 {count} 项。未运行核心。",if saving {"保存"}else{"删除"}));
                if Self::smoke() {
                    eprintln!("WEAVE_TEMPLATE_{}_OK count={count}",if saving {"SAVE"}else{"DELETE"});
                }
            }
            Err(error)=>{
                self.invalidate_list();
                self.clear_applied();
                if Self::smoke(){eprintln!("WEAVE_TEMPLATE_WRITE_REJECTED {:?}",error);}
                self.status.set_text(&format!("{}未确认：{}。请刷新后重试。",if saving {"保存"}else{"删除"},error.message()));
            }
        }
        self.controls();
        self.finish_deferred_close(close,success);
    }
    fn finish_deferred_close(&self,close:bool,success:bool){
        if !close{return;}
        if success{if let Some(window)=self.window.upgrade(){window.close();}}
        else if let Some(refused)=self.close_refused.borrow().clone(){refused();}
    }
    // Existing isolated UI acceptance only. Exercise a real remembered
    // record writer refusal with an exact held local lock and the normal
    // close action in the same GTK event turn.
    pub fn verify_deferred_remember_close(&self,window:&gtk::ApplicationWindow,quit:impl Fn(),quit_pending:impl Fn()->bool){
        let wait=||{
            let end=std::time::Instant::now()+std::time::Duration::from_secs(5);
            while self.busy.get()&&std::time::Instant::now()<end{
                glib::MainContext::default().iteration(false);
                std::thread::sleep(std::time::Duration::from_millis(5));
            }
            assert!(!self.busy.get(),"typed template worker did not retire");
        };
        wait();
        self.list();wait();
        self.apply();wait();
        assert!(self.applied_review.borrow().is_some()&&self.home_remember.is_sensitive());
        let dir=super::preferences_path().expect("isolated preferences").with_file_name("template-data");
        let selector=dir.join("remembered-selection");
        let before=std::fs::read(&selector).expect("synthetic forgotten record");
        let lock=std::fs::OpenOptions::new().read(true).write(true).open(dir.join("write.lock")).unwrap();
        lock.try_lock().unwrap();
        self.remember_opt_in(false);
        assert!(self.writing.get());
        quit();
        assert!(self.close_after.get()&&window.is_visible()&&quit_pending());
        wait();
        assert!(window.is_visible()&&!self.close_after.get()&&!quit_pending());
        assert_eq!(std::fs::read(&selector).unwrap(),before);
        assert!(self.remember_status.text().contains("未确认"));
        drop(lock);
        eprintln!("WEAVE_TEMPLATE_DEFERRED_REMEMBER_REFUSAL_OK visible-error-exact-record-quit-cancelled");
        self.list();wait();
        self.apply();wait();
        assert!(self.applied_review.borrow().is_some()&&self.home_remember.is_sensitive());
        self.remember_opt_in(false);
        assert!(self.writing.get());
        quit();
        assert!(self.close_after.get()&&window.is_visible()&&quit_pending());
        eprintln!("WEAVE_TEMPLATE_DEFERRED_REMEMBER_QUIT dispatched-pending-real-writer");
        // Successful durable result, not the harness, closes the window.
    }
    pub fn has_deferred_close(&self)->bool{self.close_after.get()}
    pub fn attach_close_guard(&self,window:&gtk::ApplicationWindow,refused:impl Fn()+'static) {
        self.window.set(Some(window));
        *self.close_refused.borrow_mut()=Some(Rc::new(refused));
        let h=self.clone();
        window.connect_close_request(move |_|{
            if h.writing.get(){
                h.close_after.set(true);
                h.status.set_text("模板修改尚未确认，正在等待本地操作结束…");
                glib::Propagation::Stop
            }else{glib::Propagation::Proceed}
        });
    }
}

fn refreshed_selection(ports:&[u16],previous_selection:Option<Option<u16>>,applied:Option<u16>)->Option<u16>{
    match previous_selection{
        Some(previous)=>previous.filter(|port|ports.contains(port)),
        None=>applied.filter(|port|ports.contains(port)).or_else(||ports.first().copied()),
    }
}

#[cfg(test)]
mod refresh_selection_tests{
    use super::refreshed_selection;
    #[test]
    fn refresh_preserves_actual_choice_or_requires_new_choice(){
        assert_eq!(refreshed_selection(&[7890,7891],Some(Some(7891)),Some(7890)),Some(7891));
        assert_eq!(refreshed_selection(&[7890],Some(Some(7891)),Some(7890)),None);
        assert_eq!(refreshed_selection(&[],Some(Some(7891)),Some(7890)),None);
        assert_eq!(refreshed_selection(&[7890,7891],None,Some(7891)),Some(7891));
        assert_eq!(refreshed_selection(&[7890],None,Some(7891)),Some(7890));
        assert_eq!(refreshed_selection(&[],None,None),None);
        assert_eq!(refreshed_selection(&[7890],Some(None),Some(7890)),None);
    }
}

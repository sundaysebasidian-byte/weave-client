//! Explicit non-secret template save/list/delete. The separate typed store
//! never stores imported file paths, original bytes, endpoints or credentials.
use gtk::{gio,glib,prelude::*};
use std::{cell::{Cell,RefCell},path::PathBuf,rc::Rc};
use weave_linux_foundation::{fixture_config::FixtureConfig,
    local_workspace::{LocalError,TemplateMutation,TemplateSnapshot,TemplateStore}};

#[derive(Clone, Copy)]
pub enum SavedPreview { Loading, Applied(FixtureConfig), Rejected, Cleared }

#[derive(Clone)]
pub struct Templates {
    store:Option<TemplateStore>,
    preview:Rc<Cell<Option<FixtureConfig>>>,
    external_preview_busy:Rc<Cell<bool>>,
    applied_port:Rc<Cell<Option<u16>>>,
    on_preview:Rc<dyn Fn(SavedPreview)>,
    busy:Rc<Cell<bool>>,
    writing:Rc<Cell<bool>>,
    close_after:Rc<Cell<bool>>,
    window:Rc<glib::WeakRef<gtk::ApplicationWindow>>,
    snapshot:Rc<RefCell<Option<TemplateSnapshot>>>,
    delete_review:Rc<Cell<Option<u16>>>,
    save:gtk::Button,
    manage:gtk::Button,
    panel:gtk::Box,
    list:gtk::ComboBoxText,
    delete:gtk::Button,
    apply:gtk::Button,
    status:gtk::Label,
}
impl Templates {
    pub fn build(directory:Option<PathBuf>,on_preview:impl Fn(SavedPreview)+'static)->(gtk::Box,Self) {
        let store=directory.and_then(|p|TemplateStore::new(p).ok());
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
        panel.set_visible(false);body.append(&panel);
        let status=super::label("尚未保存；查看列表不会创建资料。","muted");
        body.append(&status);
        let h=Self{store,preview:Rc::new(Cell::new(None)),external_preview_busy:Rc::new(Cell::new(false)),
            applied_port:Rc::new(Cell::new(None)),on_preview:Rc::new(on_preview),busy:Rc::new(Cell::new(false)),
            writing:Rc::new(Cell::new(false)),close_after:Rc::new(Cell::new(false)),window:Rc::new(glib::WeakRef::new()),
            snapshot:Rc::new(RefCell::new(None)),delete_review:Rc::new(Cell::new(None)),save,manage,panel,list,delete,apply,status};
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
            let this=h.clone();h.list.connect_changed(move |_|{
                this.delete_review.set(None);
                this.delete.set_label("删除选中模板 (Alt+D)");
                this.controls();
            });
        }
        h.controls();
        (body,h)
    }
    fn smoke()->bool { std::env::var("WEAVE_UI_SMOKE").ok().as_deref()==Some("config-preview") }
    fn selected(&self)->Option<u16> {
        let port=self.list.active_id()?.parse::<u16>().ok()?;
        self.snapshot.borrow().as_ref()?.ports().contains(&port).then_some(port)
    }
    fn controls(&self) {
        let ready=!self.busy.get() && self.store.is_some();
        self.save.set_sensitive(ready&&self.preview.get().is_some());
        self.manage.set_sensitive(ready);
        self.delete.set_sensitive(ready&&self.panel.is_visible()&&self.selected().is_some());
        self.apply.set_sensitive(ready&&!self.external_preview_busy.get()&&self.panel.is_visible()&&self.selected().is_some());
        self.list.set_sensitive(ready);
    }
    pub fn set_preview(&self,value:Option<FixtureConfig>) {
        self.preview.set(value);
        self.applied_port.set(None);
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
    pub fn set_external_preview_busy(&self,busy:bool){self.external_preview_busy.set(busy);self.controls();}
    fn clear_applied(&self){
        if self.applied_port.take().is_some(){
            (self.on_preview)(SavedPreview::Cleared);
            if Self::smoke(){eprintln!("WEAVE_TEMPLATE_APPLY_CLEARED");}
        }
    }
    fn update_list(&self,snapshot:TemplateSnapshot) {
        let ports=snapshot.ports().to_vec();
        if self.applied_port.get().is_some_and(|port|!ports.contains(&port)){self.clear_applied();}
        *self.snapshot.borrow_mut()=Some(snapshot);
        self.list.remove_all();
        for port in &ports {
            self.list.append(Some(&port.to_string()),&format!("直连模板，端口 {port}"));
        }
        self.delete_review.set(None);
        self.delete.set_label("删除选中模板 (Alt+D)");
        if !ports.is_empty() {self.list.set_active(Some(0));}
        self.controls();
        if Self::smoke() {
            assert_eq!(self.list.active_id().as_deref().and_then(|id|id.parse::<u16>().ok()),ports.first().copied());
            eprintln!("WEAVE_TEMPLATE_LIST_READY count={}",ports.len());
        }
    }
    fn invalidate_list(&self){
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
                    h.update_list(snapshot);
                    h.status.set_text(&format!("已保存 {count} 项直连端口模板。未启用连接。"));
                    h.reveal_manager();
                }
                Err(error)=>{
                    h.invalidate_list();
                    h.clear_applied();
                    h.status.set_text(&format!("读取未确认：{}。未覆盖已有资料。",error.message()));
                }
            }
        });
    }
    fn apply(&self) {
        if self.busy.get() || self.external_preview_busy.get() || !self.apply.is_sensitive(){return;}
        let Some(port)=self.selected() else{return;};
        let Some(store)=self.store.clone() else{return;};
        let Some(expected)=self.snapshot.borrow().clone() else{return;};
        self.preview.set(None);
        self.applied_port.set(None);
        self.delete_review.set(None);
        self.delete.set_label("删除选中模板 (Alt+D)");
        self.busy.set(true);
        self.controls();
        (self.on_preview)(SavedPreview::Loading);
        self.status.set_text("正在重新核验选中的本地模板…");
        let h=self.clone();
        glib::MainContext::default().spawn_local(async move {
            let result=gio::spawn_blocking(move ||store.reviewed_template(&expected,port)).await
                .unwrap_or(Err(LocalError::Io));
            h.busy.set(false);
            let applied=match result {
                Ok(config)=>{
                    h.applied_port.set(Some(config.port()));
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
                    assert!(h.apply.has_focus());
                    eprintln!("WEAVE_TEMPLATE_APPLY_OK port={port}");
                    eprintln!("WEAVE_TEMPLATE_APPLY_READY");
                }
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
            h.finish_write(result,true);
        });
    }
    fn delete(&self) {
        if self.busy.get() || !self.delete.is_sensitive() {return;}
        let Some(port)=self.selected() else {return;};
        if self.delete_review.get()!=Some(port) {
            self.delete_review.set(Some(port));
            self.delete.set_label(&format!("确认删除端口 {port}（点击或空格）"));
            self.status.set_text("点击确认或按空格，仅删除选中的本地模板。");
            self.delete.grab_focus();
            if Self::smoke() {assert!(self.delete.has_focus());eprintln!("WEAVE_TEMPLATE_DELETE_REVIEW_OK");}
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
            h.finish_write(result,false);
        });
    }
    fn begin_write(&self){
        self.busy.set(true);self.writing.set(true);
        self.close_after.set(false);
        self.controls();
    }
    fn finish_write(&self,result:Result<TemplateSnapshot,LocalError>,saving:bool) {
        self.writing.set(false);self.busy.set(false);
        let close=self.close_after.replace(false);
        match result {
            Ok(snapshot)=>{
                let count=snapshot.ports().len();
                self.update_list(snapshot);
                self.status.set_text(&format!("{}已确认，现有 {count} 项。未运行核心。",if saving {"保存"}else{"删除"}));
                if Self::smoke() {
                    eprintln!("WEAVE_TEMPLATE_{}_OK count={count}",if saving {"SAVE"}else{"DELETE"});
                }
                if close {if let Some(window)=self.window.upgrade(){window.close();}}
            }
            Err(error)=>{
                self.invalidate_list();
                self.clear_applied();
                if Self::smoke(){eprintln!("WEAVE_TEMPLATE_WRITE_REJECTED {:?}",error);}
                self.status.set_text(&format!("{}未确认：{}。请刷新后重试。",if saving {"保存"}else{"删除"},error.message()));
            }
        }
        self.controls();
    }
    pub fn attach_close_guard(&self,window:&gtk::ApplicationWindow) {
        self.window.set(Some(window));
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

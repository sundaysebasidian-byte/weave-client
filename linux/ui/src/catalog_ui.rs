//! GTK view for the local display-label catalog. No network or secret handling.
use gtk::{gio, glib, prelude::*};
use std::{cell::RefCell, path::PathBuf, rc::Rc};
use weave_linux_foundation::local_workspace::{Catalog, ImportDisposition, ImportError, ImportReview, LocalError, LocalStore, PreviousChange, PreviousReview, RecoveryKind, RecoveryReview, Snapshot, LabelExportError, read_label_file};

enum RestoreReview {
    History(PreviousReview),
    Recovery(RecoveryReview),
}

struct State {
    path: Option<PathBuf>,
    store: Option<LocalStore>,
    snapshot: Option<Snapshot>,
    error: Option<LocalError>,
    pending: Option<(Snapshot, Catalog)>,
    remove_confirm: Option<u32>,
    search: String,
    visible_ids: Vec<u32>,
    updating_list: bool,
    previous_pending: Option<RestoreReview>,
    review_epoch: u64,
    file_busy: bool,
    commit_pending: bool,
    close_after_commit: bool,
    close_refused:Option<Rc<dyn Fn()>>,
    window: glib::WeakRef<gtk::ApplicationWindow>,
    dialog: Option<gtk::FileChooserNative>,
    file_folder: Option<PathBuf>,
}
impl State {
    fn new(path: Option<PathBuf>) -> Self {
        Self { path, store: None, snapshot: None, error: None, pending: None, remove_confirm: None, search: String::new(), visible_ids: Vec::new(), updating_list: false, previous_pending: None, review_epoch: 0, file_busy: false, commit_pending: false, close_after_commit: false, close_refused:None, window: glib::WeakRef::new(), dialog: None, file_folder: None }
    }
}
#[derive(Clone)]
struct Widgets {
    tabs: gtk::Stack,
    library_tab: gtk::Button,
    import_tab: gtk::Button,
    list: gtk::ListBox,
    list_scroll: gtk::ScrolledWindow,
    import_feedback: gtk::Label,
    count: gtk::Label,
    search: gtk::Entry,
    clear_search: gtk::Button,
    name: gtk::Entry,
    add: gtk::Button,
    rename: gtk::Button,
    remove: gtk::Button,
    refresh: gtk::Button,
    restore: gtk::Button,
    previous: gtk::Button,
    previous_panel: gtk::Box,
    previous_summary: gtk::Label,
    previous_rows: gtk::ListBox,
    previous_confirm: gtk::Button,
    previous_cancel: gtk::Button,
    status: gtk::Label,
    import_text: gtk::TextView,
    preview: gtk::Button,
    apply: gtk::Button,
    export: gtk::Button,
    open_file: gtk::Button,
    save_file: gtk::Button,
    review_rows: gtk::ListBox,
    review_scroll: gtk::ScrolledWindow,
}

#[derive(Clone)]
pub struct Harness {
    state: Rc<RefCell<State>>,
    widgets: Widgets,
}

fn status(w: &Widgets, text: &str) { w.status.set_text(text); }

fn row_id(row: &gtk::ListBoxRow) -> Option<u32> {
    row.widget_name().strip_prefix("weave-catalog-entry-")?.parse().ok()
}

fn selected_id(s: &Rc<RefCell<State>>, w: &Widgets) -> Option<u32> {
    let id = row_id(&w.list.selected_row()?)?;
    let state = s.borrow();
    if !state.visible_ids.contains(&id) { return None; }
    state.snapshot.as_ref()?.catalog().entries().iter().find(|e| e.id()==id).map(|e|e.id())
}

fn clear_previous(s: &Rc<RefCell<State>>, w: &Widgets) {
    // Invalidates both a displayed review and any in-flight read, even if
    // the user leaves and returns before its worker completes.
    {
        let mut st=s.borrow_mut();
        st.previous_pending=None;
        st.review_epoch=st.review_epoch.wrapping_add(1);
    }
    w.previous_confirm.set_label("确认恢复上一版本");
    w.previous_panel.set_visible(false);
    while let Some(row)=w.previous_rows.first_child(){ w.previous_rows.remove(&row); }
}

fn recoverable_error(error: Option<LocalError>) -> bool {
    matches!(error, Some(LocalError::Format | LocalError::Duplicate | LocalError::InvalidName | LocalError::Capacity | LocalError::MissingCurrent))
}

fn sync_controls(s: &Rc<RefCell<State>>, w: &Widgets) {
    let busy = s.borrow().file_busy;
    let writable = s.borrow().snapshot.is_some() && !busy;
    let selected = selected_id(s, w).is_some();
    let pending = s.borrow().pending.is_some();
    let previous_pending = s.borrow().previous_pending.is_some();
    let can_recover = recoverable_error(s.borrow().error);
    let confirm_allowed = {
        let st=s.borrow();
        !busy && st.store.is_some() && match &st.previous_pending {
            Some(RestoreReview::History(_)) => st.snapshot.is_some(),
            Some(RestoreReview::Recovery(_)) => st.snapshot.is_none() && can_recover,
            None => false,
        }
    };
    w.add.set_sensitive(writable);
    w.name.set_sensitive(writable);
    w.list.set_sensitive(!busy);
    w.search.set_sensitive(writable);
    w.clear_search.set_sensitive(writable && !w.search.text().is_empty());
    w.rename.set_sensitive(writable && selected);
    w.remove.set_sensitive(writable && selected);
    w.previous.set_visible(s.borrow().snapshot.is_some());
    w.previous.set_sensitive(writable);
    w.previous_confirm.set_sensitive(confirm_allowed);
    w.previous_cancel.set_sensitive(!busy && previous_pending);
    w.preview.set_sensitive(writable);
    w.apply.set_sensitive(writable && pending);
    w.export.set_sensitive(writable);
    w.open_file.set_sensitive(writable);
    w.save_file.set_sensitive(writable);
    w.refresh.set_sensitive(!busy);
    w.import_text.set_editable(!busy);
    w.restore.set_visible(can_recover);
    w.restore.set_sensitive(!busy && can_recover && s.borrow().store.is_some());
}

fn compute_projection(s: &Rc<RefCell<State>>, w: &Widgets) {
    // Never hold a mutable state borrow while GTK properties may reenter
    // layout/filter callbacks. Calculate projection first, then publish it.
    let (height, text) = {
        let mut st=s.borrow_mut();
        st.visible_ids=st.snapshot.as_ref().map(|x|x.catalog().matching_ids(&st.search)).unwrap_or_default();
        if let Some(snapshot)=&st.snapshot {
            let total=snapshot.catalog().entries().len();
            let shown=st.visible_ids.len();
            let text=if total==0 {"暂无本地资料。可添加名称或预览导入。".to_owned()}
                else if st.search.trim().is_empty() {format!("共 {total} 项本地展示名称")}
                else if shown==0 {format!("无匹配名称（共 {total} 项）；原资料未改变。")}
                else {format!("显示 {shown} / 共 {total} 项本地展示名称")};
            ((shown as i32 * 48).clamp(80,188),text)
        }else{(80,"资料已暂停读写，原文件保持不变。".to_owned())}
    };
    w.list_scroll.set_min_content_height(height);
    w.count.set_text(&text);
}

fn row_for(w:&Widgets,id:u32)->Option<gtk::ListBoxRow>{
    // GTK's list filter does not make child index a data identity.
    let mut child=w.list.first_child();
    while let Some(widget)=child {
        child=widget.next_sibling();
        if let Ok(row)=widget.downcast::<gtk::ListBoxRow>() {
            if row_id(&row)==Some(id){return Some(row);}
        }
    }
    None
}
fn apply_filter(s:&Rc<RefCell<State>>,w:&Widgets) {
    let selected=selected_id(s,w);
    {
        let mut st=s.borrow_mut();
        st.search=w.search.text().to_string();
        st.updating_list=true;
        st.remove_confirm=None;
    }
    clear_previous(s,w);
    compute_projection(s,w);
    w.list.invalidate_filter();
    if let Some(id)=selected.filter(|id|s.borrow().visible_ids.contains(id)) {
        w.list.select_row(row_for(w,id).as_ref());
    }else{
        w.list.unselect_all();
        if selected.is_some(){status(w,"筛选已隐藏原选择；修改前请重新选中资料。");}
    }
    s.borrow_mut().updating_list=false;
    w.remove.set_label("移除选中");
    sync_controls(s,w);
}

fn render(s: &Rc<RefCell<State>>, w: &Widgets) {
    let selected=selected_id(s,w);
    let entries = s.borrow().snapshot.as_ref().map(|v| v.catalog().entries().to_vec());
    s.borrow_mut().updating_list=true;
    compute_projection(s,w);
    while let Some(child) = w.list.first_child() { w.list.remove(&child); }
    if let Some(entries) = entries {
        for entry in entries {
            let row = gtk::ListBoxRow::new();
            row.set_widget_name(&format!("weave-catalog-entry-{}",entry.id()));
            // Name the actual selectable row, not just its nested display
            // label. Screen-reader and native keyboard selection therefore
            // target the same stable row identity after filtering.
            row.set_selectable(true);
            row.set_focusable(true);
            row.update_property(&[gtk::accessible::Property::Label(entry.name()),
                gtk::accessible::Property::Description("选中后可重命名或移除")]);
            let label = super::label(entry.name(), "catalog-row");
            label.set_margin_start(12);
            label.set_margin_end(12);
            label.set_margin_top(10);
            label.set_margin_bottom(10);
            row.set_child(Some(&label));
            w.list.append(&row);
        }
    }
    w.list.invalidate_filter();
    if let Some(id)=selected.filter(|id|s.borrow().visible_ids.contains(id)){
        w.list.select_row(row_for(w,id).as_ref());
        let selected_name=s.borrow().snapshot.as_ref().and_then(|x|x.catalog().entries().iter().find(|e|e.id()==id)).map(|e|e.name().to_owned());
        if let Some(name)=selected_name { w.name.set_text(&name); }
    }else{w.list.unselect_all();}
    s.borrow_mut().updating_list=false;
    w.remove.set_label("移除选中");
    sync_controls(s, w);
}

fn reload(s: &Rc<RefCell<State>>, w: &Widgets) {
    if s.borrow().file_busy { return; }
    clear_previous(s,w);
    clear_review(w);
    w.import_feedback.set_text("资料已刷新；请重新预览导入。");
    let result = s.borrow().path.clone().ok_or(LocalError::UnsafePath).and_then(LocalStore::open);
    let opened = result.and_then(|store| {
        s.borrow_mut().store = Some(store.clone());
        store.load()
    });
    let mut state = s.borrow_mut();
    state.pending = None;
    state.remove_confirm = None;
    match opened {
        Ok(snapshot) => {
            state.snapshot = Some(snapshot);
            state.error = None;
            status(w, "本地资料已读取");
        }
        Err(error) => {
            state.snapshot = None;
            state.error = Some(error);
            status(w, error.message());
        }
    }
    drop(state);
    render(s, w);
}

fn prepare(s: &Rc<RefCell<State>>) -> Option<(LocalStore, Snapshot, Catalog)> {
    let state = s.borrow();
    if state.file_busy {return None;}
    let expected = state.snapshot.clone()?;
    Some((state.store.clone()?, expected.clone(), expected.catalog().clone()))
}

enum MutationFinish {
    Add(String),
    Rename(String),
    Remove,
    Import,
}

/// Catalog writes share the same window/application lifetime contract,
/// including reviewed history and recovery (not only add/rename/remove).
fn begin_commit(s: &Rc<RefCell<State>>) {
    let mut st=s.borrow_mut();
    st.file_busy=true;
    st.commit_pending=true;
    st.close_after_commit=false;
    st.pending=None;
    st.remove_confirm=None;
}

struct DeferredClose {
    requested: bool,
    window: Option<gtk::ApplicationWindow>,
    refused: Option<Rc<dyn Fn()>>,
}
impl DeferredClose {
    fn resolve(self, committed: bool) {
        if self.requested {
            if committed {if let Some(window)=self.window {window.close();}}
            else if let Some(refused)=self.refused {refused();}
        }
    }
}
fn end_commit(s: &Rc<RefCell<State>>) -> DeferredClose {
    let mut st=s.borrow_mut();
    st.file_busy=false;
    st.commit_pending=false;
    let requested=std::mem::take(&mut st.close_after_commit);
    DeferredClose {requested,window:st.window.upgrade(),refused:st.close_refused.clone()}
}

/// The immutable candidate and expected snapshot move to the existing bounded
/// local worker. GTK receives the actual commit receipt, not an optimistic row.
fn persist(s: &Rc<RefCell<State>>, w: &Widgets, store: LocalStore, expected: Snapshot, candidate: Catalog,
           success: &'static str, completion: MutationFinish) {
    if s.borrow().file_busy { return; }
    clear_previous(s,w);
    begin_commit(s);
    clear_review(w);
    status(w, "正在保存本地资料…");
    w.import_feedback.set_text("正在保存本地资料…");
    sync_controls(s,w);
    let s=s.clone();
    let w=w.clone();
    // A normal window close is deferred below. Retain application lifetime
    // as well so the selected storage operation cannot disappear mid-commit.
    let hold=s.borrow().window.upgrade().and_then(|window|window.application()).map(|app|app.hold());
    glib::MainContext::default().spawn_local(async move {
        let _hold=hold;
        let result=gio::spawn_blocking(move||store.commit(&expected,&candidate)).await
            .unwrap_or(Err(LocalError::Io));
        let committed=result.is_ok();
        let deferred=end_commit(&s);
        finish_persist(&s,&w,result,success);
        match completion {
            MutationFinish::Add(draft)=>w.name.set_text(if committed {""} else {&draft}),
            MutationFinish::Rename(draft) if !committed=>w.name.set_text(&draft),
            MutationFinish::Import=>w.import_feedback.set_text(w.status.text().as_str()),
            _=>{},
        }
        deferred.resolve(committed);
        // On refusal retain the visible draft and error; do not close the
        // window on a failed commit merely because the user requested close.
    });
}

fn finish_persist(s:&Rc<RefCell<State>>,w:&Widgets,result:Result<Snapshot,LocalError>,success:&str){
    clear_previous(s,w);
    {
        let mut state = s.borrow_mut();
        state.pending = None;
        state.remove_confirm = None;
        match result {
            Ok(snapshot) => {
                state.snapshot = Some(snapshot);
                state.error = None;
                status(w, success);
            }
            Err(error) => {
                // A conflict, unsafe file or actual I/O failure can mean the
                // current snapshot is stale. Leave disk untouched and require reload.
                if !matches!(error, LocalError::Busy) {
                    state.snapshot = None;
                    state.error = Some(error);
                }
                status(w, error.message());
            }
        }
    }
    clear_review(w);
    w.import_feedback.set_text("资料已变化；请重新预览导入。");
    render(s, w);
}

fn text(w: &Widgets) -> String {
    let b = w.import_text.buffer();
    b.text(&b.start_iter(), &b.end_iter(), true).to_string()
}

fn clear_review(w: &Widgets) {
    while let Some(child) = w.review_rows.first_child() { w.review_rows.remove(&child); }
    w.review_scroll.set_visible(false);
}
fn failure_message(e: ImportError) -> String {
    match e.line {
        Some(line) => format!("第 {line} 行：{}。未保存任何资料。", e.reason.message()),
        None => format!("{}。未保存任何资料。", e.reason.message()),
    }
}
fn present_review(s: &Rc<RefCell<State>>, w: &Widgets, snapshot: Snapshot, review: ImportReview) {
    clear_review(w);
    let added=review.added();
    let skipped=review.rows.len()-added;
    for row in &review.rows {
        let disposition=match row.disposition {
            ImportDisposition::Add=>"新增",
            ImportDisposition::AlreadyPresent=>"已存在",
            ImportDisposition::RepeatedInput=>"文件内重复",
        };
        let item=gtk::ListBoxRow::new();
        item.set_selectable(false);
        item.set_activatable(false);
        let caption=super::label(&format!("{disposition}：{}",row.name),"catalog-row");
        caption.set_margin_start(10);
        caption.set_margin_end(10);
        caption.set_margin_top(5);
        caption.set_margin_bottom(5);
        caption.set_wrap_mode(gtk::pango::WrapMode::WordChar);
        item.set_child(Some(&caption));
        w.review_rows.append(&item);
    }
    w.review_scroll.set_visible(!review.rows.is_empty());
    s.borrow_mut().pending=if added>0 {Some((snapshot,review.candidate))} else {None};
    w.import_feedback.set_text(&format!("将新增 {added} 项，跳过 {skipped} 项；尚未保存。"));
    sync_controls(s,w);
}
fn preview_text(s: &Rc<RefCell<State>>, w: &Widgets, input: &str, from_file: bool) {
    s.borrow_mut().pending=None;
    clear_review(w);
    let Some((_,snapshot,catalog))=prepare(s) else { sync_controls(s,w);return; };
    match catalog.review_import(input) {
        Ok(review)=>{
            // Never put an unrecognized or rejected file's contents in the
            // editor. A validated file is visible for user review, not saved.
            if from_file { w.import_text.buffer().set_text(input); }
            present_review(s,w,snapshot,review);
        },
        Err(e)=>w.import_feedback.set_text(&failure_message(e)),
    }
    sync_controls(s,w);
}
fn preview_previous(s:&Rc<RefCell<State>>,w:&Widgets){
    let Some((store,expected,_))=prepare(s) else{return;};
    clear_previous(s,w);
    let epoch={
        let mut st=s.borrow_mut();st.file_busy=true;st.remove_confirm=None;st.review_epoch
    };
    w.remove.set_label("移除选中");
    status(w,"正在审阅上一版本…");
    sync_controls(s,w);
    let s=s.clone();let w=w.clone();
    glib::MainContext::default().spawn_local(async move{
        let worker_expected=expected.clone();
        let result=gio::spawn_blocking(move||store.review_previous(&worker_expected)).await.unwrap_or(Err(LocalError::Io));
        s.borrow_mut().file_busy=false;
        let current_review={
            let st=s.borrow();st.review_epoch==epoch && st.snapshot.as_ref()==Some(&expected)
        };
        let visible= w.previous.is_mapped() && w.tabs.visible_child_name().as_deref()==Some("library");
        if !current_review || !visible {
            status(&w,"上一版本预览已取消。原资料未改变。");
            sync_controls(&s,&w);return;
        }
        match result {
            Ok(review) => {
                let(mut restored,mut removed,mut renamed)=(0,0,0);
                for change in review.changes(){
                    let caption=match change{
                        PreviousChange::Restore{name,..}=>{restored+=1;format!("恢复：{name}")},
                        PreviousChange::Remove{name,..}=>{removed+=1;format!("移除：{name}")},
                        PreviousChange::Rename{from,to,..}=>{renamed+=1;format!("改名：{from} → {to}")},
                    };
                    let row=gtk::ListBoxRow::new();row.set_selectable(false);row.set_activatable(false);
                    let label=super::label(&caption,"catalog-row");label.set_wrap(true);label.set_wrap_mode(gtk::pango::WrapMode::WordChar);
                    label.set_margin_start(8);label.set_margin_end(8);label.set_margin_top(5);label.set_margin_bottom(5);
                    row.set_child(Some(&label));w.previous_rows.append(&row);
                }
                let order=if review.order_changed(){"；恢复原有顺序"}else{""};
                w.previous_summary.set_text(&format!("将恢复 {restored} 项、移除 {removed} 项、改名 {renamed} 项{order}。尚未改变资料。"));
                s.borrow_mut().previous_pending=Some(RestoreReview::History(review));
                w.previous_panel.set_visible(true);
                status(&w,"请核对上一版本变化，再决定是否恢复。");
            },
            Err(e)=>{
                if matches!(e,LocalError::Conflict|LocalError::MissingCurrent|LocalError::UnsafePath){
                    let mut st=s.borrow_mut();st.snapshot=None;st.error=Some(e);
                    drop(st);render(&s,&w);
                }
                status(&w,e.message());
            },
        }
        sync_controls(&s,&w);
    });
}

fn preview_recovery(s:&Rc<RefCell<State>>,w:&Widgets) {
    let (store,error)={
        let st=s.borrow();
        if st.file_busy || st.snapshot.is_some() || !recoverable_error(st.error) {return;}
        let Some(store)=st.store.clone() else{return;};
        (store,st.error)
    };
    clear_previous(s,w);
    let epoch={
        let mut st=s.borrow_mut();st.file_busy=true;st.remove_confirm=None;st.review_epoch
    };
    status(w,"正在审阅可恢复的备份…");
    sync_controls(s,w);
    let s=s.clone();let w=w.clone();
    glib::MainContext::default().spawn_local(async move{
        let result=gio::spawn_blocking(move||store.review_recovery()).await.unwrap_or(Err(LocalError::Io));
        s.borrow_mut().file_busy=false;
        let current_review={
            let st=s.borrow();st.review_epoch==epoch && st.snapshot.is_none() && st.error==error
        };
        let visible=w.restore.is_mapped() && w.tabs.visible_child_name().as_deref()==Some("library");
        if !current_review || !visible {
            status(&w,"备份预览已取消。原资料未改变。");
            sync_controls(&s,&w);return;
        }
        match result {
            Ok(review)=>{
                for entry in review.entries() {
                    let row=gtk::ListBoxRow::new();row.set_selectable(false);row.set_activatable(false);
                    let caption=super::label(&format!("备份中：{}",entry.name()),"catalog-row");
                    caption.set_wrap(true);caption.set_wrap_mode(gtk::pango::WrapMode::WordChar);
                    caption.set_margin_start(8);caption.set_margin_end(8);
                    caption.set_margin_top(5);caption.set_margin_bottom(5);
                    row.set_child(Some(&caption));w.previous_rows.append(&row);
                }
                let message=match review.kind(){
                    RecoveryKind::Missing=>format!("当前资料缺失；备份包含 {} 项。无法重建缺失的较新变更。尚未改变资料。",review.entries().len()),
                    RecoveryKind::Corrupt=>format!("当前资料不可读取；备份包含 {} 项。未知变更无法比较，确认后将保留损坏原件。尚未改变资料。",review.entries().len()),
                };
                w.previous_summary.set_text(&message);
                w.previous_confirm.set_label("确认恢复所审阅备份");
                s.borrow_mut().previous_pending=Some(RestoreReview::Recovery(review));
                w.previous_panel.set_visible(true);
                status(&w,"请核对备份中的名称，再决定是否恢复。");
            }
            Err(e)=>status(&w,e.message()),
        }
        sync_controls(&s,&w);
    });
}

fn confirm_previous(s:&Rc<RefCell<State>>,w:&Widgets){
    if s.borrow().file_busy{return;}
    let review=s.borrow_mut().previous_pending.take();
    let store=s.borrow().store.clone();
    let (Some(review),Some(store))=(review,store) else{return;};
    clear_previous(s,w);
    begin_commit(s);
    status(w,"正在恢复已审阅的资料…");
    sync_controls(s,w);
    let s=s.clone();let w=w.clone();
    let hold=s.borrow().window.upgrade().and_then(|window|window.application()).map(|app|app.hold());
    glib::MainContext::default().spawn_local(async move{
        let _hold=hold;
        let (result,success)=gio::spawn_blocking(move||match review{
            RestoreReview::History(review)=>(store.restore_reviewed(&review),
                "已恢复所审阅的上一版本；恢复前版本已保留。"),
            RestoreReview::Recovery(review)=>{
                let success=match review.kind(){
                    RecoveryKind::Missing=>"已恢复上一份完好备份；缺失的较新变更无法从该备份重建。",
                    RecoveryKind::Corrupt=>"已恢复完好备份；损坏原件已在本机保留。",
                };
                (store.restore_recovery(&review),success)
            }
        }).await.unwrap_or((Err(LocalError::Io),""));
        let committed=result.is_ok();
        let deferred=end_commit(&s);
        finish_persist(&s,&w,result,success);
        deferred.resolve(committed);
    });
}

fn choose_file(s: &Rc<RefCell<State>>, w: &Widgets, export: bool) {
    if s.borrow().file_busy || s.borrow().snapshot.is_none() {return;}
    let Some(parent)=w.open_file.root().and_then(|root|root.downcast::<gtk::Window>().ok()) else {return;};
    let title=if export {"保存本地标签文件"} else {"选择本地标签文件"};
    let action=if export {gtk::FileChooserAction::Save} else {gtk::FileChooserAction::Open};
    let dialog=gtk::FileChooserNative::new(Some(title),Some(&parent),action,
        Some(if export {"保存新文件"} else {"预览文件"}),Some("取消"));
    clear_previous(s,w);
    s.borrow_mut().remove_confirm=None;
    w.remove.set_label("移除选中");
    dialog.set_modal(true);
    dialog.set_select_multiple(false);
    let filter=gtk::FileFilter::new();
    filter.set_name(Some("本地标签文本（.txt）"));
    filter.add_pattern("*.txt");
    dialog.add_filter(&filter);
    // Start in the last explicitly selected local folder for this process;
    // otherwise prefer the actual local home directory. No persisted recent
    // paths or guesses about external locations.
    let folder=s.borrow().file_folder.clone().or_else(||std::env::var_os("HOME").map(PathBuf::from))
        .filter(|folder|folder.is_absolute());
    if let Some(folder)=folder {
        let _=dialog.set_current_folder(Some(&gio::File::for_path(folder)));
    }
    if export {dialog.set_current_name("weave-local-labels.txt");}
    {
        let mut state=s.borrow_mut();
        state.file_busy=true;
        state.dialog=Some(dialog.clone());
    }
    sync_controls(s,w);
    let s=s.clone();
    let w=w.clone();
    dialog.connect_response(move |dialog,response|{
        let path=if response==gtk::ResponseType::Accept {dialog.file().and_then(|f|f.path())} else {None};
        dialog.hide();
        s.borrow_mut().dialog=None;
        if response!=gtk::ResponseType::Accept || path.is_none() {
            s.borrow_mut().file_busy=false;
            w.import_feedback.set_text(if response==gtk::ResponseType::Accept {
                "只接受明确选择的本机普通文件。未保存任何资料。"
            } else {"已取消文件选择；原资料未改变。"});
            sync_controls(&s,&w);
            return;
        }
        let path=path.unwrap();
        s.borrow_mut().file_folder=path.parent().map(|p|p.to_path_buf());
        let s=s.clone();
        let w=w.clone();
        if export {
            let reviewed={
                let st=s.borrow();st.store.clone().zip(st.snapshot.clone())
            };
            let Some((store,snapshot))=reviewed else {
                s.borrow_mut().file_busy=false;
                sync_controls(&s,&w);return;
            };
            w.import_feedback.set_text("正在核对资料并保存新文件…");
            glib::MainContext::default().spawn_local(async move {
                let result=gio::spawn_blocking(move ||store.checked_export_file(&snapshot,&path)).await
                    .unwrap_or(Err(LabelExportError::Snapshot(LocalError::Io)));
                s.borrow_mut().file_busy=false;
                match result {
                    Ok(())=>w.import_feedback.set_text("已保存本地标签文件；未覆盖原有文件。"),
                    Err(LabelExportError::Snapshot(e))=> {
                        finish_persist(&s,&w,Err(e),"");
                        w.import_feedback.set_text(e.message());
                    },
                    Err(LabelExportError::Destination(e))=>w.import_feedback.set_text(e.message()),
                }
                sync_controls(&s,&w);
            });
        } else {
            s.borrow_mut().pending=None;
            clear_review(&w);
            w.import_feedback.set_text("正在读取所选文件…");
            glib::MainContext::default().spawn_local(async move {
                let result=gio::spawn_blocking(move ||read_label_file(&path)).await.unwrap_or(Err(LocalError::Io));
                s.borrow_mut().file_busy=false;
                match result {
                    Ok(input)=>preview_text(&s,&w,&input,true),
                    Err(e)=>w.import_feedback.set_text(&format!("{}。未保存任何资料。",e.message())),
                }
                sync_controls(&s,&w);
            });
        }
    });
    dialog.show();
}

fn display_checked_export(s:&Rc<RefCell<State>>,w:&Widgets) {
    let Some((store,expected,_))=prepare(s) else{return;};
    clear_previous(s,w);
    s.borrow_mut().file_busy=true;
    w.import_feedback.set_text("正在核对当前资料…");
    sync_controls(s,w);
    let s=s.clone();let w=w.clone();
    glib::MainContext::default().spawn_local(async move{
        let result=gio::spawn_blocking(move||store.checked_export_text(&expected)).await.unwrap_or(Err(LocalError::Io));
        s.borrow_mut().file_busy=false;
        match result {
            Ok(exported)=>{
                w.import_text.buffer().set_text(&exported);
                w.import_feedback.set_text("已显示导出文本，未发送到任何位置。");
            },
            Err(e)=>{
                finish_persist(&s,&w,Err(e),"");
                w.import_feedback.set_text(e.message());
            }
        }
        sync_controls(&s,&w);
    });
}

pub fn build(path: Option<PathBuf>) -> (gtk::Box, Harness) {
    let page = gtk::Box::new(gtk::Orientation::Vertical, 16);
    page.add_css_class("content");
    page.append(&super::label("本地资料", "page-title"));
    page.append(&super::label("只管理展示名称。不导入真实订阅、地址、节点或密钥。", "muted"));
    let tab_bar = gtk::Box::new(gtk::Orientation::Horizontal, 8);
    let library_tab = gtk::Button::with_label("资料列表");
    let import_tab = gtk::Button::with_label("导入与导出");
    library_tab.add_css_class("local-tab");
    import_tab.add_css_class("local-tab");
    tab_bar.append(&library_tab);
    tab_bar.append(&import_tab);
    page.append(&tab_bar);
    let tabs = gtk::Stack::new();
    tabs.set_hhomogeneous(false);
    tabs.set_vhomogeneous(false);
    page.append(&tabs);
    {
        let tabs = tabs.clone();
        library_tab.connect_clicked(move |_| tabs.set_visible_child_name("library"));
    }
    {
        let tabs = tabs.clone();
        import_tab.connect_clicked(move |_| tabs.set_visible_child_name("import"));
    }
    {
        let library_tab = library_tab.clone();
        let import_tab = import_tab.clone();
        tabs.connect_visible_child_name_notify(move |tabs| {
            let current = tabs.visible_child_name();
            for (button, name) in [(&library_tab, "library"), (&import_tab, "import")] {
                if current.as_deref() == Some(name) {
                    button.add_css_class("selected");
                    button.update_property(&[gtk::accessible::Property::Description("当前资料页面")]);
                } else {
                    button.remove_css_class("selected");
                    button.update_property(&[gtk::accessible::Property::Description("打开此资料页面")]);
                }
            }
        });
    }
    let state = Rc::new(RefCell::new(State::new(path)));
    let library = super::card(12);
    library.append(&super::section_title("资料列表"));
    let count = super::label("", "muted");
    library.append(&count);
    let search_row=gtk::Box::new(gtk::Orientation::Horizontal,8);
    let search=gtk::Entry::new();search.set_hexpand(true);search.set_max_length(48);
    search.set_placeholder_text(Some("筛选展示名称"));
    search.update_property(&[gtk::accessible::Property::Label("筛选本地展示名称"),gtk::accessible::Property::Description("按名称筛选，仅改变列表显示")]);
    search.set_icon_from_icon_name(gtk::EntryIconPosition::Primary,Some("system-search-symbolic"));
    let clear_search=gtk::Button::with_label("清除筛选");
    search_row.append(&search);search_row.append(&clear_search);library.append(&search_row);
    let list = gtk::ListBox::new();
    list.set_selection_mode(gtk::SelectionMode::Single);
    list.add_css_class("catalog-list");
    {
        let s=state.clone();
        list.set_filter_func(move |row|row_id(row).is_some_and(|id|s.borrow().visible_ids.contains(&id)));
    }
    let list_scroll = gtk::ScrolledWindow::builder()
        .hscrollbar_policy(gtk::PolicyType::Never)
        .vscrollbar_policy(gtk::PolicyType::Automatic)
        .min_content_height(80)
        .max_content_height(188)
        .propagate_natural_height(true)
        .child(&list)
        .build();
    library.append(&list_scroll);
    let name = gtk::Entry::new();
    name.set_placeholder_text(Some("输入或修改展示名称"));
    name.update_property(&[gtk::accessible::Property::Label("本地展示名称"),gtk::accessible::Property::Description("只输入非敏感展示名称")]);
    name.set_max_length(48);
    library.append(&name);
    let buttons = gtk::Box::new(gtk::Orientation::Horizontal, 8);
    buttons.set_homogeneous(true);
    let add = gtk::Button::with_label("添加");
    add.add_css_class("primary");
    let rename = gtk::Button::with_label("重命名");
    let remove = gtk::Button::with_label("移除选中");
    buttons.append(&add);
    buttons.append(&rename);
    buttons.append(&remove);
    library.append(&buttons);
    let feedback = super::label("", "muted");
    library.append(&feedback);
    let actions = gtk::Box::new(gtk::Orientation::Horizontal, 8);
    let refresh = gtk::Button::with_label("刷新资料");
    let restore = gtk::Button::with_label("预览完好备份");
    let previous=gtk::Button::with_label("预览恢复上一版本");
    actions.append(&refresh);
    actions.append(&restore);
    actions.append(&previous);
    library.append(&actions);
    let previous_panel=gtk::Box::new(gtk::Orientation::Vertical,8);
    previous_panel.append(&super::section_title("上一版本恢复预览"));
    let previous_summary=super::label("","muted");
    previous_summary.set_wrap(true);previous_panel.append(&previous_summary);
    let previous_rows=gtk::ListBox::new();
    previous_rows.set_selection_mode(gtk::SelectionMode::None);
    previous_rows.add_css_class("catalog-list");
    let previous_scroll=gtk::ScrolledWindow::builder().hscrollbar_policy(gtk::PolicyType::Never)
        .min_content_height(50).max_content_height(145).propagate_natural_height(true).child(&previous_rows).build();
    previous_panel.append(&previous_scroll);
    let previous_actions=gtk::Box::new(gtk::Orientation::Horizontal,8);
    let previous_cancel=gtk::Button::with_label("取消恢复");
    let previous_confirm=gtk::Button::with_label("确认恢复上一版本");
    previous_confirm.add_css_class("primary");
    previous_actions.append(&previous_cancel);previous_actions.append(&previous_confirm);
    previous_panel.append(&previous_actions);
    previous_panel.set_visible(false);
    library.append(&previous_panel);
    tabs.add_named(&library, Some("library"));

    let imports = super::card(10);
    imports.append(&super::section_title("导入与导出"));
    let help = super::label("第一行：WEAVE_LOCAL_LABELS_V1\n随后每行一个名称；预览不会保存。", "muted");
    help.set_wrap_mode(gtk::pango::WrapMode::WordChar);
    help.set_max_width_chars(34);
    imports.append(&help);
    let files=gtk::Box::new(gtk::Orientation::Horizontal,8);
    files.set_homogeneous(true);
    let open_file=gtk::Button::with_label("选择标签文件");
    let save_file=gtk::Button::with_label("导出新文件");
    files.append(&open_file);files.append(&save_file);
    imports.append(&files);
    let import_text = gtk::TextView::new();
    import_text.update_property(&[gtk::accessible::Property::Label("本地标签导入文本"),gtk::accessible::Property::Description("仅本地名称；预览不会保存")]);
    import_text.set_wrap_mode(gtk::WrapMode::WordChar);
    let editor = gtk::ScrolledWindow::builder()
        .hscrollbar_policy(gtk::PolicyType::Never)
        .min_content_height(92)
        .max_content_height(120)
        .child(&import_text)
        .build();
    editor.add_css_class("catalog-editor");
    imports.append(&editor);
    let import_buttons = gtk::Box::new(gtk::Orientation::Horizontal, 8);
    import_buttons.set_homogeneous(true);
    let preview = gtk::Button::with_label("预览导入");
    let apply = gtk::Button::with_label("确认保存");
    apply.add_css_class("primary");
    let export = gtk::Button::with_label("显示导出文本");
    import_buttons.append(&preview);
    import_buttons.append(&apply);
    import_buttons.append(&export);
    imports.append(&import_buttons);
    let import_feedback = super::label("尚未预览导入", "muted");
    imports.append(&import_feedback);
    let review_rows=gtk::ListBox::new();
    review_rows.set_selection_mode(gtk::SelectionMode::None);
    review_rows.add_css_class("catalog-list");
    let review_scroll=gtk::ScrolledWindow::builder()
        .hscrollbar_policy(gtk::PolicyType::Never)
        .vscrollbar_policy(gtk::PolicyType::Automatic)
        .min_content_height(50).max_content_height(145)
        .propagate_natural_height(true).child(&review_rows).build();
    review_scroll.set_visible(false);
    imports.append(&review_scroll);
    tabs.add_named(&imports, Some("import"));
    tabs.set_visible_child_name("library");
    library_tab.add_css_class("selected");
    library_tab.update_property(&[gtk::accessible::Property::Description("当前资料页面")]);

    let w = Widgets { tabs, library_tab, import_tab, list, list_scroll, import_feedback, count, search, clear_search, name, add, rename, remove, refresh, restore, previous, previous_panel, previous_summary, previous_rows, previous_confirm, previous_cancel, status: feedback, import_text, preview, apply, export, open_file, save_file, review_rows, review_scroll };
    {
        let s = state.clone();
        let w = w.clone();
        w.list.clone().connect_row_selected(move |_,_| {
            if s.borrow().updating_list{return;}
            let name=selected_id(&s,&w).and_then(|id|s.borrow().snapshot.as_ref()?.catalog().entries().iter().find(|e|e.id()==id).map(|e|e.name().to_owned()));
            s.borrow_mut().remove_confirm=None;
            w.remove.set_label("移除选中");
            if let Some(name)=name {w.name.set_text(&name);}
            sync_controls(&s,&w);
        });
    }
    {
        let s=state.clone();let w=w.clone();
        w.search.clone().connect_changed(move |_|apply_filter(&s,&w));
    }
    {
        let w=w.clone();
        w.clear_search.clone().connect_clicked(move |_|w.search.set_text(""));
    }
    {
        let s=state.clone();let w=w.clone();
        w.tabs.clone().connect_visible_child_name_notify(move |_|{
            s.borrow_mut().remove_confirm=None;w.remove.set_label("移除选中");
            clear_previous(&s,&w);sync_controls(&s,&w);
        });
    }
    {
        let s=state.clone();let w=w.clone();
        w.previous.clone().connect_clicked(move |_|preview_previous(&s,&w));
    }
    {
        let s=state.clone();let w=w.clone();
        w.previous_confirm.clone().connect_clicked(move |_|confirm_previous(&s,&w));
    }
    {
        let s=state.clone();let w=w.clone();
        w.previous_cancel.clone().connect_clicked(move |_|{
            clear_previous(&s,&w);status(&w,"已取消恢复；原资料未改变。");sync_controls(&s,&w);
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.add.clone().connect_clicked(move |_| {
            let Some((store, expected, mut c)) = prepare(&s) else { return; };
            let draft = w.name.text();
            match c.add(draft.as_str()) {
                Ok(_) => {
                    persist(&s, &w, store, expected, c, "已添加本地展示名称", MutationFinish::Add(draft.to_string()));
                }
                Err(e) => status(&w, e.message()),
            }
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.rename.clone().connect_clicked(move |_| {
            let Some(id) = selected_id(&s, &w) else { return; };
            let Some((store, expected, mut c)) = prepare(&s) else { return; };
            let draft = w.name.text();
            match c.rename(id, draft.as_str()) {
                Ok(()) => {
                    persist(&s, &w, store, expected, c, "已重命名", MutationFinish::Rename(draft.to_string()));
                }
                Err(e) => status(&w, e.message()),
            }
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.remove.clone().connect_clicked(move |_| {
            if s.borrow().file_busy { return; }
            let Some(id) = selected_id(&s, &w) else { return; };
            if s.borrow().remove_confirm != Some(id) {
                s.borrow_mut().remove_confirm = Some(id);
                w.remove.set_label("确认移除");
                status(&w, "再次点击确认，仅移除选中的展示名称。");
                return;
            }
            let Some((store, expected, mut c)) = prepare(&s) else { return; };
            match c.remove(id) {
                Ok(()) => { persist(&s, &w, store, expected, c, "已移除选中资料", MutationFinish::Remove); }
                Err(e) => status(&w, e.message()),
            }
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.refresh.clone().connect_clicked(move |_| reload(&s, &w));
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.restore.clone().connect_clicked(move |_|preview_recovery(&s,&w));
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.import_text.buffer().connect_changed(move |_| {
            if s.borrow_mut().pending.take().is_some() || w.review_scroll.is_visible() {
                clear_review(&w);
                w.import_feedback.set_text("导入文本已变化，请重新预览。");
            }
            sync_controls(&s, &w);
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.preview.clone().connect_clicked(move |_| {
            preview_text(&s,&w,&text(&w),false);
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.apply.clone().connect_clicked(move |_| {
            if s.borrow().file_busy { return; }
            let pending = s.borrow_mut().pending.take();
            let store = s.borrow().store.clone();
            if let (Some((snapshot, candidate)), Some(store)) = (pending, store) {
                persist(&s, &w, store, snapshot, candidate, "已完整保存本地资料", MutationFinish::Import);
            }
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.export.clone().connect_clicked(move |_|display_checked_export(&s,&w));
    }
    {
        let s=state.clone();let w=w.clone();
        page.connect_unmap(move |_|{
            s.borrow_mut().remove_confirm=None;
            w.remove.set_label("移除选中");
            clear_previous(&s,&w);
            sync_controls(&s,&w);
        });
    }
    for (button,export) in [(&w.open_file,false),(&w.save_file,true)] {
        let s=state.clone();
        let w=w.clone();
        button.connect_clicked(move |_|choose_file(&s,&w,export));
    }
    reload(&state, &w);
    (page, Harness { state, widgets: w })
}

impl Harness {
    pub fn has_deferred_close(&self)->bool{self.state.borrow().close_after_commit}
    pub fn attach_close_guard(&self, window: &gtk::ApplicationWindow,refused:impl Fn()+'static) {
        self.state.borrow().window.set(Some(window));
        self.state.borrow_mut().close_refused=Some(Rc::new(refused));
        let state=self.state.clone();
        let widgets=self.widgets.clone();
        window.connect_close_request(move |_| {
            if !state.borrow().commit_pending {return glib::Propagation::Proceed;}
            state.borrow_mut().close_after_commit=true;
            status(&widgets,"正在保存本地资料；成功后关闭窗口。");
            glib::Propagation::Stop
        });
    }

    pub fn verify_pending_close(&self, window: &gtk::ApplicationWindow) {
        self.verify_pending_close_with(window,||window.close(),||{});
    }
    pub fn verify_pending_close_with(&self, window:&gtk::ApplicationWindow,request_close:impl Fn(),after_refused:impl FnOnce()){
        self.await_file_worker();
        let w=&self.widgets;
        assert!(self.names().is_empty());
        // An independently held cooperative writer lock must refuse the save,
        // not close the window or discard the draft on the pending-close path.
        use std::os::unix::fs::OpenOptionsExt;
        let dir=self.state.borrow().path.clone().expect("synthetic catalog directory");
        let lock=std::fs::File::options().read(true).write(true).create_new(true).mode(0o600)
            .open(dir.join("write.lock")).unwrap();
        lock.try_lock().unwrap();
        w.name.set_text("关闭时保留草稿");
        w.add.emit_clicked();
        assert!(self.state.borrow().commit_pending);
        request_close();
        assert!(self.state.borrow().close_after_commit && window.is_visible());
        self.await_file_worker();
        assert!(window.is_visible() && !self.state.borrow().close_after_commit);
        assert_eq!(w.name.text().as_str(),"关闭时保留草稿");
        assert!(self.names().is_empty() && !dir.join("catalog").exists() && !dir.join("catalog.previous").exists());
        drop(lock);
        after_refused();
        eprintln!("WEAVE_CATALOG_CLOSE_REFUSAL_OK retained-window-draft-no-files");
        w.name.set_text("关闭前保存");
        w.add.emit_clicked();
        // Same main-context turn: the worker cannot have delivered its reply.
        assert!(self.state.borrow().commit_pending && self.state.borrow().file_busy);
        assert!(!w.add.is_sensitive() && !w.rename.is_sensitive() && !w.apply.is_sensitive());
        request_close();
        assert!(self.state.borrow().close_after_commit && window.is_visible());
        eprintln!("WEAVE_CATALOG_PENDING_CLOSE_DEFERRED actual-gtk-close-during-durable-worker");
        // The real worker result, not this harness, performs the final close.
    }

    // Separate synthetic roots exercise actual reviewed restore commands,
    // including close/explicit Quit before the asynchronous result is delivered.
    pub fn verify_restore_pending_close(&self, window:&gtk::ApplicationWindow, recovery:bool,
                                        request_quit:impl Fn(), quit_pending:impl Fn()->bool) {
        self.await_file_worker();
        assert!(self.names().is_empty());
        let w=&self.widgets;
        w.name.set_text("恢复基线");w.add.emit_clicked();self.await_file_worker();
        w.name.set_text("恢复新增");w.add.emit_clicked();self.await_file_worker();
        assert_eq!(self.names(), ["恢复基线","恢复新增"]);
        let dir=self.state.borrow().path.clone().expect("synthetic catalog directory");
        if recovery {
            std::fs::write(dir.join("catalog"),b"broken synthetic recovery fixture").unwrap();
            w.refresh.emit_clicked();
            assert!(self.state.borrow().snapshot.is_none() && w.restore.is_visible());
        }
        let disk=|| (std::fs::read(dir.join("catalog")).unwrap(),
                     std::fs::read(dir.join("catalog.previous")).unwrap());
        let archives=|| std::fs::read_dir(&dir).unwrap().filter_map(Result::ok)
            .filter(|e|e.file_name().to_string_lossy().starts_with("catalog.corrupt-")).count();
        let before=disk();
        assert_eq!(archives(),0);
        let preview=||{
            if recovery {w.restore.emit_clicked();} else {w.previous.emit_clicked();}
            self.await_file_worker();
            assert!(w.previous_confirm.is_sensitive());
            let state=self.state.borrow();
            assert!(if recovery {matches!(&state.previous_pending,Some(RestoreReview::Recovery(_)))}
                    else {matches!(&state.previous_pending,Some(RestoreReview::History(_)))});
        };
        preview();
        let lock=std::fs::File::options().read(true).write(true).open(dir.join("write.lock")).unwrap();
        lock.try_lock().unwrap();
        w.previous_confirm.emit_clicked();
        assert!(self.state.borrow().file_busy && self.state.borrow().commit_pending);
        request_quit();
        assert!(window.is_visible() && self.state.borrow().close_after_commit && quit_pending());
        self.await_file_worker();
        assert!(window.is_visible() && !self.state.borrow().commit_pending
                && !self.state.borrow().close_after_commit && !quit_pending());
        assert_eq!(disk(),before);
        assert_eq!(archives(),0);
        drop(lock);
        let kind=if recovery{"recovery"}else{"history"};
        eprintln!("WEAVE_CATALOG_RESTORE_CLOSE_REFUSAL_OK {kind} visible exact-current-prior no-archive quit-cleared");
        preview();
        w.previous_confirm.emit_clicked();
        assert!(self.state.borrow().file_busy && self.state.borrow().commit_pending);
        if recovery {request_quit();} else {window.close();}
        assert!(window.is_visible() && self.state.borrow().close_after_commit);
        eprintln!("WEAVE_CATALOG_RESTORE_CLOSE_DEFERRED {kind} actual-durable-worker");
        // The real worker result closes the window on success, not this harness.
    }

    fn names(&self) -> Vec<String> {
        self.state.borrow().snapshot.as_ref().map(|snapshot|
            snapshot.catalog().entries().iter().map(|e| e.name().to_owned()).collect()
        ).unwrap_or_default()
    }

    fn await_file_worker(&self) {
        let end=std::time::Instant::now()+std::time::Duration::from_secs(5);
        // Smoke harness only. Product file/recovery workers remain asynchronous.
        while self.state.borrow().file_busy && std::time::Instant::now()<end {
            glib::MainContext::default().iteration(false);
            std::thread::sleep(std::time::Duration::from_millis(5));
        }
        assert!(!self.state.borrow().file_busy,"catalog worker did not retire");
    }

    /// Runs only against CI's dedicated temporary XDG directory and synthetic
    /// display labels. Never calls network or imports real configurations.
    pub fn verify(&self, target: &str) {
        let w = &self.widgets;
        match target {
            "wide" => {
                assert_eq!(self.names(), Vec::<String>::new());
                w.name.set_text("本地甲");
                w.add.emit_clicked();
                self.await_file_worker();
                assert_eq!(self.names(), ["本地甲"]);
                let first_row=w.list.row_at_index(0).expect("first synthetic row widget");
                assert!(first_row.is_selectable() && first_row.is_focusable());
                w.list.select_row(Some(&first_row));
                let id = selected_id(&self.state, w).expect("first synthetic row");
                let (dir, store) = {
                    let state = self.state.borrow();
                    (state.path.clone().unwrap(), state.store.clone().unwrap())
                };
                let disk = || (std::fs::read(dir.join("catalog")).unwrap(),
                               std::fs::read(dir.join("catalog.previous")).unwrap());
                let prior = disk();
                let lock = std::fs::File::options().read(true).write(true)
                    .open(dir.join("write.lock")).unwrap();
                lock.try_lock().unwrap();
                w.name.set_text("未保存的新增草稿");
                w.add.emit_clicked();
                self.await_file_worker();
                assert_eq!(w.name.text().as_str(), "未保存的新增草稿");
                assert_eq!(selected_id(&self.state, w), Some(id));
                assert_eq!(self.names(), ["本地甲"]);
                assert_eq!(disk(), prior);
                w.name.set_text("未保存的重命名草稿");
                w.rename.emit_clicked();
                self.await_file_worker();
                assert_eq!(w.name.text().as_str(), "未保存的重命名草稿");
                assert_eq!(selected_id(&self.state, w), Some(id));
                assert_eq!(disk(), prior);
                drop(lock);
                // Another cooperative writer changes the saved row while the
                // window still has its previous snapshot. No stale retry.
                let before_external = store.load().unwrap();
                let mut updated = before_external.catalog().clone();
                updated.rename(id, "外部临时更名").unwrap();
                store.commit(&before_external, &updated).unwrap();
                let external = disk();
                w.name.set_text("冲突时保留的草稿");
                w.add.emit_clicked();
                self.await_file_worker();
                assert_eq!(w.name.text().as_str(), "冲突时保留的草稿");
                assert!(self.state.borrow().snapshot.is_none());
                assert_eq!(disk(), external);
                w.refresh.emit_clicked();
                assert_eq!(w.name.text().as_str(), "冲突时保留的草稿");
                assert_eq!(self.names(), ["外部临时更名"]);
                w.list.select_row(w.list.row_at_index(0).as_ref());
                assert_eq!(selected_id(&self.state, w), Some(id));
                w.name.set_text("本地甲 更新");
                w.rename.emit_clicked();
                self.await_file_worker();
                assert_eq!(self.names(), ["本地甲 更新"]);
                // Ordinary successful add still clears the name entry.
                w.name.set_text("正常新增验证");
                w.add.emit_clicked();
                self.await_file_worker();
                assert!(w.name.text().is_empty());
                assert_eq!(self.names(), ["本地甲 更新", "正常新增验证"]);
                w.list.select_row(w.list.row_at_index(1).as_ref());
                w.remove.emit_clicked();
                self.await_file_worker();
                w.remove.emit_clicked();
                self.await_file_worker();
                assert_eq!(self.names(), ["本地甲 更新"]);
                eprintln!("WEAVE_CATALOG_DRAFT_RETENTION_OK lock-add lock-rename stale-add refresh successful-add");
                w.import_tab.emit_clicked();
                assert_eq!(w.tabs.visible_child_name().as_deref(), Some("import"));
                w.import_text.buffer().set_text("WEAVE_LOCAL_LABELS_V1\n本地乙\n本地丙\n");
                w.preview.emit_clicked();
                assert!(w.apply.is_sensitive());
                assert_eq!(self.names().len(), 1);
                w.import_text.buffer().set_text("WEAVE_LOCAL_LABELS_V1\nhttps://example.invalid\n");
                assert!(!w.apply.is_sensitive());
                w.preview.emit_clicked();
                assert!(!w.apply.is_sensitive());
                assert_eq!(self.names().len(), 1);
                w.import_text.buffer().set_text("WEAVE_LOCAL_LABELS_V1\n本地乙\n本地丙\n");
                w.preview.emit_clicked();
                w.apply.emit_clicked();
                self.await_file_worker();
                assert_eq!(self.names(), ["本地甲 更新", "本地乙", "本地丙"]);
                w.library_tab.emit_clicked();
                assert_eq!(w.tabs.visible_child_name().as_deref(), Some("library"));
                w.list.select_row(w.list.row_at_index(1).as_ref());
                w.remove.emit_clicked();
                self.await_file_worker();
                assert_eq!(self.names().len(), 3);
                w.remove.emit_clicked();
                self.await_file_worker();
                assert_eq!(self.names(), ["本地甲 更新", "本地丙"]);
                w.import_tab.emit_clicked();
                w.export.emit_clicked();
                self.await_file_worker();
                assert_eq!(text(w), "WEAVE_LOCAL_LABELS_V1\n本地甲 更新\n本地丙\n");
                eprintln!("WEAVE_CATALOG_NATIVE_OK create rename preview invalidate reject atomic-import confirm-remove export");
            }
            "narrow" => {
                assert!(self.state.borrow().snapshot.is_none());
                assert!(w.restore.is_visible());
                w.restore.emit_clicked();
                self.await_file_worker();
                assert!(w.previous_panel.is_visible() && w.previous_confirm.is_sensitive());
                assert!(matches!(&self.state.borrow().previous_pending,Some(RestoreReview::Recovery(_))));
                assert!(self.state.borrow().snapshot.is_none());
                w.previous_cancel.emit_clicked();
                assert!(!w.previous_panel.is_visible());
                assert!(self.state.borrow().snapshot.is_none());
                w.restore.emit_clicked();
                self.await_file_worker();
                assert!(w.previous_confirm.is_sensitive());
                w.previous_confirm.emit_clicked();
                self.await_file_worker();
                assert_eq!(self.names(), ["本地甲 更新", "本地乙", "本地丙"]);
                eprintln!("WEAVE_CATALOG_RECOVERY_OK preserved-invalid-and-restored-previous reviewed cancel-no-change");
            }
            _ => {
                assert_eq!(self.names(), ["本地甲 更新", "本地乙", "本地丙"]);
                if target == "catalog-import" {
                    w.import_tab.emit_clicked();
                    assert_eq!(w.tabs.visible_child_name().as_deref(), Some("import"));
                    w.import_text.buffer().set_text("WEAVE_LOCAL_LABELS_V1\n额外展示名称\n");
                    w.preview.emit_clicked();
                    assert!(w.apply.is_sensitive());
                    assert_eq!(self.names().len(), 3);
                }
                eprintln!("WEAVE_CATALOG_REOPEN_OK");
            }
        }
    }
}

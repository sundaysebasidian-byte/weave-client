//! GTK view for the local display-label catalog. No network or secret handling.
use gtk::{gio, glib, prelude::*};
use std::{cell::RefCell, path::PathBuf, rc::Rc};
use weave_linux_foundation::local_workspace::{Catalog, ImportDisposition, ImportError, ImportReview, LocalError, LocalStore, Snapshot, read_label_file, export_label_file};

struct State {
    path: Option<PathBuf>,
    store: Option<LocalStore>,
    snapshot: Option<Snapshot>,
    error: Option<LocalError>,
    pending: Option<(Snapshot, Catalog)>,
    remove_confirm: Option<u32>,
    file_busy: bool,
    dialog: Option<gtk::FileChooserNative>,
    file_folder: Option<PathBuf>,
}
impl State {
    fn new(path: Option<PathBuf>) -> Self {
        Self { path, store: None, snapshot: None, error: None, pending: None, remove_confirm: None, file_busy: false, dialog: None, file_folder: None }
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
    name: gtk::Entry,
    add: gtk::Button,
    rename: gtk::Button,
    remove: gtk::Button,
    refresh: gtk::Button,
    restore: gtk::Button,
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

fn selected_id(s: &Rc<RefCell<State>>, w: &Widgets) -> Option<u32> {
    let i = w.list.selected_row()?.index();
    if i < 0 { return None; }
    s.borrow().snapshot.as_ref()?.catalog().entries().get(i as usize).map(|e| e.id())
}

fn sync_controls(s: &Rc<RefCell<State>>, w: &Widgets) {
    let busy = s.borrow().file_busy;
    let writable = s.borrow().snapshot.is_some() && !busy;
    let selected = selected_id(s, w).is_some();
    let pending = s.borrow().pending.is_some();
    let can_recover = matches!(s.borrow().error, Some(LocalError::Format | LocalError::Duplicate | LocalError::InvalidName | LocalError::Capacity));
    w.add.set_sensitive(writable);
    w.name.set_sensitive(writable);
    w.rename.set_sensitive(writable && selected);
    w.remove.set_sensitive(writable && selected);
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

fn render(s: &Rc<RefCell<State>>, w: &Widgets) {
    let entries = s.borrow().snapshot.as_ref().map(|v| v.catalog().entries().to_vec());
    while let Some(child) = w.list.first_child() {
        w.list.remove(&child);
    }
    if let Some(entries) = entries {
        w.list_scroll.set_min_content_height((entries.len() as i32 * 48).clamp(80, 188));
        w.count.set_text(&format!("共 {} 项本地展示名称", entries.len()));
        if entries.is_empty() {
            w.count.set_text("暂无本地资料。可添加名称或预览导入。");
        }
        for entry in entries {
            let row = gtk::ListBoxRow::new();
            let label = super::label(entry.name(), "catalog-row");
            label.set_margin_start(12);
            label.set_margin_end(12);
            label.set_margin_top(10);
            label.set_margin_bottom(10);
            row.set_child(Some(&label));
            w.list.append(&row);
        }
    } else {
        w.list_scroll.set_min_content_height(80);
        w.count.set_text("资料已暂停读写，原文件保持不变。");
    }
    w.remove.set_label("移除选中");
    sync_controls(s, w);
}

fn reload(s: &Rc<RefCell<State>>, w: &Widgets) {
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

fn persist(s: &Rc<RefCell<State>>, w: &Widgets, store: LocalStore, expected: Snapshot, candidate: Catalog, success: &str) {
    let result = store.commit(&expected, &candidate);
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
fn choose_file(s: &Rc<RefCell<State>>, w: &Widgets, export: bool) {
    if s.borrow().file_busy || s.borrow().snapshot.is_none() {return;}
    let Some(parent)=w.open_file.root().and_then(|root|root.downcast::<gtk::Window>().ok()) else {return;};
    let title=if export {"保存本地标签文件"} else {"选择本地标签文件"};
    let action=if export {gtk::FileChooserAction::Save} else {gtk::FileChooserAction::Open};
    let dialog=gtk::FileChooserNative::new(Some(title),Some(&parent),action,
        Some(if export {"保存新文件"} else {"预览文件"}),Some("取消"));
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
            let catalog={s.borrow().snapshot.as_ref().map(|v|v.catalog().clone())};
            let Some(catalog)=catalog else {
                s.borrow_mut().file_busy=false;
                sync_controls(&s,&w);return;
            };
            w.import_feedback.set_text("正在保存新文件…");
            glib::MainContext::default().spawn_local(async move {
                let result=gio::spawn_blocking(move ||export_label_file(&path,&catalog)).await.unwrap_or(Err(LocalError::Io));
                s.borrow_mut().file_busy=false;
                w.import_feedback.set_text(match result {
                    Ok(())=>"已保存本地标签文件；未覆盖原有文件。",
                    Err(e)=>e.message(),
                });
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
    let list = gtk::ListBox::new();
    list.set_selection_mode(gtk::SelectionMode::Single);
    list.add_css_class("catalog-list");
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
    let restore = gtk::Button::with_label("恢复上一份完好备份");
    actions.append(&refresh);
    actions.append(&restore);
    library.append(&actions);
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

    let w = Widgets { tabs, library_tab, import_tab, list, list_scroll, import_feedback, count, name, add, rename, remove, refresh, restore, status: feedback, import_text, preview, apply, export, open_file, save_file, review_rows, review_scroll };
    {
        let s = state.clone();
        let w = w.clone();
        w.list.clone().connect_row_selected(move |_, row| {
            let name = row.and_then(|r| {
                let i = r.index();
                if i < 0 { return None; }
                s.borrow().snapshot.as_ref()?.catalog().entries().get(i as usize).map(|e| e.name().to_owned())
            });
            s.borrow_mut().remove_confirm = None;
            w.remove.set_label("移除选中");
            if let Some(name) = name { w.name.set_text(&name); }
            sync_controls(&s, &w);
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.add.clone().connect_clicked(move |_| {
            let Some((store, expected, mut c)) = prepare(&s) else { return; };
            match c.add(w.name.text().as_str()) {
                Ok(_) => { persist(&s, &w, store, expected, c, "已添加本地展示名称"); w.name.set_text(""); }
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
            match c.rename(id, w.name.text().as_str()) {
                Ok(()) => persist(&s, &w, store, expected, c, "已重命名"),
                Err(e) => status(&w, e.message()),
            }
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.remove.clone().connect_clicked(move |_| {
            let Some(id) = selected_id(&s, &w) else { return; };
            if s.borrow().remove_confirm != Some(id) {
                s.borrow_mut().remove_confirm = Some(id);
                w.remove.set_label("确认移除");
                status(&w, "再次点击确认，仅移除选中的展示名称。");
                return;
            }
            let Some((store, expected, mut c)) = prepare(&s) else { return; };
            match c.remove(id) {
                Ok(()) => persist(&s, &w, store, expected, c, "已移除选中资料"),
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
        w.restore.clone().connect_clicked(move |_| {
            let store = s.borrow().store.clone();
            let Some(store) = store else { return; };
            match store.recover_previous() {
                Ok(_) => { reload(&s, &w); status(&w, "已恢复完好备份；损坏原件已在本机保留。"); }
                Err(e) => status(&w, e.message()),
            }
        });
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
            let pending = s.borrow_mut().pending.take();
            let store = s.borrow().store.clone();
            if let (Some((snapshot, candidate)), Some(store)) = (pending, store) {
                persist(&s, &w, store, snapshot, candidate, "已完整保存本地资料");
                w.import_feedback.set_text(w.status.text().as_str());
            }
        });
    }
    {
        let s = state.clone();
        let w = w.clone();
        w.export.clone().connect_clicked(move |_| {
            let exported = s.borrow().snapshot.as_ref().map(|snapshot| snapshot.catalog().export_labels());
            if let Some(exported) = exported {
                w.import_text.buffer().set_text(&exported);
                w.import_feedback.set_text("已显示导出文本，未发送到任何位置。");
            }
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
    fn names(&self) -> Vec<String> {
        self.state.borrow().snapshot.as_ref().map(|snapshot|
            snapshot.catalog().entries().iter().map(|e| e.name().to_owned()).collect()
        ).unwrap_or_default()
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
                assert_eq!(self.names(), ["本地甲"]);
                w.list.select_row(w.list.row_at_index(0).as_ref());
                w.name.set_text("本地甲 更新");
                w.rename.emit_clicked();
                assert_eq!(self.names(), ["本地甲 更新"]);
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
                assert_eq!(self.names(), ["本地甲 更新", "本地乙", "本地丙"]);
                w.library_tab.emit_clicked();
                assert_eq!(w.tabs.visible_child_name().as_deref(), Some("library"));
                w.list.select_row(w.list.row_at_index(1).as_ref());
                w.remove.emit_clicked();
                assert_eq!(self.names().len(), 3);
                w.remove.emit_clicked();
                assert_eq!(self.names(), ["本地甲 更新", "本地丙"]);
                w.import_tab.emit_clicked();
                w.export.emit_clicked();
                assert_eq!(text(w), "WEAVE_LOCAL_LABELS_V1\n本地甲 更新\n本地丙\n");
                eprintln!("WEAVE_CATALOG_NATIVE_OK create rename preview invalidate reject atomic-import confirm-remove export");
            }
            "narrow" => {
                assert!(self.state.borrow().snapshot.is_none());
                assert!(w.restore.is_visible());
                w.restore.emit_clicked();
                assert_eq!(self.names(), ["本地甲 更新", "本地乙", "本地丙"]);
                eprintln!("WEAVE_CATALOG_RECOVERY_OK preserved-invalid-and-restored-previous");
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

//! Native Linux design and workflow prototype. All runtime observations are
//! explicit synthetic demonstrations. This program never creates a connection.
use gtk::{gdk, gio, glib, prelude::*};
use std::{cell::{Cell, RefCell}, fs, io::{self, Read, Write}, path::{Path, PathBuf}, rc::Rc};
use weave_linux_foundation::{DesktopState, Effect, Event, Phase, ProfileId, Request};
mod catalog_ui;
mod diagnostics_ui;
mod core_custody;
mod config_preview_file;
mod template_ui;
mod tray_ui;
mod motion_ui;
use weave_linux_foundation::diagnostics::{DiagnosticEvent, DisplayKind, PreferenceHealth};
#[cfg(feature = "isolated-core-fixture")]
mod core_fixture_ui;

const CSS: &str = include_str!("style.css");

#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
struct Preferences {
    dark: bool,
    reduced_motion: bool,
    low_resource_renderer: bool,
}

/// The user's explicit change, not a whole stale window snapshot.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum PreferenceChange {
    Theme(bool),
    ReducedMotion(bool),
    LowResourceRenderer(bool),
}
impl PreferenceChange {
    fn apply(self, prefs:&mut Preferences) {
        match self {
            Self::Theme(value)=>prefs.dark=value,
            Self::ReducedMotion(value)=>prefs.reduced_motion=value,
            Self::LowResourceRenderer(value)=>prefs.low_resource_renderer=value,
        }
    }
}

fn uid() -> io::Result<u32> {
    let status = fs::read_to_string("/proc/self/status")?;
    status.lines().find_map(|line| line.strip_prefix("Uid:").and_then(|line| line.split_whitespace().nth(1)))
        .ok_or_else(|| io::Error::new(io::ErrorKind::InvalidData, "uid"))?
        .parse().map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "uid"))
}
fn private_regular(info: &fs::Metadata) -> io::Result<()> {
    use std::os::unix::fs::MetadataExt;
    if !info.is_file() || info.uid() != uid()? || info.mode() & 0o077 != 0 || info.nlink() != 1 {
        return Err(io::Error::new(io::ErrorKind::PermissionDenied, "unsafe local file"));
    }
    Ok(())
}
impl Preferences {
    fn read_private_bytes(path: &Path) -> io::Result<Option<Vec<u8>>> {
        match fs::symlink_metadata(path) {
            Ok(info) => private_regular(&info)?,
            Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(None),
            Err(e) => return Err(e),
        }
        let file = fs::File::open(path)?;
        private_regular(&file.metadata()?)?;
        let mut raw = Vec::new();
        file.take(1025).read_to_end(&mut raw)?;
        if raw.len() > 1024 { return Err(io::Error::new(io::ErrorKind::InvalidData, "preferences too large")); }
        Ok(Some(raw))
    }
    fn read_checked(path: &Path) -> io::Result<Option<Self>> {
        Self::read_private_bytes(path)?.map(|raw| Self::parse(&raw)).transpose()
    }
    fn parse(raw: &[u8]) -> io::Result<Self> {
        let raw = std::str::from_utf8(raw).map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "invalid preferences encoding"))?;
        let mut dark = None;
        let mut motion = None;
        let mut low_resource = None;
        for line in raw.lines() {
            match line {
                "dark=true" if dark.is_none() => dark = Some(true),
                "dark=false" if dark.is_none() => dark = Some(false),
                "reduced_motion=true" if motion.is_none() => motion = Some(true),
                "reduced_motion=false" if motion.is_none() => motion = Some(false),
                "low_resource_renderer=true" if low_resource.is_none() => low_resource = Some(true),
                "low_resource_renderer=false" if low_resource.is_none() => low_resource = Some(false),
                _ => return Err(io::Error::new(io::ErrorKind::InvalidData, "unrecognized preferences")),
            }
        }
        match (dark, motion) {
            (Some(dark), Some(reduced_motion)) => Ok(Self { dark, reduced_motion, low_resource_renderer: low_resource.unwrap_or(false) }),
            _ => Err(io::Error::new(io::ErrorKind::InvalidData, "incomplete preferences")),
        }
    }
    fn read(path: &Path) -> Self {
        Self::read_checked(path).ok().flatten().unwrap_or_default()
    }
    fn prepare_parent(path: &Path) -> io::Result<&Path> {
        use std::os::unix::fs::{DirBuilderExt, MetadataExt};
        let parent = path.parent().ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "preferences path"))?;
        let grandparent = parent.parent().ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "preferences directory"))?;
        if !parent.exists() {
            fs::create_dir_all(grandparent)?;
            match fs::DirBuilder::new().mode(0o700).create(parent) {
                Ok(()) => {}
                Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
                Err(e) => return Err(e),
            }
        }
        let info = fs::symlink_metadata(parent)?;
        if !info.is_dir() || info.uid() != uid()? || info.mode() & 0o022 != 0 {
            return Err(io::Error::new(io::ErrorKind::PermissionDenied, "unsafe preferences directory"));
        }
        Ok(parent)
    }
    fn acquire_lock(parent: &Path) -> io::Result<fs::File> {
        use std::os::unix::fs::OpenOptionsExt;
        let path = parent.join(".preferences-write.lock");
        match fs::OpenOptions::new().read(true).write(true).create_new(true).mode(0o600).open(&path) {
            Ok(_) => {}
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {}
            Err(e) => return Err(e),
        }
        private_regular(&fs::symlink_metadata(&path)?)?;
        let file = fs::OpenOptions::new().read(true).write(true).open(path)?;
        private_regular(&file.metadata()?)?;
        file.try_lock().map_err(|e| match e {
            fs::TryLockError::WouldBlock => io::Error::new(io::ErrorKind::WouldBlock, "preferences are in use"),
            _ => io::Error::new(io::ErrorKind::Other, "preferences lock unavailable"),
        })?;
        Ok(file)
    }
    fn unique() -> io::Result<u128> {
        std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_nanos()).map_err(|_| io::Error::new(io::ErrorKind::InvalidData, "time"))
    }
    fn write_new(path: &Path, bytes: &[u8]) -> io::Result<()> {
        use std::os::unix::fs::OpenOptionsExt;
        let mut file = fs::OpenOptions::new().write(true).create_new(true).mode(0o600).open(path)?;
        let result = file.write_all(bytes).and_then(|_| file.sync_all());
        if result.is_err() { let _ = fs::remove_file(path); }
        result
    }
    fn write_locked(self, path: &Path, parent: &Path) -> io::Result<()> {
        match fs::symlink_metadata(path) {
            Ok(info) => private_regular(&info)?,
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(e) => return Err(e),
        }
        let temp = parent.join(format!(".preferences-{}-{}.tmp", std::process::id(), Self::unique()?));
        let data = format!("dark={}\nreduced_motion={}\nlow_resource_renderer={}\n", self.dark, self.reduced_motion, self.low_resource_renderer);
        Self::write_new(&temp, data.as_bytes())?;
        let result = fs::rename(&temp, path).and_then(|_| fs::File::open(parent)?.sync_all());
        if result.is_err() { let _ = fs::remove_file(temp); }
        result
    }
    /// Apply one explicit field to the latest validated settings under the
    /// existing cooperative write lock. Return the complete durable result so
    /// the UI can synchronize other fields without issuing another save.
    fn save_change(path:&Path, change:PreferenceChange) -> io::Result<Self> {
        let parent=Self::prepare_parent(path)?;
        let _lock=Self::acquire_lock(parent)?;
        let current=Self::read_checked(path)?;
        let mut next=current.unwrap_or_default();
        change.apply(&mut next);
        if current!=Some(next) {
            Self::write_locked(next,path,parent)?;
        }
        if Self::read_checked(path)?!=Some(next) {
            return Err(io::Error::new(io::ErrorKind::InvalidData,"preference save not confirmed"));
        }
        Ok(next)
    }
    // Full replacement is kept only for the existing synthetic model fixtures.
    #[cfg(test)]
    fn save(self, path: &Path) -> io::Result<()> {
        let parent = Self::prepare_parent(path)?;
        let _lock = Self::acquire_lock(parent)?;
        // Unknown or corrupt existing data is not silently replaced.
        Self::read_checked(path)?;
        self.write_locked(path, parent)
    }
    /// Explicit local repair only. Preserve the exact bytes under a private
    /// unique name before replacing a bounded corrupt, owner-only regular file.
    /// No symlinks, foreign data, oversized files or valid preferences are repaired.
    fn repair_corrupt(self, path: &Path) -> io::Result<()> {
        let parent = Self::prepare_parent(path)?;
        let _lock = Self::acquire_lock(parent)?;
        let raw = Self::read_private_bytes(path)?.ok_or_else(|| io::Error::new(io::ErrorKind::InvalidInput, "no corrupt preferences"))?;
        if Self::parse(&raw).is_ok() {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "preferences are valid"));
        }
        let archive = parent.join(format!("preferences.corrupt-{}-{}", std::process::id(), Self::unique()?));
        Self::write_new(&archive, &raw)?;
        fs::File::open(parent)?.sync_all()?;
        if Self::read_private_bytes(path)?.as_deref() != Some(raw.as_slice()) {
            return Err(io::Error::new(io::ErrorKind::WouldBlock, "preferences changed during repair"));
        }
        self.write_locked(path, parent)?;
        if Self::read_checked(path)? != Some(self) {
            return Err(io::Error::new(io::ErrorKind::InvalidData, "repair not confirmed"));
        }
        Ok(())
    }
}

/// Automated widget mutations are allowed only inside the explicitly marked,
/// private throwaway directory created by the test harness. Do not run them
/// against a user's ordinary XDG configuration even if the smoke flag leaks.
fn smoke_root_valid() -> bool {
    use std::os::unix::fs::MetadataExt;
    let Some(root) = std::env::var_os("WEAVE_SMOKE_ROOT").map(PathBuf::from) else { return false; };
    let Some(config) = std::env::var_os("XDG_CONFIG_HOME").map(PathBuf::from) else { return false; };
    if root.parent() != Some(std::env::temp_dir().as_path())
        || !root.file_name().and_then(|n| n.to_str()).is_some_and(|n| n.starts_with("weave-linux-smoke."))
        || config != root.join("config")
    {
        return false;
    }
    let Ok(info) = fs::symlink_metadata(&root) else { return false; };
    if !info.is_dir() || info.mode() & 0o077 != 0 || uid().ok() != Some(info.uid()) { return false; }
    let marker = root.join("test-only");
    let Ok(info) = fs::symlink_metadata(&marker) else { return false; };
    if private_regular(&info).is_err() { return false; }
    let mut content = String::new();
    fs::File::open(marker).and_then(|file| file.take(64).read_to_string(&mut content)).is_ok()
        && content == "WEAVE_LINUX_SYNTHETIC_TEST_ONLY\n"
}

fn preferences_health() -> PreferenceHealth {
    match preferences_path().as_deref().map(Preferences::read_checked) {
        Some(Ok(Some(_))) => PreferenceHealth::Readable,
        Some(Ok(None)) => PreferenceHealth::Unconfigured,
        _ => PreferenceHealth::Invalid,
    }
}
fn preferences_path() -> Option<PathBuf> {
    let base = std::env::var_os("XDG_CONFIG_HOME")
        .map(PathBuf::from)
        .filter(|path| path.is_absolute())
        .or_else(|| std::env::var_os("HOME").map(PathBuf::from).filter(|p| p.is_absolute()).map(|p| p.join(".config")))?;
    Some(base.join("weave-linux-prototype").join("preferences"))
}

struct AppState {
    desktop: DesktopState,
    preferences: Preferences,
}

fn label(text: &str, class: &str) -> gtk::Label {
    let label = match class {
        "page-title" | "section" => gtk::Label::builder().label(text).accessible_role(gtk::AccessibleRole::Heading).build(),
        _ => gtk::Label::new(Some(text)),
    };
    if matches!(class,"page-title"|"section") {
        label.update_property(&[gtk::accessible::Property::Level(if class=="page-title"{1}else{2})]);
    }
    label.set_xalign(0.0);
    label.set_wrap(true);
    label.add_css_class(class);
    label
}

fn section_title(text: &str) -> gtk::Label {
    label(text, "section")
}

fn card(spacing: i32) -> gtk::Box {
    let b = gtk::Box::new(gtk::Orientation::Vertical, spacing);
    b.add_css_class("card");
    b
}

fn apply_prefs(root: &gtk::Box, prefs: Preferences) {
    if prefs.dark {
        root.add_css_class("dark");
    } else {
        root.remove_css_class("dark");
    }
}

/// A static rendering of the Android prolate cycloid centrepiece. Dimensions
/// follow WeaveStrandGeometry.kt and HomeWeaveField.kt in the parent project.
/// The exact connected geometry is rendered only for the explicit demo state.
fn strand(area: &gtk::DrawingArea, state: Rc<RefCell<AppState>>, motion: motion_ui::NativeMotion) {
    area.set_draw_func(move |_, cr, width, height| {
        let model = state.borrow();
        let dark = model.preferences.dark;
        let progress = motion.value_for_draw();
        let (ink, paper) = if dark {
            ((0.925, 0.933, 0.945), (0.098, 0.106, 0.122))
        } else {
            ((0.09, 0.09, 0.09), (0.98, 0.98, 0.98))
        };
        let w = f64::from(width);
        let h = f64::from(height);
        let x0 = 0.06 * w;
        let x1 = 0.94 * w;
        let radius = (h * 0.24).min(54.0) * progress;
        let window = (0.3_f64).min(2.0 * radius / (x1 - x0).max(1.0));
        let lead = 0.5 - window / 2.0;
        let base = h / 2.0 + 0.62 * radius;
        let point = |u: f64| {
            let q = if window > 0.0 { (u - lead) / window } else { 0.0 };
            let phi = if q > 0.0 && q < 1.0 { std::f64::consts::TAU * q } else { 0.0 };
            (x0 + (x1 - x0) * u + radius * phi.sin(), base - radius * (1.0 - phi.cos()) * 0.7)
        };
        cr.set_line_cap(gtk::cairo::LineCap::Round);
        cr.set_line_join(gtk::cairo::LineJoin::Round);
        cr.set_source_rgb(ink.0, ink.1, ink.2);
        // A wide desktop needs enough actual samples across the small central
        // loop. The mobile sample count alone produces polygonal corners.
        let samples = (w * 1.5).round().clamp(320.0, 2048.0) as usize;
        for i in 0..samples {
            let u = i as f64 / samples as f64;
            let v = (i + 1) as f64 / samples as f64;
            let (x, y) = point(u);
            let (xx, yy) = point(v);
            cr.set_line_width(0.7 + 2.0 * (std::f64::consts::PI * (u + v) * 0.5).sin().max(0.0).sqrt());
            cr.move_to(x, y);
            cr.line_to(xx, yy);
            let _ = cr.stroke();
        }
        // The second segment crosses over the first, with a thin paper gap.
        if radius >= 8.0 {
            let span = (x1 - x0) * window;
            let f = |q: f64| 2.0 * span * q + 2.0 * radius * (std::f64::consts::TAU * q).sin() - span;
            let (mut lo, mut hi) = (0.0, 0.25);
            if f(hi) > 0.0 {
                for _ in 0..32 {
                    let mid = (lo + hi) * 0.5;
                    if f(mid) < 0.0 { lo = mid; } else { hi = mid; }
                }
                let u = lead + window * (1.0 - (lo + hi) * 0.5);
                let (ax,ay) = point(u - 0.0001);
                let (bx,by) = point(u + 0.0001);
                let speed = ((bx-ax).hypot(by-ay) / 0.0002).max(1.0);
                // Match Android's overlapping ink/ground principle. The ink
                // pass is longer than the tiny separator, avoiding a seam.
                for (color, line, half_pixels) in [(paper, 5.5, 3.5), (ink, 2.7, 8.0)] {
                    cr.set_source_rgb(color.0, color.1, color.2);
                    cr.set_line_width(line);
                    let d = half_pixels * (radius / 16.0).min(1.0) / speed;
                    let (x,y) = point((u - d).max(0.0));
                    cr.move_to(x,y);
                    for n in 1..=32 {
                        let (x,y) = point((u - d + 2.0 * d * n as f64 / 32.0).min(1.0));
                        cr.line_to(x,y);
                    }
                    let _ = cr.stroke();
                }
            }
        }
    });
}

#[derive(Clone)]
struct Home {
    status: gtk::Label,
    description: gtk::Label,
    start: gtk::Button,
    stop: gtk::Button,
    check: gtk::Button,
    fail: gtk::Button,
    strand: gtk::DrawingArea,
    motion: motion_ui::NativeMotion,
    picked: gtk::ComboBoxText,
}

fn refresh(state: &Rc<RefCell<AppState>>, home: &Home) {
    let view = state.borrow().desktop.presentation();
    let (title, description) = match view.phase {
        Phase::Idle => ("未连接", "仅演示界面，不创建网络连接。"),
        Phase::Starting => ("演示准备中", "正在模拟生命周期事件，并未启动网络服务。"),
        Phase::ReadyUnverified => if view.failure.is_some() {
            ("演示核验未通过", "模拟失败；实际网络未检测。")
        } else {
            ("演示就绪，等待核验", "模拟运行时已就绪；实际网络未检测。")
        },
        Phase::Verified => ("演示核验通过", "合成事件通过；不是实际连接或隐私证明。"),
        Phase::Stopping => ("演示停止中", "等待模拟运行时停止。"),
        Phase::Failed => ("演示运行失败", "没有真实网络服务在运行。"),
    };
    home.status.set_text(title);
    home.description.set_text(description);
    home.start.set_sensitive(view.can_begin);
    home.stop.set_sensitive(view.can_stop);
    home.check.set_sensitive(view.can_check);
    home.fail.set_sensitive(view.can_check);
    let reduced=state.borrow().preferences.reduced_motion;
    home.motion.retarget(&home.strand, view.phase==Phase::Verified, reduced);
}

fn selected_profile(selected: Option<glib::GString>) -> Option<ProfileId> {
    match selected.as_deref() {
        Some("demo-a") => Some(ProfileId(1)),
        Some("demo-b") => Some(ProfileId(2)),
        _ => None,
    }
}

/// A synchronized settings projection uses weak references to avoid adding
/// a new control -> callback -> same control ownership cycle. Native signals
/// emitted by programmatic synchronization are not user write intents.
#[derive(Clone)]
struct AppearanceControls {
    theme: glib::WeakRef<gtk::ComboBoxText>,
    motion: glib::WeakRef<gtk::ToggleButton>,
    renderer: glib::WeakRef<gtk::ToggleButton>,
    syncing: Rc<Cell<bool>>,
}
impl AppearanceControls {
    fn new(theme:&gtk::ComboBoxText,motion:&gtk::ToggleButton,renderer:&gtk::ToggleButton)->Self {
        Self { theme:theme.downgrade(), motion:motion.downgrade(), renderer:renderer.downgrade(), syncing:Rc::new(Cell::new(false)) }
    }
    fn sync(&self,prefs:Preferences) {
        if self.syncing.replace(true){return;}
        if let Some(theme)=self.theme.upgrade() {
            let selected=if prefs.dark{"dark"}else{"paper"};
            if theme.active_id().as_deref()!=Some(selected){theme.set_active_id(Some(selected));}
        }
        if let Some(motion)=self.motion.upgrade() {
            if motion.is_active()!=prefs.reduced_motion{motion.set_active(prefs.reduced_motion);}
            motion.set_label(if prefs.reduced_motion{"减弱动效偏好：开"}else{"减弱动效偏好：关"});
        }
        if let Some(renderer)=self.renderer.upgrade() {
            if renderer.is_active()!=prefs.low_resource_renderer{renderer.set_active(prefs.low_resource_renderer);}
            renderer.set_label(if prefs.low_resource_renderer{"低资源渲染（重启生效）：开"}else{"低资源渲染（重启生效）：关"});
        }
        self.syncing.set(false);
    }
}
fn save_preferences(change:PreferenceChange,state: &Rc<RefCell<AppState>>, root: &gtk::Box, status: &gtk::Label,
    diagnostics: &diagnostics_ui::Diagnostics, repair: &gtk::Box, controls:&AppearanceControls, home:&Home)
{
    let before=state.borrow().preferences;
    let mut selected=before;change.apply(&mut selected);
    let result=preferences_path().map_or_else(
        ||Err(io::Error::new(io::ErrorKind::NotFound,"configuration directory unavailable")),
        |path|Preferences::save_change(&path,change));
    let effective=match result{
        Ok(saved)=>{
            status.set_text(if saved==selected{"已保存本地外观设置"}else{"已保存本次外观选择；其他设置已同步为最新保存值。"});
            diagnostics.preference_result(true,PreferenceHealth::Readable);
            repair.set_visible(false);
            saved
        },
        Err(_)=>{
            status.set_text("保存未确认：请检查本地设置文件。当前界面暂时保留选择。");
            let health=preferences_health();
            diagnostics.preference_result(false,health);
            repair.set_visible(health==PreferenceHealth::Invalid);
            selected
        },
    };
    state.borrow_mut().preferences=effective;
    controls.sync(effective);
    apply_prefs(root,effective);
    if before.reduced_motion!=effective.reduced_motion{refresh(state,home);}
    if before.dark!=effective.dark{home.strand.queue_draw();}
}

fn page(content: &gtk::Box) -> gtk::ScrolledWindow {
    gtk::ScrolledWindow::builder()
        .hscrollbar_policy(gtk::PolicyType::Never)
        .vscrollbar_policy(gtk::PolicyType::Automatic)
        .child(content)
        .hexpand(true)
        .vexpand(true)
        .build()
}

fn build(app: &gtk::Application) {
    let smoke = std::env::var("WEAVE_UI_SMOKE").ok();
    #[cfg(feature = "isolated-core-fixture")]
    let installed_core_mode=smoke.as_deref()==Some("core-ui-installed")&&std::env::var("WEAVE_UI_INSTALLED_FIXTURE").ok().as_deref()==Some("1");
    #[cfg(feature = "isolated-core-fixture")]
    let core_mode = installed_core_mode || (smoke.as_deref() == Some("core-ui") && std::env::var_os("WEAVE_UI_CORE_FIXTURE").is_some());
    let (prefs, pref_health) = match preferences_path().as_deref().map(Preferences::read_checked) {
        Some(Ok(Some(value))) => (value, PreferenceHealth::Readable),
        Some(Ok(None)) => (Preferences::default(), PreferenceHealth::Unconfigured),
        _ => (Preferences::default(), PreferenceHealth::Invalid),
    };
    let template_directory=preferences_path().and_then(|p|p.parent().map(|p|p.join("template-data")));
    let catalog_directory=preferences_path().and_then(|p|p.parent().map(|p|p.join("catalog-data")));
    let (diagnostic_page, configuration_page,home_configuration, diagnostics) = diagnostics_ui::Diagnostics::build(pref_health,template_directory,catalog_directory.clone());
    let state = Rc::new(RefCell::new(AppState { desktop: DesktopState::new(), preferences: prefs }));
    let root = gtk::Box::new(gtk::Orientation::Horizontal, 0);
    root.add_css_class("weave");
    apply_prefs(&root, prefs);
    let provider = gtk::CssProvider::new();
    provider.load_from_data(CSS);
    gtk::style_context_add_provider_for_display(&gdk::Display::default().expect("GTK display"), &provider, gtk::STYLE_PROVIDER_PRIORITY_APPLICATION);
    let sidebar = gtk::Box::new(gtk::Orientation::Vertical, 8);
    sidebar.add_css_class("sidebar");
    let brand = label("Weave", "brand");
    sidebar.append(&brand);
    let sub = label("Linux · 开发原型", "muted");
    sidebar.append(&sub);
    let stack = gtk::Stack::new();
    stack.set_hhomogeneous(false);
    stack.set_hexpand(true);
    stack.set_vexpand(true);
    let nav_home = gtk::Button::with_label("连接");
    let nav_configuration = gtk::Button::with_label("本地配置");
    let nav_profiles = gtk::Button::with_label("演示项目");
    let nav_settings = gtk::Button::with_label("设置");
    let nav_catalog = gtk::Button::with_label("本地资料");
    let nav_diagnostics = gtk::Button::with_label("诊断");
    for (nav,key) in [(&nav_home,"Alt+1"),(&nav_configuration,"Alt+6"),(&nav_profiles,"Alt+2"),(&nav_settings,"Alt+3"),(&nav_catalog,"Alt+4"),(&nav_diagnostics,"Alt+5")] {
        nav.update_property(&[gtk::accessible::Property::KeyShortcuts(key)]);
    }
    for (nav, name) in [(&nav_home, "home"), (&nav_configuration,"configuration"), (&nav_profiles, "profiles"), (&nav_catalog, "catalog"), (&nav_diagnostics, "diagnostics"), (&nav_settings, "settings")] {
        nav.add_css_class("nav");
        if let Some(child) = nav.child() {
            if let Ok(text) = child.downcast::<gtk::Label>() { text.set_xalign(0.0); }
        }
        sidebar.append(nav);
        let stack = stack.clone();
        nav.connect_clicked(move |_| stack.set_visible_child_name(name));
    }
    // Keep selection visible on all navigation paths, including keyboard.
    let nav_items = [(nav_home.clone(), "home"), (nav_configuration.clone(),"configuration"), (nav_profiles.clone(), "profiles"), (nav_catalog.clone(), "catalog"), (nav_diagnostics.clone(), "diagnostics"), (nav_settings.clone(), "settings")];
    let smoke_nav = smoke.is_some();
    let home_selection=diagnostics.clone();
    stack.connect_visible_child_name_notify(move |stack| {
        let current = stack.visible_child_name();
        if current.as_deref()!=Some("configuration"){home_selection.leave_configuration();}
        if current.as_deref()==Some("home"){home_selection.refresh_home_selection();}
        for (button, name) in &nav_items {
            if current.as_deref() == Some(*name) {
                button.add_css_class("selected");
                button.update_property(&[gtk::accessible::Property::Description("当前页面")]);
            } else {
                button.remove_css_class("selected");
                button.update_property(&[gtk::accessible::Property::Description("打开此页面")]);
            }
        }
        if smoke_nav {
            eprintln!("WEAVE_NATIVE_NAV {}", current.unwrap_or_default());
        }
    });
    for (action_name, shortcut, page) in [("home", "<Alt>1", "home"), ("configuration","<Alt>6","configuration"), ("profiles", "<Alt>2", "profiles"), ("settings", "<Alt>3", "settings"), ("catalog", "<Alt>4", "catalog"), ("diagnostics", "<Alt>5", "diagnostics")] {
        let action = gio::SimpleAction::new(action_name, None);
        let stack = stack.clone();
        action.connect_activate(move |_, _| stack.set_visible_child_name(page));
        app.add_action(&action);
        app.set_accels_for_action(&format!("app.{action_name}"), &[shortcut]);
    }
    let health_action=gio::SimpleAction::new("workspace-health",None);
    {
        let stack=stack.clone();let diagnostics=diagnostics.clone();
        health_action.connect_activate(move |_,_|{
            if stack.visible_child_name().as_deref()==Some("diagnostics"){diagnostics.activate_workspace_check();}
        });
    }
    app.add_action(&health_action);
    app.set_accels_for_action("app.workspace-health",&["<Alt><Shift>h"]);
    let action=gio::SimpleAction::new("fixture-preview",None);
    {
        let stack=stack.clone();
        let diagnostics=diagnostics.clone();
        action.connect_activate(move |_,_| {
            if stack.visible_child_name().as_deref()==Some("configuration") { diagnostics.activate_preview(); }
        });
    }
    app.add_action(&action);
    app.set_accels_for_action("app.fixture-preview", &["<Alt>p"]);
    let action=gio::SimpleAction::new("local-config-preview",None);
    {
        let stack=stack.clone();
        let diagnostics=diagnostics.clone();
        action.connect_activate(move |_,_| {
            if stack.visible_child_name().as_deref()==Some("configuration") { diagnostics.activate_file_preview(); }
        });
    }
    app.add_action(&action);
    app.set_accels_for_action("app.local-config-preview", &["<Alt>o"]);
    for (name,shortcut,action) in [("template-save","<Alt>s",0),("template-list","<Alt>m",1),("template-apply","<Alt>u",3),("template-port","<Alt>n",4),("template-create","<Alt>r",5),("template-replace","<Alt>e",6),("template-export","<Alt>x",7),("template-undo","<Alt>z",8),("template-backup-import","<Alt><Shift>i",9),("template-backup-export","<Alt><Shift>b",10),("template-recovery","<Alt><Shift>r",11)] {
        let command=gio::SimpleAction::new(name,None);
        let stack=stack.clone();let diagnostics=diagnostics.clone();
        command.connect_activate(move |_,_| {
            if stack.visible_child_name().as_deref()==Some("configuration") {
                match action {0=>diagnostics.activate_template_save(),1=>diagnostics.activate_template_list(),3=>diagnostics.activate_template_apply(),4=>diagnostics.focus_template_manual(),5=>diagnostics.review_template_create(),6=>diagnostics.review_template_replace(),7=>diagnostics.activate_template_export(),8=>diagnostics.review_template_undo(),9=>diagnostics.activate_template_backup_import(),10=>diagnostics.activate_template_backup_export(),11=>diagnostics.activate_template_recovery(),_=>unreachable!()}
            }
        });
        app.add_action(&command);app.set_accels_for_action(&format!("app.{name}"),&[shortcut]);
    }
    let home_check=gio::SimpleAction::new("home-template-check",None);
    {
        let stack=stack.clone();let diagnostics=diagnostics.clone();
        home_check.connect_activate(move |_,_|{
            if stack.visible_child_name().as_deref()==Some("home"){diagnostics.activate_home_template_check();}
        });
    }
    app.add_action(&home_check);app.set_accels_for_action("app.home-template-check",&["<Alt>j"]);
    for (name,shortcut,forget) in [("home-remember","<Alt>y",false),("home-forget","<Alt>g",true)]{
        let command=gio::SimpleAction::new(name,None);
        let stack=stack.clone();let diagnostics=diagnostics.clone();
        command.connect_activate(move |_,_|{
            if stack.visible_child_name().as_deref()==Some("home"){
                if forget{diagnostics.activate_home_forget();}else{diagnostics.activate_home_remember();}
            }
        });
        app.add_action(&command);app.set_accels_for_action(&format!("app.{name}"),&[shortcut]);
    }
    let spacer = gtk::Box::new(gtk::Orientation::Vertical, 0);
    spacer.set_vexpand(true);
    sidebar.append(&spacer);
    sidebar.append(&label("本地开发预览", "muted"));
    #[cfg(feature = "isolated-core-fixture")]
    let core_harness = if core_mode {
        let (fixture_page, harness) = core_fixture_ui::build(installed_core_mode);
        stack.add_named(&page(&fixture_page), Some("core-fixture"));
        let nav = gtk::Button::with_label("隔离核心实测");
        nav.add_css_class("nav");
        nav.add_css_class("selected");
        let destination = stack.clone();
        nav.connect_clicked(move |_| destination.set_visible_child_name("core-fixture"));
        sidebar.insert_child_after(&nav, Some(&nav_settings));
        let selected = nav.clone();
        stack.connect_visible_child_name_notify(move |stack| {
            if stack.visible_child_name().as_deref() == Some("core-fixture") {
                selected.add_css_class("selected");
            } else { selected.remove_css_class("selected"); }
        });
        Some(harness)
    } else { None };
    root.append(&sidebar);
    root.append(&stack);
    stack.add_named(&page(&diagnostic_page), Some("diagnostics"));
    stack.add_named(&page(&configuration_page),Some("configuration"));
    {
        let stack=stack.clone();diagnostics.connect_configuration_navigation(move ||stack.set_visible_child_name("configuration"));
    }
    {
        let stack=stack.clone();diagnostics.connect_workspace_navigation(move |page|stack.set_visible_child_name(page));
    }

    let content = gtk::Box::new(gtk::Orientation::Vertical, 16);
    content.add_css_class("content");
    content.append(&label("连接", "page-title"));
    let intro = label("连接体验预览；实际外部连接尚未启用。", "muted");
    intro.set_hexpand(true);
    let intro_row=gtk::Box::new(gtk::Orientation::Horizontal,10);
    let configure=gtk::Button::with_label("打开本地配置 (Alt+6)");
    {let stack=stack.clone();configure.connect_clicked(move |_|stack.set_visible_child_name("configuration"));}
    intro_row.append(&intro);intro_row.append(&configure);content.append(&intro_row);
    content.append(&home_configuration);

    let hero = card(12);
    let status = label("未连接", "status-title");
    // GtkLabel's native LABEL role exposes its text. A status container
    // groups these real visible labels rather than overriding the label role.
    let status_group=gtk::Box::builder().orientation(gtk::Orientation::Vertical)
        .spacing(12).accessible_role(gtk::AccessibleRole::Status).build();
    status_group.append(&status);
    let description = label("仅演示界面，不创建网络连接。", "muted");
    status_group.append(&description);
    hero.append(&status_group);
    let art = gtk::DrawingArea::builder().accessible_role(gtk::AccessibleRole::Presentation).build();
    art.set_content_height(160);
    art.set_hexpand(true);
    let brand_motion=motion_ui::NativeMotion::new(smoke.as_deref().is_some_and(|s| s.starts_with("motion-")));
    strand(&art, state.clone(),brand_motion.clone());
    hero.append(&art);
    let picked = gtk::ComboBoxText::new();
    picked.append(Some("none"), "未选择演示项目");
    picked.append(Some("demo-a"), "本地演示 A");
    picked.append(Some("demo-b"), "本地演示 B");
    picked.set_active_id(Some("none"));
    picked.set_tooltip_text(Some("仅选择合成演示标识，不是实际订阅"));
    picked.update_property(&[gtk::accessible::Property::Label("选择演示项目"),gtk::accessible::Property::Description("仅合成演示标识，不是实际订阅")]);
    hero.append(&picked);
    let action = gtk::Box::new(gtk::Orientation::Horizontal, 8);
    action.set_homogeneous(true);
    let start = gtk::Button::with_label("模拟启动");
    start.add_css_class("primary");
    let stop = gtk::Button::with_label("模拟停止");
    action.append(&start);
    action.append(&stop);
    hero.append(&action);
    content.append(&hero);

    let checks = card(10);
    checks.append(&section_title("演示核验"));
    checks.append(&label("用明确标记的合成事件体验等待、成功和失败。", "muted"));
    let check = gtk::Button::with_label("模拟核验通过");
    let fail = gtk::Button::with_label("模拟核验失败");
    let controls = gtk::Box::new(gtk::Orientation::Horizontal, 8);
    controls.set_homogeneous(true);
    controls.append(&check);
    controls.append(&fail);
    checks.append(&controls);
    content.append(&checks);
    stack.add_named(&page(&content), Some("home"));

    let home = Home { status, description, start, stop, check, fail, strand: art, motion: brand_motion, picked };
    {
        let state = state.clone();
        let home = home.clone();
        let diagnostics = diagnostics.clone();
        home.picked.clone().connect_changed(move |combo| {
            let choice = selected_profile(combo.active_id());
            if state.borrow().desktop.presentation().selected != choice {
                diagnostics.record(DiagnosticEvent::SelectionChanged);
            }
            let effect = state.borrow_mut().desktop.request(Request::Select(choice));
            if let Effect::Stop(attempt) = effect {
                state.borrow_mut().desktop.observe(Event::RuntimeEnded(attempt));
                diagnostics.record(DiagnosticEvent::DemoStopped);
            }
            refresh(&state, &home);
        });
    }
    {
        let state = state.clone();
        let home = home.clone();
        let diagnostics = diagnostics.clone();
        home.start.clone().connect_clicked(move |_| {
            let effect = state.borrow_mut().desktop.request(Request::Begin);
            if let Effect::Begin(attempt) = effect {
                state.borrow_mut().desktop.observe(Event::RuntimeReady(attempt));
                diagnostics.record(DiagnosticEvent::DemoReady);
            }
            refresh(&state, &home);
        });
    }
    {
        let state = state.clone();
        let home = home.clone();
        let diagnostics = diagnostics.clone();
        home.stop.clone().connect_clicked(move |_| {
            let effect = state.borrow_mut().desktop.request(Request::Stop);
            if let Effect::Stop(attempt) = effect {
                state.borrow_mut().desktop.observe(Event::RuntimeEnded(attempt));
                diagnostics.record(DiagnosticEvent::DemoStopped);
            }
            refresh(&state, &home);
        });
    }
    for (button, success) in [(&home.check, true), (&home.fail, false)] {
        let state = state.clone();
        let home = home.clone();
        let diagnostics = diagnostics.clone();
        button.connect_clicked(move |_| {
            let effect = state.borrow_mut().desktop.request(Request::Check);
            if let Effect::Check(probe) = effect {
                state.borrow_mut().desktop.observe(Event::CheckFinished(probe, success));
                diagnostics.record(if success { DiagnosticEvent::DemoCheckPassed } else { DiagnosticEvent::DemoCheckFailed });
            }
            refresh(&state, &home);
        });
    }

    let profiles = gtk::Box::new(gtk::Orientation::Vertical, 16);
    profiles.add_css_class("content");
    profiles.append(&label("演示项目", "page-title"));
    profiles.append(&label("以下为合成标识，不含节点、地址、订阅或密钥。", "muted"));
    let library = card(12);
    let mut profile_choices = Vec::new();
    for (id, title, caption) in [("demo-a", "本地演示 A", "体验就绪、核验和停止"), ("demo-b", "本地演示 B", "体验更改选择和重新开始")] {
        let row = gtk::Box::new(gtk::Orientation::Horizontal, 12);
        let labels = gtk::Box::new(gtk::Orientation::Vertical, 4);
        labels.set_hexpand(true);
        labels.append(&section_title(title));
        labels.append(&label(caption, "muted"));
        row.append(&labels);
        let choose = gtk::Button::with_label(&format!("选择 {}", title));
        let stack = stack.clone();
        let picker = home.picked.clone();
        choose.connect_clicked(move |_| {
            picker.set_active_id(Some(id));
            stack.set_visible_child_name("home");
        });
        profile_choices.push(choose.clone());
        row.append(&choose);
        library.append(&row);
    }
    profiles.append(&library);
    stack.add_named(&page(&profiles), Some("profiles"));
    let catalog_path = catalog_directory;
    let (catalog, catalog_harness) = catalog_ui::build(catalog_path);
    stack.add_named(&page(&catalog), Some("catalog"));

    let settings = gtk::Box::new(gtk::Orientation::Vertical, 16);
    settings.add_css_class("content");
    settings.append(&label("设置", "page-title"));
    let appearance = card(12);
    appearance.append(&section_title("外观"));
    appearance.append(&label("设置保存在本机。一笔画仅在演示状态变化时转场。", "muted"));
    let theme = gtk::ComboBoxText::new();
    theme.update_property(&[gtk::accessible::Property::Label("外观主题")]);
    theme.append(Some("paper"), "素纸");
    theme.append(Some("dark"), "深色");
    theme.set_active_id(Some(if prefs.dark { "dark" } else { "paper" }));
    appearance.append(&theme);
    let motion = gtk::ToggleButton::with_label(if prefs.reduced_motion { "减弱动效偏好：开" } else { "减弱动效偏好：关" });
    motion.add_css_class("preference");
    motion.set_tooltip_text(Some("减弱品牌转场。系统关闭动画时也直接显示最终状态。"));
    motion.set_active(prefs.reduced_motion);
    appearance.append(&motion);
    let renderer_choice = gtk::ToggleButton::with_label(if prefs.low_resource_renderer { "低资源渲染（重启生效）：开" } else { "低资源渲染（重启生效）：关" });
    renderer_choice.add_css_class("preference");
    renderer_choice.set_active(prefs.low_resource_renderer);
    renderer_choice.set_tooltip_text(Some("仅选择本应用的 Cairo 渲染器；默认系统渲染更适合多数硬件加速环境"));
    appearance.append(&renderer_choice);
    let saved = label("仅保存非敏感外观设置", "muted");
    appearance.append(&saved);
    let repair_panel = gtk::Box::new(gtk::Orientation::Vertical, 8);
    repair_panel.append(&label("如果设置文件已损坏，可以保留原文件并保存当前外观。仅处理本应用的小型私有设置文件。", "muted"));
    let repair_begin = gtk::Button::with_label("修复不可读的设置");
    let repair_confirm = gtk::Button::with_label("确认：保留旧文件并修复");
    repair_confirm.set_visible(false);
    repair_panel.append(&repair_begin);
    repair_panel.append(&repair_confirm);
    repair_panel.set_visible(pref_health == PreferenceHealth::Invalid);
    appearance.append(&repair_panel);
    {
        let confirm = repair_confirm.clone();
        repair_begin.connect_clicked(move |button| {
            let show = !confirm.is_visible();
            confirm.set_visible(show);
            button.set_label(if show { "取消修复" } else { "修复不可读的设置" });
        });
    }
    {
        let s = state.clone();
        let msg = saved.clone();
        let diagnostics = diagnostics.clone();
        let panel = repair_panel.clone();
        let begin = repair_begin.clone();
        repair_confirm.connect_clicked(move |confirm| {
            if !confirm.is_visible() || !panel.is_visible() { return; }
            let prefs = s.borrow().preferences;
            let result = preferences_path().ok_or_else(|| io::Error::new(io::ErrorKind::NotFound, "configuration directory unavailable"))
                .and_then(|path| prefs.repair_corrupt(&path));
            confirm.set_visible(false);
            begin.set_label("修复不可读的设置");
            match result {
                Ok(()) => {
                    diagnostics.preference_recovered();
                    msg.set_text("已保留损坏的旧设置，并核实当前外观设置可读取。");
                    panel.set_visible(false);
                }
                Err(_) => {
                    let health = preferences_health();
                    diagnostics.preference_result(false, health);
                    panel.set_visible(health == PreferenceHealth::Invalid);
                    msg.set_text("修复未确认。正常文件、非私有文件、链接、过大文件或正在使用的文件不会被覆盖。");
                }
            }
        });
    }
    settings.append(&appearance);
    let (tray_card,tray) = tray_ui::Tray::build();
    settings.append(&tray_card);
    let about = card(8);
    about.append(&section_title("关于此原型"));
    about.append(&label("连接功能尚未接入，不会运行核心或改动系统代理。可在诊断页检查固定本机核心。", "muted"));
    settings.append(&about);
    stack.add_named(&page(&settings), Some("settings"));
    let appearance_controls=AppearanceControls::new(&theme,&motion,&renderer_choice);
    {
        let s=state.clone();let root=root.clone();let saved=saved.clone();let diagnostics=diagnostics.clone();
        let repair=repair_panel.clone();let controls=appearance_controls.clone();let home=home.clone();
        theme.connect_changed(move |combo|{
            if controls.syncing.get(){return;}
            let change=match combo.active_id().as_deref(){Some("dark")=>PreferenceChange::Theme(true),Some("paper")=>PreferenceChange::Theme(false),_=>return};
            save_preferences(change,&s,&root,&saved,&diagnostics,&repair,&controls,&home);
        });
    }
    {
        let s=state.clone();let root=root.clone();let saved=saved.clone();let diagnostics=diagnostics.clone();
        let repair=repair_panel.clone();let controls=appearance_controls.clone();let home=home.clone();
        motion.connect_toggled(move |control|{
            if controls.syncing.get(){return;}
            save_preferences(PreferenceChange::ReducedMotion(control.is_active()),&s,&root,&saved,&diagnostics,&repair,&controls,&home);
        });
    }
    {
        let s=state.clone();let root=root.clone();let saved=saved.clone();let diagnostics=diagnostics.clone();
        let repair=repair_panel.clone();let controls=appearance_controls.clone();let home=home.clone();
        renderer_choice.connect_toggled(move |control|{
            if controls.syncing.get(){return;}
            save_preferences(PreferenceChange::LowResourceRenderer(control.is_active()),&s,&root,&saved,&diagnostics,&repair,&controls,&home);
        });
    }

    refresh(&state, &home);
    stack.set_visible_child_name("home");
    let window = gtk::ApplicationWindow::builder()
        .application(app)
        .title("Weave Linux")
        .default_width(if matches!(smoke.as_deref(), Some("narrow" | "catalog-narrow" | "catalog-import" | "renderer-enable" | "diagnostics-narrow")) { 720 } else { 1120 })
        .default_height(if matches!(smoke.as_deref(), Some("narrow" | "catalog-narrow" | "catalog-import" | "renderer-enable" | "diagnostics-narrow")) { 600 } else { 760 })
        .child(&root)
        .build();
    window.present();
    diagnostics.set_native_environment(&window);
    #[cfg(feature = "isolated-core-fixture")]
    if let Some(harness) = core_harness {
        stack.set_visible_child_name("core-fixture");
        harness.attach(&window, app);
        harness.run_smoke();
        return;
    }

    let catalog_tray=tray.clone();
    catalog_harness.attach_close_guard(&window,move ||catalog_tray.cancel_pending_quit());
    let template_tray=tray.clone();
    diagnostics.attach_template_close_guard(&window,move ||template_tray.cancel_pending_quit());
    // Keep the destructive review shortcut local to diagnostics. Capture it
    // before focused GTK controls can consume Alt+D after a preview action.
    let delete_key=gtk::EventControllerKey::new();
    delete_key.set_propagation_phase(gtk::PropagationPhase::Capture);
    {
        let stack=stack.clone();let diagnostics=diagnostics.clone();
        delete_key.connect_key_pressed(move |_,key,_,state|{
            let alt=state.contains(gdk::ModifierType::ALT_MASK)
                && !state.intersects(gdk::ModifierType::CONTROL_MASK|gdk::ModifierType::SHIFT_MASK|gdk::ModifierType::SUPER_MASK);
            if alt && matches!(key,gdk::Key::d|gdk::Key::D) && stack.visible_child_name().as_deref()==Some("configuration") {
                if std::env::var("WEAVE_UI_SMOKE").ok().as_deref()==Some("config-preview"){eprintln!("WEAVE_TEMPLATE_DELETE_KEY_CAPTURED");}
                diagnostics.activate_template_delete();
                glib::Propagation::Stop
            }else{glib::Propagation::Proceed}
        });
    }
    window.add_controller(delete_key);
    let close=gio::SimpleAction::new("close-window",None);
    let weak=window.downgrade();
    close.connect_activate(move |_,_|{if let Some(window)=weak.upgrade(){window.close();}});
    app.add_action(&close);
    app.set_accels_for_action("app.close-window", &["<Alt>F4"]);
    let catalog_close=catalog_harness.clone();let template_close=diagnostics.clone();
    tray.attach(&window,app,move ||catalog_close.has_deferred_close()||template_close.has_deferred_template_close());
    if smoke.as_deref()==Some("tray-policy-pending-quit"){
        let application=app.clone();
        glib::MainContext::default().spawn_local(async move{
            let start=std::time::Instant::now();
            while !tray.policy_host_ready(){
                assert!(start.elapsed()<std::time::Duration::from_secs(10));
                glib::timeout_future(std::time::Duration::from_millis(50)).await;
            }
            // Host observation is asynchronous. The existing synchronous
            // native smoke helper iterates the main context while waiting for
            // a writer; run it in a separate GLib source, not inside a
            // TaskSource future (which cannot re-enter the futures executor).
            glib::timeout_add_local_once(std::time::Duration::from_millis(0),move ||{
                assert!(window.is_visible());
                nav_catalog.emit_clicked();
                let quit=application.lookup_action("prototype-quit").expect("explicit quit action");
                catalog_harness.verify_pending_close_with(&window,||quit.activate(None),||{
                    assert!(!tray.quit_pending());
                    eprintln!("WEAVE_TRAY_PENDING_QUIT_REFUSAL_CLEARED");
                });
            });
        });
        return;
    }
    if matches!(smoke.as_deref(),Some("tray-host"|"tray-no-host")) {
        nav_settings.emit_clicked();
        tray.smoke(smoke.as_deref()==Some("tray-host"));
        return;
    }
    if let Some(mode)=smoke.as_deref().filter(|s| s.starts_with("motion-")) {
        nav_home.emit_clicked();
        let settings=gtk::Settings::default().expect("GTK test settings");
        settings.set_gtk_enable_animations(mode!="motion-system-reduced");
        motion.set_active(mode=="motion-app-reduced");
        assert_eq!(settings.is_gtk_enable_animations(),mode!="motion-system-reduced");
        let h=home.clone();
        let mode=mode.to_owned();
        glib::MainContext::default().spawn_local(async move {
            // Give the actual mapped drawing area an initial frame.
            glib::timeout_future(std::time::Duration::from_millis(150)).await;
            h.picked.set_active_id(Some("demo-a"));
            h.start.emit_clicked();
            if mode=="motion-normal" {
                h.motion.reset_observations();
                h.check.emit_clicked();
                let begin=std::time::Instant::now();
                loop {
                    let last=h.motion.observations().last;
                    if last>0.25 && last<0.9 {break;}
                    assert!(begin.elapsed()<std::time::Duration::from_secs(3),"actual intermediate frame not drawn");
                    glib::timeout_future(std::time::Duration::from_millis(20)).await;
                }
                h.motion.reset_observations();
                h.stop.emit_clicked();
                let collapse=wait_motion_frame(&h.motion,0.0).await;
                assert!(collapse.intermediate>0 && collapse.ticks>0);
                h.start.emit_clicked();
                h.motion.reset_observations();
                h.check.emit_clicked();
                let open=wait_motion_frame(&h.motion,1.0).await;
                assert!(open.intermediate>0 && open.ticks>0);
                glib::timeout_future(std::time::Duration::from_millis(350)).await;
                assert_eq!(h.motion.observations().ticks,open.ticks);
                assert!(!h.motion.active());
                eprintln!("WEAVE_NATIVE_MOTION_OK mode=normal open_draws={} open_intermediate={} collapse_intermediate={} ticks={} callback-removed",open.draws,open.intermediate,collapse.intermediate,open.ticks);
            } else {
                h.motion.reset_observations();
                h.check.emit_clicked();
                let open=wait_motion_frame(&h.motion,1.0).await;
                assert_eq!(open.intermediate,0);
                assert_eq!(open.ticks,0);
                h.motion.reset_observations();
                h.stop.emit_clicked();
                let close=wait_motion_frame(&h.motion,0.0).await;
                assert_eq!(close.intermediate,0);
                assert_eq!(close.ticks,0);
                h.start.emit_clicked();
                h.check.emit_clicked();
                wait_motion_frame(&h.motion,1.0).await;
                assert!(!h.motion.active());
                eprintln!("WEAVE_NATIVE_MOTION_OK mode={} intermediate=0 ticks=0 final-state-drawn",mode);
            }
        });
        return;
    }
    // Explicit CI-only native widget signal/observation journey.
    // No hidden runtime or real network activity is available.
    if let Some(target) = smoke {
        glib::timeout_add_local_once(std::time::Duration::from_millis(600), move || {
            assert!(window.is_visible());
            let actual_renderer = window.renderer().map(|r| r.type_().name().to_owned()).unwrap_or_default();
            eprintln!("WEAVE_GSK_RENDERER {actual_renderer}");
            if target=="workspace-health"{
                nav_diagnostics.emit_clicked();
                diagnostics.verify_workspace_navigation(||stack.visible_child_name().expect("visible page").to_string(),||nav_diagnostics.emit_clicked());
                eprintln!("WEAVE_UI_SMOKE_OK page=diagnostics width={} height={}",window.width(),window.height());
                return;
            }
            if target=="template-remembered"{
                nav_home.emit_clicked();
                assert_eq!(stack.visible_child_name().as_deref(),Some("home"));
                eprintln!("WEAVE_UI_SMOKE_OK page=home width={} height={}",window.width(),window.height());
                return;
            }
            if target=="template-close-refusal"{
                nav_configuration.emit_clicked();
                let application=window.application().expect("ordinary application");
                let quit=application.lookup_action("prototype-quit").expect("explicit quit action");
                diagnostics.verify_deferred_remember_close(&window,||quit.activate(None),||tray.quit_pending());
                return;
            }
            if target == "config-preview" {
                nav_configuration.emit_clicked();
                assert_eq!(stack.visible_child_name().as_deref(), Some("configuration"));
                diagnostics.verify_preview_adverse();
                eprintln!("WEAVE_UI_SMOKE_OK page=configuration width={} height={}",window.width(),window.height());
                return;
            }
            if target.starts_with("core-custody-") {
                let expected=match target.as_str() {
                    "core-custody-missing"=>core_custody::State::Missing,
                    "core-custody-verified"=>core_custody::State::Verified,
                    "core-custody-unsafe"=>core_custody::State::UnsafeCustody,
                    "core-custody-wrong-digest"=>core_custody::State::WrongDigest,
                    "core-custody-wrong-architecture"=>core_custody::State::WrongArchitecture,
                    _=>panic!("unknown fixed custody smoke case"),
                };
                nav_diagnostics.emit_clicked();
                diagnostics.verify_custody(expected,||nav_configuration.emit_clicked(),||nav_home.emit_clicked(),||nav_diagnostics.emit_clicked());
                return;
            }
            if target == "diagnostics-invalid" || target == "diagnostics-repair" {
                diagnostics.set_native_environment(&window);
                assert_eq!(pref_health, PreferenceHealth::Invalid);
                let path = preferences_path().expect("isolated preferences");
                let before = fs::read(&path).expect("synthetic corrupt file");
                assert_eq!(before, b"broken synthetic preferences");
                theme.set_active_id(Some("dark"));
                let after = fs::read(&path).expect("preserved synthetic corrupt file");
                assert_eq!(before, after);
                nav_diagnostics.emit_clicked();
                let report = diagnostics.report();
                assert!(report.contains("本地设置不可读取；保留原文件"));
                assert!(report.contains("设置保存未确认"));
                assert!(report.contains("不可读取；未自动覆盖"));
                eprintln!("WEAVE_DIAGNOSTIC_INVALID_PREFERENCES_OK preserved-bytes save-failure-visible");
                if target == "diagnostics-repair" {
                    nav_settings.emit_clicked();
                    assert!(repair_panel.is_visible() && !repair_confirm.is_visible());
                    repair_begin.emit_clicked();
                    assert!(repair_confirm.is_visible());
                    repair_begin.emit_clicked();
                    assert!(!repair_confirm.is_visible());
                    assert_eq!(fs::read(&path).unwrap(), before);
                    repair_begin.emit_clicked();
                    repair_confirm.emit_clicked();
                    assert!(!repair_panel.is_visible());
                    assert_eq!(Preferences::read(&path), state.borrow().preferences);
                    let archives: Vec<_> = fs::read_dir(path.parent().unwrap()).unwrap().filter_map(Result::ok)
                        .filter(|e| e.file_name().to_string_lossy().starts_with("preferences.corrupt-")).collect();
                    assert_eq!(archives.len(), 1);
                    assert_eq!(fs::read(archives[0].path()).unwrap(), before);
                    private_regular(&fs::symlink_metadata(archives[0].path()).unwrap()).unwrap();
                    nav_diagnostics.emit_clicked();
                    let recovered = diagnostics.report();
                    assert!(recovered.contains("已保留损坏旧设置并修复"));
                    assert!(recovered.contains("本地设置：可读取"));
                    eprintln!("WEAVE_DIAGNOSTIC_PREFERENCES_REPAIR_OK cancel-no-change confirmed-private-archive exact-reopen");
                }
                eprintln!("WEAVE_UI_SMOKE_OK page=diagnostics width={} height={}", window.width(), window.height());
                return;
            }
            nav_catalog.emit_clicked();
            assert_eq!(stack.visible_child_name().as_deref(), Some("catalog"));
            if target == "catalog-pending-close" {
                catalog_harness.verify_pending_close(&window);
                return;
            }
            if matches!(target.as_str(),"catalog-history-close"|"catalog-recovery-close"){
                let application=window.application().expect("ordinary application");
                let quit=application.lookup_action("prototype-quit").expect("explicit quit action");
                catalog_harness.verify_restore_pending_close(&window,target=="catalog-recovery-close",
                    ||quit.activate(None),||tray.quit_pending());
                return;
            }
            catalog_harness.verify(if target == "diagnostics-wayland" { "wide" } else { &target });
            nav_home.emit_clicked();
            assert!(!home.start.is_sensitive());
            nav_profiles.emit_clicked();
            assert_eq!(stack.visible_child_name().as_deref(), Some("profiles"));
            profile_choices[0].emit_clicked();
            assert_eq!(stack.visible_child_name().as_deref(), Some("home"));
            assert!(home.start.is_sensitive());
            home.start.emit_clicked();
            assert_eq!(state.borrow().desktop.presentation().phase, Phase::ReadyUnverified);
            home.fail.emit_clicked();
            assert!(state.borrow().desktop.presentation().failure.is_some());
            home.check.emit_clicked();
            assert_eq!(state.borrow().desktop.presentation().phase, Phase::Verified);
            assert!(state.borrow().desktop.presentation().failure.is_none());
            home.picked.set_active_id(Some("demo-b"));
            assert_eq!(state.borrow().desktop.presentation().phase, Phase::Idle);
            home.start.emit_clicked();
            home.stop.emit_clicked();
            assert_eq!(state.borrow().desktop.presentation().phase, Phase::Idle);
            nav_settings.emit_clicked();
            assert_eq!(stack.visible_child_name().as_deref(), Some("settings"));
            let path = preferences_path().expect("isolated preferences");
            if target=="diagnostics" {
                // Actual isolated native widgets must synchronize a different
                // valid persisted choice without introducing a second write.
                Preferences::save_change(&path,PreferenceChange::ReducedMotion(true)).unwrap();
                Preferences::save_change(&path,PreferenceChange::LowResourceRenderer(true)).unwrap();
                assert!(!motion.is_active() && !renderer_choice.is_active());
                theme.set_active_id(Some("dark"));
                let effective=Preferences::read_checked(&path).unwrap().unwrap();
                assert_eq!(effective,Preferences{dark:true,reduced_motion:true,low_resource_renderer:true});
                assert_eq!(state.borrow().preferences,effective);
                assert!(motion.is_active()&&renderer_choice.is_active()&&root.has_css_class("dark"));
                assert_eq!(motion.label().as_deref(),Some("减弱动效偏好：开"));
                assert_eq!(renderer_choice.label().as_deref(),Some("低资源渲染（重启生效）：开"));
                assert!(saved.text().contains("其他设置已同步为最新保存值"));
                assert_eq!(diagnostics.report().matches("外观设置保存成功").count(),1);
                eprintln!("WEAVE_PREFERENCE_FIELD_INTENT_OK native-controls exact durable merge no reentrant write");
                // Restore the ordinary existing diagnostic fixture expectation.
                renderer_choice.set_active(false);
            }
            theme.set_active_id(Some("dark"));
            motion.set_active(true);
            assert!(root.has_css_class("dark"));
            let stored = Preferences::read(&path);
            assert!(stored.dark && stored.reduced_motion);
            assert_eq!(stored.low_resource_renderer, target == "renderer-active");
            diagnostics.set_native_environment(&window);
            if target == "diagnostics" || target == "diagnostics-narrow" || target == "diagnostics-clipboard" || target == "diagnostics-wayland" {
                theme.set_active_id(Some("paper"));
                theme.set_active_id(Some("dark"));
                nav_diagnostics.emit_clicked();
                assert_eq!(stack.visible_child_name().as_deref(), Some("diagnostics"));
                diagnostics.validate_before_clear(if target == "diagnostics-wayland" { DisplayKind::Wayland } else { DisplayKind::X11 });
                if target == "diagnostics-clipboard" { diagnostics.verify_clipboard_and_clear(); }
            } else if target == "renderer-enable" {
                renderer_choice.set_active(true);
                assert!(Preferences::read(&path).low_resource_renderer);
                eprintln!("WEAVE_RENDERER_PREFERENCE_SAVED");
            } else if target == "catalog" || target == "catalog-narrow" || target == "catalog-import" {
                nav_catalog.emit_clicked();
            } else if target == "paper" {
                theme.set_active_id(Some("paper"));
                assert!(!root.has_css_class("dark"));
                let stored = Preferences::read(&path);
                assert!(!stored.dark && stored.reduced_motion && !stored.low_resource_renderer);
                nav_profiles.emit_clicked();
            } else if target != "narrow" {
                nav_home.emit_clicked();
                home.start.emit_clicked();
                home.check.emit_clicked();
                assert_eq!(state.borrow().desktop.presentation().phase, Phase::Verified);
            }
            if target == "renderer-active" {
                assert!(actual_renderer.contains("Cairo"));
                eprintln!("WEAVE_RENDERER_PREFERENCE_ACTIVE actual={actual_renderer}");
            }
            eprintln!("WEAVE_UI_SMOKE_OK page={} width={} height={}", stack.visible_child_name().unwrap_or_default(), window.width(), window.height());
        });
    }
}

async fn wait_motion_frame(motion:&motion_ui::NativeMotion,target:f64)->motion_ui::FrameStats{
    let start=std::time::Instant::now();
    loop {
        let stats=motion.observations();
        if !motion.active() && (stats.last-target).abs()<1e-9 {
            assert!(stats.draws>0);
            return stats;
        }
        assert!(start.elapsed()<std::time::Duration::from_secs(4),"native final frame not drawn");
        glib::timeout_future(std::time::Duration::from_millis(20)).await;
    }
}
fn main() -> glib::ExitCode {
    let smoke=std::env::var("WEAVE_UI_SMOKE").ok();
    let extracted=std::env::var_os("WEAVE_UI_CORE_FIXTURE").is_some()||smoke.as_deref()==Some("core-ui");
    let installed=std::env::var_os("WEAVE_UI_INSTALLED_FIXTURE").is_some()||smoke.as_deref()==Some("core-ui-installed");
    let extracted_ok=cfg!(feature="isolated-core-fixture")&&std::env::var_os("WEAVE_UI_CORE_FIXTURE").is_some()
        &&smoke.as_deref()==Some("core-ui")&&smoke_root_valid();
    let installed_ok=cfg!(feature="isolated-installed-core-fixture")
        &&std::env::var("WEAVE_UI_INSTALLED_FIXTURE").ok().as_deref()==Some("1")
        &&smoke.as_deref()==Some("core-ui-installed")&&smoke_root_valid();
    if (extracted&&installed)||(extracted&&!extracted_ok)||(installed&&!installed_ok){
        eprintln!("Isolated core UI acceptance requires exactly one compiled test mode and private fixture root.");
        return glib::ExitCode::FAILURE;
    }
    if std::env::var_os("WEAVE_UI_SMOKE").is_some() && !smoke_root_valid() {
        eprintln!("Smoke mode requires the dedicated synthetic test directory.");
        return glib::ExitCode::FAILURE;
    }
    // This per-user preference affects only this process, before GTK starts.
    // Explicit external GSK_RENDERER values always take precedence.
    if preferences_path().as_deref().map(Preferences::read).unwrap_or_default().low_resource_renderer
        && std::env::var_os("GSK_RENDERER").is_none()
    {
        std::env::set_var("GSK_RENDERER", "cairo");
    }
    let builder=gtk::Application::builder().application_id("io.weave.client.linux.prototype");
    // Normal desktop activation is unique within the existing user session.
    // Explicit guarded smoke runs remain separate so tests never activate a
    // regular application or mutate its data.
    let app=if std::env::var_os("WEAVE_UI_SMOKE").is_some() {
        builder.flags(gio::ApplicationFlags::NON_UNIQUE).build()
    } else {builder.build()};
    app.connect_activate(|app| {
        if let Some(window)=app.windows().into_iter().next() {
            if let Some(show)=app.lookup_action("tray-show") { show.activate(None); }
            else { window.present(); }
            return;
        }
        build(app);
    });
    app.run()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;
    #[test]
    fn preferences_round_trip_and_replace() {
        let dir = std::env::temp_dir().join(format!("weave-linux-pref-test-{}-{}", std::process::id(), std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos()));
        fs::create_dir(&dir).unwrap();
        let path = dir.join("preferences");
        assert_eq!(Preferences::read(&path), Preferences::default());
        let first = Preferences { dark: true, reduced_motion: false, low_resource_renderer: false };
        first.save(&path).unwrap();
        assert_eq!(Preferences::read(&path), first);
        let second = Preferences { dark: false, reduced_motion: true, low_resource_renderer: true };
        second.save(&path).unwrap();
        assert_eq!(Preferences::read(&path), second);
        assert_eq!(fs::metadata(&path).unwrap().permissions().mode() & 0o777, 0o600);
        fs::write(&path, vec![b'a'; 2048]).unwrap();
        assert_eq!(Preferences::read(&path), Preferences::default());
        assert!(first.save(&path).is_err());
        assert_eq!(fs::metadata(&path).unwrap().len(), 2048);
        fs::remove_file(&path).unwrap();
        let target = dir.join("protected");
        fs::write(&target, b"synthetic protected fixture").unwrap();
        std::os::unix::fs::symlink(&target, &path).unwrap();
        assert!(first.save(&path).is_err());
        assert_eq!(fs::read(&target).unwrap(), b"synthetic protected fixture");
        fs::remove_file(path).unwrap();
        fs::remove_file(target).unwrap();
        fs::remove_file(dir.join(".preferences-write.lock")).unwrap();
        fs::remove_dir(dir).unwrap();
    }
    struct PreferenceFixture(PathBuf);
    impl PreferenceFixture {
        fn new()->Self{
            let dir=std::env::temp_dir().join(format!("weave-pref-intent-test-{}-{}",std::process::id(),Preferences::unique().unwrap()));
            fs::create_dir(&dir).unwrap();Self(dir)
        }
        fn path(&self)->PathBuf{self.0.join("preferences")}
    }
    impl Drop for PreferenceFixture{fn drop(&mut self){let _=fs::remove_dir_all(&self.0);}}

    #[test]
    fn only_explicit_theme_change_retains_independently_saved_motion_and_renderer() {
        let f=PreferenceFixture::new();let path=f.path();
        Preferences::default().save(&path).unwrap();
        let mut stale=Preferences::read(&path);
        let other=Preferences::save_change(&path,PreferenceChange::ReducedMotion(true)).unwrap();
        assert!(other.reduced_motion&&!other.dark&&!other.low_resource_renderer);
        let other=Preferences::save_change(&path,PreferenceChange::LowResourceRenderer(true)).unwrap();
        assert!(other.reduced_motion&&other.low_resource_renderer);
        PreferenceChange::Theme(true).apply(&mut stale);
        assert!(!stale.reduced_motion&&!stale.low_resource_renderer); // actual old cached state
        let actual=Preferences::save_change(&path,PreferenceChange::Theme(true)).unwrap();
        assert_eq!(actual,Preferences{dark:true,..other});
        assert_eq!(Preferences::read_checked(&path).unwrap(),Some(actual));
        let changed=Preferences::save_change(&path,PreferenceChange::ReducedMotion(false)).unwrap();
        assert_eq!(changed,Preferences{dark:true,reduced_motion:false,low_resource_renderer:true});
        let changed=Preferences::save_change(&path,PreferenceChange::LowResourceRenderer(false)).unwrap();
        assert_eq!(changed,Preferences{dark:true,reduced_motion:false,low_resource_renderer:false});
        eprintln!("ACTUAL_THEME_INTENT_ONLY true MOTION_AND_RENDERER_PRESERVED true ALL_THREE_INTENTS true");
    }

    #[test]
    fn same_value_preserves_legacy_bytes_and_existing_inode_but_fresh_first_choice_persists(){
        use std::os::unix::fs::{MetadataExt,PermissionsExt};
        let f=PreferenceFixture::new();let path=f.path();
        let initial=Preferences::save_change(&path,PreferenceChange::ReducedMotion(true)).unwrap();
        assert_eq!(initial,Preferences{dark:false,reduced_motion:true,low_resource_renderer:false});
        assert_eq!(fs::metadata(&path).unwrap().permissions().mode()&0o777,0o600);
        let legacy=b"reduced_motion=true\ndark=false\n";
        fs::write(&path,legacy).unwrap();let ino=fs::metadata(&path).unwrap().ino();
        let same=Preferences::save_change(&path,PreferenceChange::ReducedMotion(true)).unwrap();
        assert_eq!(same,initial);
        assert_eq!(fs::read(&path).unwrap(),legacy);
        assert_eq!(fs::metadata(&path).unwrap().ino(),ino);
        let changed=Preferences::save_change(&path,PreferenceChange::LowResourceRenderer(true)).unwrap();
        assert_eq!(changed,Preferences{low_resource_renderer:true,..initial});
        assert_eq!(Preferences::read_checked(&path).unwrap(),Some(changed));
    }

    #[test]
    fn busy_or_corrupt_choice_does_not_become_implicit_later_write(){
        let f=PreferenceFixture::new();let path=f.path();
        let initial=Preferences::save_change(&path,PreferenceChange::ReducedMotion(true)).unwrap();
        let bytes=fs::read(&path).unwrap();
        let lock=Preferences::acquire_lock(path.parent().unwrap()).unwrap();
        let mut temporary=initial;PreferenceChange::Theme(true).apply(&mut temporary);
        assert!(temporary.dark);
        assert_eq!(Preferences::save_change(&path,PreferenceChange::Theme(true)).unwrap_err().kind(),io::ErrorKind::WouldBlock);
        assert_eq!(fs::read(&path).unwrap(),bytes);drop(lock);
        let result=Preferences::save_change(&path,PreferenceChange::LowResourceRenderer(true)).unwrap();
        assert_eq!(result,Preferences{dark:false,reduced_motion:true,low_resource_renderer:true});
        fs::write(&path,b"not recognized preferences").unwrap();
        assert!(Preferences::save_change(&path,PreferenceChange::Theme(true)).is_err());
        assert_eq!(fs::read(&path).unwrap(),b"not recognized preferences");
        assert!(!fs::read_dir(&f.0).unwrap().any(|e|e.unwrap().file_name().to_string_lossy().contains("preferences.corrupt")));
    }

    #[test]
    fn explicit_preference_repair_preserves_private_corruption_and_refuses_unsafe_inputs() {
        let dir = std::env::temp_dir().join(format!("weave-pref-repair-{}-{}", std::process::id(), Preferences::unique().unwrap()));
        fs::create_dir(&dir).unwrap();
        let path = dir.join("preferences");
        let prefs = Preferences { dark: true, reduced_motion: true, low_resource_renderer: false };
        prefs.save(&path).unwrap();
        assert!(prefs.repair_corrupt(&path).is_err());
        let damaged = b"broken synthetic\xff";
        fs::write(&path, damaged).unwrap();
        let lock = Preferences::acquire_lock(&dir).unwrap();
        assert!(prefs.repair_corrupt(&path).is_err());
        assert_eq!(fs::read(&path).unwrap().as_slice(), damaged);
        drop(lock);
        prefs.repair_corrupt(&path).unwrap();
        assert_eq!(Preferences::read_checked(&path).unwrap(), Some(prefs));
        let archives: Vec<_> = fs::read_dir(&dir).unwrap().filter_map(Result::ok)
            .filter(|e| e.file_name().to_string_lossy().starts_with("preferences.corrupt-")).collect();
        assert_eq!(archives.len(), 1);
        assert_eq!(fs::read(archives[0].path()).unwrap().as_slice(), damaged);
        private_regular(&fs::symlink_metadata(archives[0].path()).unwrap()).unwrap();
        fs::write(&path, vec![b'x'; 1025]).unwrap();
        assert!(prefs.repair_corrupt(&path).is_err());
        assert_eq!(fs::metadata(&path).unwrap().len(), 1025);
        fs::remove_file(&path).unwrap();
        let protected = dir.join("protected");
        fs::write(&protected, b"synthetic protected").unwrap();
        std::os::unix::fs::symlink(&protected, &path).unwrap();
        assert!(prefs.repair_corrupt(&path).is_err());
        assert_eq!(fs::read(&protected).unwrap(), b"synthetic protected");
        fs::remove_dir_all(dir).unwrap();
    }
}

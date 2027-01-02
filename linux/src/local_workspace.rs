//! Local-only display-label catalog. This is not a subscription parser or a
//! credential vault. No URI, endpoint or authentication fields are supported.
//! Names are handled as local data and are never written to logs.
use std::{
    collections::HashSet,
    fs::{self, File, OpenOptions},
    io::{Read, Write},
    os::unix::fs::{DirBuilderExt, MetadataExt, OpenOptionsExt},
    path::{Path, PathBuf},
    sync::atomic::{AtomicU64, Ordering},
};

const CATALOG_MAGIC: &str = "WEAVE_LOCAL_CATALOG_V1";
pub const IMPORT_MAGIC: &str = "WEAVE_LOCAL_LABELS_V1";
const MAX_BYTES: usize = 64 * 1024;
pub const MAX_ENTRIES: usize = 64;
const FIRST_ID: u32 = 1000;
static TEMP_NO: AtomicU64 = AtomicU64::new(0);

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LocalError {
    Io, UnsafePath, Busy, Conflict, Format, TooLarge, Duplicate, Capacity,
    InvalidName, IdExhausted, MissingEntry, NoBackup, NotCorrupt, MissingCurrent, NoPreviousChange, AlreadyExists, ExportUnconfirmed,
}

impl LocalError {
    /// Fixed descriptions; no path, label or underlying user data is included.
    pub fn message(self) -> &'static str {
        match self {
            Self::Io => "无法访问本地资料",
            Self::UnsafePath => "本地文件权限或类型不安全",
            Self::Busy => "资料正在由另一个窗口修改",
            Self::Conflict => "资料已变化，请刷新后重试",
            Self::Format => "资料格式无效",
            Self::TooLarge => "资料超过允许大小",
            Self::Duplicate => "存在重复名称或编号",
            Self::Capacity => "资料数量已达上限",
            Self::InvalidName => "名称仅允许文字、数字和常见分隔符",
            Self::IdExhausted => "资料编号已达上限",
            Self::MissingEntry => "找不到该资料",
            Self::NoBackup => "没有可验证的备份",
            Self::NotCorrupt => "当前资料未损坏，不需恢复",
            Self::MissingCurrent => "当前资料缺失，发现上一份完好备份；请明确恢复",
            Self::NoPreviousChange => "上一份资料与当前一致，无需恢复",
            Self::AlreadyExists => "目标文件已存在，未覆盖任何内容",
            Self::ExportUnconfirmed => "导出文件可能已创建，但完成状态未确认；未覆盖原有文件",
        }
    }
}

type Result<T> = std::result::Result<T, LocalError>;

/// Distinguish a changed/unreadable catalog from a rejected output path.
/// Only the former invalidates a UI's cached catalog snapshot.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum LabelExportError {
    Snapshot(LocalError),
    Destination(LocalError),
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TemplateExportError{
    Snapshot(LocalError),
    Destination(LocalError),
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    id: u32,
    name: String,
}
impl Entry {
    pub fn id(&self) -> u32 { self.id }
    pub fn name(&self) -> &str { &self.name }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Catalog {
    next_id: u32,
    entries: Vec<Entry>,
}
impl Default for Catalog {
    fn default() -> Self {
        Self { next_id: FIRST_ID, entries: Vec::new() }
    }
}
fn checked_name(value: &str) -> Result<&str> {
    let value = value.trim();
    if value.is_empty() || value.len() > 192 || value.chars().count() > 48
        || value.chars().any(|c| !(c.is_alphanumeric() || matches!(c, ' ' | '-' | '_' | '·' | '(' | ')' | '（' | '）')))
    {
        return Err(LocalError::InvalidName);
    }
    Ok(value)
}
fn key(s: &str) -> String { s.to_lowercase() }
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ImportDisposition { Add, AlreadyPresent, RepeatedInput }
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ImportRow { pub name: String, pub disposition: ImportDisposition }
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ImportReview { pub candidate: Catalog, pub rows: Vec<ImportRow> }
impl ImportReview {
    pub fn added(&self) -> usize {
        self.rows.iter().filter(|r| r.disposition == ImportDisposition::Add).count()
    }
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct ImportError { pub line: Option<usize>, pub reason: LocalError }

impl Catalog {
    pub fn entries(&self) -> &[Entry] { &self.entries }

    /// Session-only projection; no stored order, identity or export is changed.
    /// Treat whitespace as an empty query and compare using the same Unicode
    /// lowercase semantics as duplicate detection (not full Unicode case folding).
    pub fn matching_ids(&self, query: &str) -> Vec<u32> {
        let query = key(query.trim());
        self.entries.iter().filter(|entry| query.is_empty() || key(&entry.name).contains(&query))
            .map(|entry| entry.id).collect()
    }

    pub fn add(&mut self, name: &str) -> Result<u32> {
        let name = checked_name(name)?;
        if self.entries.len() >= MAX_ENTRIES { return Err(LocalError::Capacity); }
        if self.entries.iter().any(|e| key(&e.name) == key(name)) {
            return Err(LocalError::Duplicate);
        }
        let id = self.next_id;
        let next = id.checked_add(1).ok_or(LocalError::IdExhausted)?;
        self.entries.push(Entry { id, name: name.to_owned() });
        self.next_id = next;
        Ok(id)
    }
    pub fn rename(&mut self, id: u32, name: &str) -> Result<()> {
        let name = checked_name(name)?;
        if self.entries.iter().any(|e| e.id != id && key(&e.name) == key(name)) {
            return Err(LocalError::Duplicate);
        }
        let entry = self.entries.iter_mut().find(|e| e.id == id).ok_or(LocalError::MissingEntry)?;
        entry.name = name.to_owned();
        Ok(())
    }
    pub fn remove(&mut self, id: u32) -> Result<()> {
        let index = self.entries.iter().position(|e| e.id == id).ok_or(LocalError::MissingEntry)?;
        self.entries.remove(index);
        Ok(())
    }
    pub fn import_preview(&self, text: &str) -> Result<Self> {
        if text.len() > MAX_BYTES { return Err(LocalError::TooLarge); }
        let mut lines = text.lines();
        if lines.next() != Some(IMPORT_MAGIC) { return Err(LocalError::Format); }
        let mut candidate = self.clone();
        let mut added = 0;
        for line in lines {
            candidate.add(line)?;
            added += 1;
        }
        if added == 0 { return Err(LocalError::Format); }
        Ok(candidate)
    }
    /// Reviewed, non-destructive merge of the same label-only format. Supports
    /// the UTF-8 BOM emitted by some Windows editors and either LF or CRLF.
    /// Every original line is accounted for; no invalid input is partly saved.
    pub fn review_import(&self, input: &str) -> std::result::Result<ImportReview, ImportError> {
        let err = |line, reason| ImportError { line, reason };
        if input.len() > MAX_BYTES { return Err(err(None, LocalError::TooLarge)); }
        let input = input.strip_prefix('\u{feff}').unwrap_or(input);
        let mut lines = input.lines();
        if lines.next() != Some(IMPORT_MAGIC) { return Err(err(Some(1), LocalError::Format)); }
        let existing: HashSet<_> = self.entries.iter().map(|e| key(&e.name)).collect();
        let mut seen = HashSet::new();
        let mut candidate = self.clone();
        let mut rows = Vec::new();
        for (index, line) in lines.enumerate() {
            let number = index + 2;
            if rows.len() >= MAX_ENTRIES { return Err(err(Some(number), LocalError::Capacity)); }
            let name = checked_name(line).map_err(|e| err(Some(number), e))?;
            let name_key = key(name);
            let disposition = if !seen.insert(name_key.clone()) {
                ImportDisposition::RepeatedInput
            } else if existing.contains(&name_key) {
                ImportDisposition::AlreadyPresent
            } else {
                candidate.add(name).map_err(|e| err(Some(number), e))?;
                ImportDisposition::Add
            };
            rows.push(ImportRow { name: name.to_owned(), disposition });
        }
        Ok(ImportReview { candidate, rows })
    }
    pub fn export_labels(&self) -> String {
        let mut result = format!("{IMPORT_MAGIC}\n");
        for entry in &self.entries {
            result.push_str(&entry.name);
            result.push('\n');
        }
        result
    }
    fn serialize(&self) -> Vec<u8> {
        let mut result = format!("{CATALOG_MAGIC}\n{}\n", self.next_id);
        for entry in &self.entries {
            result.push_str(&format!("{}\t{}\n", entry.id, entry.name));
        }
        result.into_bytes()
    }
    fn parse(raw: &[u8]) -> Result<Self> {
        if raw.len() > MAX_BYTES { return Err(LocalError::TooLarge); }
        let text = std::str::from_utf8(raw).map_err(|_| LocalError::Format)?;
        let mut lines = text.lines();
        if lines.next() != Some(CATALOG_MAGIC) { return Err(LocalError::Format); }
        let next_id = lines.next().ok_or(LocalError::Format)?.parse::<u32>().map_err(|_| LocalError::Format)?;
        if next_id < FIRST_ID { return Err(LocalError::Format); }
        let mut entries = Vec::new();
        let mut ids = HashSet::new();
        let mut names = HashSet::new();
        for line in lines {
            if entries.len() >= MAX_ENTRIES { return Err(LocalError::Capacity); }
            let (id, raw_name) = line.split_once('\t').ok_or(LocalError::Format)?;
            let id = id.parse::<u32>().map_err(|_| LocalError::Format)?;
            let name = checked_name(raw_name)?;
            if name != raw_name || id < FIRST_ID || id >= next_id { return Err(LocalError::Format); }
            if !ids.insert(id) || !names.insert(key(name)) { return Err(LocalError::Duplicate); }
            entries.push(Entry { id, name: name.to_owned() });
        }
        let catalog = Self { next_id, entries };
        // Canonical encoding only. Avoid accepting a silent normalization of
        // unfamiliar or ambiguous file syntax.
        if catalog.serialize() != raw { return Err(LocalError::Format); }
        Ok(catalog)
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Snapshot {
    catalog: Catalog,
    bytes: Option<Vec<u8>>,
}
impl Snapshot {
    pub fn catalog(&self) -> &Catalog { &self.catalog }
    fn from_bytes(bytes: Option<Vec<u8>>) -> Result<Self> {
        let catalog = bytes.as_deref().map(Catalog::parse).transpose()?.unwrap_or_default();
        Ok(Self { catalog, bytes })
    }
}

/// An explicitly reviewed, bounded local previous-state transition. These
/// names are exclusively user-visible local labels, never diagnostic records.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum PreviousChange {
    Restore { id: u32, name: String },
    Remove { id: u32, name: String },
    Rename { id: u32, from: String, to: String },
}
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PreviousReview {
    expected: Snapshot,
    previous: Vec<u8>,
    candidate: Catalog,
    changes: Vec<PreviousChange>,
    order_changed: bool,
}
impl PreviousReview {
    pub fn changes(&self) -> &[PreviousChange] { &self.changes }
    pub fn order_changed(&self) -> bool { self.order_changed }
    fn new(expected: Snapshot, previous: Vec<u8>) -> Result<Self> {
        let mut candidate = Catalog::parse(&previous).map_err(|_| LocalError::NoBackup)?;
        let current = expected.catalog();
        // A valid restore must not rewind the allocation high-water mark:
        // a later addition cannot reuse an ID that has already existed.
        candidate.next_id = candidate.next_id.max(current.next_id);
        if candidate == *current { return Err(LocalError::NoPreviousChange); }
        let mut changes = Vec::new();
        for entry in &current.entries {
            match candidate.entries.iter().find(|old| old.id == entry.id) {
                None => changes.push(PreviousChange::Remove { id: entry.id, name: entry.name.clone() }),
                Some(old) if old.name != entry.name => changes.push(PreviousChange::Rename {
                    id: entry.id, from: entry.name.clone(), to: old.name.clone(),
                }),
                Some(_) => {},
            }
        }
        for entry in &candidate.entries {
            if !current.entries.iter().any(|e| e.id == entry.id) {
                changes.push(PreviousChange::Restore { id: entry.id, name: entry.name.clone() });
            }
        }
        let current_common: Vec<_> = current.entries.iter().filter(|e| candidate.entries.iter().any(|x|x.id==e.id)).map(|e| e.id).collect();
        let previous_common: Vec<_> = candidate.entries.iter().filter(|e| current.entries.iter().any(|x|x.id==e.id)).map(|e| e.id).collect();
        let order_changed = current_common != previous_common;
        // If the only difference is allocator metadata, there is no useful
        // user-visible change to confirm and no disk write is necessary.
        if changes.is_empty() && !order_changed { return Err(LocalError::NoPreviousChange); }
        Ok(Self { expected, previous, candidate, changes, order_changed })
    }
}

/// The current catalogue is unavailable, so only the validated prior
/// names can be reviewed. Never infer a diff from unknown current contents.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RecoveryKind { Missing, Corrupt }

/// Opaque exact current/prior bytes and store identity. Its Debug output
/// intentionally cannot print corrupt bytes, label text or private paths.
#[derive(Clone, PartialEq, Eq)]
pub struct RecoveryReview {
    directory: PathBuf,
    identity: (u64, u64),
    current: Option<Vec<u8>>,
    previous: Vec<u8>,
    candidate: Catalog,
}
impl std::fmt::Debug for RecoveryReview {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("RecoveryReview")
            .field("kind", &self.kind())
            .field("entries", &self.candidate.entries.len())
            .finish_non_exhaustive()
    }
}
impl RecoveryReview {
    pub fn kind(&self) -> RecoveryKind {
        if self.current.is_none() { RecoveryKind::Missing } else { RecoveryKind::Corrupt }
    }
    pub fn entries(&self) -> &[Entry] { self.candidate.entries() }
}

/// The private directory is dedicated to this non-sensitive label format.
/// Protects against other local accounts under normal Linux filesystem
/// permissions; a process already running as the same UID is not a security
/// boundary. No encryption/credential-store capability is claimed.
#[derive(Clone, Debug)]
pub struct LocalStore {
    directory: PathBuf,
    uid: u32,
}

fn effective_uid() -> Result<u32> {
    let text = fs::read_to_string("/proc/self/status").map_err(|_| LocalError::Io)?;
    text.lines().find_map(|line| {
        line.strip_prefix("Uid:").and_then(|rest| rest.split_whitespace().nth(1))
    }).ok_or(LocalError::Io)?.parse().map_err(|_| LocalError::Io)
}
fn missing(error: &std::io::Error) -> bool { error.kind() == std::io::ErrorKind::NotFound }

/// A deliberately selected local regular file, never a URL, symlink, FIFO,
/// socket, device, directory or network client. The byte cap is checked again
/// after opening. On Linux O_NONBLOCK avoids hanging if a path is replaced
/// with a FIFO between metadata and open; O_NOFOLLOW rejects a final symlink.
/// Only the strict label manifest may be subsequently presented or saved.
pub fn read_label_file(path: &Path) -> Result<String> {
    if !path.is_absolute() || path.file_name().is_none() { return Err(LocalError::UnsafePath); }
    let before = fs::symlink_metadata(path).map_err(|_| LocalError::Io)?;
    if !before.is_file() { return Err(LocalError::UnsafePath); }
    if before.len() > MAX_BYTES as u64 { return Err(LocalError::TooLarge); }
    const O_NONBLOCK: i32 = 0o4000;
    const O_NOFOLLOW: i32 = 0o400000;
    let file = OpenOptions::new().read(true).custom_flags(O_NONBLOCK | O_NOFOLLOW)
        .open(path).map_err(|_| LocalError::Io)?;
    let opened = file.metadata().map_err(|_| LocalError::Io)?;
    if !opened.is_file() || before.dev() != opened.dev() || before.ino() != opened.ino() {
        return Err(LocalError::UnsafePath);
    }
    if opened.len() > MAX_BYTES as u64 { return Err(LocalError::TooLarge); }
    let mut bytes = Vec::new();
    file.take((MAX_BYTES + 1) as u64).read_to_end(&mut bytes).map_err(|_| LocalError::Io)?;
    if bytes.len() > MAX_BYTES { return Err(LocalError::TooLarge); }
    String::from_utf8(bytes).map_err(|_| LocalError::Format)
}

/// Same-directory, owner-only temporary followed by atomic no-clobber link.
/// A filesystem without hard-link support returns an error rather than
/// silently replacing data. This never overwrites an existing destination.
fn export_label_file(path: &Path, catalog: &Catalog) -> Result<()> {
    export_bytes_file(path,catalog.export_labels().as_bytes(),"labels")
}
fn export_bytes_file(path:&Path,bytes:&[u8],kind:&str)->Result<()> {
    if !path.is_absolute() || path.file_name().is_none() { return Err(LocalError::UnsafePath); }
    let parent = path.parent().ok_or(LocalError::UnsafePath)?;
    let directory=fs::symlink_metadata(parent).map_err(|_| LocalError::Io)?;
    if !directory.is_dir() || directory.uid()!=effective_uid()? || directory.mode()&0o022!=0 {
        return Err(LocalError::UnsafePath);
    }
    match fs::symlink_metadata(path) {
        Ok(_) => return Err(LocalError::AlreadyExists),
        Err(e) if missing(&e) => {},
        Err(_) => return Err(LocalError::Io),
    }
    let temp = parent.join(format!(".weave-{kind}-{}-{}", std::process::id(), TEMP_NO.fetch_add(1, Ordering::Relaxed)));
    let mut file = OpenOptions::new().write(true).create_new(true).mode(0o600)
        .open(&temp).map_err(|_| LocalError::Io)?;
    let result = file.write_all(bytes).and_then(|_| file.sync_all())
        .and_then(|_| fs::hard_link(&temp, path));
    drop(file);
    let cleanup = fs::remove_file(&temp);
    match result {
        Ok(()) => {
            cleanup.map_err(|_| LocalError::ExportUnconfirmed)?;
            File::open(parent).and_then(|directory| directory.sync_all()).map_err(|_| LocalError::ExportUnconfirmed)
        },
        Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => Err(LocalError::AlreadyExists),
        Err(_) => Err(LocalError::Io),
    }
}


impl LocalStore {
    pub fn open(directory: PathBuf) -> Result<Self> {
        if !directory.is_absolute() { return Err(LocalError::UnsafePath); }
        let uid = effective_uid()?;
        match fs::symlink_metadata(&directory) {
            Ok(_) => {}
            Err(e) if missing(&e) => {
                let parent = directory.parent().ok_or(LocalError::UnsafePath)?;
                fs::create_dir_all(parent).map_err(|_| LocalError::Io)?;
                match fs::DirBuilder::new().mode(0o700).create(&directory) {
                    Ok(()) => {}
                    Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {}
                    Err(_) => return Err(LocalError::Io),
                }
            }
            Err(_) => return Err(LocalError::Io),
        }
        let store = Self { directory, uid };
        store.check_directory()?;
        Ok(store)
    }

    fn check_directory(&self) -> Result<()> {
        let md = fs::symlink_metadata(&self.directory).map_err(|_| LocalError::Io)?;
        if !md.is_dir() || md.uid() != self.uid || md.mode() & 0o077 != 0 {
            return Err(LocalError::UnsafePath);
        }
        Ok(())
    }
    fn safe_file(&self, path: &Path) -> Result<bool> {
        match fs::symlink_metadata(path) {
            Ok(md) => {
                if !md.is_file() || md.uid() != self.uid || md.mode() & 0o077 != 0 || md.nlink() != 1 {
                    return Err(LocalError::UnsafePath);
                }
                Ok(true)
            }
            Err(e) if missing(&e) => Ok(false),
            Err(_) => Err(LocalError::Io),
        }
    }
    fn read_private(&self, name: &str) -> Result<Option<Vec<u8>>> {
        self.check_directory()?;
        let path = self.directory.join(name);
        if !self.safe_file(&path)? { return Ok(None); }
        let file = File::open(&path).map_err(|_| LocalError::Io)?;
        let md = file.metadata().map_err(|_| LocalError::Io)?;
        if !md.is_file() || md.uid() != self.uid || md.mode() & 0o077 != 0 || md.nlink() != 1 {
            return Err(LocalError::UnsafePath);
        }
        let mut raw = Vec::new();
        file.take((MAX_BYTES + 1) as u64).read_to_end(&mut raw).map_err(|_| LocalError::Io)?;
        if raw.len() > MAX_BYTES { return Err(LocalError::TooLarge); }
        Ok(Some(raw))
    }
    fn acquire(&self) -> Result<File> {
        self.check_directory()?;
        let path = self.directory.join("write.lock");
        if !self.safe_file(&path)? {
            match OpenOptions::new().read(true).write(true).create_new(true).mode(0o600).open(&path) {
                Ok(_) => {}
                Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => {}
                Err(_) => return Err(LocalError::Io),
            }
        }
        if !self.safe_file(&path)? { return Err(LocalError::Io); }
        let file = OpenOptions::new().read(true).write(true).open(&path).map_err(|_| LocalError::Io)?;
        file.try_lock().map_err(|error| match error {
            fs::TryLockError::WouldBlock => LocalError::Busy,
            _ => LocalError::Io,
        })?;
        Ok(file)
    }
    fn new_private(&self, name: &str, data: &[u8]) -> Result<PathBuf> {
        let path = self.directory.join(name);
        let mut file = OpenOptions::new().write(true).create_new(true).mode(0o600).open(&path).map_err(|_| LocalError::Io)?;
        if file.write_all(data).and_then(|_| file.sync_all()).is_err() {
            let _ = fs::remove_file(&path);
            return Err(LocalError::Io);
        }
        Ok(path)
    }
    fn sync_directory(&self) -> Result<()> {
        File::open(&self.directory).and_then(|file| file.sync_all()).map_err(|_| LocalError::Io)
    }
    fn write_atomic(&self, name: &str, data: &[u8]) -> Result<()> {
        self.check_directory()?;
        let target = self.directory.join(name);
        self.safe_file(&target)?;
        let temp = format!(".tmp-{}-{}", std::process::id(), TEMP_NO.fetch_add(1, Ordering::Relaxed));
        let temp_path = self.new_private(&temp, data)?;
        if fs::rename(&temp_path, target).is_err() {
            let _ = fs::remove_file(temp_path);
            return Err(LocalError::Io);
        }
        self.sync_directory()
    }
    pub fn load(&self) -> Result<Snapshot> {
        let current = self.read_private("catalog")?;
        if current.is_none() {
            if let Some(previous) = self.read_private("catalog.previous")? {
                Catalog::parse(&previous).map_err(|_| LocalError::NoBackup)?;
                // Even a canonical empty prior is ambiguous: first-save
                // interruption and loss of the first saved current look alike.
                // Never silently present a fresh empty catalog when any valid
                // prior exists. Recovery is explicit and only to that prior.
                return Err(LocalError::MissingCurrent);
            }
        }
        Snapshot::from_bytes(current)
    }
    fn commit_locked(&self, current: Snapshot, candidate: &Catalog) -> Result<Snapshot> {
        if candidate == current.catalog() { return Ok(current); }
        let data = candidate.serialize();
        if Catalog::parse(&data)? != *candidate { return Err(LocalError::Format); }
        // First successful save has a canonical empty previous snapshot,
        // enabling explicit reversal. load() already refuses missing
        // current whenever a previous file exists, valid or invalid.
        let previous = current.bytes.clone().unwrap_or_else(||Catalog::default().serialize());
        self.write_atomic("catalog.previous", &previous)?;
        self.write_atomic("catalog", &data)?;
        self.load()
    }
    pub fn commit(&self, expected: &Snapshot, candidate: &Catalog) -> Result<Snapshot> {
        let _lock = self.acquire()?;
        let current = self.load()?;
        if &current != expected { return Err(LocalError::Conflict); }
        self.commit_locked(current, candidate)
    }
    fn export_current_locked(&self, expected: &Snapshot) -> Result<Snapshot> {
        let current = self.load()?;
        if &current != expected { return Err(LocalError::Conflict); }
        Ok(current)
    }

    /// Display export text only from the exact current catalog reviewed by
    /// the caller. No new file or catalog version is written.
    pub fn checked_export_text(&self, expected: &Snapshot) -> Result<String> {
        let _lock = self.acquire()?;
        Ok(self.export_current_locked(expected)?.catalog().export_labels())
    }

    /// Validate the *selected* parent and resolve its actual directory before
    /// any file creation. Never place an interchange file in the database's
    /// dedicated internal namespace, including an aliased path to that store.
    /// The identified canonical parent is passed to the no-clobber writer.
    fn export_destination(&self, path:&Path) -> std::result::Result<PathBuf,LabelExportError> {
        use LabelExportError::{Snapshot,Destination};
        if !path.is_absolute() || path.file_name().is_none() {
            return Err(Destination(LocalError::UnsafePath));
        }
        let parent=path.parent().ok_or(Destination(LocalError::UnsafePath))?;
        let observed=fs::symlink_metadata(parent).map_err(|_|Destination(LocalError::Io))?;
        if !observed.is_dir() || observed.uid()!=self.uid || observed.mode()&0o022!=0 {
            return Err(Destination(LocalError::UnsafePath));
        }
        let resolved=fs::canonicalize(parent).map_err(|_|Destination(LocalError::Io))?;
        let actual=fs::symlink_metadata(&resolved).map_err(|_|Destination(LocalError::Io))?;
        if !actual.is_dir() || actual.uid()!=self.uid || actual.mode()&0o022!=0
            || observed.dev()!=actual.dev() || observed.ino()!=actual.ino()
        {
            return Err(Destination(LocalError::UnsafePath));
        }
        self.check_directory().map_err(Snapshot)?;
        let store=fs::canonicalize(&self.directory).map_err(|_|Snapshot(LocalError::Io))?;
        let store_meta=fs::symlink_metadata(&store).map_err(|_|Snapshot(LocalError::Io))?;
        if !store_meta.is_dir() || store_meta.uid()!=self.uid || store_meta.mode()&0o077!=0 {
            return Err(Snapshot(LocalError::UnsafePath));
        }
        if resolved.starts_with(&store) || (store_meta.dev()==actual.dev() && store_meta.ino()==actual.ino()) {
            return Err(Destination(LocalError::UnsafePath));
        }
        Ok(resolved.join(path.file_name().ok_or(Destination(LocalError::UnsafePath))?))
    }

    /// Export only the current exact reviewed snapshot, with the original
    /// cooperative writer lock held through the no-clobber durable file write.
    /// Underlying catalog and previous version are never changed by export.
    pub fn checked_export_file(&self, expected:&Snapshot, path:&Path)
        -> std::result::Result<(),LabelExportError>
    {
        use LabelExportError::{Snapshot,Destination};
        let _lock=self.acquire().map_err(Snapshot)?;
        let current=self.export_current_locked(expected).map_err(Snapshot)?;
        let target=self.export_destination(path)?;
        export_label_file(&target,current.catalog()).map_err(Destination)
    }

    /// Review a valid current -> previous state, under the same cooperative
    /// writer lock, without changing either catalog file. The exact current
    /// and prior bytes are bound to the resulting opaque review.
    pub fn review_previous(&self, expected: &Snapshot) -> Result<PreviousReview> {
        let _lock = self.acquire()?;
        let current = self.load()?;
        if &current != expected { return Err(LocalError::Conflict); }
        if current.bytes.is_none() { return Err(LocalError::NoBackup); }
        let previous = self.read_private("catalog.previous")?.ok_or(LocalError::NoBackup)?;
        PreviousReview::new(current, previous)
    }
    /// Confirm only the exact reviewed bytes. Before writing, rederive
    /// the transition under the writer lock; an external change to either
    /// version invalidates the review. A successful restore retains the
    /// pre-restore state as the ordinary previous version (reviewable again).
    pub fn restore_reviewed(&self, review: &PreviousReview) -> Result<Snapshot> {
        let _lock = self.acquire()?;
        let current = self.load()?;
        if current != review.expected { return Err(LocalError::Conflict); }
        let previous = self.read_private("catalog.previous")?.ok_or(LocalError::Conflict)?;
        if previous != review.previous { return Err(LocalError::Conflict); }
        let exact = PreviousReview::new(current.clone(), previous)?;
        if &exact != review { return Err(LocalError::Conflict); }
        self.commit_locked(current, &review.candidate)
    }
    fn recovery_identity(&self) -> Result<(u64, u64)> {
        self.check_directory()?;
        let md = fs::symlink_metadata(&self.directory).map_err(|_| LocalError::Io)?;
        if !md.is_dir() || md.uid() != self.uid || md.mode() & 0o077 != 0 {
            return Err(LocalError::UnsafePath);
        }
        Ok((md.dev(), md.ino()))
    }

    /// Preview only the readable, validated prior. Lock and bind both actual
    /// byte states, including absent current, without committing/replacing
    /// either version. A corrupt current is never parsed as displayable data.
    pub fn review_recovery(&self) -> Result<RecoveryReview> {
        let _lock = self.acquire()?;
        let identity = self.recovery_identity()?;
        let current = self.read_private("catalog")?;
        if current.as_deref().is_some_and(|raw| Catalog::parse(raw).is_ok()) {
            return Err(LocalError::NotCorrupt);
        }
        let previous = self.read_private("catalog.previous")?
            .ok_or(if current.is_none() { LocalError::NotCorrupt } else { LocalError::NoBackup })?;
        let candidate = Catalog::parse(&previous).map_err(|_| LocalError::NoBackup)?;
        if self.recovery_identity()? != identity { return Err(LocalError::Conflict); }
        Ok(RecoveryReview { directory: self.directory.clone(), identity, current, previous, candidate })
    }

    /// Recover exactly the reviewed bytes. No changed current or substitute
    /// prior may be silently accepted, even if the new pair is individually
    /// valid for recovery. A corrupt original is retained byte-for-byte; a
    /// missing current has no original to archive. The prior stays intact.
    /// Unknown newer allocator history cannot be reconstructed from a backup.
    pub fn restore_recovery(&self, review: &RecoveryReview) -> Result<Snapshot> {
        let _lock = self.acquire()?;
        if self.directory != review.directory || self.recovery_identity()? != review.identity {
            return Err(LocalError::Conflict);
        }
        let current = self.read_private("catalog")?;
        if current != review.current { return Err(LocalError::Conflict); }
        let previous = self.read_private("catalog.previous")?.ok_or(LocalError::Conflict)?;
        if previous != review.previous { return Err(LocalError::Conflict); }
        if current.as_deref().is_some_and(|raw| Catalog::parse(raw).is_ok()) {
            return Err(LocalError::NotCorrupt);
        }
        let candidate = Catalog::parse(&previous).map_err(|_| LocalError::NoBackup)?;
        if candidate != review.candidate || self.recovery_identity()? != review.identity {
            return Err(LocalError::Conflict);
        }
        if let Some(raw) = current {
            let archive = format!("catalog.corrupt-{}-{}", std::process::id(), TEMP_NO.fetch_add(1, Ordering::Relaxed));
            self.new_private(&archive, &raw)?;
            self.sync_directory()?;
        }
        self.write_atomic("catalog", &previous)?;
        self.load()
    }
}

// Separate versioned non-secret direct template store. The V1 display label
// catalog is never opened, migrated or modified by this store.
const TEMPLATE_MAGIC: &str = "WEAVE_LOCAL_TEMPLATES_V1";
const TEMPLATE_BYTES: usize = 1024;
pub const TEMPLATE_BACKUP_MAX_BYTES:usize=TEMPLATE_BYTES;
const REMEMBERED_MAGIC:&str="WEAVE_LOCAL_REMEMBERED_SELECTION_V1";
const REMEMBERED_BYTES:usize=TEMPLATE_BYTES+64;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TemplateSnapshot {
    bytes: Option<Vec<u8>>,
    ports: Vec<u16>,
}
impl TemplateSnapshot {
    pub fn ports(&self)->&[u16] { &self.ports }
    fn from_bytes(bytes:Option<Vec<u8>>)->Result<Self> {
        let Some(raw)=bytes.as_ref() else {return Ok(Self{bytes,ports:Vec::new()});};
        if raw.len()>TEMPLATE_BYTES {return Err(LocalError::TooLarge);}
        let text=std::str::from_utf8(raw).map_err(|_|LocalError::Format)?;
        let prefix=format!("{TEMPLATE_MAGIC}\n");
        let rest=text.strip_prefix(&prefix).ok_or(LocalError::Format)?;
        let mut ports=Vec::new();
        if !rest.is_empty() {
            let data=rest.strip_suffix('\n').ok_or(LocalError::Format)?;
            for line in data.split('\n') {
                let value=line.parse::<u16>().map_err(|_|LocalError::Format)?;
                if value==0 || value.to_string()!=line { return Err(LocalError::Format); }
                if ports.last().is_some_and(|p| *p>=value) {return Err(LocalError::Format);}
                ports.push(value);
                if ports.len()>MAX_ENTRIES {return Err(LocalError::Capacity);}
            }
        }
        Ok(Self{bytes,ports})
    }
}
/// Exact prior recovery review. Raw unreadable current bytes are never
/// displayed; the previous version and remembered selection are bound.
#[derive(Clone,PartialEq,Eq)]
pub struct TemplateRecoveryReview {
    directory:PathBuf,
    identity:(u64,u64),
    current:Option<Vec<u8>>,
    previous:Vec<u8>,
    remembered:RememberedTemplate,
    candidate:TemplateSnapshot,
}
impl std::fmt::Debug for TemplateRecoveryReview {
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result {
        f.debug_struct("TemplateRecoveryReview").field("kind",&self.kind())
            .field("ports",&self.candidate.ports.len()).finish_non_exhaustive()
    }
}
impl TemplateRecoveryReview {
    pub fn kind(&self)->RecoveryKind {if self.current.is_none(){RecoveryKind::Missing}else{RecoveryKind::Corrupt}}
    pub fn ports(&self)->&[u16] {self.candidate.ports()}
}
/// Review of a deliberately restored *valid* previous version, distinct
/// from damage recovery. The actual current becomes the new previous.
#[derive(Clone,PartialEq,Eq)]
pub struct TemplatePreviousReview {
    directory:PathBuf,
    identity:(u64,u64),
    expected:TemplateSnapshot,
    candidate:TemplateSnapshot,
    remembered:RememberedTemplate,
    added:Vec<u16>,
    removed:Vec<u16>,
}
impl std::fmt::Debug for TemplatePreviousReview{
    fn fmt(&self,f:&mut std::fmt::Formatter<'_>)->std::fmt::Result{
        f.debug_struct("TemplatePreviousReview").field("added",&self.added.len())
            .field("removed",&self.removed.len()).finish_non_exhaustive()
    }
}
impl TemplatePreviousReview{
    pub fn added(&self)->&[u16]{&self.added}
    pub fn removed(&self)->&[u16]{&self.removed}
    pub fn ports(&self)->&[u16]{self.candidate.ports()}
}
/// Portable canonical direct-port backup; retains only validated typed values.
#[derive(Clone,Debug,PartialEq,Eq)]
pub struct TemplateBackup{ports:Vec<u16>}
impl TemplateBackup{
    pub fn parse(bytes:&[u8])->Result<Self>{
        if bytes.len()>TEMPLATE_BACKUP_MAX_BYTES{return Err(LocalError::TooLarge);}
        let parsed=TemplateSnapshot::from_bytes(Some(bytes.to_vec()))?;
        Ok(Self{ports:parsed.ports})
    }
    pub fn ports(&self)->&[u16]{&self.ports}
}
#[derive(Clone,Debug,PartialEq,Eq)]
pub struct TemplateBackupReview{
    expected:TemplateSnapshot,
    imported:TemplateBackup,
    additions:Vec<u16>,
    merged:TemplateSnapshot,
}
impl TemplateBackupReview{
    pub fn additions(&self)->&[u16]{&self.additions}
    pub fn duplicates(&self)->usize{self.imported.ports.len()-self.additions.len()}
    fn build(expected:TemplateSnapshot,imported:TemplateBackup)->Result<Self>{
        let additions=imported.ports.iter().copied().filter(|p|!expected.ports.contains(p)).collect::<Vec<_>>();
        let mut ports=expected.ports.clone();
        ports.extend(additions.iter().copied());ports.sort_unstable();
        if ports.len()>MAX_ENTRIES{return Err(LocalError::Capacity);}
        let mut raw=format!("{TEMPLATE_MAGIC}\n");
        for port in &ports{raw.push_str(&format!("{port}\n"));}
        let merged=TemplateSnapshot::from_bytes(Some(raw.into_bytes()))?;
        if merged.ports!=ports{return Err(LocalError::Format);}
        Ok(Self{expected,imported,additions,merged})
    }
}
#[derive(Clone,Debug,PartialEq,Eq)]
pub struct RememberedTemplate{
    bytes:Option<Vec<u8>>,
    binding:Option<(u16,TemplateSnapshot)>,
}
impl RememberedTemplate{
    pub fn port(&self)->Option<u16>{self.binding.as_ref().map(|(port,_)|*port)}
    pub fn matches_saved(&self,snapshot:&TemplateSnapshot)->bool{self.binding.as_ref().is_some_and(|(_,expected)|expected==snapshot)}
    fn from_bytes(bytes:Option<Vec<u8>>)->Result<Self>{
        let Some(raw)=bytes.as_ref() else{return Ok(Self{bytes,binding:None});};
        if raw.len()>REMEMBERED_BYTES{return Err(LocalError::TooLarge);}
        let text=std::str::from_utf8(raw).map_err(|_|LocalError::Format)?;
        let prefix=format!("{REMEMBERED_MAGIC}\n");
        let rest=text.strip_prefix(&prefix).ok_or(LocalError::Format)?;
        if rest.is_empty(){return Ok(Self{bytes,binding:None});}
        let (port,source)=rest.split_once('\n').ok_or(LocalError::Format)?;
        let number=port.parse::<u16>().map_err(|_|LocalError::Format)?;
        if number==0||number.to_string()!=port{return Err(LocalError::Format);}
        let snapshot=TemplateSnapshot::from_bytes(Some(source.as_bytes().to_vec()))?;
        if !snapshot.ports.contains(&number){return Err(LocalError::Format);}
        Ok(Self{bytes,binding:Some((number,snapshot))})
    }
    fn bound(snapshot:&TemplateSnapshot,port:u16)->Result<Self>{
        if !snapshot.ports.contains(&port){return Err(LocalError::MissingEntry);}
        let mut raw=format!("{REMEMBERED_MAGIC}\n{port}\n").into_bytes();
        raw.extend_from_slice(snapshot.bytes.as_deref().ok_or(LocalError::Format)?);
        Self::from_bytes(Some(raw))
    }
    fn forgotten()->Result<Self>{Self::from_bytes(Some(format!("{REMEMBERED_MAGIC}\n").into_bytes()))}
}
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TemplateMutation {
    Save(crate::fixture_config::FixtureConfig),
    Delete(u16),
    Replace{old:u16,new:crate::fixture_config::FixtureConfig},
}
#[derive(Clone)]
pub struct TemplateStore { directory:PathBuf }

/// Coarse read-only workspace observations. No paths, labels, port numbers,
/// contents or error strings enter this value or the diagnostic report.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum StoreHealth { Empty, Readable, MissingWithPrior, Damaged, Unsafe, Unconfirmed }
impl StoreHealth {
    fn from_error(error:LocalError)->Self{
        match error{
            LocalError::MissingCurrent=>Self::MissingWithPrior,
            LocalError::UnsafePath=>Self::Unsafe,
            LocalError::Format|LocalError::TooLarge|LocalError::Capacity|LocalError::Duplicate|LocalError::NoBackup|LocalError::InvalidName|LocalError::IdExhausted=>Self::Damaged,
            _=>Self::Unconfirmed,
        }
    }
    pub const fn text(self)->&'static str{
        match self{
            Self::Empty=>"尚无已保存资料",
            Self::Readable=>"当前资料可读取",
            Self::MissingWithPrior=>"当前资料缺失，存在可读取的上一份；前往管理页审阅恢复",
            Self::Damaged=>"当前资料或必要备份无效；前往管理页检查，不自动覆盖",
            Self::Unsafe=>"文件类型或权限不安全；保留原资料",
            Self::Unconfirmed=>"未能确认；资料可能正在变化，请稍后重新检查",
        }
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RememberHealth { Absent, Matching, Stale, Unconfirmed }
impl RememberHealth {
    pub const fn text(self)->&'static str{
        match self{
            Self::Absent=>"未记住选用",
            Self::Matching=>"记录与当前模板一致；不代表连接",
            Self::Stale=>"记住项已过期；在连接页重新选择或忘记",
            Self::Unconfirmed=>"记住项无法确认；不会自动修复或选用",
        }
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct WorkspaceHealth{
    pub catalog:StoreHealth,
    pub templates:StoreHealth,
    pub remembered:RememberHealth,
}
impl WorkspaceHealth {
    fn catalog_observation(directory:PathBuf)->Result<StoreHealth>{
        // Reuse the stricter existing no-follow bounded template reader for
        // this observational catalog path. Do not open/create a LocalStore.
        let observer=TemplateStore::new(directory)?;
        let Some(store)=observer.existing()?else{return Ok(StoreHealth::Empty);};
        let current=TemplateStore::read_exact_private(&store,"catalog",MAX_BYTES)?;
        if let Some(raw)=current.as_ref(){
            let parsed=Catalog::parse(raw)?;
            return Ok(if parsed.entries().is_empty(){StoreHealth::Empty}else{StoreHealth::Readable});
        }
        let previous=TemplateStore::read_exact_private(&store,"catalog.previous",MAX_BYTES)?;
        if TemplateStore::read_exact_private(&store,"catalog",MAX_BYTES)?.is_some(){
            return Err(LocalError::Conflict);
        }
        match previous{
            Some(raw)=>{Catalog::parse(&raw).map_err(|_|LocalError::NoBackup)?;Ok(StoreHealth::MissingWithPrior)}
            None=>Ok(StoreHealth::Empty),
        }
    }
    fn template_observation(directory:PathBuf)->(StoreHealth,RememberHealth){
        let Ok(store)=TemplateStore::new(directory)else{return (StoreHealth::Unsafe,RememberHealth::Unconfirmed);};
        let snapshot=store.load();
        let health=match &snapshot{
            Ok(value)=>if value.ports().is_empty(){StoreHealth::Empty}else{StoreHealth::Readable},
            Err(error)=>StoreHealth::from_error(*error),
        };
        let record=match store.load_remembered(){
            Ok(value)=>value,Err(_)=>return (health,RememberHealth::Unconfirmed),
        };
        let selection=if record.port().is_none(){RememberHealth::Absent}
            else if let Ok(value)=snapshot{
                // Recheck both exact observations; never restore into UI or
                // treat independently changing records as a matching pair.
                if store.load().ok().as_ref()!=Some(&value)||store.load_remembered().ok().as_ref()!=Some(&record){
                    return (StoreHealth::Unconfirmed,RememberHealth::Unconfirmed);
                }
                if record.matches_saved(&value){RememberHealth::Matching}else{RememberHealth::Stale}
            }else{RememberHealth::Unconfirmed};
        (health,selection)
    }
    pub fn inspect(catalog:Option<PathBuf>,templates:Option<PathBuf>)->Self{
        let catalog=catalog.map(Self::catalog_observation).map(|r|r.unwrap_or_else(StoreHealth::from_error)).unwrap_or(StoreHealth::Unconfirmed);
        let (templates,remembered)=templates.map(Self::template_observation).unwrap_or((StoreHealth::Unconfirmed,RememberHealth::Unconfirmed));
        Self{catalog,templates,remembered}
    }
    pub fn summary(self)->String{
        format!("展示名称：{}\n直连模板：{}\n记住的选用：{}",self.catalog.text(),self.templates.text(),self.remembered.text())
    }
}

fn same_private_metadata(a:&fs::Metadata,b:&fs::Metadata)->bool {
    a.dev()==b.dev() && a.ino()==b.ino() && a.mode()==b.mode()
        && a.uid()==b.uid() && a.gid()==b.gid() && a.nlink()==b.nlink()
        && a.len()==b.len() && a.mtime()==b.mtime() && a.mtime_nsec()==b.mtime_nsec()
        && a.ctime()==b.ctime() && a.ctime_nsec()==b.ctime_nsec()
}
fn valid_private_metadata(m:&fs::Metadata,uid:u32)->bool {
    m.is_file() && m.uid()==uid && m.mode()&0o077==0 && m.nlink()==1
}
const TEMPLATE_OPEN_FLAGS:i32=0o4000|0o400000; // Linux O_NONBLOCK | O_NOFOLLOW
impl TemplateStore {
    pub fn new(directory:PathBuf)->Result<Self> {
        if !directory.is_absolute() {return Err(LocalError::UnsafePath);}
        Ok(Self{directory})
    }
    // Pure listing does not create a directory, lock or metadata file.
    fn existing(&self)->Result<Option<LocalStore>> {
        match fs::symlink_metadata(&self.directory) {
            Err(e) if missing(&e)=>Ok(None),
            Err(_)=>Err(LocalError::Io),
            Ok(_)=>{
                let store=LocalStore{directory:self.directory.clone(),uid:effective_uid()?};
                store.check_directory()?;
                Ok(Some(store))
            }
        }
    }
    fn read_snapshot(store:&LocalStore)->Result<TemplateSnapshot> {
        let current=Self::read_exact_private(store,"templates",TEMPLATE_BYTES)?;
        if current.is_none(){
            if let Some(previous)=Self::read_exact_private(store,"templates.previous",TEMPLATE_BYTES)?{
                TemplateSnapshot::from_bytes(Some(previous)).map_err(|_|LocalError::NoBackup)?;
                return Err(LocalError::MissingCurrent);
            }
        }
        TemplateSnapshot::from_bytes(current)
    }
    // All actual typed-list changes retain the last validated snapshot first.
    // Failure between the two atomic writes cannot invent an empty current.
    fn commit_snapshot(store:&LocalStore,current:&TemplateSnapshot,candidate:&TemplateSnapshot)->Result<TemplateSnapshot>{
        if current==candidate{return Ok(current.clone());}
        if Self::read_snapshot(store)?!=*current{return Err(LocalError::Conflict);}
        let previous=current.bytes.clone().unwrap_or_else(||format!("{TEMPLATE_MAGIC}\n").into_bytes());
        let next=candidate.bytes.as_deref().ok_or(LocalError::Format)?;
        if TemplateSnapshot::from_bytes(Some(next.to_vec()))?!=*candidate{return Err(LocalError::Format);}
        store.write_atomic("templates.previous",&previous)?;
        if Self::read_exact_private(store,"templates.previous",TEMPLATE_BYTES)?.as_deref()!=Some(previous.as_slice()){
            return Err(LocalError::Conflict);
        }
        store.write_atomic("templates",next)?;
        let saved=Self::read_snapshot(store)?;
        if saved!=*candidate{return Err(LocalError::Conflict);}
        Ok(saved)
    }
    /// Review a missing or corrupted current against one intact durable prior.
    /// Valid current never uses recovery; unsafe/oversized files remain untouched.
    pub fn review_recovery(&self)->Result<TemplateRecoveryReview>{
        let store=self.existing()?.ok_or(LocalError::NoBackup)?;
        let _lock=Self::acquire(&store)?;
        let identity=store.recovery_identity()?;
        let current=Self::read_exact_private(&store,"templates",TEMPLATE_BYTES)?;
        if current.as_ref().is_some_and(|raw|TemplateSnapshot::from_bytes(Some(raw.clone())).is_ok()){
            return Err(LocalError::NotCorrupt);
        }
        let previous=Self::read_exact_private(&store,"templates.previous",TEMPLATE_BYTES)?.ok_or(LocalError::NoBackup)?;
        let candidate=TemplateSnapshot::from_bytes(Some(previous.clone())).map_err(|_|LocalError::NoBackup)?;
        let remembered=Self::read_remembered(&store)?;
        if store.recovery_identity()?!=identity{return Err(LocalError::Conflict);}
        Ok(TemplateRecoveryReview{directory:self.directory.clone(),identity,current,previous,remembered,candidate})
    }
    /// Explicit recovery only. Clear an exact previously remembered selection
    /// before making an old snapshot current, so recovery cannot restore old
    /// preview on the next launch. An interrupted recovery can forget the
    /// selection but never replaces current with an unreviewed version.
    pub fn restore_recovery(&self,review:&TemplateRecoveryReview)->Result<(TemplateSnapshot,RememberedTemplate)>{
        let store=self.existing()?.ok_or(LocalError::Conflict)?;
        let _lock=Self::acquire(&store)?;
        if review.directory!=self.directory||store.recovery_identity()?!=review.identity{return Err(LocalError::Conflict);}
        let current=Self::read_exact_private(&store,"templates",TEMPLATE_BYTES)?;
        let previous=Self::read_exact_private(&store,"templates.previous",TEMPLATE_BYTES)?.ok_or(LocalError::Conflict)?;
        let remembered=Self::read_remembered(&store)?;
        if current!=review.current||previous!=review.previous||remembered!=review.remembered{return Err(LocalError::Conflict);}
        if current.as_ref().is_some_and(|raw|TemplateSnapshot::from_bytes(Some(raw.clone())).is_ok()){
            return Err(LocalError::NotCorrupt);
        }
        let candidate=TemplateSnapshot::from_bytes(Some(previous.clone())).map_err(|_|LocalError::NoBackup)?;
        if candidate!=review.candidate||store.recovery_identity()?!=review.identity{return Err(LocalError::Conflict);}
        if let Some(raw)=&current{
            let archive=format!("templates.corrupt-{}-{}",std::process::id(),TEMP_NO.fetch_add(1,Ordering::Relaxed));
            store.new_private(&archive,raw)?;
            store.sync_directory()?;
        }
        let remembered=Self::forget_for_restore(&store,remembered)?;
        if store.recovery_identity()?!=review.identity
            ||Self::read_exact_private(&store,"templates",TEMPLATE_BYTES)?!=current
            ||Self::read_exact_private(&store,"templates.previous",TEMPLATE_BYTES)?.as_deref()!=Some(previous.as_slice())
            ||Self::read_remembered(&store)?!=remembered{return Err(LocalError::Conflict);}
        store.write_atomic("templates",&previous)?;
        let saved=Self::read_snapshot(&store)?;
        if saved!=candidate||Self::read_remembered(&store)?!=remembered{return Err(LocalError::Conflict);}
        Ok((saved,remembered))
    }
    fn forget_for_restore(store:&LocalStore,remembered:RememberedTemplate)->Result<RememberedTemplate>{
        if Self::read_remembered(store)?!=remembered{return Err(LocalError::Conflict);}
        if remembered.port().is_none(){return Ok(remembered);}
        let forgotten=RememberedTemplate::forgotten()?;
        store.write_atomic("remembered-selection",forgotten.bytes.as_deref().ok_or(LocalError::Format)?)?;
        let saved=Self::read_remembered(store)?;
        if saved!=forgotten{return Err(LocalError::Conflict);}
        Ok(saved)
    }
    fn previous_review_locked(&self,store:&LocalStore,expected:&TemplateSnapshot)->Result<TemplatePreviousReview>{
        let identity=store.recovery_identity()?;
        let current=Self::read_snapshot(store)?;
        if &current!=expected{return Err(LocalError::Conflict);}
        let previous=Self::read_exact_private(store,"templates.previous",TEMPLATE_BYTES)?.ok_or(LocalError::NoBackup)?;
        let candidate=TemplateSnapshot::from_bytes(Some(previous)).map_err(|_|LocalError::NoBackup)?;
        if candidate==current{return Err(LocalError::NoPreviousChange);}
        let remembered=Self::read_remembered(store)?;
        let added=candidate.ports.iter().copied().filter(|p|!current.ports.contains(p)).collect();
        let removed=current.ports.iter().copied().filter(|p|!candidate.ports.contains(p)).collect();
        if store.recovery_identity()?!=identity{return Err(LocalError::Conflict);}
        Ok(TemplatePreviousReview{directory:self.directory.clone(),identity,expected:current,candidate,remembered,added,removed})
    }
    /// Review a durable rollback of a still-valid list. No mutation, no
    /// automatic selection, and no rollback if current/prior are equal.
    pub fn review_previous(&self,expected:&TemplateSnapshot)->Result<TemplatePreviousReview>{
        let store=self.existing()?.ok_or(LocalError::NoBackup)?;
        let _lock=Self::acquire(&store)?;
        self.previous_review_locked(&store,expected)
    }
    pub fn restore_previous(&self,review:&TemplatePreviousReview)->Result<(TemplateSnapshot,RememberedTemplate)>{
        let store=self.existing()?.ok_or(LocalError::Conflict)?;
        let _lock=Self::acquire(&store)?;
        if review.directory!=self.directory||store.recovery_identity()?!=review.identity{return Err(LocalError::Conflict);}
        let exact=self.previous_review_locked(&store,&review.expected)?;
        if exact!=*review{return Err(LocalError::Conflict);}
        // Clear the prior binding before restoring a potentially matching
        // old list. Interrupted restore may forget but never auto-selects.
        let remembered=Self::forget_for_restore(&store,exact.remembered)?;
        let prior=Self::read_exact_private(&store,"templates.previous",TEMPLATE_BYTES)?;
        if prior!=exact.candidate.bytes||store.recovery_identity()?!=review.identity||
            Self::read_snapshot(&store)?!=exact.expected||Self::read_remembered(&store)?!=remembered{
            return Err(LocalError::Conflict);
        }
        let saved=Self::commit_snapshot(&store,&exact.expected,&exact.candidate)?;
        if Self::read_remembered(&store)?!=remembered{return Err(LocalError::Conflict);}
        Ok((saved,remembered))
    }
    fn read_remembered(store:&LocalStore)->Result<RememberedTemplate>{
        RememberedTemplate::from_bytes(Self::read_exact_private(store,"remembered-selection",REMEMBERED_BYTES)?)
    }
    fn read_exact_private(store:&LocalStore,name:&str,limit:usize)->Result<Option<Vec<u8>>>{
        store.check_directory()?;
        let path=store.directory.join(name);
        let before=match fs::symlink_metadata(&path) {
            Err(e) if missing(&e)=>return Ok(None),
            Err(_)=>return Err(LocalError::Io),
            Ok(m)=>m,
        };
        if !valid_private_metadata(&before,store.uid) {return Err(LocalError::UnsafePath);}
        if before.len()>limit as u64 {return Err(LocalError::TooLarge);}
        let file=OpenOptions::new().read(true).custom_flags(TEMPLATE_OPEN_FLAGS).open(&path)
            .map_err(|_|LocalError::Io)?;
        let opened=file.metadata().map_err(|_|LocalError::Io)?;
        if !same_private_metadata(&before,&opened) {return Err(LocalError::Conflict);}
        let mut raw=Vec::new();
        (&file).take((limit+1) as u64).read_to_end(&mut raw).map_err(|_|LocalError::Io)?;
        if raw.len()>limit {return Err(LocalError::TooLarge);}
        let after_fd=file.metadata().map_err(|_|LocalError::Io)?;
        let after_path=fs::symlink_metadata(&path).map_err(|_|LocalError::Conflict)?;
        if !same_private_metadata(&opened,&after_fd) || !same_private_metadata(&after_fd,&after_path)
            || raw.len() as u64!=after_fd.len() {return Err(LocalError::Conflict);}
        store.check_directory()?;
        Ok(Some(raw))
    }
    fn acquire(store:&LocalStore)->Result<File> {
        store.check_directory()?;
        let path=store.directory.join("write.lock");
        match OpenOptions::new().read(true).write(true).create_new(true).mode(0o600)
            .custom_flags(TEMPLATE_OPEN_FLAGS).open(&path) {
            Ok(_)=>{},
            Err(e) if e.kind()==std::io::ErrorKind::AlreadyExists=>{},
            Err(_)=>return Err(LocalError::Io),
        }
        let before=fs::symlink_metadata(&path).map_err(|_|LocalError::Io)?;
        if !valid_private_metadata(&before,store.uid) {return Err(LocalError::UnsafePath);}
        let lock=OpenOptions::new().read(true).write(true).custom_flags(TEMPLATE_OPEN_FLAGS).open(&path)
            .map_err(|_|LocalError::Io)?;
        let opened=lock.metadata().map_err(|_|LocalError::Io)?;
        if !same_private_metadata(&before,&opened) {return Err(LocalError::Conflict);}
        lock.try_lock().map_err(|e|match e {
            fs::TryLockError::WouldBlock=>LocalError::Busy,
            _=>LocalError::Io,
        })?;
        let after=fs::symlink_metadata(&path).map_err(|_|LocalError::Conflict)?;
        if !same_private_metadata(&opened,&after) {return Err(LocalError::Conflict);}
        Ok(lock)
    }
    pub fn load(&self)->Result<TemplateSnapshot> {
        match self.existing()? {
            Some(store)=>Self::read_snapshot(&store),
            None=>TemplateSnapshot::from_bytes(None),
        }
    }
    /// Read-only opt-in selection record. No directory or lock is created.
    pub fn load_remembered(&self)->Result<RememberedTemplate>{
        match self.existing()?{Some(store)=>Self::read_remembered(&store),None=>RememberedTemplate::from_bytes(None)}
    }
    /// Restore only the exact remembered record AND bound saved snapshot.
    /// An unrelated changed port list is stale rather than silently accepted.
    pub fn restore_remembered(&self,expected:&RememberedTemplate)->Result<Option<(TemplateSnapshot,crate::fixture_config::FixtureConfig)>>{
        if self.load_remembered()?!=*expected{return Err(LocalError::Conflict);}
        let Some((port,snapshot))=&expected.binding else{return Ok(None);};
        let config=self.reviewed_template(snapshot,*port)?;
        if self.load_remembered()?!=*expected||self.reviewed_template(snapshot,*port)?!=config{return Err(LocalError::Conflict);}
        Ok(Some((snapshot.clone(),config)))
    }
    pub fn remember_template(&self,previous:&RememberedTemplate,expected:&TemplateSnapshot,port:u16)->Result<RememberedTemplate>{
        let store=self.existing()?.ok_or(LocalError::MissingEntry)?;
        let _lock=Self::acquire(&store)?;
        let current=Self::read_remembered(&store)?;
        if &current!=previous||Self::read_snapshot(&store)?!=*expected{return Err(LocalError::Conflict);}
        let candidate=RememberedTemplate::bound(expected,port)?;
        if current==candidate{return Ok(current);}
        store.write_atomic("remembered-selection",candidate.bytes.as_deref().ok_or(LocalError::Format)?)?;
        let saved=Self::read_remembered(&store)?;
        if saved!=candidate||Self::read_snapshot(&store)?!=*expected{return Err(LocalError::Conflict);}
        Ok(saved)
    }
    /// Explicit forget retains no port/snapshot in the new record, without
    /// mutating the typed list or touching a changed/unreadable record.
    pub fn forget_remembered(&self,previous:&RememberedTemplate)->Result<RememberedTemplate>{
        let Some(store)=self.existing()? else{
            let absent=RememberedTemplate::from_bytes(None)?;
            return if &absent==previous{Ok(absent)}else{Err(LocalError::Conflict)};
        };
        let _lock=Self::acquire(&store)?;
        let current=Self::read_remembered(&store)?;
        if &current!=previous{return Err(LocalError::Conflict);}
        if current.binding.is_none(){return Ok(current);}
        let forgotten=RememberedTemplate::forgotten()?;
        store.write_atomic("remembered-selection",forgotten.bytes.as_deref().ok_or(LocalError::Format)?)?;
        let saved=Self::read_remembered(&store)?;
        if saved!=forgotten{return Err(LocalError::Conflict);}
        Ok(saved)
    }
    /// Read-only application of the exact reviewed saved record. A changed
    /// list or missing port cannot silently substitute a different preview.
    pub fn reviewed_template(&self,expected:&TemplateSnapshot,port:u16)->Result<crate::fixture_config::FixtureConfig> {
        let current=self.load()?;
        if &current!=expected {return Err(LocalError::Conflict);}
        if !current.ports.contains(&port) {return Err(LocalError::MissingEntry);}
        let config=crate::fixture_config::FixtureConfig::from_port(port).map_err(|_|LocalError::Format)?;
        if crate::fixture_config::FixtureConfig::parse(config.encode().as_bytes())!=Ok(config) {return Err(LocalError::Format);}
        Ok(config)
    }
    /// A new canonical fixture or complete non-secret backup file, under
    /// the exact cooperative source lock. Never overwrite source/destination.
    pub fn checked_export_template(&self,expected:&TemplateSnapshot,port:u16,path:&Path)
        ->std::result::Result<(),TemplateExportError>{
        self.checked_export_content(expected,path,"template",|current|{
            if !current.ports.contains(&port){return Err(LocalError::MissingEntry);}
            let config=crate::fixture_config::FixtureConfig::from_port(port).map_err(|_|LocalError::Format)?;
            let raw=config.encode();
            if crate::fixture_config::FixtureConfig::parse(raw.as_bytes())!=Ok(config){return Err(LocalError::Format);}
            Ok(raw.into_bytes())
        })
    }
    pub fn checked_export_backup(&self,expected:&TemplateSnapshot,path:&Path)
        ->std::result::Result<(),TemplateExportError>{
        self.checked_export_content(expected,path,"template-backup",|current|{
            if current.ports.is_empty(){return Err(LocalError::MissingEntry);}
            let raw=current.bytes.clone().ok_or(LocalError::Format)?;
            if TemplateBackup::parse(&raw)?.ports!=current.ports{return Err(LocalError::Format);}
            Ok(raw)
        })
    }
    fn checked_export_content(&self,expected:&TemplateSnapshot,path:&Path,kind:&str,
        content:impl FnOnce(&TemplateSnapshot)->Result<Vec<u8>>)
        ->std::result::Result<(),TemplateExportError>{
        use TemplateExportError::{Snapshot,Destination};
        let store=self.existing().map_err(Snapshot)?.ok_or(Snapshot(LocalError::MissingEntry))?;
        let _lock=Self::acquire(&store).map_err(Snapshot)?;
        let current=Self::read_snapshot(&store).map_err(Snapshot)?;
        if &current!=expected{return Err(Snapshot(LocalError::Conflict));}
        let raw=content(&current).map_err(Snapshot)?;
        let target=store.export_destination(path).map_err(|error|match error{
            LabelExportError::Snapshot(e)=>Snapshot(e),
            LabelExportError::Destination(e)=>Destination(e),
        })?;
        let app_dir=self.directory.parent().ok_or(Snapshot(LocalError::UnsafePath))?;
        let app_dir=fs::canonicalize(app_dir).map_err(|_|Snapshot(LocalError::Io))?;
        if target.starts_with(&app_dir){return Err(Destination(LocalError::UnsafePath));}
        export_bytes_file(&target,&raw,kind).map_err(Destination)?;
        let uncertain=Destination(LocalError::ExportUnconfirmed);
        let before=fs::symlink_metadata(&target).map_err(|_|uncertain)?;
        if !valid_private_metadata(&before,store.uid)||before.len()!=raw.len() as u64{return Err(uncertain);}
        let file=OpenOptions::new().read(true).custom_flags(TEMPLATE_OPEN_FLAGS).open(&target).map_err(|_|uncertain)?;
        let opened=file.metadata().map_err(|_|uncertain)?;
        if !same_private_metadata(&before,&opened){return Err(uncertain);}
        let mut actual=Vec::new();
        (&file).take((raw.len()+1) as u64).read_to_end(&mut actual).map_err(|_|uncertain)?;
        let after=file.metadata().map_err(|_|uncertain)?;
        let path_after=fs::symlink_metadata(&target).map_err(|_|uncertain)?;
        if !same_private_metadata(&opened,&after)||!same_private_metadata(&after,&path_after)
            ||actual!=raw{return Err(uncertain);}
        if Self::read_snapshot(&store).map_err(Snapshot)?!=current{return Err(uncertain);}
        Ok(())
    }
    /// Review only; do not create directories, lock files or change saved values.
    pub fn review_backup(&self,expected:&TemplateSnapshot,backup:TemplateBackup)->Result<TemplateBackupReview>{
        let current=self.load()?;
        if &current!=expected{return Err(LocalError::Conflict);}
        TemplateBackupReview::build(current,backup)
    }
    /// One cooperative exact-snapshot transaction; imports only missing typed
    /// ports and cannot remove existing entries or substitute another preview.
    pub fn merge_backup(&self,review:&TemplateBackupReview)->Result<TemplateSnapshot>{
        if review.additions.is_empty(){return if self.load()?==review.expected{Ok(review.expected.clone())}else{Err(LocalError::Conflict)};}
        let store=match self.existing()?{
            Some(store)=>store,
            None=>{
                if review.expected.bytes.is_some(){return Err(LocalError::Conflict);}
                LocalStore::open(self.directory.clone())?
            }
        };
        let _lock=Self::acquire(&store)?;
        let current=Self::read_snapshot(&store)?;
        if current!=review.expected{return Err(LocalError::Conflict);}
        let recomputed=TemplateBackupReview::build(current.clone(),review.imported.clone())?;
        if &recomputed!=review{return Err(LocalError::Conflict);}
        if Self::read_snapshot(&store)?!=current{return Err(LocalError::Conflict);}
        Self::commit_snapshot(&store,&current,&review.merged)
    }
    pub fn mutate(&self,expected:&TemplateSnapshot,mutation:TemplateMutation)->Result<TemplateSnapshot> {
        // A missing-store delete or stale review never creates any files.
        let store=match self.existing()? {
            Some(store)=>store,
            None=>{
                if expected.bytes.is_some() {return Err(LocalError::Conflict);}
                if !matches!(mutation,TemplateMutation::Save(_)) {return Err(LocalError::MissingEntry);}
                LocalStore::open(self.directory.clone())?
            }
        };
        let _lock=Self::acquire(&store)?;
        let current=Self::read_snapshot(&store)?;
        if &current!=expected {return Err(LocalError::Conflict);}
        let mut ports=current.ports.clone();
        match mutation {
            TemplateMutation::Save(value)=>{
                match ports.binary_search(&value.port()) {
                    Ok(_)=>return Ok(current),
                    Err(index)=>{
                        if ports.len()>=MAX_ENTRIES {return Err(LocalError::Capacity);}
                        ports.insert(index,value.port());
                    }
                }
            }
            TemplateMutation::Delete(port)=>{
                let index=ports.binary_search(&port).map_err(|_|LocalError::MissingEntry)?;
                ports.remove(index);
            }
            TemplateMutation::Replace{old,new}=>{
                let index=ports.binary_search(&old).map_err(|_|LocalError::MissingEntry)?;
                if old==new.port(){return Ok(current);}
                if ports.binary_search(&new.port()).is_ok(){return Err(LocalError::Duplicate);}
                ports.remove(index);
                let index=match ports.binary_search(&new.port()){Err(index)=>index,Ok(_)=>return Err(LocalError::Duplicate)};
                ports.insert(index,new.port());
            }
        }
        let mut raw=format!("{TEMPLATE_MAGIC}\n");
        for port in &ports {raw.push_str(&format!("{port}\n"));}
        let candidate=TemplateSnapshot::from_bytes(Some(raw.into_bytes()))?;
        if candidate.ports!=ports {return Err(LocalError::Format);}
        if Self::read_snapshot(&store)?!=current {return Err(LocalError::Conflict);}
        Self::commit_snapshot(&store,&current,&candidate)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::{PermissionsExt, symlink};

    struct TestDir(PathBuf);
    impl TestDir {
        fn new() -> Self {
            let p = std::env::temp_dir().join(format!("weave-labels-{}-{}-{}", std::process::id(),
                std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_nanos(),
                TEMP_NO.fetch_add(1, Ordering::Relaxed)));
            fs::create_dir(&p).unwrap();
            Self(p)
        }
        fn store(&self) -> LocalStore { LocalStore::open(self.0.join("private")).unwrap() }
    }
    impl Drop for TestDir {
        fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); }
    }

    #[test]
    fn workspace_health_observes_absent_and_unsafe_without_creating_files(){
        let root=TestDir::new();
        let catalog=root.0.join("catalog");
        let templates=root.0.join("templates");
        let check=||WorkspaceHealth::inspect(Some(catalog.clone()),Some(templates.clone()));
        assert_eq!(check(),WorkspaceHealth{catalog:StoreHealth::Empty,templates:StoreHealth::Empty,remembered:RememberHealth::Absent});
        assert!(!catalog.exists()&&!templates.exists());
        for path in [&catalog,&templates]{
            fs::DirBuilder::new().mode(0o700).create(path).unwrap();
        }
        let sentinel=root.0.join("sentinel");
        fs::write(&sentinel,b"untouched").unwrap();
        symlink(&sentinel,catalog.join("catalog")).unwrap();
        symlink(&sentinel,templates.join("templates")).unwrap();
        assert_eq!(check(),WorkspaceHealth{catalog:StoreHealth::Unsafe,templates:StoreHealth::Unsafe,remembered:RememberHealth::Absent});
        assert!(!catalog.join("write.lock").exists()&&!templates.join("write.lock").exists());
        assert_eq!(fs::read(&sentinel).unwrap(),b"untouched");
    }
    #[test]
    fn typed_valid_previous_rollback_is_reviewed_reversible_and_never_reselects(){
        use crate::fixture_config::FixtureConfig;
        let root=TestDir::new();
        let dir=root.0.join("typed");
        let store=TemplateStore::new(dir.clone()).unwrap();
        let empty=store.load().unwrap();
        assert_eq!(store.review_previous(&empty),Err(LocalError::NoBackup));
        let first=store.mutate(&empty,TemplateMutation::Save(FixtureConfig::from_port(42431).unwrap())).unwrap();
        let record=store.remember_template(&store.load_remembered().unwrap(),&first,42431).unwrap();
        let second=store.mutate(&first,TemplateMutation::Replace{old:42431,new:FixtureConfig::from_port(42432).unwrap()}).unwrap();
        let restarted=TemplateStore::new(dir.clone()).unwrap();
        let review=restarted.review_previous(&second).unwrap();
        assert_eq!(review.added(),&[42431]);
        assert_eq!(review.removed(),&[42432]);
        assert_eq!(review.ports(),&[42431]);
        assert_eq!(restarted.load().unwrap(),second);
        assert_eq!(restarted.load_remembered().unwrap(),record);
        let previous=fs::read(dir.join("templates.previous")).unwrap();
        fs::write(dir.join("templates.previous"),b"WEAVE_LOCAL_TEMPLATES_V1\n42430\n").unwrap();
        assert_eq!(restarted.restore_previous(&review),Err(LocalError::Conflict));
        assert_eq!(restarted.load_remembered().unwrap(),record);
        assert_eq!(restarted.load().unwrap(),second);
        fs::write(dir.join("templates.previous"),previous).unwrap();
        // Changed current prevents any write including remembered retirement.
        let other=restarted.mutate(&second,TemplateMutation::Save(FixtureConfig::from_port(42433).unwrap())).unwrap();
        assert_eq!(restarted.restore_previous(&review),Err(LocalError::Conflict));
        assert_eq!(restarted.load().unwrap(),other);
        assert_eq!(restarted.load_remembered().unwrap(),record);
        let review=restarted.review_previous(&other).unwrap();
        assert_eq!(review.removed(),&[42433]);
        let (restored,forgotten)=restarted.restore_previous(&review).unwrap();
        assert_eq!(restored,second);
        assert_eq!(forgotten.port(),None);
        assert_eq!(restarted.restore_remembered(&forgotten),Ok(None));
        let reverse=restarted.review_previous(&restored).unwrap();
        assert_eq!(reverse.added(),&[42433]);
        let (back,selection)=restarted.restore_previous(&reverse).unwrap();
        assert_eq!(back,other);
        assert_eq!(selection,forgotten);
        fs::write(dir.join("templates.previous"),fs::read(dir.join("templates")).unwrap()).unwrap();
        assert_eq!(restarted.review_previous(&back),Err(LocalError::NoPreviousChange));
    }

    #[test]
    fn typed_prior_recovery_binds_actual_bytes_and_retires_remembered_selection(){
        use crate::fixture_config::FixtureConfig;
        let root=TestDir::new();
        let dir=root.0.join("typed");
        let store=TemplateStore::new(dir.clone()).unwrap();
        assert_eq!(store.review_recovery(),Err(LocalError::NoBackup));
        assert!(!dir.exists());
        let first=store.mutate(&store.load().unwrap(),TemplateMutation::Save(FixtureConfig::from_port(42431).unwrap())).unwrap();
        assert_eq!(fs::read(dir.join("templates.previous")).unwrap(),b"WEAVE_LOCAL_TEMPLATES_V1\n");
        let before=store.load_remembered().unwrap();
        let remembered=store.remember_template(&before,&first,42431).unwrap();
        let second=store.mutate(&first,TemplateMutation::Save(FixtureConfig::from_port(42432).unwrap())).unwrap();
        let prior=fs::read(dir.join("templates.previous")).unwrap();
        assert_eq!(prior,b"WEAVE_LOCAL_TEMPLATES_V1\n42431\n");
        assert_eq!(store.review_recovery(),Err(LocalError::NotCorrupt));
        assert_eq!(store.mutate(&second,TemplateMutation::Save(FixtureConfig::from_port(42432).unwrap())).unwrap(),second);
        assert_eq!(fs::read(dir.join("templates.previous")).unwrap(),prior);
        fs::remove_file(dir.join("templates")).unwrap();
        assert_eq!(store.load(),Err(LocalError::MissingCurrent));
        assert_eq!(store.restore_remembered(&remembered),Err(LocalError::MissingCurrent));
        let review=store.review_recovery().unwrap();
        assert_eq!(review.kind(),RecoveryKind::Missing);
        assert_eq!(review.ports(),&[42431]);
        assert!(!dir.join("templates").exists());
        fs::write(dir.join("templates.previous"),b"WEAVE_LOCAL_TEMPLATES_V1\n42433\n").unwrap();
        assert_eq!(store.restore_recovery(&review),Err(LocalError::Conflict));
        assert!(!dir.join("templates").exists());
        fs::write(dir.join("templates.previous"),&prior).unwrap();
        let review=store.review_recovery().unwrap();
        let record=fs::read(dir.join("remembered-selection")).unwrap();
        fs::write(dir.join("remembered-selection"),b"WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n").unwrap();
        assert_eq!(store.restore_recovery(&review),Err(LocalError::Conflict));
        assert!(!dir.join("templates").exists());
        fs::write(dir.join("remembered-selection"),record).unwrap();
        let review=store.review_recovery().unwrap();
        let (restored,selection)=store.restore_recovery(&review).unwrap();
        assert_eq!(restored,first);
        assert_eq!(selection.port(),None);
        assert_eq!(store.restore_remembered(&selection),Ok(None));
        assert_eq!(fs::read(dir.join("templates.previous")).unwrap(),prior);
        assert_eq!(store.restore_recovery(&review),Err(LocalError::Conflict));

        let broken=b"bad synthetic template";
        fs::write(dir.join("templates"),broken).unwrap();
        assert_eq!(store.load(),Err(LocalError::Format));
        let review=store.review_recovery().unwrap();
        assert_eq!(review.kind(),RecoveryKind::Corrupt);
        fs::write(dir.join("templates"),b"changed synthetic template").unwrap();
        assert_eq!(store.restore_recovery(&review),Err(LocalError::Conflict));
        fs::write(dir.join("templates"),broken).unwrap();
        let review=store.review_recovery().unwrap();
        let (restored,_)=store.restore_recovery(&review).unwrap();
        assert_eq!(restored,first);
        let archives:Vec<_>=fs::read_dir(&dir).unwrap().filter_map(|e|e.ok())
            .filter(|e|e.file_name().to_string_lossy().starts_with("templates.corrupt-")).collect();
        assert_eq!(archives.len(),1);
        assert_eq!(fs::read(archives[0].path()).unwrap(),broken);
        assert_eq!(fs::metadata(archives[0].path()).unwrap().mode()&0o777,0o600);
        fs::remove_file(dir.join("templates")).unwrap();
        let outside=root.0.join("outside-prior");
        fs::rename(dir.join("templates.previous"),&outside).unwrap();
        symlink(&outside,dir.join("templates.previous")).unwrap();
        assert_eq!(store.load(),Err(LocalError::UnsafePath));
        assert_eq!(store.review_recovery(),Err(LocalError::UnsafePath));
        assert_eq!(fs::read(&outside).unwrap(),prior);
        assert!(!dir.join("templates").exists());
    }

    #[test]
    fn portable_template_backup_exact_review_merge_and_export(){
        use crate::fixture_config::FixtureConfig;
        use TemplateExportError::{Snapshot,Destination};
        let root=TestDir::new();
        let app=root.0.join("app");
        let dir=app.join("typed");
        let store=TemplateStore::new(dir.clone()).unwrap();
        let empty=store.load().unwrap();
        let data=b"WEAVE_LOCAL_TEMPLATES_V1\n42431\n42432\n";
        let imported=TemplateBackup::parse(data).unwrap();
        assert_eq!(imported.ports(),&[42431,42432]);
        for bad in [b"WEAVE_LOCAL_TEMPLATES_V1\n42432\n42431\n".as_slice(),b"WEAVE_LOCAL_TEMPLATES_V1\n42431\n42431\n",b"WEAVE_LOCAL_TEMPLATES_V1\n0\n",b"WEAVE_LOCAL_TEMPLATES_V1\npassword: demo\n",b"WEAVE_LOCAL_TEMPLATES_V1\n42431"]{
            assert_eq!(TemplateBackup::parse(bad),Err(LocalError::Format));
        }
        assert_eq!(TemplateBackup::parse(&vec![b'x';TEMPLATE_BACKUP_MAX_BYTES+1]),Err(LocalError::TooLarge));
        let review=store.review_backup(&empty,imported.clone()).unwrap();
        assert_eq!(review.additions(),&[42431,42432]);assert_eq!(review.duplicates(),0);
        assert!(!dir.exists(),"review cannot create data or lock");
        let saved=store.merge_backup(&review).unwrap();
        assert_eq!(saved.ports(),&[42431,42432]);
        assert_eq!(fs::read(dir.join("templates")).unwrap(),data);
        assert_eq!(fs::metadata(dir.join("templates")).unwrap().mode()&0o777,0o600);
        assert_eq!(store.merge_backup(&review),Err(LocalError::Conflict));
        let no_op=store.review_backup(&saved,imported).unwrap();
        let inode=fs::metadata(dir.join("templates")).unwrap().ino();
        assert!(no_op.additions().is_empty()&&no_op.duplicates()==2);
        assert_eq!(store.merge_backup(&no_op).unwrap(),saved);
        assert_eq!(fs::metadata(dir.join("templates")).unwrap().ino(),inode);
        let target=root.0.join("backup.txt");
        assert_eq!(store.checked_export_backup(&empty,&target),Err(Snapshot(LocalError::Conflict)));
        assert!(!target.exists());
        assert_eq!(store.checked_export_backup(&saved,&app.join("backup.txt")),Err(Destination(LocalError::UnsafePath)));
        store.checked_export_backup(&saved,&target).unwrap();
        assert_eq!(fs::read(&target).unwrap(),data);
        assert_eq!(fs::metadata(&target).unwrap().mode()&0o777,0o600);
        assert_eq!(store.checked_export_backup(&saved,&target),Err(Destination(LocalError::AlreadyExists)));
        let mixed=TemplateBackup::parse(b"WEAVE_LOCAL_TEMPLATES_V1\n42432\n42433\n").unwrap();
        let review=store.review_backup(&saved,mixed.clone()).unwrap();
        assert_eq!(review.additions(),&[42433]);assert_eq!(review.duplicates(),1);
        let outside=store.mutate(&saved,TemplateMutation::Save(FixtureConfig::from_port(42434).unwrap())).unwrap();
        assert_eq!(store.merge_backup(&review),Err(LocalError::Conflict));
        assert_eq!(store.load().unwrap(),outside);
        let review=store.review_backup(&outside,mixed).unwrap();
        let merged=store.merge_backup(&review).unwrap();
        assert_eq!(merged.ports(),&[42431,42432,42433,42434]);
        assert_eq!(fs::read(&target).unwrap(),data);
        assert!(!dir.join("remembered-selection").exists());
        let mut full=format!("{TEMPLATE_MAGIC}\n");
        for port in 1..=MAX_ENTRIES{full.push_str(&format!("{port}\n"));}
        let full=TemplateBackup::parse(full.as_bytes()).unwrap();
        assert_eq!(store.review_backup(&merged,full),Err(LocalError::Capacity));
    }

    #[test]
    fn separate_template_store_cas_and_rollback_compatibility() {
        use crate::fixture_config::FixtureConfig;
        let root=TestDir::new();
        let labels=root.store();
        let old=labels.load().unwrap();
        let mut catalog=old.catalog().clone();
        catalog.add("既有资料").unwrap();
        labels.commit(&old,&catalog).unwrap();
        let unchanged=fs::read(labels.directory.join("catalog")).unwrap();
        let dir=root.0.join("typed");
        let store=TemplateStore::new(dir.clone()).unwrap();
        let initial=store.load().unwrap();
        assert!(initial.ports().is_empty() && !dir.exists());
        assert_eq!(store.mutate(&initial,TemplateMutation::Delete(42424)),Err(LocalError::MissingEntry));
        assert!(!dir.exists());
        let typed=FixtureConfig::from_port(42424).unwrap();
        let saved=store.mutate(&initial,TemplateMutation::Save(typed)).unwrap();
        assert_eq!(saved.ports(),&[42424]);
        assert_eq!(fs::read(dir.join("templates")).unwrap(),b"WEAVE_LOCAL_TEMPLATES_V1\n42424\n");
        assert_eq!(fs::metadata(&dir).unwrap().mode()&0o777,0o700);
        assert_eq!(fs::metadata(dir.join("templates")).unwrap().mode()&0o777,0o600);
        assert_eq!(store.mutate(&initial,TemplateMutation::Save(typed)),Err(LocalError::Conflict));
        assert_eq!(store.mutate(&saved,TemplateMutation::Save(typed)).unwrap(),saved);
        let restarted=TemplateStore::new(dir.clone()).unwrap();
        assert_eq!(restarted.load().unwrap(),saved);
        let exact_before=fs::read(dir.join("templates")).unwrap();
        assert_eq!(restarted.reviewed_template(&saved,42424),Ok(typed));
        assert_eq!(restarted.reviewed_template(&saved,12345),Err(LocalError::MissingEntry));
        assert_eq!(fs::read(dir.join("templates")).unwrap(),exact_before);
        let newer=restarted.mutate(&saved,TemplateMutation::Save(FixtureConfig::from_port(12345).unwrap())).unwrap();
        assert_eq!(newer.ports(),&[12345,42424]);
        assert_eq!(restarted.reviewed_template(&saved,42424),Err(LocalError::Conflict));
        assert_eq!(store.mutate(&saved,TemplateMutation::Delete(42424)),Err(LocalError::Conflict));
        let lock=TemplateStore::acquire(&LocalStore::open(dir.clone()).unwrap()).unwrap();
        assert_eq!(restarted.mutate(&newer,TemplateMutation::Delete(42424)),Err(LocalError::Busy));
        drop(lock);
        let final_state=restarted.mutate(&newer,TemplateMutation::Delete(42424)).unwrap();
        assert_eq!(final_state.ports(),&[12345]);
        assert_eq!(restarted.reviewed_template(&newer,42424),Err(LocalError::Conflict));
        assert_eq!(restarted.reviewed_template(&final_state,42424),Err(LocalError::MissingEntry));
        let empty=restarted.mutate(&final_state,TemplateMutation::Delete(12345)).unwrap();
        assert!(empty.ports().is_empty());
        assert_eq!(fs::read(dir.join("templates")).unwrap(),b"WEAVE_LOCAL_TEMPLATES_V1\n");
        assert_eq!(fs::read(labels.directory.join("catalog")).unwrap(),unchanged);
    }
    #[test]
    fn remembered_template_opt_in_exact_restart_stale_forget(){
        use crate::fixture_config::FixtureConfig;
        let root=TestDir::new();let dir=root.0.join("remembered");
        let store=TemplateStore::new(dir.clone()).unwrap();
        let empty=store.load().unwrap();let absent=store.load_remembered().unwrap();
        assert_eq!(absent.port(),None);assert_eq!(store.restore_remembered(&absent).unwrap(),None);
        assert_eq!(store.forget_remembered(&absent).unwrap(),absent);
        assert!(!dir.exists());
        let typed=FixtureConfig::from_port(42424).unwrap();
        let saved=store.mutate(&empty,TemplateMutation::Save(typed)).unwrap();
        let path=dir.join("remembered-selection");
        assert!(!path.exists());
        assert_eq!(store.remember_template(&absent,&empty,42424),Err(LocalError::Conflict));
        assert_eq!(store.remember_template(&absent,&saved,42),Err(LocalError::MissingEntry));
        let remembered=store.remember_template(&absent,&saved,42424).unwrap();
        let exact=fs::read(&path).unwrap();
        assert_eq!(exact,b"WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n42424\nWEAVE_LOCAL_TEMPLATES_V1\n42424\n");
        assert_eq!(fs::metadata(&path).unwrap().mode()&0o777,0o600);
        assert_eq!(store.restore_remembered(&absent),Err(LocalError::Conflict));
        let restarted=TemplateStore::new(dir.clone()).unwrap();
        assert_eq!(restarted.load_remembered().unwrap(),remembered);
        assert_eq!(restarted.restore_remembered(&remembered).unwrap(),Some((saved.clone(),typed)));
        assert_eq!(restarted.load().unwrap(),saved);
        let newer=restarted.mutate(&saved,TemplateMutation::Save(FixtureConfig::from_port(42425).unwrap())).unwrap();
        assert_eq!(restarted.restore_remembered(&remembered),Err(LocalError::Conflict));
        assert_eq!(fs::read(&path).unwrap(),exact);
        assert_eq!(restarted.remember_template(&absent,&newer,42425),Err(LocalError::Conflict));
        let replacement=restarted.remember_template(&remembered,&newer,42425).unwrap();
        assert_eq!(replacement.port(),Some(42425));
        assert_eq!(restarted.forget_remembered(&remembered),Err(LocalError::Conflict));
        let lock=TemplateStore::acquire(&LocalStore::open(dir.clone()).unwrap()).unwrap();
        assert_eq!(restarted.forget_remembered(&replacement),Err(LocalError::Busy));drop(lock);
        let forgotten=restarted.forget_remembered(&replacement).unwrap();
        assert_eq!(forgotten.port(),None);
        assert_eq!(fs::read(&path).unwrap(),b"WEAVE_LOCAL_REMEMBERED_SELECTION_V1\n");
        assert_eq!(restarted.restore_remembered(&forgotten).unwrap(),None);
        assert_eq!(restarted.load().unwrap(),newer);
        fs::remove_file(&path).unwrap();
        let outside=root.0.join("outside");fs::write(&outside,b"do not touch").unwrap();symlink(&outside,&path).unwrap();
        assert_eq!(restarted.load_remembered(),Err(LocalError::UnsafePath));
        assert_eq!(restarted.forget_remembered(&forgotten),Err(LocalError::UnsafePath));
        assert_eq!(fs::read(&outside).unwrap(),b"do not touch");
    }
    #[test]
    fn typed_port_export_exact_private_no_overwrite_and_roundtrip(){
        use crate::fixture_config::FixtureConfig;
        use TemplateExportError::{Snapshot,Destination};
        let root=TestDir::new();
        let app=root.0.join("app");fs::create_dir(&app).unwrap();
        let dir=app.join("template-data");
        let out=root.0.join("exports");fs::create_dir(&out).unwrap();
        let store=TemplateStore::new(dir.clone()).unwrap();
        let empty=store.load().unwrap();let target=out.join("direct.yaml");
        assert_eq!(store.checked_export_template(&empty,42424,&target),Err(Snapshot(LocalError::MissingEntry)));
        assert!(!dir.exists()&&!target.exists());
        let typed=FixtureConfig::from_port(42424).unwrap();
        let saved=store.mutate(&empty,TemplateMutation::Save(typed)).unwrap();
        assert_eq!(store.checked_export_template(&empty,42424,&target),Err(Snapshot(LocalError::Conflict)));
        assert_eq!(store.checked_export_template(&saved,42,&target),Err(Snapshot(LocalError::MissingEntry)));
        assert!(!target.exists());
        assert_eq!(store.checked_export_template(&saved,42424,&app.join("unexpected.yaml")),Err(Destination(LocalError::UnsafePath)));
        assert!(!app.join("unexpected.yaml").exists());
        let lock=TemplateStore::acquire(&LocalStore::open(dir.clone()).unwrap()).unwrap();
        assert_eq!(store.checked_export_template(&saved,42424,&target),Err(Snapshot(LocalError::Busy)));
        drop(lock);
        assert!(!target.exists());
        let protected=out.join("protected.yaml");
        fs::write(&protected,b"preserve").unwrap();
        assert_eq!(store.checked_export_template(&saved,42424,&protected),Err(Destination(LocalError::AlreadyExists)));
        let link=out.join("link.yaml");symlink(&protected,&link).unwrap();
        assert_eq!(store.checked_export_template(&saved,42424,&link),Err(Destination(LocalError::AlreadyExists)));
        assert_eq!(fs::read(&protected).unwrap(),b"preserve");
        let unsafe_dir=root.0.join("unsafe");fs::create_dir(&unsafe_dir).unwrap();
        fs::set_permissions(&unsafe_dir,fs::Permissions::from_mode(0o777)).unwrap();
        assert_eq!(store.checked_export_template(&saved,42424,&unsafe_dir.join("bad.yaml")),Err(Destination(LocalError::UnsafePath)));
        let alias=root.0.join("alias");symlink(&out,&alias).unwrap();
        assert_eq!(store.checked_export_template(&saved,42424,&alias.join("wrong.yaml")),Err(Destination(LocalError::UnsafePath)));
        store.checked_export_template(&saved,42424,&target).unwrap();
        let bytes=fs::read(&target).unwrap();
        assert_eq!(bytes,typed.encode().into_bytes());
        assert_eq!(fs::metadata(&target).unwrap().mode()&0o777,0o600);
        assert_eq!(FixtureConfig::parse_local_import(&bytes),Ok(typed));
        assert_eq!(store.checked_export_template(&saved,42424,&target),Err(Destination(LocalError::AlreadyExists)));
        assert_eq!(fs::read(&target).unwrap(),bytes);
        assert_eq!(store.load().unwrap(),saved);
        assert!(!fs::read_dir(&out).unwrap().any(|entry|entry.unwrap().file_name().to_string_lossy().starts_with(".weave-")));
    }
    #[test]
    fn typed_port_replace_atomic_cas_and_duplicate_refusal(){
        use crate::fixture_config::FixtureConfig;
        let root=TestDir::new();
        let dir=root.0.join("typed-replace");
        let store=TemplateStore::new(dir.clone()).unwrap();
        let typed=|port|FixtureConfig::from_port(port).unwrap();
        let empty=store.load().unwrap();
        assert_eq!(store.mutate(&empty,TemplateMutation::Replace{old:10,new:typed(11)}),Err(LocalError::MissingEntry));
        assert!(!dir.exists());
        let first=store.mutate(&empty,TemplateMutation::Save(typed(10))).unwrap();
        let both=store.mutate(&first,TemplateMutation::Save(typed(20))).unwrap();
        let bytes=fs::read(dir.join("templates")).unwrap();
        assert_eq!(store.mutate(&both,TemplateMutation::Replace{old:10,new:typed(20)}),Err(LocalError::Duplicate));
        assert_eq!(store.mutate(&both,TemplateMutation::Replace{old:11,new:typed(30)}),Err(LocalError::MissingEntry));
        assert_eq!(store.mutate(&first,TemplateMutation::Replace{old:10,new:typed(30)}),Err(LocalError::Conflict));
        assert_eq!(store.mutate(&both,TemplateMutation::Replace{old:10,new:typed(10)}).unwrap(),both);
        assert_eq!(fs::read(dir.join("templates")).unwrap(),bytes);
        let lock=TemplateStore::acquire(&LocalStore::open(dir.clone()).unwrap()).unwrap();
        assert_eq!(store.mutate(&both,TemplateMutation::Replace{old:10,new:typed(30)}),Err(LocalError::Busy));
        drop(lock);
        let changed=store.mutate(&both,TemplateMutation::Replace{old:10,new:typed(30)}).unwrap();
        assert_eq!(changed.ports(),&[20,30]);
        assert_eq!(fs::read(dir.join("templates")).unwrap(),b"WEAVE_LOCAL_TEMPLATES_V1\n20\n30\n");
        assert_eq!(store.reviewed_template(&both,10),Err(LocalError::Conflict));
        assert_eq!(store.reviewed_template(&changed,10),Err(LocalError::MissingEntry));
        assert_eq!(store.reviewed_template(&changed,30).unwrap(),typed(30));
        assert_eq!(TemplateStore::new(dir).unwrap().load().unwrap(),changed);
    }
    #[test]
    fn separate_template_store_refuses_unsafe_or_corrupt_files() {
        use crate::fixture_config::FixtureConfig;
        let root=TestDir::new();
        let dir=root.0.join("typed");
        let store=TemplateStore::new(dir.clone()).unwrap();
        let initial=store.load().unwrap();
        let save=TemplateMutation::Save(FixtureConfig::from_port(5).unwrap());
        let saved=store.mutate(&initial,save).unwrap();
        let path=dir.join("templates");
        for data in ["WEAVE_LOCAL_TEMPLATES_V1\n00\n","WEAVE_LOCAL_TEMPLATES_V1\n9\n1\n",
                     "WEAVE_LOCAL_TEMPLATES_V1\n1\n1\n","WEAVE_LOCAL_TEMPLATES_V1\nsecret\n"] {
            fs::write(&path,data).unwrap();
            assert_eq!(store.load(),Err(LocalError::Format));
            assert_eq!(store.mutate(&saved,save),Err(LocalError::Format));
            assert_eq!(fs::read_to_string(&path).unwrap(),data);
        }
        fs::write(&path,saved.bytes.as_ref().unwrap()).unwrap();
        let external=root.0.join("external");
        fs::rename(&path,&external).unwrap();
        symlink(&external,&path).unwrap();
        assert_eq!(store.load(),Err(LocalError::UnsafePath));
        fs::remove_file(&path).unwrap();
        fs::hard_link(&external,&path).unwrap();
        assert_eq!(store.load(),Err(LocalError::UnsafePath));
        fs::remove_file(&path).unwrap();
        fs::rename(&external,&path).unwrap();
        let lock=dir.join("write.lock");
        fs::remove_file(&lock).unwrap();
        symlink(&path,&lock).unwrap();
        assert_eq!(store.mutate(&saved,save),Err(LocalError::UnsafePath));
        assert_eq!(fs::read(&path).unwrap(),saved.bytes.unwrap());
    }

    #[test]
    fn labels_add_rename_remove_preserve_identity() {
        let mut c = Catalog::default();
        let a = c.add("本地 A").unwrap();
        let b = c.add("本地 B").unwrap();
        c.rename(a, "我的项目").unwrap();
        c.remove(b).unwrap();
        let next = c.add("本地 C").unwrap();
        assert_eq!(c.entries()[0].id(), a);
        assert!(next > b);
        assert_eq!(Catalog::parse(&c.serialize()).unwrap(), c);
    }
    #[test]
    fn rejected_input_never_partially_changes_catalog() {
        let mut c = Catalog::default();
        c.add("已有").unwrap();
        let snapshot = c.clone();
        for text in [
            "missing header\nA", "WEAVE_LOCAL_LABELS_V1\nA\nhttps://example.invalid",
            "WEAVE_LOCAL_LABELS_V1\nA\na", "WEAVE_LOCAL_LABELS_V1\nA\n已有",
            "WEAVE_LOCAL_LABELS_V1\nA\n", "WEAVE_LOCAL_LABELS_V1\n",
        ] {
            if text == "WEAVE_LOCAL_LABELS_V1\nA\n" {
                assert_eq!(c.import_preview(text).unwrap().entries().len(), 2);
            } else { assert!(c.import_preview(text).is_err()); }
            assert_eq!(c, snapshot);
        }
        for name in ["a:b", "user@example.invalid", "x/y", "foo.bar", "a\tb", "a\u{202e}b"] {
            assert_eq!(c.add(name), Err(LocalError::InvalidName));
        }
    }
    #[test]
    fn capacity_and_export_round_trip() {
        let mut c = Catalog::default();
        for i in 0..MAX_ENTRIES { c.add(&format!("Label {i}")).unwrap(); }
        assert_eq!(c.add("overflow"), Err(LocalError::Capacity));
        let fresh = Catalog::default().import_preview(&c.export_labels()).unwrap();
        assert_eq!(fresh, c);
        assert_eq!(Catalog::default().import_preview(&"x".repeat(MAX_BYTES + 1)), Err(LocalError::TooLarge));
    }
    #[test]
    fn reviewed_import_accounts_for_every_line_and_never_replaces() {
        let mut c = Catalog::default();
        let original = c.add("Existing").unwrap();
        let review = c.review_import("\u{feff}WEAVE_LOCAL_LABELS_V1\r\nexisting\r\nNew Label\r\nnew label\r\nExisting\r\n").unwrap();
        assert_eq!(review.added(), 1);
        assert_eq!(review.rows.iter().map(|r|r.disposition).collect::<Vec<_>>(), [
            ImportDisposition::AlreadyPresent, ImportDisposition::Add,
            ImportDisposition::RepeatedInput, ImportDisposition::RepeatedInput]);
        assert_eq!(review.candidate.entries()[0].id(), original);
        assert_eq!(c.entries().len(), 1);
        assert_eq!(review.candidate.entries()[1].name(), "New Label");
        assert_eq!(c.review_import("WEAVE_LOCAL_LABELS_V1\nNew\nhttps://example.invalid"), Err(ImportError {
            line: Some(3), reason: LocalError::InvalidName }));
        assert_eq!(c.entries().len(), 1);
        assert_eq!(c.review_import("WEAVE_LOCAL_LABELS_V1\n").unwrap().added(), 0);
        assert_eq!(c.review_import(&format!("WEAVE_LOCAL_LABELS_V1\n{}", "Existing\n".repeat(MAX_ENTRIES+1))),
            Err(ImportError{line:Some(MAX_ENTRIES+2),reason:LocalError::Capacity}));
    }
    #[test]
    fn selected_local_files_round_trip_and_refuse_unsafe_or_existing_targets() {
        let dir = TestDir::new();
        let mut c = Catalog::default();
        c.add("文件 样例").unwrap();
        let output = dir.0.join("label file.txt");
        export_label_file(&output, &c).unwrap();
        let bytes = fs::read(&output).unwrap();
        assert_eq!(fs::metadata(&output).unwrap().mode() & 0o777, 0o600);
        assert_eq!(Catalog::default().review_import(&read_label_file(&output).unwrap()).unwrap().candidate, c);
        assert_eq!(export_label_file(&output, &Catalog::default()), Err(LocalError::AlreadyExists));
        assert_eq!(fs::read(&output).unwrap(), bytes);
        let link=dir.0.join("link");
        symlink(&output,&link).unwrap();
        assert_eq!(read_label_file(&link), Err(LocalError::UnsafePath));
        assert_eq!(export_label_file(&link, &c), Err(LocalError::AlreadyExists));
        assert_eq!(read_label_file(&dir.0), Err(LocalError::UnsafePath));
        let large=dir.0.join("large");
        fs::write(&large, vec![b'a'; MAX_BYTES+1]).unwrap();
        assert_eq!(read_label_file(&large), Err(LocalError::TooLarge));
        let invalid=dir.0.join("invalid");
        fs::write(&invalid, [0xff]).unwrap();
        assert_eq!(read_label_file(&invalid), Err(LocalError::Format));
        assert!(fs::read_dir(&dir.0).unwrap().all(|e|!e.unwrap().file_name().to_string_lossy().starts_with(".weave-labels-")));
    }
    #[test]
    fn malformed_storage_is_rejected() {
        for raw in [
            b"WEAVE_LOCAL_CATALOG_V1\n1001\n1000\tA\n1000\tB\n".as_slice(),
            b"WEAVE_LOCAL_CATALOG_V1\n1001\n1001\tA\n".as_slice(),
            b"WEAVE_LOCAL_CATALOG_V1\n999\n".as_slice(),
            b"WEAVE_LOCAL_CATALOG_V1\n1001\n1000\tA".as_slice(),
            b"WEAVE_LOCAL_CATALOG_V1\n1002\n1000\tA\n1001\ta\n".as_slice(),
            b"\xff".as_slice(),
        ] { assert!(Catalog::parse(raw).is_err()); }
    }
    #[test]
    fn private_mode_atomic_reopen_and_conflict() {
        let dir = TestDir::new();
        let store = dir.store();
        let old = store.load().unwrap();
        let mut c = old.catalog().clone();
        c.add("首份本地资料").unwrap();
        let first = store.commit(&old, &c).unwrap();
        assert_eq!(fs::metadata(store.directory.clone()).unwrap().mode() & 0o777, 0o700);
        assert_eq!(fs::metadata(store.directory.join("catalog")).unwrap().mode() & 0o777, 0o600);
        c.add("第二份").unwrap();
        let second = store.commit(&first, &c).unwrap();
        assert_eq!(dir.store().load().unwrap(), second);
        assert_eq!(store.commit(&old, &c), Err(LocalError::Conflict));
        assert_eq!(fs::read(store.directory.join("catalog.previous")).unwrap(), first.bytes.unwrap());
    }
    #[test]
    fn rejects_symlinks_shared_or_hardlinked_files() {
        let dir = TestDir::new();
        let store = dir.store();
        let target = dir.0.join("other");
        fs::write(&target, b"do not touch").unwrap();
        let catalog = store.directory.join("catalog");
        symlink(&target, &catalog).unwrap();
        assert_eq!(store.load(), Err(LocalError::UnsafePath));
        assert_eq!(fs::read(&target).unwrap(), b"do not touch");
        fs::remove_file(&catalog).unwrap();
        fs::hard_link(&target, &catalog).unwrap();
        fs::set_permissions(&catalog, fs::Permissions::from_mode(0o600)).unwrap();
        assert_eq!(store.load(), Err(LocalError::UnsafePath));
        fs::remove_file(&catalog).unwrap();
        fs::write(&catalog, b"invalid").unwrap();
        fs::set_permissions(&catalog, fs::Permissions::from_mode(0o644)).unwrap();
        assert_eq!(store.load(), Err(LocalError::UnsafePath));
        fs::set_permissions(&store.directory, fs::Permissions::from_mode(0o755)).unwrap();
        assert_eq!(store.load(), Err(LocalError::UnsafePath));
    }
    #[test]
    fn explicit_recovery_preserves_corrupt_original_and_backup() {
        let dir = TestDir::new();
        let store = dir.store();
        let original = store.load().unwrap();
        let mut c = Catalog::default();
        c.add("A").unwrap();
        let first = store.commit(&original, &c).unwrap();
        c.add("B").unwrap();
        let second = store.commit(&first, &c).unwrap();
        assert_eq!(store.review_recovery(), Err(LocalError::NotCorrupt));
        fs::write(store.directory.join("catalog"), b"broken sample").unwrap();
        assert_eq!(store.load(), Err(LocalError::Format));
        assert_eq!(store.commit(&second, &c), Err(LocalError::Format));
        let reviewed = store.review_recovery().unwrap();
        assert_eq!(reviewed.kind(), RecoveryKind::Corrupt);
        assert_eq!(reviewed.entries()[0].name(), "A");
        assert_eq!(fs::read(store.directory.join("catalog")).unwrap(), b"broken sample");
        let restored = store.restore_recovery(&reviewed).unwrap();
        assert_eq!(restored, first);
        assert_eq!(fs::read(store.directory.join("catalog.previous")).unwrap(), first.bytes.unwrap());
        let archives: Vec<_> = fs::read_dir(&store.directory).unwrap().filter_map(|e| e.ok())
            .filter(|e| e.file_name().to_string_lossy().starts_with("catalog.corrupt-")).collect();
        assert_eq!(archives.len(), 1);
        assert_eq!(fs::read(archives[0].path()).unwrap(), b"broken sample");
        assert_eq!(fs::metadata(archives[0].path()).unwrap().mode() & 0o777, 0o600);
    }
    #[test]
    fn lock_contention_leaves_existing_data() {
        let dir = TestDir::new();
        let store = dir.store();
        let snapshot = store.load().unwrap();
        let mut c = snapshot.catalog().clone();
        c.add("A").unwrap();
        let lock = store.acquire().unwrap();
        assert_eq!(store.commit(&snapshot, &c), Err(LocalError::Busy));
        assert_eq!(store.load().unwrap(), snapshot);
        drop(lock);
        assert_eq!(store.commit(&snapshot, &c).unwrap().catalog(), &c);
    }
}

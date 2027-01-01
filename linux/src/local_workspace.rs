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
    InvalidName, IdExhausted, MissingEntry, NoBackup, NotCorrupt, AlreadyExists, ExportUnconfirmed,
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
            Self::AlreadyExists => "目标文件已存在，未覆盖任何内容",
            Self::ExportUnconfirmed => "导出文件可能已创建，但完成状态未确认；未覆盖原有文件",
        }
    }
}

type Result<T> = std::result::Result<T, LocalError>;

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
pub fn export_label_file(path: &Path, catalog: &Catalog) -> Result<()> {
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
    let temp = parent.join(format!(".weave-labels-{}-{}", std::process::id(), TEMP_NO.fetch_add(1, Ordering::Relaxed)));
    let mut file = OpenOptions::new().write(true).create_new(true).mode(0o600)
        .open(&temp).map_err(|_| LocalError::Io)?;
    let result = file.write_all(catalog.export_labels().as_bytes()).and_then(|_| file.sync_all())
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
        Snapshot::from_bytes(self.read_private("catalog")?)
    }
    pub fn commit(&self, expected: &Snapshot, candidate: &Catalog) -> Result<Snapshot> {
        let _lock = self.acquire()?;
        let current = self.load()?;
        if &current != expected { return Err(LocalError::Conflict); }
        if candidate == current.catalog() { return Ok(current); }
        let data = candidate.serialize();
        if Catalog::parse(&data)? != *candidate { return Err(LocalError::Format); }
        if let Some(bytes) = current.bytes.as_deref() {
            self.write_atomic("catalog.previous", bytes)?;
        }
        self.write_atomic("catalog", &data)?;
        self.load()
    }
    /// Recovery is explicit. The invalid current data is preserved locally
    /// before replacement. Unsafe paths and oversized data remain untouched.
    pub fn recover_previous(&self) -> Result<Snapshot> {
        let _lock = self.acquire()?;
        let current = self.read_private("catalog")?.ok_or(LocalError::NotCorrupt)?;
        if Catalog::parse(&current).is_ok() { return Err(LocalError::NotCorrupt); }
        let backup = self.read_private("catalog.previous")?.ok_or(LocalError::NoBackup)?;
        Catalog::parse(&backup).map_err(|_| LocalError::NoBackup)?;
        let archive = format!("catalog.corrupt-{}-{}", std::process::id(), TEMP_NO.fetch_add(1, Ordering::Relaxed));
        self.new_private(&archive, &current)?;
        self.sync_directory()?;
        self.write_atomic("catalog", &backup)?;
        self.load()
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
        assert_eq!(store.recover_previous(), Err(LocalError::NotCorrupt));
        fs::write(store.directory.join("catalog"), b"broken sample").unwrap();
        assert_eq!(store.load(), Err(LocalError::Format));
        assert_eq!(store.commit(&second, &c), Err(LocalError::Format));
        let restored = store.recover_previous().unwrap();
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

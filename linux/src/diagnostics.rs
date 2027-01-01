//! Bounded, typed local diagnostic history. No arbitrary strings, identifiers,
//! configuration contents, paths, network data or timestamps can enter it.
use std::collections::VecDeque;

pub const MAX_EVENTS: usize = 16;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DiagnosticEvent {
    SessionOpened,
    SelectionChanged,
    DemoReady,
    DemoCheckFailed,
    DemoCheckPassed,
    DemoStopped,
    PreferencesSaved,
    PreferencesSaveFailed,
    PreferencesLoaded,
    PreferencesInvalid,
    PreferencesRecovered,
}
impl DiagnosticEvent {
    pub const fn text(self) -> &'static str {
        match self {
            Self::SessionOpened => "本地界面已启动",
            Self::SelectionChanged => "演示项目选择已变更",
            Self::DemoReady => "演示运行时就绪；没有真实连接",
            Self::DemoCheckFailed => "模拟核验未通过；可重新核验",
            Self::DemoCheckPassed => "模拟核验通过；不是网络可达性证明",
            Self::DemoStopped => "演示已停止",
            Self::PreferencesSaved => "外观设置保存成功",
            Self::PreferencesSaveFailed => "设置保存未确认；请检查本地设置",
            Self::PreferencesLoaded => "已载入本地外观设置",
            Self::PreferencesInvalid => "本地设置不可读取；保留原文件",
            Self::PreferencesRecovered => "已保留损坏旧设置并修复",
        }
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DisplayKind { X11, Wayland, Other }
impl DisplayKind {
    pub const fn text(self) -> &'static str {
        match self { Self::X11 => "X11", Self::Wayland => "Wayland", Self::Other => "其他或未知" }
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RendererKind { Cairo, Gl, Vulkan, Other }
impl RendererKind {
    pub const fn text(self) -> &'static str {
        match self { Self::Cairo => "Cairo", Self::Gl => "OpenGL", Self::Vulkan => "Vulkan", Self::Other => "其他或未知" }
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PreferenceHealth { Unconfigured, Readable, Invalid }
impl PreferenceHealth {
    pub const fn text(self) -> &'static str {
        match self { Self::Unconfigured => "尚未设置", Self::Readable => "可读取", Self::Invalid => "不可读取；未自动覆盖" }
    }
}
#[derive(Clone, Debug, Default)]
pub struct Journal {
    entries: VecDeque<DiagnosticEvent>,
}
impl Journal {
    pub fn record(&mut self, event: DiagnosticEvent) {
        if self.entries.len() == MAX_EVENTS { self.entries.pop_front(); }
        self.entries.push_back(event);
    }
    pub fn clear(&mut self) { self.entries.clear(); }
    pub fn events(&self) -> impl DoubleEndedIterator<Item = DiagnosticEvent> + '_ {
        self.entries.iter().copied()
    }
    pub fn report(&self, display: DisplayKind, renderer: RendererKind, prefs: PreferenceHealth) -> String {
        let mut lines = vec![
            "Weave Linux — 本地诊断（开发原型）".to_owned(),
            "运行模式：仅本地演示，不检测真实网络".to_owned(),
            format!("桌面显示：{}", display.text()),
            format!("实际渲染：{}", renderer.text()),
            format!("本地设置：{}", prefs.text()),
            format!("本次记录：{}（最多 {} 条）", self.entries.len(), MAX_EVENTS),
        ];
        if self.entries.is_empty() { lines.push("暂无本次记录".into()); }
        for (i, event) in self.events().enumerate() {
            lines.push(format!("{}. {}", i + 1, event.text()));
        }
        lines.join("\n")
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn caps_history_and_keeps_failure_recovery_in_order() {
        let mut journal = Journal::default();
        for _ in 0..20 { journal.record(DiagnosticEvent::SessionOpened); }
        journal.record(DiagnosticEvent::DemoCheckFailed);
        journal.record(DiagnosticEvent::DemoCheckPassed);
        assert_eq!(journal.events().count(), MAX_EVENTS);
        let mut tail = journal.events().rev();
        assert_eq!(tail.next(), Some(DiagnosticEvent::DemoCheckPassed));
        assert_eq!(tail.next(), Some(DiagnosticEvent::DemoCheckFailed));
        let report = journal.report(DisplayKind::Wayland, RendererKind::Cairo, PreferenceHealth::Readable);
        assert!(report.contains("桌面显示：Wayland"));
        assert!(report.contains("实际渲染：Cairo"));
        assert!(report.find("模拟核验未通过") < report.find("模拟核验通过"));
        assert!(report.contains("本次记录：16（最多 16 条）"));
    }
    #[test]
    fn clear_is_empty_and_environment_is_coarse() {
        let mut journal = Journal::default();
        journal.record(DiagnosticEvent::PreferencesInvalid);
        journal.clear();
        let report = journal.report(DisplayKind::Other, RendererKind::Other, PreferenceHealth::Invalid);
        assert!(report.contains("暂无本次记录"));
        assert!(report.contains("不可读取；未自动覆盖"));
        assert!(!report.contains("本地设置不可读取；保留原文件"));
        for forbidden in ["/home/", "https://", "@", "secret", "token"] { assert!(!report.contains(forbidden)); }
    }
}

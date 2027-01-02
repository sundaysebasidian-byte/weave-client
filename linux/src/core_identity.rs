//! Build-pinned public upstream core identity. No I/O or runtime authority.
pub const VERSION: &str = "v1.19.35";
pub const SOURCE_COMMIT: &str = "af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0";

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct CoreIdentity {
    pub arch: &'static str,
    pub bytes: u64,
    pub sha256: &'static str,
    pub elf_machine: u16,
}

pub fn for_arch(arch: &str) -> Option<CoreIdentity> {
    match arch {
        "x86_64" => Some(CoreIdentity {
            arch: "x86_64",
            bytes: 61997182,
            sha256: "183f7f842cd7cd5d545e663c83dfa40af50dd82ed1984670157297ad1f3aa6d4",
            elf_machine: 62,
        }),
        "aarch64" => Some(CoreIdentity {
            arch: "aarch64",
            bytes: 57344126,
            sha256: "482a2c247334e892356598d956d492067d100cc7cc874145b0e0c96e4529db13",
            elf_machine: 183,
        }),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_exact_supported_architectures_have_pinned_identities() {
        let a = for_arch("x86_64").unwrap();
        let b = for_arch("aarch64").unwrap();
        assert_eq!((a.elf_machine, b.elf_machine), (62, 183));
        assert_ne!(a.sha256, b.sha256);
        assert_eq!((a.bytes, b.bytes), (61997182, 57344126));
        assert!(for_arch("amd64").is_none() && for_arch("arm").is_none());
    }
}

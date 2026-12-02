use weave_subscription_envelope::{decode, DecodeError::*};
#[test]
fn contract() {
    for (s, want) in [
        ("", ""),
        ("  ", ""),
        ("TQ", "M"),
        ("TQ=", "M"),
        ("TQ==", "M"),
        ("TU E=", "MA"),
        ("TR", "M"),
        ("TWFu", "Man"),
        ("5Lit5paH", "中文"),
        ("4KC+", "࠾"),
        ("4KC-", "࠾"),
        ("77u/VA==", "\u{feff}T"),
    ] {
        assert_eq!(decode(s).as_deref(), Ok(want), "{s}");
    }
    for ws in [
        9, 10, 11, 12, 13, 28, 29, 30, 31, 32, 160, 5760, 8192, 8202, 8232, 8233, 8239, 8287, 12288,
    ] {
        assert_eq!(
            decode(&format!("T{}Q=", char::from_u32(ws).unwrap())).unwrap(),
            "M"
        );
    }
    for s in [
        "A",
        "=",
        "TT===",
        "TT=T",
        "TWFu=",
        "TWE==",
        "4KC-4KC+",
        "T\u{85}Q",
        "T\u{200b}Q",
        "T\u{feff}Q",
    ] {
        assert_eq!(decode(s), Err(InvalidBase64), "{s}");
    }
    for s in ["//8=", "__8", "wIA=", "7aCA", "9JCAgA==", "4g=="] {
        assert_eq!(decode(s), Err(InvalidUtf8), "{s}");
    }
}

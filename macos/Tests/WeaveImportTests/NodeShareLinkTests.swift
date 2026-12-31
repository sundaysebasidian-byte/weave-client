import Testing
@testable import WeaveImport

private func node(_ link: String) throws -> Fields {
    try #require(try NodeImport.read(link)?.converted.nodes.first)
}

@Test(arguments: [
    "ss://YWVzLTEyOC1nY206cGFzcw@example.com:8388#Tokyo%201",
    "trojan://pass%20word@example.com:443?sni=cdn.example.com#T",
    "vless://11111111-2222-3333-4444-555555555555@example.com:443?security=reality&pbk=abc&sid=01&sni=a.example.com&type=tcp&flow=xtls-rprx-vision&fp=chrome#V",
    "vless://11111111-2222-3333-4444-555555555555@[2001:db8::1]:443?security=tls&type=ws&path=%2Fray&host=cdn.example.com#W",
    "hysteria2://secret@example.com:443?sni=a.example.com&insecure=1&obfs=salamander&obfs-password=x#H",
    "socks5://user:pass@example.com:1080#S",
])
func aSharedNodeReadsBackTheSame(_ link: String) throws {
    let original = try node(link)
    let shared = try #require(NodeShareLink.export(original))
    #expect(try node(shared)["server"] == original["server"])
    #expect(try node(shared)["name"] == original["name"])
}

/// A link that would drop or add a setting is not offered at all.
@Test func aNodeWithSettingsALinkCannotCarryIsNotShared() throws {
    var fields = try node("trojan://p@example.com:443#T")
    fields["dialer-proxy"] = "Entry"
    #expect(NodeShareLink.export(fields) == nil)
    #expect(NodeShareLink.export(["name": "W", "type": "wireguard", "server": "example.com", "port": 51820]) == nil)
}

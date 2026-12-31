import Testing
@testable import WeaveImport

/// JSON is a subset of YAML; the runtime tests read the YAML spelling.
private func parse(_ json: String) throws -> ConfigOverride {
    guard case let .map(root) = try RelaxedJSON.document(json) else { throw ConfigOverride.Problem("YAML") }
    return try ConfigOverride(root) { $0.hasPrefix("https://") || $0.hasPrefix("tls://") }
}

private func problem(_ json: String) -> String? {
    do { _ = try parse(json); return nil } catch { return (error as? ConfigOverride.Problem)?.path }
}

@Test func everySectionIsReadAndTheRestIsNamed() throws {
    let plan = try parse(#"""
    {"unified-delay": false, "keep-alive-interval": 30, "mode": "global", "tun": {"enable": false},
     "dns": {"prefer-h3": true, "use-hosts": false, "enable": false, "fake-ip-filter": ["+.console.example"],
             "nameserver-policy": {"+.corp.example": "https://new.example/dns-query", "+.team.example": ["tls://dns.team.example"]}},
     "hosts": {"nas.example": "192.168.1.9"},
     "proxies": [{"name": "Home", "type": "socks5", "server": "127.0.0.1", "port": 1080}],
     "proxy-groups": [{"name": "Fast", "type": "url-test", "use": ["Airport"], "filter": "(?i)tokyo", "proxies": ["Home"]},
                      {"name": "Everything", "type": "select", "include-all-providers": true, "proxies": ["Fast", "DIRECT", "Family"]}],
     "rule-providers": {"mine": {"type": "inline", "behavior": "domain", "payload": ["+.mine.example"]}},
     "rules": ["RULE-SET,mine,Fast", "DOMAIN-SUFFIX,direct.example,DIRECT", "IP-CIDR,192.0.2.0/24,Everything,no-resolve",
               "AND,((DOMAIN,a.example),(NETWORK,UDP)),REJECT", "DOMAIN-REGEX,^a{1,3}\\.example$,Family", "MATCH,Fast"]}
    """#)
    #expect(plan.ignored == ["mode", "tun", "dns.enable", "rules[5]"])
    #expect(plan.summary.map(\.0) == ["general", "dns", "hosts", "proxies", "proxy-groups", "rule-providers", "rules"])
    #expect(plan.summary.map(\.1) == [2, 5, 1, 1, 2, 1, 5])
    #expect(plan.outerGroups == ["Family"])
    #expect(plan.usedSubscriptions == ["Airport"])
    #expect(plan.usesAllSubscriptions)
    #expect(!plan.needsGeodata)
    #expect(plan.rules.map(\.payload) == ["mine", "direct.example", "192.0.2.0/24", "((DOMAIN,a.example),(NETWORK,UDP))", "^a{1,3}\\.example$"])
    #expect(plan.rules[2].option == "no-resolve")
    #expect(plan.groups[0]["url"] == "https://www.gstatic.com/generate_204")
    #expect(plan.groups[1]["url"] == nil)
}

@Test func problemsNameTheSettingAndNotItsValue() {
    #expect(problem(#"{"unified-delay": "secret"}"#) == "unified-delay")
    #expect(problem(#"{"keep-alive-idle": 1}"#) == "keep-alive-idle")
    #expect(problem(#"{"dns": {"nameserver-policy": {"+.a.example": "192.0.2.1"}}}"#) == "dns.nameserver-policy.+.a.example")
    #expect(problem(#"{"proxy-groups": [{"name": "A", "type": "relay", "proxies": ["DIRECT"]}]}"#) == "proxy-groups[0].type")
    #expect(problem(#"{"rule-providers": {"a": {"type": "http", "behavior": "domain"}}}"#) == "rule-providers.a.type")
    #expect(problem(#"{"proxy-groups": [{"name": "DIRECT", "type": "select", "proxies": ["REJECT"]}]}"#) == "name: DIRECT")
    #expect(problem(#"{"proxies": [{"type": "direct"}]}"#) == "proxies")
}

@Test(arguments: [
    "PROCESS-NAME,com.example,DIRECT", "DOMAIN,a.example", "DOMAIN,a.example,b,DIRECT", "RULE-SET,missing,DIRECT",
    "AND,((PROCESS-NAME,x),(NETWORK,UDP)),DIRECT", "AND,((DOMAIN,a.example),DIRECT", "SUB-RULE,(NETWORK,TCP),x",
    "IP-ASN,13335,DIRECT", "NONSENSE",
])
func rulesThatCannotWorkAreRefused(_ line: String) {
    #expect(problem("{\"rules\": [\"\(line)\"]}")?.hasPrefix("rules[0]") == true)
}

@Test func geodataIsAskedForWhenARuleOrPolicyNeedsIt() throws {
    #expect(try parse(#"{"rules": ["GEOSITE,netflix,DIRECT"]}"#).needsGeodata)
    #expect(try parse(#"{"rules": ["AND,((GEOIP,JP),(NETWORK,UDP)),DIRECT"]}"#).needsGeodata)
    #expect(try parse(#"{"dns": {"nameserver-policy": {"geosite:cn": "https://a.example/dns-query"}}}"#).needsGeodata)
}

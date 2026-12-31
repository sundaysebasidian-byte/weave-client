import Testing
@testable import WeaveImport

@Test func yamlAndPlainListsReadTheSame() throws {
    let yaml = "# list\npayload:\n  - '+.example.com'\n  - \"a.example.org\" # note\n  - +.example.com\n"
    #expect(try RuleSets.parse(yaml, behavior: .domain) == ["+.example.com", "a.example.org"])
    #expect(try RuleSets.parse("+.example.com\r\na.example.org\n// x\n", behavior: .domain) == ["+.example.com", "a.example.org"])
}

@Test func classicalEntriesAreCheckedFieldByField() throws {
    let text = "DOMAIN-SUFFIX,example.com\nip-cidr, 10.0.0.0/8, no-resolve\nDST-PORT,8000-9000\nGEOSITE,geolocation-!cn"
    #expect(try RuleSets.parse(text, behavior: .classical) == ["DOMAIN-SUFFIX,example.com", "IP-CIDR,10.0.0.0/8,no-resolve", "DST-PORT,8000-9000", "GEOSITE,geolocation-!cn"])
    for bad in ["MATCH,DIRECT", "DOMAIN,a.com,DIRECT", "IP-CIDR,1.2.3.4", "DST-PORT,9000-8000", "RULE-SET,x", "PROCESS-NAME,a b"] {
        #expect(throws: (any Error).self) { try RuleSets.parse(bad, behavior: .classical) }
    }
}

@Test func addressListsNeedAPrefixLength() throws {
    #expect(try RuleSets.parse("1.2.3.0/24\n2001:db8::/32", behavior: .ipcidr).count == 2)
    for bad in ["1.2.3.4", "01.2.3.4/8", "1.2.3.4/33", "example.com/8"] {
        #expect(throws: (any Error).self) { try RuleSets.parse(bad, behavior: .ipcidr) }
    }
    #expect(throws: (any Error).self) { try RuleSets.parse("# only comments", behavior: .domain) }
}

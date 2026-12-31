import Testing
@testable import WeaveImport

@Test func combinedRulesCompileToTheCoresLogic() throws {
    let rule = try #require(RouteExpression("(*.example.test | api.test) & tcp & port:443"))
    #expect(rule.core == "AND,((AND,((OR,((AND,((DOMAIN-SUFFIX,example.test),(NOT,((DOMAIN,example.test))))),(DOMAIN,api.test))),(NETWORK,TCP))),(DST-PORT,443))")
    #expect(rule.matches("a.example.test", transport: "tcp", port: 443))
    #expect(rule.matches("api.test", transport: "tcp", port: 443))
    #expect(!rule.matches("example.test", transport: "tcp", port: 443))
    #expect(!rule.matches("api.test", transport: "udp", port: 443))
    #expect(!rule.matches("api.test"))
    let negated = try #require(RouteExpression("!+.example.com"))
    #expect(negated.core == "NOT,((DOMAIN-SUFFIX,example.com))")
    #expect(negated.matches("other.org") && !negated.matches("a.example.com"))
    let pattern = try #require(RouteExpression(#"re:^cdn[0-9]\.example\.com$"#))
    #expect(pattern.matches("cdn7.example.com") && !pattern.matches("cdnx.example.com"))
    #expect(try #require(RouteExpression("port:8000-9000 | udp")).core == "OR,((DST-PORT,8000-9000),(NETWORK,UDP))")
}

@Test(arguments: [
    "", "a.com,b.com", "a.com &", "(a.com", "a.com b.com", "port:0", "port:080", "port:9000-8000", "port:70000",
    "re:^.*$", "re:^a+\\.com$", "nodot", "例子.com", "-a.com",
    "((((((((a.com))))))))", "a.com|b.com|c.com|d.com|e.com|f.com|g.com|h.com|i.com|j.com|k.com|l.com|m.com",
])
func combinedRulesRefuseWhatTheyCannotCheck(_ text: String) {
    #expect(RouteExpression(text) == nil)
}

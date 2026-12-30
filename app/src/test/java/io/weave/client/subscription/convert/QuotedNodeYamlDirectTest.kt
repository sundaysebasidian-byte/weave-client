package io.weave.client.subscription.convert
import org.junit.Test
import org.junit.Assert.*
class QuotedNodeYamlDirectTest {
 @Test fun quotedKeysCertificateEscapesAndIndentedListsRemainByteExact() {
  val node=linkedMapOf<String,Any?>("name" to "O'Brien","weird: key" to "line\n\"quoted\"\\end",
    "nested" to linkedMapOf("zero" to "false","alpn" to listOf("h2","h'3",null,7)))
  assertEquals("proxies:\n  - name: 'O''Brien'\n    'weird: key': \"line\\n\\\"quoted\\\"\\\\end\"\n    nested:\n      zero: 'false'\n      alpn:\n      - 'h2'\n      - 'h''3'\n      - null\n      - 7\n",
   QuotedNodeYaml.write(listOf(node)))
 }
}

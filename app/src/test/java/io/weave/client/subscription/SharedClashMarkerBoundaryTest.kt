package io.weave.client.subscription
import org.junit.Assert.*
import org.junit.Test
class SharedClashMarkerBoundaryTest {
 @Test fun exactNodeSectionMarkerKeysAndDecoys(){
  for(line in listOf("proxies:","  proxies: []","{ 'proxies': []","\tproxy-providers: {}","proxies: &anchor []","proxy-providers: *alias","  \"proxies\": # comment")){
   assertTrue(line,ClashSubscriptionDocument.hasNodeSectionLine("title\n"+line))
  }
  for(line in listOf("PROXIES: []","proxy: []","proxies: nearby servers","proxies: &a scalar","proxies: *","a proxies: []","https://example.invalid/","other: [ ]")){
   assertFalse(line,ClashSubscriptionDocument.hasNodeSectionLine("title\n"+line))
  }
 }
 @Test fun lateRealNodeSectionStillOverridesIncidentalRemoteLink(){
   val remote="https://example.invalid/profile"
   val prefix="$remote\n"+List(500){"  - DOMAIN,fixture$it.example,DIRECT"}.joinToString("\n")
   assertEquals(remote,(ExternalImportParser.fromSharedText(prefix) as ExternalImport.Remote).url)
   val doc="$prefix\nproxies: []"
   assertEquals(ExternalImport.Inline(doc),ExternalImportParser.fromSharedText(doc))
 }
}

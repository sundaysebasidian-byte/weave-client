package io.weave.client.ui
import io.weave.client.core.diagnostics.RecordedQuery.Source
import org.junit.Assert.*
import org.junit.Test
class DnsRecordSourceFilterTest {
 @Test fun sourcePartitionsAreCompleteAndDisjoint() {
   assertEquals(Source.entries.toList(),Source.entries.filter(DnsRecordSourceFilter.ALL::accepts))
   assertEquals(listOf(Source.UPSTREAM),Source.entries.filter(DnsRecordSourceFilter.UPSTREAM::accepts))
   assertEquals(listOf(Source.CACHE,Source.FAKE_IP,Source.HOSTS),Source.entries.filter(DnsRecordSourceFilter.LOCAL::accepts))
   assertEquals(listOf(Source.UNKNOWN),Source.entries.filter(DnsRecordSourceFilter.UNKNOWN::accepts))
   for(source in Source.entries) assertEquals(1,DnsRecordSourceFilter.entries.drop(1).count{it.accepts(source)})
 }
 @Test fun filteringDoesNotReorderOrInventSources() {
   val old=listOf(Source.CACHE,Source.UNKNOWN,Source.UPSTREAM,Source.HOSTS,Source.CACHE,Source.FAKE_IP)
   assertEquals(listOf(Source.CACHE,Source.HOSTS,Source.CACHE,Source.FAKE_IP),old.filter(DnsRecordSourceFilter.LOCAL::accepts))
   assertEquals(listOf(Source.UNKNOWN),old.filter(DnsRecordSourceFilter.UNKNOWN::accepts))
   assertEquals(old,old.filter(DnsRecordSourceFilter.ALL::accepts))
 }
}

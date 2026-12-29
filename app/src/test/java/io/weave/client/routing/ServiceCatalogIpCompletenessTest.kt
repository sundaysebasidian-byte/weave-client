package io.weave.client.routing

import org.junit.Assert.*
import org.junit.Test

class ServiceCatalogIpCompletenessTest {
    private val ipCategories = ServiceCategory.entries.filter { it.addresses.isNotEmpty() }
    private val domains = ServiceCategory.entries.associateWith { cat -> List(10) { "host$it.${cat.id}.example" } }
    private fun addresses(count: Int) = List(count) { i ->
        if (i % 2 == 0) "198.51.$i.0/24" else "2001:db8:$i::/48"
    }
    private fun catalog(counts: Map<ServiceCategory, Int>, prior: ServiceCatalog? = null,
                        domainRows: Map<ServiceCategory,List<String>> = domains): ServiceCatalog =
        ServiceCatalog.of("2027-01-02", domainRows, ipCategories.associateWith { addresses(counts.getValue(it)) }, prior)
    private fun rows(size: Int) = ipCategories.associateWith { size }

    @Test fun everyActualNetworkCategoryRejectsAValidButTruncatedList() {
        assertEquals(listOf(ServiceCategory.MESSAGING,ServiceCategory.STREAMING,ServiceCategory.SOCIAL),ipCategories)
        val before=catalog(rows(10))
        for (category in ipCategories) {
            val smaller=rows(10)+(category to 4)
            val error=assertThrows("partial IP list for ${category.id}",RuleSetException::class.java) {
                catalog(smaller,before)
            }
            assertEquals("服务分类数据不完整",error.message)
        }
    }
    @Test fun belowHalfForAnOddPriorSizeIsRejected() {
        val before=catalog(rows(5))
        assertThrows(RuleSetException::class.java) { catalog(rows(2),before) }
    }
    @Test fun exactlyHalfAndAbovePreserveCompleteNewBytesAndRoutes() {
        val before=catalog(rows(10))
        val next=catalog(rows(5),before)
        val above=catalog(rows(6),before)
        assertEquals(catalog(rows(5)).write(),next.write())
        assertEquals(catalog(rows(6)).write(),above.write())
        for(category in ipCategories) {
            assertEquals(addresses(5),next.networks(category))
            assertEquals("198.51.0.0/24",next.matchAddress(category,"198.51.0.20"))
            assertEquals("2001:db8:1::/48",next.matchAddress(category,"2001:db8:1::5"))
            assertNull(next.matchAddress(category,"198.51.8.20"))
        }
    }
    @Test fun firstValidCatalogAndCategoriesWithNoDeclaredIpRemainValid() {
        val first=catalog(rows(1))
        for(category in ServiceCategory.entries-ipCategories.toSet()) assertTrue(first.networks(category).isEmpty())
        assertEquals(first.write(),ServiceCatalog.parse(first.write()).write())
        assertEquals(first.write(),catalog(rows(1),first).write())
    }
    @Test fun emptyDeclaredNetworkAndShrunkenDomainsRemainRejected() {
        val prior=catalog(rows(10))
        assertThrows(RuleSetException::class.java){catalog(rows(0),prior)}
        val shorter=domains+(ServiceCategory.AI to domains.getValue(ServiceCategory.AI).take(4))
        assertThrows(RuleSetException::class.java){catalog(rows(10),prior,shorter)}
        val half=domains+(ServiceCategory.AI to domains.getValue(ServiceCategory.AI).take(5))
        assertEquals(5,catalog(rows(10),prior,half).domains(ServiceCategory.AI).size)
    }
}

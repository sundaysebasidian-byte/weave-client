package io.weave.client.ui

import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.subscription.ExactNodeReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExactNodeBindingsTest {
    private fun target(source: String, id: String, kind: RouteKind = RouteKind.FIXED) =
        RouteTarget(kind, "same name", source, id)
    private fun origin(source: String, id: String, epoch: String = "v1") =
        ExactNodeReview.Origin(source, "same source name", "same node name", ExactNodeReview.TagIdentity(id, epoch, "revision", null, 0L))

    @Test fun sameNamesAndNodeIdsDoNotCrossSources() {
        val refs = ExactNodeBindings("v1", setOf("A/n"), target("B", "n"), sequenceOf(target("A", "n"), target("A", "n")))
        assertEquals(ExactNodeBindings.Flags(true, false, true), refs.forOrigin(origin("A", "n")))
        assertEquals(ExactNodeBindings.Flags(false, true, false), refs.forOrigin(origin("B", "n")))
        assertEquals(ExactNodeBindings.Flags(false, false, false), refs.forOrigin(origin("C", "n")))
    }

    @Test fun unknownIdentitiesDoNotGuessByNameOrRecycledId() {
        val refs = ExactNodeBindings("v2", setOf("A/n"), target("A", "n"), sequenceOf(target("A", "n")))
        assertNull(refs.forOrigin(origin("A", "n", epoch = "v1")))
        assertNull(refs.forOrigin(ExactNodeReview.Origin("A", "same source name", "same node name")))
    }

    @Test fun nonFixedRoutesAndIncompleteTargetsDoNotClaimDirectBindings() {
        val refs = ExactNodeBindings("v1", emptySet(), target("A", "n", RouteKind.AUTO),
            sequenceOf(target("A", "n", RouteKind.GROUP), RouteTarget(RouteKind.FIXED, "", "A", null)))
        assertEquals(ExactNodeBindings.Flags(false, false, false), refs.forOrigin(origin("A", "n")))
    }
}

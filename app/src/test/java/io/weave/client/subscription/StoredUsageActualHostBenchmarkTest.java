package io.weave.client.subscription;

import org.junit.Test;

public final class StoredUsageActualHostBenchmarkTest {
    @Test public void actualStoredUsageWithKotlinDomainAndPairedHostWorkloads() {
        StoredUsageDiagnostic.main(new String[] {"0"});
    }
}

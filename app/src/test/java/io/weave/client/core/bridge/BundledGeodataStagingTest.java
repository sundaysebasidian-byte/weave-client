package io.weave.client.core.bridge;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class BundledGeodataStagingTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void removesPartiallyWrittenFileAndPreservesActiveData() throws Exception {
        Path home = folder.getRoot().toPath();
        Path active = Files.writeString(home.resolve("GeoIP.dat"), "previous data");
        Path pending = home.resolve("GeoIP.dat.pending");
        IOException interrupted = new IOException("fixture asset read interrupted");

        try {
            BundledGeodataStaging.run(pending.toFile(), () -> {
                Files.writeString(pending, "partially copied");
                throw interrupted;
            });
            fail("expected the original copy failure");
        } catch (IOException actual) {
            assertSame(interrupted, actual);
        }

        assertFalse(Files.exists(pending));
        assertEquals("previous data", Files.readString(active));
    }

    @Test
    public void replacesAStaleRegularStageBeforePromotingVerifiedBytes() throws Exception {
        Path home = folder.getRoot().toPath();
        Path active = home.resolve("GeoIP.dat");
        Path pending = Files.writeString(home.resolve("GeoIP.dat.pending"), "from previous attempt");

        BundledGeodataStaging.run(pending.toFile(), () -> {
            assertTrue(!Files.exists(pending) || Files.size(pending) == 0L);
            Files.writeString(pending, "fixture verified data");
            Files.move(pending, active);
        });

        assertFalse(Files.exists(pending));
        assertEquals("fixture verified data", Files.readString(active));
    }

    @Test
    public void stillRecoversFromAnEmptyLegacyStageDirectory() throws Exception {
        Path home = folder.getRoot().toPath();
        Path active = home.resolve("GeoIP.dat");
        Path pending = Files.createDirectory(home.resolve("GeoIP.dat.pending"));

        BundledGeodataStaging.run(pending.toFile(), () -> {
            Files.writeString(pending, "fixture verified data");
            Files.move(pending, active);
        });

        assertFalse(Files.exists(pending));
        assertEquals("fixture verified data", Files.readString(active));
    }
    @Test
    public void refusesUnownedStageBeforeInvokingWriter() throws Exception {
        Path pending = Files.writeString(folder.getRoot().toPath().resolve("stage"), "previous");
        java.io.File denied = new java.io.File(pending.toString()) {
            @Override public boolean delete() { return false; }
        };
        int[] writes = {0};
        try {
            BundledGeodataStaging.run(denied, () -> {
                writes[0]++;
                Files.writeString(pending, "unexpected");
            });
            fail("must reject unowned staging path");
        } catch (IOException expected) { }
        assertEquals(0, writes[0]);
        assertEquals("previous", Files.readString(pending));
    }

    @Test
    public void occupiedStageDirectoryCannotInvokeWriter() throws Exception {
        Path pending = Files.createDirectory(folder.getRoot().toPath().resolve("occupied"));
        Path child = Files.writeString(pending.resolve("child"), "keep");
        int[] writes = {0};
        try {
            BundledGeodataStaging.run(pending.toFile(), () -> writes[0]++);
            fail("must reject nonempty directory");
        } catch (IOException expected) { }
        assertEquals(0, writes[0]);
        assertEquals("keep", Files.readString(child));
    }
}

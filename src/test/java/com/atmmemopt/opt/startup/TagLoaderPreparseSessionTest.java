package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.mojang.serialization.Codec;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.tags.TagFile;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Module 48: the preparse session must be identity-, order- and size-exact, must keep small
 * loads sequential, and must never pretend a failed item can be replayed.
 */
class TagLoaderPreparseSessionTest {
    private static final String DIRECTORY = "tags/test";

    private static TagLoaderTestFixtures.FakeResourceManager managerWith(
            int files, String packId, String json) {
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack(packId);
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        for (int i = 0; i < files; i++) {
            manager.add("test:" + DIRECTORY + "/tag_" + i + ".json",
                    new TagLoaderTestFixtures.FileSpec(pack, json));
        }
        return manager;
    }

    @Test
    void belowMinimumStartsNoWorkersAndAtMinimumBuildsASession() {
        TagLoaderPreparseHelper.resetDiag();
        long workerTasksBefore = TagLoaderPreparseHelper.getWorkerTasks();

        TagLoaderPreparseSession.Build below = TagLoaderPreparseSession.build(
                managerWith(TagLoaderPreparseHelper.MIN_ENTRIES - 1, "pack", "{\"values\":[\"test:a\"]}")
                        .listOnce(),
                true, TagLoaderPreparseSession::parseTagFile);
        assertNull(below.session, "small loads must stay exactly sequential");
        assertFalse(below.restoreInterrupt);
        assertEquals(workerTasksBefore, TagLoaderPreparseHelper.getWorkerTasks(),
                "below the minimum no worker task may be submitted");
        assertEquals(0L, TagLoaderPreparseHelper.getSessions());

        TagLoaderPreparseSession.Build at = TagLoaderPreparseSession.build(
                managerWith(TagLoaderPreparseHelper.MIN_ENTRIES, "pack", "{\"values\":[\"test:a\"]}")
                        .listOnce(),
                true, TagLoaderPreparseSession::parseTagFile);
        assertNotNull(at.session, "at the minimum a session may be built");
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES, at.session.totalResources());
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES, at.session.preParsedCount());
        assertTrue(TagLoaderPreparseHelper.getWorkerTasks() > workerTasksBefore);
    }

    @Test
    void listingMustMatchKeysPackIdentityOrderAndSizeExactly() {
        TagLoaderTestFixtures.FakePack packA = new TagLoaderTestFixtures.FakePack("packA");
        TagLoaderTestFixtures.FakePack packB = new TagLoaderTestFixtures.FakePack("packB");
        Resource a1 = new TagLoaderTestFixtures.FileSpec(packA, "{\"values\":[\"test:a\"]}").newResource();
        Resource b1 = new TagLoaderTestFixtures.FileSpec(packB, "{\"values\":[\"test:b\"]}").newResource();
        Map<ResourceLocation, List<Resource>> listing = new LinkedHashMap<>();
        listing.put(ResourceLocation.parse("test:test/one.json"), List.of(a1));
        listing.put(ResourceLocation.parse("test:test/two.json"), List.of(b1));
        // Pad to the minimum with unique valid resources.
        for (int i = 2; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            listing.put(ResourceLocation.parse("test:test/pad_" + i + ".json"),
                    List.of(new TagLoaderTestFixtures.FileSpec(packA, "{\"values\":[\"test:p" + i + "\"]}")
                            .newResource()));
        }

        TagLoaderPreparseSession session = TagLoaderPreparseSession.build(
                listing, true, TagLoaderPreparseSession::parseTagFile).session;
        assertNotNull(session);

        // Fresh wrappers, same shared PackResources instances, same order: exact match.
        Map<ResourceLocation, List<Resource>> fresh = new LinkedHashMap<>();
        int i = 0;
        for (Map.Entry<ResourceLocation, List<Resource>> entry : listing.entrySet()) {
            List<Resource> stack = new ArrayList<>();
            for (Resource resource : entry.getValue()) {
                TagLoaderTestFixtures.FakePack pack =
                        resource.source() == packA ? packA : packB;
                stack.add(new TagLoaderTestFixtures.FileSpec(pack, "{\"values\":[\"test:x\"]}").newResource());
                i++;
            }
            fresh.put(entry.getKey(), stack);
        }
        assertTrue(session.listingMatches(fresh));
        assertSame(session.preScannedListing(), session.replayListingOr(fresh),
                "an exact listing match must replay the pre-scanned Resource identities");

        // Different pack instance under a key: must not replay.
        TagLoaderTestFixtures.FakePack impostor = new TagLoaderTestFixtures.FakePack("packA");
        Map<ResourceLocation, List<Resource>> wrongPack = new LinkedHashMap<>(listing);
        wrongPack.put(ResourceLocation.parse("test:test/one.json"),
                List.of(new TagLoaderTestFixtures.FileSpec(impostor, "{\"values\":[\"test:a\"]}").newResource()));
        assertFalse(session.listingMatches(wrongPack));
        assertSame(wrongPack, session.replayListingOr(wrongPack));
        assertTrue(session.replayDisabled());
        assertEquals(1, session.listingMismatches());

        // Replay stays disabled even if the next listing happens to look right.
        assertSame(fresh, session.replayListingOr(fresh));
        assertEquals(1, session.listingMismatches(), "the mismatch is sticky and counted once");

        // Once replay is disabled, even a pre-scanned Resource instance must not be marked.
        try (BufferedReader reader = a1.openAsReader()) {
            assertSame(reader, session.markReader(a1, reader),
                    "disabled session must never mark a reader even if Resource identity matches");
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void itemsAreOnlyServedWhenTheirExactIdentityAndValueAreReplayable() throws Exception {
        TagLoaderPreparseHelper.resetDiag();
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES - 1; i++) {
            manager.add("test:test/good_" + i + ".json",
                    new TagLoaderTestFixtures.FileSpec(pack, "{\"values\":[\"test:g" + i + "\"]}"));
        }
        manager.add("test:test/bad.json",
                new TagLoaderTestFixtures.FileSpec(pack, "{\"values\":["));
        Map<ResourceLocation, List<Resource>> listing = manager.listOnce();
        TagLoaderPreparseSession session = TagLoaderPreparseSession.build(
                listing, true, TagLoaderPreparseSession::parseTagFile).session;
        assertNotNull(session);
        assertEquals(1, session.failedCount(), "the malformed file is captured per item");

        Resource good = listing.get(ResourceLocation.parse("test:test/good_0.json")).get(0);
        Resource bad = listing.get(ResourceLocation.parse("test:test/bad.json")).get(0);
        Resource unknown = new TagLoaderTestFixtures.FileSpec(pack, "{\"values\":[\"test:u\"]}").newResource();

        BufferedReader goodReader = good.openAsReader();
        BufferedReader marked = session.markReader(good, goodReader);
        assertTrue(marked instanceof TagLoaderPreparseSession.MarkedReader);
        JsonElement json = TagLoaderPreparseSession.replayJson(session, marked, () -> {
            throw new AssertionError("a replayable item must not re-parse");
        });
        assertNotNull(json);
        TagFile tagFile = TagLoaderPreparseSession.replayTagFileOrNull(
                session, TagFile.CODEC, new Dynamic<>(JsonOps.INSTANCE, json));
        assertNotNull(tagFile, "the exact cached JSON identity must replay its TagFile");
        assertEquals(1, session.replayedCount());

        // Wrong codec / non-Dynamic input never replays.
        assertNull(TagLoaderPreparseSession.replayTagFileOrNull(
                session, Codec.STRING, new Dynamic<>(JsonOps.INSTANCE, json)));
        assertNull(TagLoaderPreparseSession.replayTagFileOrNull(session, TagFile.CODEC, json));

        // A failed outcome keeps the plain reader; the vanilla body re-runs that file stock.
        BufferedReader badReader = bad.openAsReader();
        assertSame(badReader, session.markReader(bad, badReader));
        assertEquals(1, session.redoneCount());
        assertTrue(TagLoaderPreparseHelper.getRedoneFiles() >= 1);

        // An item that was not pre-scanned is a miss, not a filter.
        BufferedReader unknownReader = unknown.openAsReader();
        assertSame(unknownReader, session.markReader(unknown, unknownReader));
        assertEquals(1, session.misses());

        JsonNull stock = JsonNull.INSTANCE;
        assertSame(stock, TagLoaderPreparseSession.replayJson(session, unknownReader, () -> stock),
                "an unmarked reader must run the exact stock parse");
    }

    @Test
    void duplicateResourceIdentityIsNeverStoredAndFallsBackToStock() throws Exception {
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        Resource shared = new TagLoaderTestFixtures.FileSpec(pack, "{\"values\":[\"test:a\"]}").newResource();
        Map<ResourceLocation, List<Resource>> listing = new LinkedHashMap<>();
        listing.put(ResourceLocation.parse("test:test/shared_a.json"), List.of(shared));
        listing.put(ResourceLocation.parse("test:test/shared_b.json"), List.of(shared));
        Resource[] unique = new Resource[TagLoaderPreparseHelper.MIN_ENTRIES];
        for (int i = 0; i < unique.length; i++) {
            unique[i] = new TagLoaderTestFixtures.FileSpec(pack,
                    "{\"values\":[\"test:u" + i + "\"]}").newResource();
            listing.put(ResourceLocation.parse("test:test/u_" + i + ".json"), List.of(unique[i]));
        }
        TagLoaderPreparseSession session = TagLoaderPreparseSession.build(
                listing, true, TagLoaderPreparseSession::parseTagFile).session;
        assertNotNull(session);
        BufferedReader sharedReader = shared.openAsReader();
        assertSame(sharedReader, session.markReader(shared, sharedReader),
                "an ambiguous Resource identity must not replay");
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES, session.unitCount());
    }

    @Test
    void callerInterruptIsClearedForVanillaAndReportedForRestore() {
        TagLoaderTestFixtures.FakeResourceManager manager = managerWith(
                TagLoaderPreparseHelper.MIN_ENTRIES, "pack", "{\"values\":[\"test:a\"]}");
        Thread.interrupted();
        try {
            Thread.currentThread().interrupt();
            TagLoaderPreparseSession.Build build = TagLoaderPreparseSession.build(
                    manager.listOnce(), true, TagLoaderPreparseSession::parseTagFile);
            assertNull(build.session);
            assertTrue(build.restoreInterrupt,
                    "the interrupt must be restored after the vanilla load completes");
            assertFalse(Thread.currentThread().isInterrupted(),
                    "the flag must be clear while the vanilla fallback runs");
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void workerInterruptionOrErrorDiscardsTheWholeSession() {
        TagLoaderPreparseHelper.resetDiag();
        TagLoaderTestFixtures.FakeResourceManager manager = managerWith(
                TagLoaderPreparseHelper.MIN_ENTRIES, "pack", "{\"values\":[\"test:a\"]}");
        Map<ResourceLocation, List<Resource>> listing = manager.listOnce();

        TagLoaderPreparseSession.Build interrupted = TagLoaderPreparseSession.build(
                listing, true, resource -> {
                    throw new InterruptedException("synthetic interruption");
                });
        assertNull(interrupted.session, "an interrupted worker must discard the session");
        assertFalse(interrupted.restoreInterrupt);
        assertEquals(1L, TagLoaderPreparseHelper.getAbortedSessions());

        TagLoaderPreparseSession.Build errored = TagLoaderPreparseSession.build(
                listing, true, resource -> {
                    throw new AssertionError("synthetic JVM error");
                });
        assertNull(errored.session, "a captured Error must discard the session");
        assertEquals(2L, TagLoaderPreparseHelper.getAbortedSessions());

        // The same listing still loads through the exact stock path (all resources are valid).
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES,
                new net.minecraft.tags.TagLoader<String>(
                        id -> java.util.Optional.of(id.toString()), DIRECTORY)
                        .load(manager).size());
    }
}

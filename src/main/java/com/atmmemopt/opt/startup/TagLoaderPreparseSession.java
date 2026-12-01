package com.atmmemopt.opt.startup;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagFile;
import net.neoforged.neoforge.common.conditions.ConditionalOps;

import java.io.BufferedReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Module 48: per-{@code TagLoader.load} session of pre-parsed tag files.
 *
 * <p>The session is built on the loading thread from one read-only listing of the exact tag
 * directory. Every resource file is parsed on the shared bounded pool with the exact vanilla
 * body ({@link #parseTagFile}). The session is then replayed by the unmodified vanilla
 * {@code TagLoader.load} loop:
 * <ul>
 *   <li>{@link #replayListingOr} substitutes the pre-scanned listing only when the fresh
 *       listing is key-, size-, pack-identity- and order-identical; otherwise the fresh
 *       listing is returned and replay is permanently disabled for that session;</li>
 *   <li>{@link #markReader} attaches the per-file outcome to the exact {@link Resource}
 *       instance; items without a replayable outcome keep the plain reader, so vanilla
 *       re-reads and re-decodes that file with the stock code path;</li>
 *   <li>{@link #replayJson} serves the cached {@link JsonElement} only for a marked,
 *       replayable outcome;</li>
 *   <li>{@link #replayTagFileOrNull} serves the cached {@link TagFile} only when the
 *       {@code TagFile.CODEC.parse} call receives that exact cached JSON instance.</li>
 * </ul>
 *
 * <p>The vanilla loop remains the only code that applies {@code replace}, {@code remove}
 * entries, source-pack ids and map insertion order. Nothing here mutates any Minecraft state.
 */
public final class TagLoaderPreparseSession {
    /**
     * Recursion depth cap for {@link #containsConditionsKey(JsonElement)}. Deeper JSON structures
     * fail closed to {@code true} (routed to sequential vanilla decode) rather than risking
     * stack overflow or missing a nested condition.
     */
    static final int MAX_CONDITION_SCAN_DEPTH = 64;

    /** One resource's immutable parse outcome. Exactly one of value/error/conditionBearing is meaningful. */
    public static final class Outcome {
        public final JsonElement json;
        public final TagFile tagFile;
        public final Throwable error;
        public final boolean conditionBearing;

        private Outcome(JsonElement json, TagFile tagFile, Throwable error, boolean conditionBearing) {
            this.json = json;
            this.tagFile = tagFile;
            this.error = error;
            this.conditionBearing = conditionBearing;
        }

        static Outcome ok(JsonElement json, TagFile tagFile) {
            return new Outcome(json, tagFile, null, false);
        }

        static Outcome fail(Throwable error) {
            return new Outcome(null, null, error, false);
        }

        static Outcome conditionBearing() {
            return new Outcome(null, null, null, true);
        }

        public boolean replayable() {
            return !conditionBearing && error == null && json != null && tagFile != null;
        }
    }

    /** Result of a build attempt: {@code session == null} means "run the exact vanilla load". */
    public static final class Build {
        public static final Build NONE = new Build(null, false);

        public final TagLoaderPreparseSession session;
        /** True when a caller interruption was cleared and must be restored after vanilla load. */
        public final boolean restoreInterrupt;

        private Build(TagLoaderPreparseSession session, boolean restoreInterrupt) {
            this.session = session;
            this.restoreInterrupt = restoreInterrupt;
        }
    }

    /** A successfully parsed pair (or condition-bearing sentinel); package-visible for test seams. */
    public static final class Parsed {
        static final Parsed CONDITION_BEARING = new Parsed(null, null, true);

        public final JsonElement json;
        public final TagFile tagFile;
        public final boolean conditionBearing;

        Parsed(JsonElement json, TagFile tagFile) {
            this(json, tagFile, false);
        }

        private Parsed(JsonElement json, TagFile tagFile, boolean conditionBearing) {
            this.json = json;
            this.tagFile = tagFile;
            this.conditionBearing = conditionBearing;
        }
    }

    /** Exact vanilla per-file body. Kept as a seam so tests can force errors/interruption. */
    @FunctionalInterface
    interface Parser {
        Parsed parse(Resource resource) throws Exception;
    }

    /** Codec decode seam used by {@link #parseTagFile(Resource, TagFileDecoder)} for tests. */
    @FunctionalInterface
    interface TagFileDecoder {
        TagFile decode(JsonElement json) throws Exception;
    }

    /** BufferedReader wrapper that carries the exact per-file outcome to the JSON hook. */
    public static final class MarkedReader extends BufferedReader {
        private final Outcome outcome;

        MarkedReader(Reader in, Outcome outcome) {
            super(in);
            this.outcome = outcome;
        }

        public Outcome outcome() {
            return outcome;
        }
    }

    private final Map<ResourceLocation, List<Resource>> listing;
    private final IdentityHashMap<Resource, Outcome> byResource;
    private final IdentityHashMap<JsonElement, Outcome> byJson;
    private final int totalResources;
    private final int preParsed;
    private final int failed;
    private final int conditionFallbacks;

    private boolean replayDisabled;
    private int listingChecks;
    private int listingMismatches;
    private int jsonHookCalls;
    private int replayed;
    private int redone;
    private int misses;
    private int jsonIdentityMisses;

    private TagLoaderPreparseSession(Map<ResourceLocation, List<Resource>> listing,
                                     IdentityHashMap<Resource, Outcome> byResource,
                                     IdentityHashMap<JsonElement, Outcome> byJson,
                                     int totalResources, int preParsed, int failed,
                                     int conditionFallbacks) {
        this.listing = listing;
        this.byResource = byResource;
        this.byJson = byJson;
        this.totalResources = totalResources;
        this.preParsed = preParsed;
        this.failed = failed;
        this.conditionFallbacks = conditionFallbacks;
    }

    /**
     * Production entry point: lists the tag directory once and pre-parses every resource with
     * the exact vanilla body. Returns {@link Build#NONE} for small directories or on any doubt.
     */
    public static Build build(FileToIdConverter converter, ResourceManager manager, boolean parallel) {
        if (converter == null || manager == null) {
            return Build.NONE;
        }
        Map<ResourceLocation, List<Resource>> listing;
        try {
            listing = converter.listMatchingResourceStacks(manager);
        } catch (RuntimeException failure) {
            // The extra listing must never change vanilla behaviour. The stock load performs
            // its own listing and will surface the same failure exactly where it always did.
            TagLoaderPreparseHelper.debug(
                    "[AtmMemOpt] M48: pre-scan listing failed; using the exact vanilla TagLoader.load.", failure);
            TagLoaderPreparseHelper.recordSessionAborted();
            return Build.NONE;
        }
        return build(listing, parallel, TagLoaderPreparseSession::parseTagFile);
    }

    /** Testable overload with an explicit listing parser. */
    static Build build(Map<ResourceLocation, List<Resource>> listing, boolean parallel, Parser parser) {
        if (listing == null || parser == null) {
            return Build.NONE;
        }
        // Preserve the listing's own iteration order (TreeMap in vanilla); never re-sort.
        Map<ResourceLocation, List<Resource>> ordered = new LinkedHashMap<>(listing);
        int total = 0;
        for (List<Resource> stack : ordered.values()) {
            if (stack != null) {
                total += stack.size();
            }
        }
        if (total < TagLoaderPreparseHelper.MIN_ENTRIES) {
            // Small load: byte-identical vanilla path, no workers, no session.
            return Build.NONE;
        }
        // An already-interrupted caller: submit nothing, clear the flag for the vanilla load
        // and report that the mixin must restore it after the load completes.
        if (Thread.currentThread().isInterrupted()) {
            Thread.interrupted();
            TagLoaderPreparseHelper.recordSessionAborted();
            return new Build(null, true);
        }

        TagLoaderPreparseHelper.recordSessionStarted();

        IdentityHashMap<Resource, Integer> identityCounts = new IdentityHashMap<>();
        for (List<Resource> stack : ordered.values()) {
            if (stack == null) {
                continue;
            }
            for (Resource resource : stack) {
                if (resource != null) {
                    identityCounts.merge(resource, 1, Integer::sum);
                }
            }
        }

        List<Resource> submittedResources = new ArrayList<>(total);
        List<TagLoaderPreparseHelper.Input<Parsed>> inputs = new ArrayList<>(total);
        int failed = 0;
        for (Map.Entry<ResourceLocation, List<Resource>> entry : ordered.entrySet()) {
            List<Resource> stack = entry.getValue();
            if (stack == null) {
                continue;
            }
            for (Resource resource : stack) {
                if (resource == null) {
                    failed++;
                    continue;
                }
                if (identityCounts.getOrDefault(resource, 0) != 1) {
                    // Ambiguous identity: skip worker submission so the vanilla body handles it stock.
                    continue;
                }
                submittedResources.add(resource);
                inputs.add(new TagLoaderPreparseHelper.Input<>(
                        entry.getKey() + "|" + resource.sourcePackId(),
                        () -> parser.parse(resource)));
            }
        }

        TagLoaderPreparseHelper.Batch<Parsed> batch =
                TagLoaderPreparseHelper.parseAll(inputs, parallel);
        if (batch.interrupted) {
            // Workers were cancelled by the caller's interrupt; let the stock sequential load
            // run and restore the flag only after it completes.
            TagLoaderPreparseHelper.recordSessionAborted();
            return new Build(null, true);
        }
        if (batch.outcomes.size() != inputs.size()) {
            TagLoaderPreparseHelper.recordSessionAborted();
            return Build.NONE;
        }

        for (TagLoaderPreparseHelper.Outcome<Parsed> outcome : batch.outcomes) {
            if (outcome == null || outcome.error == null) {
                continue;
            }
            // A JVM Error or an interrupted worker means the pre-parse is not trustworthy:
            // discard the whole session and let the exact vanilla load run.
            if (outcome.error instanceof Error || outcome.error instanceof InterruptedException) {
                TagLoaderPreparseHelper.recordSessionAborted();
                return Build.NONE;
            }
        }

        IdentityHashMap<Resource, Outcome> byResource = new IdentityHashMap<>();
        IdentityHashMap<JsonElement, Outcome> byJson = new IdentityHashMap<>();
        IdentityHashMap<JsonElement, Resource> jsonOwner = new IdentityHashMap<>();
        IdentityHashMap<JsonElement, Boolean> collidingJson = new IdentityHashMap<>();
        int preParsed = 0;
        int conditionFallbacks = 0;
        for (int i = 0; i < submittedResources.size(); i++) {
            Resource resource = submittedResources.get(i);
            TagLoaderPreparseHelper.Outcome<Parsed> outcome = batch.outcomes.get(i);
            Parsed parsed = outcome == null ? null : outcome.value;
            if (outcome != null && outcome.error == null && parsed != null && parsed.conditionBearing) {
                conditionFallbacks++;
                byResource.put(resource, Outcome.conditionBearing());
                continue;
            }
            if (outcome != null && outcome.error == null && parsed != null
                    && parsed.json != null && parsed.tagFile != null) {
                if (collidingJson.containsKey(parsed.json)) {
                    failed++;
                    byResource.put(resource, Outcome.fail(
                            new IllegalStateException("Ambiguous JsonElement identity")));
                    continue;
                }
                Resource previousOwner = jsonOwner.putIfAbsent(parsed.json, resource);
                if (previousOwner != null) {
                    collidingJson.put(parsed.json, Boolean.TRUE);
                    byJson.remove(parsed.json);
                    Outcome previousOutcome = byResource.put(previousOwner, Outcome.fail(
                            new IllegalStateException("Ambiguous JsonElement identity")));
                    if (previousOutcome != null && previousOutcome.replayable()) {
                        preParsed--;
                        failed++;
                    }
                    failed++;
                    byResource.put(resource, Outcome.fail(
                            new IllegalStateException("Ambiguous JsonElement identity")));
                    continue;
                }
                Outcome sessionOutcome = Outcome.ok(parsed.json, parsed.tagFile);
                byResource.put(resource, sessionOutcome);
                byJson.put(parsed.json, sessionOutcome);
                preParsed++;
            } else {
                failed++;
                Throwable error = outcome == null
                        ? new IllegalStateException("Null TagLoader preparse outcome")
                        : outcome.error;
                byResource.put(resource, Outcome.fail(error));
            }
        }

        TagLoaderPreparseHelper.recordPreparsedFiles(preParsed);
        TagLoaderPreparseHelper.recordFailedFiles(failed);
        TagLoaderPreparseHelper.recordConditionFallbacks(conditionFallbacks);
        if (preParsed == 0) {
            // Nothing can replay: do not publish a session (and do not claim any work).
            TagLoaderPreparseHelper.recordSessionAborted();
            return Build.NONE;
        }
        return new Build(new TagLoaderPreparseSession(
                ordered, byResource, byJson, total, preParsed, failed, conditionFallbacks), false);
    }

    /**
     * The exact vanilla per-file body, with prevention-first condition pre-screening before
     * {@link TagFile#CODEC} is ever invoked on a worker thread.
     */
    static Parsed parseTagFile(Resource resource) throws Exception {
        return parseTagFile(resource, TagLoaderPreparseSession::decodeTagFile);
    }

    /** Testable overload with an explicit decoder seam. */
    static Parsed parseTagFile(Resource resource, TagFileDecoder decoder) throws Exception {
        try (Reader reader = resource.openAsReader()) {
            JsonElement json = JsonParser.parseReader(reader);
            if (containsConditionsKey(json)) {
                return Parsed.CONDITION_BEARING;
            }
            TagFile tagFile = decoder.decode(json);
            return new Parsed(json, tagFile);
        }
    }

    private static TagFile decodeTagFile(JsonElement json) {
        return TagFile.CODEC.parse(new Dynamic<>(JsonOps.INSTANCE, json)).getOrThrow();
    }

    /**
     * Returns {@code true} if {@code json} contains NeoForge's {@code neoforge:conditions} key at
     * any depth (top-level or nested inside objects/arrays). Fails closed to {@code true} if the
     * recursion depth exceeds {@link #MAX_CONDITION_SCAN_DEPTH}.
     */
    static boolean containsConditionsKey(JsonElement json) {
        return containsConditionsKey(json, 0);
    }

    private static boolean containsConditionsKey(JsonElement json, int depth) {
        if (json == null) {
            return false;
        }
        if (depth >= MAX_CONDITION_SCAN_DEPTH) {
            return true;
        }
        if (json instanceof JsonObject obj) {
            if (obj.has(ConditionalOps.DEFAULT_CONDITIONS_KEY)) {
                return true;
            }
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                if (containsConditionsKey(entry.getValue(), depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        if (json instanceof JsonArray arr) {
            for (JsonElement element : arr) {
                if (containsConditionsKey(element, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    /**
     * Mirrors the mixin's {@code listMatchingResourceStacks} wrapper: returns the pre-scanned
     * listing only when the fresh listing is identity/order-exact; otherwise returns the fresh
     * listing and disables replay for the rest of the session.
     */
    public Map<ResourceLocation, List<Resource>> replayListingOr(Map<ResourceLocation, List<Resource>> fresh) {
        listingChecks++;
        if (fresh == null || replayDisabled || !listingMatches(fresh)) {
            if (!replayDisabled) {
                replayDisabled = true;
                listingMismatches++;
                TagLoaderPreparseHelper.recordListingMismatch();
                TagLoaderPreparseHelper.recordRedoneFiles(totalResources);
            }
            return fresh;
        }
        return listing;
    }

    /** Exact key-, size-, pack-identity- and order-match of two listings. */
    public boolean listingMatches(Map<ResourceLocation, List<Resource>> fresh) {
        if (fresh == null || fresh.size() != listing.size()) {
            return false;
        }
        Iterator<Map.Entry<ResourceLocation, List<Resource>>> expected = listing.entrySet().iterator();
        Iterator<Map.Entry<ResourceLocation, List<Resource>>> actual = fresh.entrySet().iterator();
        while (expected.hasNext() && actual.hasNext()) {
            Map.Entry<ResourceLocation, List<Resource>> left = expected.next();
            Map.Entry<ResourceLocation, List<Resource>> right = actual.next();
            if (!left.getKey().equals(right.getKey())) {
                return false;
            }
            List<Resource> leftStack = left.getValue();
            List<Resource> rightStack = right.getValue();
            if (leftStack == null || rightStack == null || leftStack.size() != rightStack.size()) {
                return false;
            }
            for (int i = 0; i < leftStack.size(); i++) {
                Resource l = leftStack.get(i);
                Resource r = rightStack.get(i);
                if (l == null || r == null) {
                    if (l != r) {
                        return false;
                    }
                    continue;
                }
                // Resource wrappers are recreated by every listing call; the shared
                // PackResources instance plus stack order is the stable input identity.
                if (l.source() != r.source()) {
                    return false;
                }
            }
        }
        return !expected.hasNext() && !actual.hasNext();
    }

    /**
     * Marks a reader with its per-file outcome when replayable. A null/failed/condition-bearing/
     * missing outcome (or a disabled session) returns the plain reader unchanged, so the exact
     * stock body re-reads and re-decodes that file (including vanilla's per-file catch/log/skip
     * semantics).
     */
    public BufferedReader markReader(Resource resource, BufferedReader reader) {
        if (replayDisabled) {
            return reader;
        }
        Outcome outcome = resource == null ? null : byResource.get(resource);
        if (outcome == null) {
            misses++;
            return reader;
        }
        if (!outcome.replayable()) {
            redone++;
            TagLoaderPreparseHelper.recordRedoneFiles(1);
            return reader;
        }
        return new MarkedReader(reader, outcome);
    }

    /**
     * Mirrors the mixin's {@code JsonParser.parseReader} wrapper. Only a marked reader is
     * substitutable; every other case runs the stock parse supplier.
     */
    public static JsonElement replayJson(TagLoaderPreparseSession session, Reader reader,
                                         Supplier<JsonElement> stockParse) {
        if (session != null && !session.replayDisabled && reader instanceof MarkedReader marked) {
            session.jsonHookCalls++;
            Outcome outcome = marked.outcome();
            if (outcome != null && outcome.replayable()) {
                return outcome.json;
            }
        }
        return stockParse.get();
    }

    /**
     * Mirrors the mixin's {@code TagFile.CODEC.parse} wrapper. Returns the cached immutable
     * {@link TagFile} only when this is the exact codec, exact {@link JsonOps#INSTANCE}, and
     * the exact cached JSON identity; otherwise {@code null} (caller runs the original decode).
     */
    public static TagFile replayTagFileOrNull(TagLoaderPreparseSession session, Object codec, Object input) {
        if (session == null || session.replayDisabled || codec != TagFile.CODEC) {
            return null;
        }
        if (!(input instanceof Dynamic<?> dynamic)
                || dynamic.getOps() != JsonOps.INSTANCE
                || !(dynamic.getValue() instanceof JsonElement json)) {
            return null;
        }
        Outcome outcome = session.byJson.get(json);
        if (outcome == null || !outcome.replayable()) {
            session.jsonIdentityMisses++;
            return null;
        }
        session.replayed++;
        TagLoaderPreparseHelper.recordReplayedFiles(1);
        return outcome.tagFile;
    }

    public int totalResources() {
        return totalResources;
    }

    /** The pre-scanned listing (test/diagnostic use; never mutated). */
    public Map<ResourceLocation, List<Resource>> preScannedListing() {
        return listing;
    }

    public int preParsedCount() {
        return preParsed;
    }

    public int failedCount() {
        return failed;
    }

    public int conditionFallbacksCount() {
        return conditionFallbacks;
    }

    public int listingChecks() {
        return listingChecks;
    }

    public int listingMismatches() {
        return listingMismatches;
    }

    public int jsonHookCalls() {
        return jsonHookCalls;
    }

    public int replayedCount() {
        return replayed;
    }

    public int redoneCount() {
        return redone;
    }

    public int misses() {
        return misses;
    }

    public int jsonIdentityMisses() {
        return jsonIdentityMisses;
    }

    public boolean replayDisabled() {
        return replayDisabled;
    }

    public int unitCount() {
        return byResource.size();
    }
}

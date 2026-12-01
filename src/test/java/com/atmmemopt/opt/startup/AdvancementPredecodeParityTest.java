package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.minecraft.SharedConstants;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementNode;
import net.minecraft.advancements.AdvancementTree;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.FalseCondition;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Module 47: pre-decode session + ON/OFF parity contract.
 *
 * <p>Plain JUnit cannot apply the Mixin transformation, so this class tests:
 * <ol>
 *   <li>the real vanilla {@code ServerAdvancementManager.apply} body (the OFF path) on large
 *       mixed inputs — loaded ids/order and the tree roots/links are the baseline;</li>
 *   <li>the real {@link AdvancementPredecodeSession} with the real
 *       {@code Advancement.CONDITIONAL_CODEC}; and</li>
 *   <li>a test-side exact mirror of the mixin's {@code lambda$apply$0} replay decision, which
 *       consumes only the session's production {@code lookup}/{@code valueOrRethrow} API and
 *       otherwise runs the same vanilla validate/skip/builder/tree steps. The mirror is the
 *       ON-path evidence; the same-input real vanilla apply is the OFF baseline.</li>
 * </ol>
 *
 * <p>The normal-path parity assertions compare loaded ids in order, decoded {@code Advancement}
 * values, validation reports (the value interpolated into vanilla's validation WARN), and tree
 * roots/parent/children. Fail-closed assertions cover condition-bearing and duplicate-identity
 * entries, malformed entries, the {@code MIN_ENTRIES} boundary, worker {@link Error}/interruption
 * and caller interruption.
 */
class AdvancementPredecodeParityTest {

    @BeforeAll
    static void bootstrapRegistries() throws Exception {
        // Same minimal harness as AdvancementReloadBehaviorCaptureTest: no full bootstrap (it
        // needs en_us.json), just the guard flip, trigger registry class init, and the built-in
        // neoforge:false condition that NeoForgeMod normally registers.
        SharedConstants.tryDetectVersion();
        Field bootstrapped = Bootstrap.class.getDeclaredField("isBootstrapped");
        bootstrapped.setAccessible(true);
        bootstrapped.setBoolean(null, true);
        BuiltInRegistries.TRIGGER_TYPES.getClass();
        ResourceLocation falseCondition = ResourceLocation.fromNamespaceAndPath("neoforge", "false");
        if (!NeoForgeRegistries.CONDITION_SERIALIZERS.containsKey(falseCondition)) {
            Registry.register(NeoForgeRegistries.CONDITION_SERIALIZERS, falseCondition, FalseCondition.CODEC);
        }
    }

    /** The same ConditionalOps state contextAwareReloadListener.makeConditionalOps() yields for RegistryAccess.EMPTY. */
    private static ConditionalOps<JsonElement> ops() {
        return new ConditionalOps<>(
                RegistryAccess.EMPTY.createSerializationContext(JsonOps.INSTANCE),
                ICondition.IContext.EMPTY);
    }

    private static String flat(String criterionName) {
        return "{\"criteria\":{\"" + criterionName + "\":{\"trigger\":\"minecraft:impossible\"}}}";
    }

    private static String childOf(String parent) {
        return "{\"parent\":\"" + parent + "\","
                + "\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}";
    }

    private static String conditionFalse() {
        return "{\"neoforge:conditions\":[{\"type\":\"neoforge:false\"}],"
                + "\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}";
    }

    private static Map<ResourceLocation, JsonElement> newInput() {
        return new LinkedHashMap<>();
    }

    private static void put(Map<ResourceLocation, JsonElement> input, String id, String json) {
        input.put(ResourceLocation.parse(id), JsonParser.parseString(json));
    }

    /** Calls the exact protected vanilla apply body via reflection (the OFF path). */
    private static ServerAdvancementManager vanillaApply(Map<ResourceLocation, JsonElement> input) throws Exception {
        ServerAdvancementManager manager = new ServerAdvancementManager(RegistryAccess.EMPTY);
        Method apply = ServerAdvancementManager.class.getDeclaredMethod(
                "apply", Map.class, ResourceManager.class, ProfilerFiller.class);
        apply.setAccessible(true);
        apply.invoke(manager, input, null, InactiveProfiler.INSTANCE);
        return manager;
    }

    private static List<ResourceLocation> loadedIds(ServerAdvancementManager manager) {
        List<ResourceLocation> ids = new ArrayList<>();
        for (AdvancementHolder holder : manager.getAllAdvancements()) {
            ids.add(holder.id());
        }
        return ids;
    }

    private static List<ResourceLocation> rootIds(AdvancementTree tree) {
        List<ResourceLocation> ids = new ArrayList<>();
        for (AdvancementNode node : tree.roots()) {
            ids.add(node.holder().id());
        }
        return ids;
    }

    private static String validationReport(Advancement advancement) {
        ProblemReporter.Collector collector = new ProblemReporter.Collector();
        advancement.validate(collector, RegistryAccess.EMPTY.asGetterLookup());
        return collector.getReport().orElse("");
    }

    /** Result of the test-side mirror of the mixin's replay decision + vanilla post-decode steps. */
    private static final class ReplayResult {
        final Map<ResourceLocation, AdvancementHolder> holders = new LinkedHashMap<>();
        final AdvancementTree tree = new AdvancementTree();
    }

    /**
     * Exact mirror of the mixin's per-entry decision: session lookup by JsonElement identity,
     * cached value / rethrown cached throwable, otherwise live decode. The surrounding
     * try/catch, validate, holder.put and tree.addAll match vanilla.
     */
    private static ReplayResult replay(Map<ResourceLocation, JsonElement> input,
                                       AdvancementPredecodeSession session,
                                       ConditionalOps<JsonElement> ops) {
        ReplayResult result = new ReplayResult();
        for (Map.Entry<ResourceLocation, JsonElement> entry : input.entrySet()) {
            ResourceLocation id = entry.getKey();
            JsonElement json = entry.getValue();
            try {
                Optional<Advancement> decoded;
                AdvancementPredecodeSession.Outcome outcome =
                        session == null ? null : session.lookup(json);
                if (session != null) {
                    session.recordHookCall();
                }
                if (outcome == null) {
                    if (session != null) {
                        session.recordLiveFallback();
                    }
                    decoded = ICondition.getWithWithConditionsCodec(
                            Advancement.CONDITIONAL_CODEC, ops, json);
                } else {
                    session.recordReplay();
                    decoded = AdvancementPredecodeSession.valueOrRethrow(outcome);
                }
                Advancement advancement = decoded.orElse(null);
                if (advancement == null) {
                    continue;
                }
                // Vanilla validate() only logs; it never mutates or skips the entry.
                validationReport(advancement);
                result.holders.put(id, new AdvancementHolder(id, advancement));
            } catch (Exception skippedExactlyLikeVanilla) {
                // Vanilla catch (Exception) -> error log + skip that entry.
            }
        }
        result.tree.addAll(result.holders.values());
        return result;
    }

    private static void assertTreeParity(AdvancementTree expected, AdvancementTree actual) {
        assertEquals(rootIds(expected), rootIds(actual), "tree roots must match in order");
        for (AdvancementNode expectedNode : expected.roots()) {
            ResourceLocation id = expectedNode.holder().id();
            AdvancementNode actualNode = actual.get(id);
            assertNotNull(actualNode, "missing tree node " + id);
            assertEquals(expectedNode.parent() == null ? null : expectedNode.parent().holder().id(),
                    actualNode.parent() == null ? null : actualNode.parent().holder().id(),
                    "parent mismatch for " + id);
            List<ResourceLocation> expectedChildren = new ArrayList<>();
            for (AdvancementNode child : expectedNode.children()) {
                expectedChildren.add(child.holder().id());
            }
            List<ResourceLocation> actualChildren = new ArrayList<>();
            for (AdvancementNode child : actualNode.children()) {
                actualChildren.add(child.holder().id());
            }
            assertEquals(expectedChildren, actualChildren, "children mismatch for " + id);
        }
    }

    private static Map<ResourceLocation, JsonElement> mixedInput() {
        Map<ResourceLocation, JsonElement> input = newInput();
        // Deliberately non-alphabetical roots, plus a child before its parent.
        put(input, "test:zulu", flat("a"));
        put(input, "test:child_before_parent", childOf("test:zulu"));
        for (int i = 0; i < 58; i++) {
            put(input, "test:root_" + i, flat("c" + i));
        }
        put(input, "test:alpha", flat("b"));
        put(input, "test:orphan", childOf("test:missing_parent"));
        put(input, "test:condition_false", conditionFalse());
        put(input, "test:missing_criteria", "{}");
        put(input, "test:json_array", "[]");
        put(input, "test:wrong_requirements",
                "{\"criteria\":{\"a\":{\"trigger\":\"minecraft:impossible\"}},\"requirements\":[[\"b\"]]}");
        // Same JsonElement instance for two ids: both identities are ambiguous and ineligible.
        JsonElement shared = JsonParser.parseString(flat("shared"));
        input.put(ResourceLocation.parse("test:duplicate_one"), shared);
        input.put(ResourceLocation.parse("test:duplicate_two"), shared);
        return input;
    }

    @Test
    void pinnedTargetStillHasTheInstanceLambdaAndExactDecodeInvoke() throws Exception {
        // The @WrapOperation target is a synthetic lambda. Lock the pinned 1.21.1/NeoForge
        // 21.1.266 shape: the lambda is an instance method (so the handler must be instance)
        // and it contains exactly the ICondition.getWithWithConditionsCodec INVOKE the mixin
        // names. A future rename/descriptor change fails this test before it can silently
        // degrade the production feature.
        try (InputStream in = AdvancementPredecodeParityTest.class.getClassLoader()
                .getResourceAsStream("net/minecraft/server/ServerAdvancementManager.class")) {
            assertNotNull(in, "ServerAdvancementManager.class must be on the test classpath");
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
            MethodNode lambda = null;
            for (MethodNode method : node.methods) {
                if ("lambda$apply$0".equals(method.name)) {
                    lambda = method;
                    break;
                }
            }
            assertNotNull(lambda, "the pinned lambda$apply$0 target is gone");
            assertEquals(0, lambda.access & Opcodes.ACC_STATIC,
                    "lambda$apply$0 must remain an instance method (the WrapOperation handler is non-static)");

            boolean foundInvoke = false;
            for (AbstractInsnNode insn : lambda.instructions) {
                if (insn instanceof MethodInsnNode call
                        && call.getOpcode() == Opcodes.INVOKESTATIC
                        && "net/neoforged/neoforge/common/conditions/ICondition".equals(call.owner)
                        && "getWithWithConditionsCodec".equals(call.name)
                        && ("(Lcom/mojang/serialization/Codec;Lcom/mojang/serialization/DynamicOps;"
                        + "Ljava/lang/Object;)Ljava/util/Optional;").equals(call.desc)) {
                    foundInvoke = true;
                }
            }
            assertTrue(foundInvoke, "the exact decode INVOKE target is gone from lambda$apply$0");
        }
    }

    @Test
    void offPathBuildsNoSessionAndRealVanillaApplyLoadsLargeInputInInputOrder() throws Exception {
        Map<ResourceLocation, JsonElement> input = mixedInput();
        assertTrue(input.size() >= AdvancementPredecodeSession.MIN_ENTRIES);

        AdvancementPredecodeSession.Build off =
                AdvancementPredecodeSession.build(input, ops(), false);
        assertNull(off.session, "OFF must never build a session");
        assertFalse(off.restoreInterrupt);

        ServerAdvancementManager manager = vanillaApply(input);
        List<ResourceLocation> expected = new ArrayList<>(input.keySet());
        expected.remove(ResourceLocation.parse("test:condition_false"));
        expected.remove(ResourceLocation.parse("test:missing_criteria"));
        expected.remove(ResourceLocation.parse("test:json_array"));
        expected.remove(ResourceLocation.parse("test:wrong_requirements"));
        assertEquals(expected, loadedIds(manager),
                "OFF path is the unmodified vanilla loop: loaded ids follow input order");
    }

    @Test
    void belowMinEntriesNeverBuildsSessionAndBoundaryBuildsOne() throws Exception {
        Map<ResourceLocation, JsonElement> small = newInput();
        for (int i = 0; i < AdvancementPredecodeSession.MIN_ENTRIES - 1; i++) {
            put(small, "test:small_" + i, flat("s" + i));
        }
        AdvancementPredecodeSession.Build below =
                AdvancementPredecodeSession.build(small, ops(), true);
        assertNull(below.session, "below MIN_ENTRIES the callback must run the exact vanilla loop");
        assertEquals(small.size(), loadedIds(vanillaApply(small)).size());

        put(small, "test:boundary", flat("boundary"));
        assertEquals(AdvancementPredecodeSession.MIN_ENTRIES, small.size());
        AdvancementPredecodeSession.Build atBoundary =
                AdvancementPredecodeSession.build(small, ops(), true);
        assertNotNull(atBoundary.session, "at MIN_ENTRIES pre-decode may engage");
        assertEquals(AdvancementPredecodeSession.MIN_ENTRIES, atBoundary.session.eligibleCount());
    }

    @Test
    void conditionBearingAndDuplicateIdentityEntriesAreNeverPredecoded() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 74; i++) {
            put(input, "test:valid_" + i, flat("v" + i));
        }
        put(input, "test:condition", conditionFalse());
        JsonElement shared = JsonParser.parseString(flat("shared"));
        input.put(ResourceLocation.parse("test:duplicate_one"), shared);
        input.put(ResourceLocation.parse("test:duplicate_two"), shared);

        AdvancementPredecodeSession.Build build =
                AdvancementPredecodeSession.build(input, ops(), true);
        AdvancementPredecodeSession session = build.session;
        assertNotNull(session);
        assertEquals(input.size(), session.inputCount());
        assertEquals(74, session.eligibleCount());
        assertEquals(1, session.conditionBearingCount());
        assertEquals(74, session.predecodedCount());
        assertEquals(0, session.errorCount());
        assertNull(session.lookup(input.get(ResourceLocation.parse("test:condition"))),
                "condition-bearing JSON must never be predecoded");
        assertNull(session.lookup(shared),
                "a JsonElement identity used twice must be ineligible for both entries");
        for (int i = 0; i < 74; i++) {
            JsonElement json = input.get(ResourceLocation.parse("test:valid_" + i));
            assertNotNull(session.lookup(json));
            assertNull(session.lookup(json).error());
        }
    }

    @Test
    void onPathReplayMirrorMatchesOffPathOnTheSameMixedInput() throws Exception {
        Map<ResourceLocation, JsonElement> input = mixedInput();

        ServerAdvancementManager off = vanillaApply(input);
        List<ResourceLocation> expectedIds = loadedIds(off);

        AdvancementPredecodeSession.Build build =
                AdvancementPredecodeSession.build(input, ops(), true);
        assertNotNull(build.session);
        ReplayResult on = replay(input, build.session, ops());

        assertEquals(expectedIds, new ArrayList<>(on.holders.keySet()),
                "ON replay must load the same ids in the same order as OFF");
        assertEquals(off.getAllAdvancements().size(), on.holders.size());

        for (ResourceLocation id : expectedIds) {
            Advancement expected = off.get(id).value();
            Advancement actual = on.holders.get(id).value();
            assertEquals(expected, actual, "decoded Advancement parity for " + id);
            assertEquals(validationReport(expected), validationReport(actual),
                    "validation report (and therefore the vanilla WARN payload) for " + id);
        }
        assertTreeParity(off.tree(), on.tree);

        // The condition skip, two duplicate identities, and three malformed entries fall back live;
        // every other entry is served from the session.
        assertEquals(input.size(), build.session.hookCalls());
        assertEquals(build.session.predecodedCount(), build.session.replayedCount());
        assertEquals(6, build.session.liveFallbacks(),
                "one condition-bearing, two duplicate identities, and three malformed entries take the live fallback");
    }

    @Test
    void malformedEntriesKeepTheExactVanillaExceptionSkipAndNeverAbortTheReload() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 64; i++) {
            put(input, "test:body_" + i, flat("b" + i));
        }
        put(input, "test:missing_criteria", "{}");
        put(input, "test:json_null", "null");
        put(input, "test:json_array", "[]");

        AdvancementPredecodeSession.Build build =
                AdvancementPredecodeSession.build(input, ops(), true);
        AdvancementPredecodeSession session = build.session;
        assertNotNull(session);
        assertEquals(3, session.errorCount(), "three undecodable entries must be counted as worker errors");

        for (String id : List.of("test:missing_criteria", "test:json_null", "test:json_array")) {
            JsonElement json = input.get(ResourceLocation.parse(id));
            assertNull(session.lookup(json),
                    "failed worker outcome must not be cached so live vanilla decode surfaces the exact error for " + id);
            assertThrows(RuntimeException.class,
                    () -> ICondition.getWithWithConditionsCodec(
                            Advancement.CONDITIONAL_CODEC, ops(), json),
                    "vanilla live decode must still fail for " + id);
        }

        ServerAdvancementManager off = vanillaApply(input);
        ReplayResult on = replay(input, session, ops());
        assertEquals(loadedIds(off), new ArrayList<>(on.holders.keySet()));
        assertEquals(64, on.holders.size(), "only the three malformed entries are skipped");
        assertEquals(3, session.liveFallbacks(), "all three malformed entries must fall back to live vanilla decode");
    }

    @Test
    void flakyWorkerExceptionRecoversSequentiallyOnCallingThread() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 64; i++) {
            put(input, "test:stable_" + i, flat("s" + i));
        }
        JsonElement flakyJson = JsonParser.parseString(flat("flaky_exc"));
        ResourceLocation flakyId = ResourceLocation.parse("test:flaky_exc");
        input.put(flakyId, flakyJson);

        AtomicInteger flakyCalls = new AtomicInteger();
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(
                input, true, json -> {
                    if (json == flakyJson && flakyCalls.incrementAndGet() == 1) {
                        throw new java.util.ConcurrentModificationException("transient parallel codec race");
                    }
                    return ICondition.getWithWithConditionsCodec(
                            Advancement.CONDITIONAL_CODEC, ops(), json);
                });
        AdvancementPredecodeSession session = build.session;
        assertNotNull(session);
        assertEquals(1, session.errorCount());
        assertNull(session.lookup(flakyJson),
                "transient worker RuntimeException must not be cached in outcomes");

        ReplayResult on = replay(input, session, ops());
        assertEquals(1, session.liveFallbacks(), "flaky entry must fall back to sequential live decode");
        assertNotNull(on.holders.get(flakyId),
                "sequential live decode must recover the advancement after a parallel-only exception");
        assertEquals(65, on.holders.size());
    }

    @Test
    void flakyWorkerEmptyOutcomeRecoversSequentiallyOnCallingThread() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 64; i++) {
            put(input, "test:stable_" + i, flat("s" + i));
        }
        JsonElement flakyJson = JsonParser.parseString(flat("flaky_empty"));
        ResourceLocation flakyId = ResourceLocation.parse("test:flaky_empty");
        input.put(flakyId, flakyJson);

        AtomicInteger flakyCalls = new AtomicInteger();
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(
                input, true, json -> {
                    if (json == flakyJson && flakyCalls.incrementAndGet() == 1) {
                        return Optional.empty();
                    }
                    return ICondition.getWithWithConditionsCodec(
                            Advancement.CONDITIONAL_CODEC, ops(), json);
                });
        AdvancementPredecodeSession session = build.session;
        assertNotNull(session);
        assertEquals(0, session.errorCount());
        assertNull(session.lookup(flakyJson),
                "worker Optional.empty() must not be cached in outcomes");

        ReplayResult on = replay(input, session, ops());
        assertEquals(1, session.liveFallbacks(), "empty worker outcome must be re-verified sequentially");
        assertNotNull(on.holders.get(flakyId),
                "sequential live decode must recover the advancement after a parallel-only empty");
        assertEquals(65, on.holders.size());
    }

    @Test
    void predecodeApplyWarmsConditionContextBeforeSubmittingWorkersAndFailsClosed() throws Exception {
        try (InputStream in = AdvancementPredecodeParityTest.class.getClassLoader()
                .getResourceAsStream("com/atmmemopt/mixin/startup/AdvancementPredecodeMixin.class")) {
            assertNotNull(in, "AdvancementPredecodeMixin.class must be on the test classpath");
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
            MethodNode predecodeApply = null;
            for (MethodNode method : node.methods) {
                if ("atmmemopt$predecodeApply".equals(method.name)) {
                    predecodeApply = method;
                    break;
                }
            }
            assertNotNull(predecodeApply, "atmmemopt$predecodeApply must exist");

            int getContextIdx = -1;
            int getAllTagsIdx = -1;
            int buildIdx = -1;
            int idx = 0;
            for (AbstractInsnNode insn : predecodeApply.instructions) {
                if (insn instanceof MethodInsnNode call) {
                    if ("atmmemopt$getConditionContext".equals(call.name) && getContextIdx == -1) {
                        getContextIdx = idx;
                    } else if ("getAllTags".equals(call.name) && getAllTagsIdx == -1) {
                        getAllTagsIdx = idx;
                    } else if ("build".equals(call.name)
                            && "com/atmmemopt/opt/startup/AdvancementPredecodeSession".equals(call.owner)
                            && buildIdx == -1) {
                        buildIdx = idx;
                    }
                }
                idx++;
            }
            assertTrue(getContextIdx >= 0, "atmmemopt$predecodeApply must fetch ConditionContext");
            assertTrue(getAllTagsIdx > getContextIdx,
                    "atmmemopt$predecodeApply must warm ConditionContext via getAllTags()");
            assertTrue(buildIdx > getAllTagsIdx,
                    "ConditionContext warm-up must happen on the calling thread before AdvancementPredecodeSession.build");
            boolean catchesRuntime = predecodeApply.tryCatchBlocks.stream()
                    .anyMatch(tcb -> "java/lang/RuntimeException".equals(tcb.type));
            assertTrue(catchesRuntime,
                    "warm-up RuntimeException must be caught so setup fails closed to the vanilla loop");
        }
    }

    @Test
    void cachedNonRuntimeThrowableIsNotCachedAndValueOrRethrowWrapsCheckedExceptions() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 64; i++) {
            put(input, "test:checked_" + i, flat("c" + i));
        }
        JsonElement checkedJson = JsonParser.parseString(flat("checked"));
        input.put(ResourceLocation.parse("test:checked_error"), checkedJson);

        Exception checked = new java.io.IOException("synthetic checked decode failure");
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(
                input, true, json -> {
                    if (json == checkedJson) {
                        throw checked;
                    }
                    return ICondition.getWithWithConditionsCodec(
                            Advancement.CONDITIONAL_CODEC, ops(), json);
                });
        assertNotNull(build.session);
        assertNull(build.session.lookup(checkedJson),
                "worker checked exception must not be cached; calling thread falls back to live decode");
        RuntimeException wrapped = assertThrows(RuntimeException.class,
                () -> AdvancementPredecodeSession.valueOrRethrow(
                        AdvancementPredecodeSession.Outcome.fail(checked)));
        assertSame(checked, wrapped.getCause(),
                "valueOrRethrow still wraps checked throwables if ever called directly");
    }

    @Test
    void duplicateJsonIdentityFallsBackLiveForBothEntriesAndLoadsBoth() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 64; i++) {
            put(input, "test:unique_" + i, flat("u" + i));
        }
        JsonElement shared = JsonParser.parseString(flat("shared"));
        input.put(ResourceLocation.parse("test:shared_one"), shared);
        input.put(ResourceLocation.parse("test:shared_two"), shared);

        AdvancementPredecodeSession session =
                AdvancementPredecodeSession.build(input, ops(), true).session;
        assertNotNull(session);
        assertNull(session.lookup(shared));
        assertEquals(64, session.eligibleCount());
        assertEquals(2, session.inputCount() - session.eligibleCount(),
                "the two duplicate entries are ineligible; the condition count is zero");

        ReplayResult on = replay(input, session, ops());
        assertEquals(2, session.liveFallbacks(), "both duplicate entries must decode live");
        assertNotNull(on.holders.get(ResourceLocation.parse("test:shared_one")));
        assertNotNull(on.holders.get(ResourceLocation.parse("test:shared_two")));
        assertEquals(66, on.holders.size());
    }

    @Test
    void forcedWorkerErrorDiscardsTheWholeSession() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 80; i++) {
            put(input, "test:worker_" + i, flat("w" + i));
        }
        AtomicInteger calls = new AtomicInteger();
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(
                input, true, json -> {
                    if (calls.incrementAndGet() == 3) {
                        throw new AssertionError("synthetic worker JVM error");
                    }
                    return ICondition.getWithWithConditionsCodec(
                            Advancement.CONDITIONAL_CODEC, ops(), json);
                });
        assertNull(build.session, "any captured Error must discard the whole session");
        // The vanilla loop still completes the load.
        assertEquals(80, loadedIds(vanillaApply(input)).size());
    }

    @Test
    void interruptedWorkerDiscardsTheWholeSession() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 80; i++) {
            put(input, "test:interrupt_" + i, flat("i" + i));
        }
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(
                input, true, json -> {
                    throw new InterruptedException("synthetic worker interruption");
                });
        assertNull(build.session, "an interrupted worker must discard the whole session");
        assertEquals(80, loadedIds(vanillaApply(input)).size());
    }

    @Test
    void callerInterruptionDuringJoinDiscardsSessionRestoresTheFlagAndVanillaCompletes() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 80; i++) {
            put(input, "test:join_" + i, flat("j" + i));
        }
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread testThread = Thread.currentThread();
        Thread.interrupted(); // start from a known-clear state

        Thread interrupter = new Thread(() -> {
            try {
                if (started.await(5, TimeUnit.SECONDS)) {
                    Thread.sleep(100);
                    testThread.interrupt();
                    interrupted.set(true);
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, "m47-test-interrupter");

        AdvancementPredecodeSession.Build build;
        try {
            interrupter.start();
            build = AdvancementPredecodeSession.build(input, true, json -> {
                started.countDown();
                release.await(10, TimeUnit.SECONDS);
                return ICondition.getWithWithConditionsCodec(
                        Advancement.CONDITIONAL_CODEC, ops(), json);
            });
        } finally {
            release.countDown();
            interrupter.join(5000);
            Thread.interrupted();
        }

        assertTrue(interrupted.get(), "test harness must actually interrupt the caller");
        assertNull(build.session, "caller interruption must discard the session");
        assertTrue(build.restoreInterrupt, "the caller interrupt must be restored after the vanilla work");
        assertFalse(Thread.currentThread().isInterrupted(),
                "the interrupt flag must be clear while the vanilla fallback runs");
        assertEquals(80, loadedIds(vanillaApply(input)).size(),
                "vanilla must still complete the load after interruption");
    }

    @Test
    void interruptRestoreFlagIsPerThreadAndStaleStateDoesNotLeak() throws Exception {
        Class<?> mixin = Class.forName("com.atmmemopt.mixin.startup.AdvancementPredecodeMixin");
        assertThrows(NoSuchFieldException.class,
                () -> mixin.getDeclaredField("atmmemopt$restoreInterrupt"),
                "the restore flag must not be an instance field on the manager/mixin");
        Field flagField = mixin.getDeclaredField("ATMMEMOPT$RESTORE_INTERRUPT");
        assertTrue(Modifier.isStatic(flagField.getModifiers()),
                "the restore flag must be static so concurrent applies share the ThreadLocal");
        assertTrue(Modifier.isFinal(flagField.getModifiers()));
        assertEquals(ThreadLocal.class, flagField.getType());
        flagField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ThreadLocal<Boolean> flag = (ThreadLocal<Boolean>) flagField.get(null);

        try {
            flag.remove();
            flag.set(true);
            AtomicBoolean otherThreadSaw = new AtomicBoolean(true);
            Thread other = new Thread(() -> {
                otherThreadSaw.set(flag.get());
                flag.set(true);
                flag.remove();
            }, "m47-test-restore-flag");
            other.start();
            other.join(5000);
            assertFalse(other.isAlive(), "the probe thread must finish");
            assertFalse(otherThreadSaw.get(),
                    "another thread must not observe this thread's restore flag");
            assertTrue(flag.get(),
                    "this thread's restore flag must survive another thread's write/remove");
            flag.remove();
            assertFalse(flag.get(),
                    "remove() must reset the per-thread flag so a later apply starts clean");
        } finally {
            flag.remove();
        }
    }

    @Test
    void multipleChunksPredecodeEveryEligibleEntryAndPreserveInputOrder() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        int count = AdvancementPredecodeSession.CHUNK_SIZE * 2 + 37;
        for (int i = 0; i < count; i++) {
            put(input, "test:chunk_" + i, flat("k" + i));
        }
        AdvancementPredecodeSession session =
                AdvancementPredecodeSession.build(input, ops(), true).session;
        assertNotNull(session);
        assertEquals(count, session.eligibleCount());
        assertEquals(count, session.predecodedCount());
        assertEquals(0, session.errorCount());
        for (JsonElement json : input.values()) {
            assertNotNull(session.lookup(json));
        }
        assertEquals(new ArrayList<>(input.keySet()), loadedIds(vanillaApply(input)),
                "chunking must not change loaded order");
    }

    @Test
    void jsonNullAndNonObjectValuesFallBackLiveAndSurfaceExactVanillaErrors() throws Exception {
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 64; i++) {
            put(input, "test:ok_" + i, flat("o" + i));
        }
        input.put(ResourceLocation.parse("test:json_null_value"), JsonNull.INSTANCE);
        input.put(ResourceLocation.parse("test:array_value"), JsonParser.parseString("[]"));

        AdvancementPredecodeSession session =
                AdvancementPredecodeSession.build(input, ops(), true).session;
        assertNotNull(session);
        assertNull(session.lookup(JsonNull.INSTANCE),
                "failed worker outcome for JsonNull must not be cached; live decode surfaces vanilla error");
        assertEquals(2, session.errorCount());

        ServerAdvancementManager off = vanillaApply(input);
        ReplayResult on = replay(input, session, ops());
        assertEquals(loadedIds(off), new ArrayList<>(on.holders.keySet()));
        assertEquals(64, on.holders.size());
        assertEquals(2, session.liveFallbacks(),
                "both undecodable values fall back to live vanilla decode");
    }

    @Test
    void nestedConditionsKeyDetectedAndExcludedFromWorkers() throws Exception {
        assertTrue(AdvancementPredecodeSession.containsConditionsKey(
                JsonParser.parseString(conditionFalse())),
                "top-level neoforge:conditions must be detected");
        assertTrue(AdvancementPredecodeSession.containsConditionsKey(
                JsonParser.parseString("{\"criteria\":{\"c\":{\"neoforge:conditions\":[{\"type\":\"neoforge:false\"}]}}}")),
                "nested object neoforge:conditions must be detected");
        assertTrue(AdvancementPredecodeSession.containsConditionsKey(
                JsonParser.parseString("{\"list\":[1,{\"inner\":[{\"neoforge:conditions\":[]}]}]}")),
                "nested array neoforge:conditions must be detected");
        assertFalse(AdvancementPredecodeSession.containsConditionsKey(
                JsonParser.parseString(flat("plain"))),
                "plain advancement JSON must not be flagged as condition-bearing");
        assertFalse(AdvancementPredecodeSession.containsConditionsKey(JsonNull.INSTANCE));
        assertFalse(AdvancementPredecodeSession.containsConditionsKey(null));

        AdvancementPredecodeSession.resetStatsForTesting();
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 64; i++) {
            put(input, "test:plain_" + i, flat("p" + i));
        }
        JsonElement nestedCond = JsonParser.parseString(
                "{\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}},"
                        + "\"extra\":{\"nested\":[{\"neoforge:conditions\":[{\"type\":\"neoforge:false\"}]}]}}");
        ResourceLocation nestedId = ResourceLocation.parse("test:nested_cond");
        input.put(nestedId, nestedCond);

        AtomicBoolean workerSawNested = new AtomicBoolean(false);
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(
                input, true, json -> {
                    if (json == nestedCond) {
                        workerSawNested.set(true);
                    }
                    return ICondition.getWithWithConditionsCodec(
                            Advancement.CONDITIONAL_CODEC, ops(), json);
                });
        assertNotNull(build.session);
        assertFalse(workerSawNested.get(),
                "nested neoforge:conditions entry must never be submitted to a worker");
        assertNull(build.session.lookup(nestedCond),
                "nested neoforge:conditions entry must fall back to live vanilla decode");
        assertEquals(1, build.session.conditionBearingCount());
        assertEquals(1L, AdvancementPredecodeSession.getTotalConditionFallbacks());

        ServerAdvancementManager off = vanillaApply(input);
        ReplayResult on = replay(input, build.session, ops());
        assertEquals(loadedIds(off), new ArrayList<>(on.holders.keySet()),
                "nested condition-bearing entry must match vanilla exactly");
    }

    @Test
    void emptyAndNullInputsBuildNoSessionAndSubmitNoWorkers() {
        AtomicInteger calls = new AtomicInteger();
        AdvancementPredecodeSession.Build emptyBuild = AdvancementPredecodeSession.build(
                Map.of(), true, json -> {
                    calls.incrementAndGet();
                    return Optional.empty();
                });
        assertNull(emptyBuild.session, "empty input must not build a session");
        assertFalse(emptyBuild.restoreInterrupt);

        AdvancementPredecodeSession.Build nullBuild = AdvancementPredecodeSession.build(
                null, true, json -> {
                    calls.incrementAndGet();
                    return Optional.empty();
                });
        assertNull(nullBuild.session, "null input must not build a session");
        assertFalse(nullBuild.restoreInterrupt);
        assertEquals(0, calls.get(), "empty and null inputs must submit no worker tasks");
    }

    @Test
    void twoConsecutiveReloadsCarryNoStaleStateAndMatchVanilla() throws Exception {
        AdvancementPredecodeSession.resetStatsForTesting();

        Map<ResourceLocation, JsonElement> reload1 = newInput();
        for (int i = 0; i < 64; i++) {
            put(reload1, "test:r1_" + i, flat("r1_" + i));
        }
        put(reload1, "test:r1_cond", conditionFalse());

        ServerAdvancementManager off1 = vanillaApply(reload1);
        AdvancementPredecodeSession session1 =
                AdvancementPredecodeSession.build(reload1, ops(), true).session;
        assertNotNull(session1);
        ReplayResult on1 = replay(reload1, session1, ops());
        assertEquals(loadedIds(off1), new ArrayList<>(on1.holders.keySet()),
                "reload 1 ON must match reload 1 OFF");
        assertTreeParity(off1.tree(), on1.tree);

        Map<ResourceLocation, JsonElement> reload2 = newInput();
        for (int i = 0; i < 66; i++) {
            put(reload2, "test:r2_" + i, flat("r2_" + i));
        }
        ServerAdvancementManager off2 = vanillaApply(reload2);
        AdvancementPredecodeSession session2 =
                AdvancementPredecodeSession.build(reload2, ops(), true).session;
        assertNotNull(session2);
        // Session 2 must not contain any JsonElement from reload 1.
        for (JsonElement r1Json : reload1.values()) {
            assertNull(session2.lookup(r1Json),
                    "reload 2 session must not leak outcomes from reload 1");
        }
        ReplayResult on2 = replay(reload2, session2, ops());
        assertEquals(loadedIds(off2), new ArrayList<>(on2.holders.keySet()),
                "reload 2 ON must match reload 2 OFF");
        assertTreeParity(off2.tree(), on2.tree);

        assertEquals(2L, AdvancementPredecodeSession.getTotalSessions());
        assertEquals(64L + 66L, AdvancementPredecodeSession.getTotalPredecoded());
        assertEquals(64L + 66L, AdvancementPredecodeSession.getTotalReplayed());
        assertEquals(1L, AdvancementPredecodeSession.getTotalFallbacks());
        assertEquals(1L, AdvancementPredecodeSession.getTotalConditionFallbacks());
        assertEquals(0L, AdvancementPredecodeSession.getTotalAbortedSessions());
    }

    @Test
    void abortedSessionsIncrementCumulativeCounter() {
        AdvancementPredecodeSession.resetStatsForTesting();
        Map<ResourceLocation, JsonElement> input = newInput();
        for (int i = 0; i < 64; i++) {
            put(input, "test:abort_" + i, flat("a" + i));
        }
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(
                input, true, json -> {
                    throw new AssertionError("synthetic worker error for counter test");
                });
        assertNull(build.session);
        assertEquals(1L, AdvancementPredecodeSession.getTotalAbortedSessions(),
                "worker Error abort must increment abortedSessions counter");
        assertEquals(0L, AdvancementPredecodeSession.getTotalSessions());
    }
}

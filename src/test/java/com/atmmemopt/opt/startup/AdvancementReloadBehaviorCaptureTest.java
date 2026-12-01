package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementNode;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.common.conditions.FalseCondition;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Wave 18 behavior capture: freezes the CURRENT vanilla {@code ServerAdvancementManager.apply}
 * contract that any future parallel pre-decode/implementation must preserve.
 *
 * <p>This test intentionally calls the real vanilla apply body (the only state-mutating path
 * today) with a {@link LinkedHashMap} whose iteration order is known. It captures:
 * <ul>
 *   <li>which entries become loaded advancements (count),</li>
 *   <li>the exact iteration order of {@code getAllAdvancements()} (the order a future
 *       parallel replay must reproduce),</li>
 *   <li>the fail-soft error handling: malformed/undecodable entries are logged and skipped,
 *       they never abort the whole reload,</li>
 *   <li>condition-gated entries are omitted without aborting, and</li>
 *   <li>the resulting {@link net.minecraft.advancements.AdvancementTree} roots/links.</li>
 * </ul>
 *
 * <p>The test invokes the real vanilla apply body via reflection. A full
 * {@code Bootstrap.bootStrap()} cannot run in plain JUnit (it validates creative tabs and
 * needs {@code en_us.json} from the game assets), so the harness flips the same
 * {@code Bootstrap.isBootstrapped} guard that {@code DataComponentPatchOptHelperTest} and
 * {@code PropertyInterningTransparencyTest} already use, registers the built-in criterion
 * triggers, and registers the built-in {@code neoforge:false} condition that
 * {@code NeoForgeMod} normally adds during mod loading. No production state is changed.
 *
 * <p>Test advancements intentionally have no display icon, so {@code DisplayInfo} decoding and
 * {@code TreeNodePosition} are out of scope (they are order-sensitive tree work that the
 * analysis rejects for parallelization). The tree's roots/links and the loaded-holder order,
 * which are the parts a replay implementation must reproduce, are asserted.
 */
class AdvancementReloadBehaviorCaptureTest {

    @BeforeAll
    static void bootstrapRegistries() throws Exception {
        // Minimal bootstrap: the real Bootstrap.bootStrap() also validates creative tabs and
        // therefore loads en_us.json, which is not on the plain-JUnit classpath (the previous
        // attempt died in Language.loadDefault). The advancement codecs only need the built-in
        // criterion-trigger registry to be registered, so flip the guard the same way
        // Bootstrap.bootStrap() does and let BuiltInRegistries register its loaders.
        // Test-harness setup only; no game state is mutated by the assertions below.
        SharedConstants.tryDetectVersion();
        Field bootstrapped = Bootstrap.class.getDeclaredField("isBootstrapped");
        bootstrapped.setAccessible(true);
        bootstrapped.setBoolean(null, true);
        // Force BuiltInRegistries' static registration and the trigger registry's contents.
        // Referencing TRIGGER_TYPES alone only registers the loader; CriteriaTriggers'
        // static init (triggered by the advancement codec) adds the actual triggers before
        // anything freezes the registry.
        BuiltInRegistries.TRIGGER_TYPES.getClass();
        // NeoForgeMod normally populates the condition-serializer registry during mod
        // construction; plain JUnit has no mod loading. Register the built-in
        // neoforge:false condition this test exercises (registration order/identity is
        // irrelevant to the vanilla apply contract). Guard against a duplicate if another
        // test in the same worker already registered it.
        ResourceLocation falseCondition = ResourceLocation.fromNamespaceAndPath("neoforge", "false");
        if (!NeoForgeRegistries.CONDITION_SERIALIZERS.containsKey(falseCondition)) {
            Registry.register(NeoForgeRegistries.CONDITION_SERIALIZERS, falseCondition, FalseCondition.CODEC);
        }
    }

    /** Minimal advancement JSON: no parent, no display, one always-satisfiable criterion. */
    private static String flat(String criterionName) {
        return "{\"criteria\":{\"" + criterionName + "\":{\"trigger\":\"minecraft:impossible\"}}}";
    }

    private static String childOf(String parent) {
        return "{\"parent\":\"" + parent + "\","
                + "\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}";
    }

    /** Calls the exact protected vanilla apply body via reflection. */
    private static ServerAdvancementManager apply(Map<ResourceLocation, JsonElement> input) throws Exception {
        ServerAdvancementManager manager = new ServerAdvancementManager(RegistryAccess.EMPTY);
        Method apply = ServerAdvancementManager.class.getDeclaredMethod(
                "apply", Map.class, ResourceManager.class, ProfilerFiller.class);
        apply.setAccessible(true);
        apply.invoke(manager, input, null, InactiveProfiler.INSTANCE);
        return manager;
    }

    private static Map<ResourceLocation, JsonElement> ordered(String... idThenJson) {
        Map<ResourceLocation, JsonElement> input = new LinkedHashMap<>();
        for (int i = 0; i < idThenJson.length; i += 2) {
            input.put(ResourceLocation.parse(idThenJson[i]), JsonParser.parseString(idThenJson[i + 1]));
        }
        return input;
    }

    private static List<ResourceLocation> loadedIds(ServerAdvancementManager manager) {
        List<ResourceLocation> ids = new ArrayList<>();
        for (AdvancementHolder holder : manager.getAllAdvancements()) {
            ids.add(holder.id());
        }
        return ids;
    }

    @Test
    void validEntriesLoadInInputOrderWhileMalformedEntriesAreLoggedSkippedAndNeverAbort() throws Exception {
        ServerAdvancementManager manager = apply(ordered(
                "test:first", flat("a"),
                "test:missing_criteria", "{}",
                "test:second", flat("b"),
                "test:unknown_trigger", "{\"criteria\":{\"x\":{\"trigger\":\"minecraft:not_a_real_trigger\"}}}",
                "test:third", flat("c"),
                "test:wrong_requirements", "{\"criteria\":{\"a\":{\"trigger\":\"minecraft:impossible\"}},"
                        + "\"requirements\":[[\"b\"]]}"
        ));

        assertEquals(List.of(
                        ResourceLocation.parse("test:first"),
                        ResourceLocation.parse("test:second"),
                        ResourceLocation.parse("test:third")),
                loadedIds(manager),
                "loaded advancement count and input-iteration order must match vanilla apply");
        assertEquals(3, manager.getAllAdvancements().size());

        assertNotNull(manager.get(ResourceLocation.parse("test:first")));
        assertNull(manager.get(ResourceLocation.parse("test:missing_criteria")),
                "a decode error must skip exactly that entry");
        assertNull(manager.get(ResourceLocation.parse("test:unknown_trigger")));
        assertNull(manager.get(ResourceLocation.parse("test:wrong_requirements")));

        List<ResourceLocation> roots = new ArrayList<>();
        for (AdvancementNode node : manager.tree().roots()) {
            roots.add(node.holder().id());
        }
        assertEquals(3, roots.size(), "all three valid entries are parentless roots");
        assertNotNull(manager.tree().get(ResourceLocation.parse("test:second")));
        assertNull(manager.tree().get(ResourceLocation.parse("test:missing_criteria")));
    }

    @Test
    void nonObjectJsonElementIsHandledLikeAnyOtherDecodeErrorAndSkipsOnlyThatEntry() throws Exception {
        Map<ResourceLocation, JsonElement> input = new LinkedHashMap<>();
        input.put(ResourceLocation.parse("test:before"), JsonParser.parseString(flat("a")));
        input.put(ResourceLocation.parse("test:json_null"), JsonNull.INSTANCE);
        input.put(ResourceLocation.parse("test:json_array"), JsonParser.parseString("[]"));
        input.put(ResourceLocation.parse("test:after"), JsonParser.parseString(flat("b")));

        ServerAdvancementManager manager = apply(input);

        assertEquals(List.of(ResourceLocation.parse("test:before"), ResourceLocation.parse("test:after")),
                loadedIds(manager));
        assertEquals(2, manager.getAllAdvancements().size());
        assertNull(manager.get(ResourceLocation.parse("test:json_null")));
        assertNull(manager.get(ResourceLocation.parse("test:json_array")));
    }

    @Test
    void conditionGatedEntryIsOmittedWithoutAbortingOrReorderingTheRest() throws Exception {
        ServerAdvancementManager manager = apply(ordered(
                "test:kept_before", flat("a"),
                "test:condition_skipped", "{\"neoforge:conditions\":[{\"type\":\"neoforge:false\"}],"
                        + "\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}",
                "test:kept_after", flat("b")
        ));

        assertEquals(List.of(ResourceLocation.parse("test:kept_before"), ResourceLocation.parse("test:kept_after")),
                loadedIds(manager),
                "condition-gated entries are omitted, and surviving entries keep input order");
        assertEquals(2, manager.getAllAdvancements().size());
        assertNull(manager.get(ResourceLocation.parse("test:condition_skipped")));
        assertNull(manager.tree().get(ResourceLocation.parse("test:condition_skipped")));
    }

    @Test
    void treeLinksChildToParentEvenWhenChildAppearsBeforeParentInInputOrder() throws Exception {
        ServerAdvancementManager manager = apply(ordered(
                "test:child", childOf("test:parent"),
                "test:parent", flat("p"),
                "test:root", flat("r")
        ));

        assertEquals(List.of(ResourceLocation.parse("test:child"), ResourceLocation.parse("test:parent"),
                        ResourceLocation.parse("test:root")),
                loadedIds(manager),
                "loaded holder order must remain the input map order, independent of tree insertion");

        AdvancementNode child = manager.tree().get(ResourceLocation.parse("test:child"));
        AdvancementNode parent = manager.tree().get(ResourceLocation.parse("test:parent"));
        assertNotNull(child);
        assertNotNull(parent);
        assertEquals(parent, child.parent(), "child must be linked to its parent");
        List<ResourceLocation> roots = new ArrayList<>();
        for (AdvancementNode node : manager.tree().roots()) {
            roots.add(node.holder().id());
        }
        assertEquals(List.of(ResourceLocation.parse("test:parent"), ResourceLocation.parse("test:root")),
                roots, "root order follows loaded-holder input order");
        List<ResourceLocation> parentChildren = new ArrayList<>();
        for (AdvancementNode node : parent.children()) {
            parentChildren.add(node.holder().id());
        }
        assertEquals(List.of(ResourceLocation.parse("test:child")), parentChildren);
    }

    @Test
    void inputIterationOrderIsPreservedEvenWhenItIsNotAlphabetical() throws Exception {
        // Deliberately reverse-alphabetical input: a future parallel merge that sorts,
        // deduplicates through a hash structure, or rebuilds the map out of order would
        // change this list.
        ServerAdvancementManager manager = apply(ordered(
                "test:zulu", flat("a"),
                "test:alpha", flat("b"),
                "test:mike", flat("c")
        ));

        assertEquals(List.of(ResourceLocation.parse("test:zulu"), ResourceLocation.parse("test:alpha"),
                        ResourceLocation.parse("test:mike")),
                loadedIds(manager),
                "loaded holder order follows the input map iteration order, not a sorted order");

        List<ResourceLocation> roots = new ArrayList<>();
        for (AdvancementNode node : manager.tree().roots()) {
            roots.add(node.holder().id());
        }
        assertEquals(List.of(ResourceLocation.parse("test:zulu"), ResourceLocation.parse("test:alpha"),
                        ResourceLocation.parse("test:mike")),
                roots, "root insertion order follows the same loaded-holder order");
    }

    @Test
    void largeBatchVanillaApplyPreservesOrderAndSkipsMalformedAndConditionEntries() throws Exception {
        // Wave 19 extension: M47's MIN_ENTRIES is 64, so capture the exact vanilla loop's
        // order/skip behavior for a batch at that scale. This is still the real unmodified
        // apply body; it is the OFF-path baseline the M47 session/replay tests compare with.
        Map<ResourceLocation, JsonElement> input = new LinkedHashMap<>();
        List<ResourceLocation> expected = new ArrayList<>();
        for (int i = 0; i < 70; i++) {
            ResourceLocation id = ResourceLocation.parse(String.format("test:batch_%02d", i));
            if (i == 17) {
                input.put(id, JsonParser.parseString("{}")); // missing criteria -> decode skip
            } else if (i == 41) {
                input.put(id, JsonParser.parseString("{\"neoforge:conditions\":["
                        + "{\"type\":\"neoforge:false\"}],\"criteria\":{\"done\":"
                        + "{\"trigger\":\"minecraft:impossible\"}}}")); // condition skip
            } else {
                input.put(id, JsonParser.parseString(flat("c" + i)));
                expected.add(id);
            }
        }

        ServerAdvancementManager manager = apply(input);

        assertEquals(expected, loadedIds(manager),
                "a >=64-entry vanilla apply must keep input order and skip only the bad entries");
        assertEquals(68, manager.getAllAdvancements().size());
        assertEquals(expected, rootsOf(manager), "root order follows the same loaded-holder order");
        assertNull(manager.get(ResourceLocation.parse("test:batch_17")));
        assertNull(manager.get(ResourceLocation.parse("test:batch_41")));
    }

    private static List<ResourceLocation> rootsOf(ServerAdvancementManager manager) {
        List<ResourceLocation> roots = new ArrayList<>();
        for (AdvancementNode node : manager.tree().roots()) {
            roots.add(node.holder().id());
        }
        return roots;
    }

    @Test
    void advancementWithMissingParentStaysInMapButIsAbsentFromTree() throws Exception {
        // Vanilla decodes the holder first, then AdvancementTree.addAll drops nodes whose
        // parent id never resolves. This is a tree-only skip, not a decode error.
        ServerAdvancementManager manager = apply(ordered(
                "test:orphan", childOf("test:missing_parent"),
                "test:root", flat("r")
        ));

        assertEquals(List.of(ResourceLocation.parse("test:orphan"), ResourceLocation.parse("test:root")),
                loadedIds(manager),
                "an unresolvable parent must not remove the decoded holder");
        assertEquals(2, manager.getAllAdvancements().size());
        assertNotNull(manager.get(ResourceLocation.parse("test:orphan")));
        assertNull(manager.tree().get(ResourceLocation.parse("test:orphan")),
                "the orphan is not inserted into the tree");
        assertNotNull(manager.tree().get(ResourceLocation.parse("test:root")));
        List<ResourceLocation> roots = new ArrayList<>();
        for (AdvancementNode node : manager.tree().roots()) {
            roots.add(node.holder().id());
        }
        assertEquals(List.of(ResourceLocation.parse("test:root")), roots);
    }
}

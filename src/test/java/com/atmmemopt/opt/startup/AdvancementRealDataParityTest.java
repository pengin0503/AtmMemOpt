package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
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
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.FalseCondition;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.registries.NeoForgeRegistries;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 28: real-data fixture parity tests for Module 47 (advancements), derived from the
 * ATM10 v8.6 corpus (9,838 real advancement JSON files across 41 sources; see REAL_DATA_SHAPES.md).
 */
class AdvancementRealDataParityTest {

    /**
     * All 9 distinct {@code neoforge:conditions} types observed across the 967 condition-bearing
     * advancement files in ATM10 v8.6.
     */
    private static final List<String> ALL_CORPUS_CONDITION_FIXTURES = List.of(
            // 1. neoforge:tag_empty + 2. neoforge:not (891 / 875 occurrences)
            "{\"neoforge:conditions\":[{\"type\":\"neoforge:not\",\"value\":{\"type\":\"neoforge:tag_empty\",\"tag\":\"c:ingots/steel\"}}],\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}",
            // 3. neoforge:mod_loaded (222 occurrences)
            "{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"create\"}],\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}",
            // 4. neoforge:item_exists (193 occurrences)
            "{\"neoforge:conditions\":[{\"type\":\"neoforge:item_exists\",\"item\":\"minecraft:diamond\"}],\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}",
            // 5. neoforge:and (1 occurrence)
            "{\"neoforge:conditions\":[{\"type\":\"neoforge:and\",\"values\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"create\"}]}],\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}",
            // 6. comforts:hammock_enabled (34 occurrences)
            "{\"neoforge:conditions\":[{\"type\":\"comforts:hammock_enabled\"}],\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}",
            // 7. comforts:sleeping_bag_enabled (32 occurrences)
            "{\"neoforge:conditions\":[{\"type\":\"comforts:sleeping_bag_enabled\"}],\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}",
            // 8. farmersdelight:vanilla_crates_enabled (3 occurrences)
            "{\"neoforge:conditions\":[{\"type\":\"farmersdelight:vanilla_crates_enabled\"}],\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}",
            // 9. twilightforest:uncrafting_table_enabled (1 occurrence)
            "{\"neoforge:conditions\":[{\"type\":\"twilightforest:uncrafting_table_enabled\"}],\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}"
    );

    /**
     * Real shape representing 8,809 files (89.5% of corpus): recipe-unlock advancement with
     * {@code parent}, no {@code display}, {@code minecraft:recipe_unlocked} + second criterion,
     * {@code requirements} OR-group, and {@code rewards.recipes}.
     */
    private static final String RECIPE_UNLOCK_JSON = """
            {
              "parent": "minecraft:recipes/root",
              "criteria": {
                "has_the_recipe": {
                  "trigger": "minecraft:recipe_unlocked",
                  "conditions": {
                    "recipe": "wave28:steel_ingot"
                  }
                },
                "has_item": {
                  "trigger": "minecraft:impossible"
                }
              },
              "requirements": [
                ["has_the_recipe", "has_item"]
              ],
              "rewards": {
                "recipes": ["wave28:steel_ingot"]
              }
            }
            """;

    /**
     * Real shape representing progression advancements with {@code sends_telemetry_event} (740 files)
     * and {@code rewards.experience} (48 files) + {@code rewards.loot} (14 files).
     */
    private static final String TELEMETRY_AND_REWARDS_JSON = """
            {
              "parent": "wave28:root",
              "criteria": {
                "done": {
                  "trigger": "minecraft:impossible"
                }
              },
              "rewards": {
                "experience": 100,
                "loot": ["wave28:chests/reward"]
              },
              "sends_telemetry_event": true
            }
            """;

    /**
     * Real shape observed in 1 corpus file (productivebees treat_on_nest.json):
     * duplicate {@code conditions} key in a criterion object.
     */
    private static final String DUPLICATE_KEY_JSON =
            "{\"criteria\":{\"c\":{\"trigger\":\"minecraft:impossible\",\"conditions\":{},\"conditions\":{}}}}";

    @BeforeAll
    static void bootstrapRegistries() throws Exception {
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

    private static ConditionalOps<JsonElement> ops() {
        return new ConditionalOps<>(
                RegistryAccess.EMPTY.createSerializationContext(JsonOps.INSTANCE),
                ICondition.IContext.EMPTY);
    }

    private static ServerAdvancementManager vanillaApply(Map<ResourceLocation, JsonElement> input) throws Exception {
        ServerAdvancementManager manager = new ServerAdvancementManager(RegistryAccess.EMPTY);
        Method apply = ServerAdvancementManager.class.getDeclaredMethod(
                "apply", Map.class, ResourceManager.class, ProfilerFiller.class);
        apply.setAccessible(true);
        apply.invoke(manager, input, null, InactiveProfiler.INSTANCE);
        return manager;
    }

    @Test
    void everyCorpusConditionTypeIsPreScreenedAndNeverDecodedOnWorker() {
        Map<ResourceLocation, JsonElement> input = new LinkedHashMap<>();
        // Pad past MIN_ENTRIES so a session is actually built.
        for (int i = 0; i < AdvancementPredecodeSession.MIN_ENTRIES; i++) {
            input.put(ResourceLocation.fromNamespaceAndPath("wave28", "plain_" + i),
                    JsonParser.parseString("{\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}"));
        }
        List<JsonElement> condElements = new ArrayList<>();
        for (int i = 0; i < ALL_CORPUS_CONDITION_FIXTURES.size(); i++) {
            JsonElement el = JsonParser.parseString(ALL_CORPUS_CONDITION_FIXTURES.get(i));
            assertTrue(AdvancementPredecodeSession.containsConditionsKey(el),
                    "corpus condition fixture #" + i + " must be detected by containsConditionsKey");
            condElements.add(el);
            input.put(ResourceLocation.fromNamespaceAndPath("wave28", "cond_" + i), el);
        }

        AtomicInteger decodedCount = new AtomicInteger();
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(input, true, json -> {
            assertFalse(condElements.contains(json),
                    "condition-bearing corpus advancement must never reach worker decoder");
            decodedCount.incrementAndGet();
            return ICondition.getWithWithConditionsCodec(Advancement.CONDITIONAL_CODEC, ops(), json);
        });

        assertNotNull(build.session);
        assertEquals(ALL_CORPUS_CONDITION_FIXTURES.size(), build.session.conditionBearingCount(),
                "every corpus condition fixture must be counted as condition-bearing");
        assertEquals(AdvancementPredecodeSession.MIN_ENTRIES, decodedCount.get(),
                "only condition-free entries may be decoded on workers");
        for (JsonElement condEl : condElements) {
            assertNull(build.session.lookup(condEl),
                    "condition-bearing entries must return null from lookup (routed to vanilla)");
        }
    }

    @Test
    void realAdvancementShapesDecodeIdenticallyToVanilla() throws Exception {
        Map<ResourceLocation, JsonElement> input = new LinkedHashMap<>();
        input.put(ResourceLocation.fromNamespaceAndPath("wave28", "root"),
                JsonParser.parseString("{\"criteria\":{\"done\":{\"trigger\":\"minecraft:impossible\"}}}"));
        input.put(ResourceLocation.fromNamespaceAndPath("wave28", "recipe_unlock"),
                JsonParser.parseString(RECIPE_UNLOCK_JSON));
        input.put(ResourceLocation.fromNamespaceAndPath("wave28", "telemetry_rewards"),
                JsonParser.parseString(TELEMETRY_AND_REWARDS_JSON));
        input.put(ResourceLocation.fromNamespaceAndPath("wave28", "duplicate_key"),
                JsonParser.parseString(DUPLICATE_KEY_JSON));
        for (int i = 0; i < AdvancementPredecodeSession.MIN_ENTRIES; i++) {
            input.put(ResourceLocation.fromNamespaceAndPath("wave28", "pad_" + i),
                    JsonParser.parseString(RECIPE_UNLOCK_JSON));
        }

        ServerAdvancementManager vanilla = vanillaApply(input);
        ConditionalOps<JsonElement> ops = ops();
        AdvancementPredecodeSession.Build build = AdvancementPredecodeSession.build(input, ops, true);
        assertNotNull(build.session);
        assertEquals(input.size(), build.session.predecodedCount());

        Map<ResourceLocation, AdvancementHolder> onHolders = new LinkedHashMap<>();
        for (Map.Entry<ResourceLocation, JsonElement> entry : input.entrySet()) {
            AdvancementPredecodeSession.Outcome outcome = build.session.lookup(entry.getValue());
            assertNotNull(outcome, "real condition-free advancement must be predecoded: " + entry.getKey());
            Optional<Advancement> decoded = AdvancementPredecodeSession.valueOrRethrow(outcome);
            assertTrue(decoded.isPresent(), "advancement must decode: " + entry.getKey());
            onHolders.put(entry.getKey(), new AdvancementHolder(entry.getKey(), decoded.get()));
        }

        List<ResourceLocation> vanillaIds = new ArrayList<>();
        for (AdvancementHolder h : vanilla.getAllAdvancements()) {
            vanillaIds.add(h.id());
        }
        assertEquals(vanillaIds, new ArrayList<>(onHolders.keySet()), "loaded advancement IDs and order must match");
        for (ResourceLocation id : vanillaIds) {
            assertEquals(vanilla.get(id).value(), onHolders.get(id).value(),
                    "decoded Advancement value must match vanilla for " + id);
        }

        AdvancementTree onTree = new AdvancementTree();
        onTree.addAll(onHolders.values());
        List<ResourceLocation> vanillaRoots = new ArrayList<>();
        for (AdvancementNode n : vanilla.tree().roots()) {
            vanillaRoots.add(n.holder().id());
        }
        List<ResourceLocation> onRoots = new ArrayList<>();
        for (AdvancementNode n : onTree.roots()) {
            onRoots.add(n.holder().id());
        }
        assertEquals(vanillaRoots, onRoots, "advancement tree roots must match vanilla");
    }
}

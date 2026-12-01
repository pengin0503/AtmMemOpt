package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.registries.datamaps.DataMapFile;
import net.neoforged.neoforge.registries.datamaps.DataMapType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 28: real-data fixture parity tests for Module 46 (data maps), derived from the
 * ATM10 v8.6 corpus (53 real data-map JSON files across 21 sources; see REAL_DATA_SHAPES.md).
 */
class DataMapRealDataParityTest {

    /**
     * Real shape from apotheosis:data_maps/dimension_type/invader_spawn_rules.json:
     * per-entry {@code neoforge:conditions} nested at depth 2 inside {@code values}.
     * Must be pre-screened before any worker calls {@code DataMapFile.codec(...).decode(...)}.
     */
    private static final String DEPTH2_CONDITIONAL_ENTRY_JSON = """
            {
              "values": {
                "twilightforest:twilight_forest_type": {
                  "neoforge:conditions": [
                    { "type": "neoforge:mod_loaded", "modid": "twilightforest" }
                  ],
                  "value": "surface"
                }
              }
            }
            """;

    /**
     * Real shape from twilightforest:data_maps/block/ore_map_color.json and
     * farmersdelight:data_maps/item/furnace_fuels.json:
     * {@code #tag} keys in {@code values} (13 in corpus), direct keys, string values, and
     * {@code remove} list.
     */
    private static final String TAG_KEY_AND_REMOVE_JSON = """
            {
              "values": {
                "#minecraft:coal_ores": "coal_color",
                "minecraft:iron_ore": "iron_color"
              },
              "remove": [
                "minecraft:oak_sign",
                "minecraft:birch_sign"
              ]
            }
            """;

    /**
     * Real shape from regions_unexplored / twilightforest:
     * omitted {@code replace}, integer values, and {@code #tag} reference keys.
     */
    private static final String INT_VALUES_WITH_TAG_KEY_JSON = """
            {
              "values": {
                "#minecraft:leaves": 30,
                "minecraft:oak_sapling": 50
              }
            }
            """;

    @Test
    void depth2PerEntryNeoforgeConditionsArePreScreenedAndNeverDecodedOnWorker() {
        JsonElement parsed = JsonParser.parseString(DEPTH2_CONDITIONAL_ENTRY_JSON);
        assertTrue(DataMapPreparseHelper.containsConditionsKey(parsed),
                "depth-2 neoforge:conditions inside values.<entry> must be detected");

        AtomicInteger decoderCalls = new AtomicInteger();
        List<DataMapPreparseHelper.Input<String>> inputs = List.of(
                new DataMapPreparseHelper.Input<>("apotheosis:invader_spawn_rules", () -> {
                    JsonElement json = JsonParser.parseString(DEPTH2_CONDITIONAL_ENTRY_JSON);
                    if (DataMapPreparseHelper.containsConditionsKey(json)) {
                        throw DataMapPreparseHelper.ConditionFallbackException.INSTANCE;
                    }
                    decoderCalls.incrementAndGet();
                    return "decoded";
                })
        );

        DataMapPreparseHelper.Batch<String> batch = DataMapPreparseHelper.parseAll(inputs, true);
        assertFalse(batch.interrupted);
        assertEquals(1, batch.outcomes.size());
        assertSame(DataMapPreparseHelper.ConditionFallbackException.INSTANCE, batch.outcomes.get(0).error,
                "condition-bearing data-map must fail closed with ConditionFallbackException");
        assertEquals(0, decoderCalls.get(),
                "worker must never invoke DataMapFile codec on a condition-bearing file");
    }

    @Test
    void tagKeysStringValuesAndRemoveListDecodeIdenticallyOnAndOff() {
        ResourceKey<Registry<String>> registryKey =
                ResourceKey.createRegistryKey(ResourceLocation.fromNamespaceAndPath("wave28", "test_str_reg"));
        DataMapType<String, String> type = DataMapType.builder(
                ResourceLocation.fromNamespaceAndPath("wave28", "ore_color"), registryKey, Codec.STRING).build();
        Codec<DataMapFile<String, String>> codec = DataMapFile.codec(registryKey, type);
        ConditionalOps<JsonElement> ops = new ConditionalOps<>(
                RegistryAccess.EMPTY.createSerializationContext(JsonOps.INSTANCE),
                ICondition.IContext.EMPTY);

        assertFalse(DataMapPreparseHelper.containsConditionsKey(JsonParser.parseString(TAG_KEY_AND_REMOVE_JSON)));

        List<DataMapPreparseHelper.Input<DataMapFile<String, String>>> inputs = List.of(
                new DataMapPreparseHelper.Input<>("tag_and_remove", () -> {
                    JsonElement json = JsonParser.parseString(TAG_KEY_AND_REMOVE_JSON);
                    return codec.decode(ops, json).getOrThrow().getFirst();
                })
        );

        DataMapPreparseHelper.Batch<DataMapFile<String, String>> off =
                DataMapPreparseHelper.parseAll(inputs, false);
        DataMapPreparseHelper.Batch<DataMapFile<String, String>> on =
                DataMapPreparseHelper.parseAll(inputs, true);

        assertNull(off.outcomes.get(0).error);
        assertNull(on.outcomes.get(0).error);
        assertNotNull(on.outcomes.get(0).value);
        assertEquals(off.outcomes.get(0).value, on.outcomes.get(0).value,
                "ON and OFF must decode #tag keys, string values, and remove lists identically");
    }

    @Test
    void intValuesWithTagKeyAndOmittedReplaceDecodeIdenticallyOnAndOff() {
        ResourceKey<Registry<Integer>> registryKey =
                ResourceKey.createRegistryKey(ResourceLocation.fromNamespaceAndPath("wave28", "test_int_reg"));
        DataMapType<Integer, Integer> type = DataMapType.builder(
                ResourceLocation.fromNamespaceAndPath("wave28", "compost"), registryKey, Codec.INT).build();
        Codec<DataMapFile<Integer, Integer>> codec = DataMapFile.codec(registryKey, type);
        ConditionalOps<JsonElement> ops = new ConditionalOps<>(
                RegistryAccess.EMPTY.createSerializationContext(JsonOps.INSTANCE),
                ICondition.IContext.EMPTY);

        List<DataMapPreparseHelper.Input<DataMapFile<Integer, Integer>>> inputs = List.of(
                new DataMapPreparseHelper.Input<>("int_tag_key", () -> {
                    JsonElement json = JsonParser.parseString(INT_VALUES_WITH_TAG_KEY_JSON);
                    return codec.decode(ops, json).getOrThrow().getFirst();
                })
        );

        DataMapPreparseHelper.Batch<DataMapFile<Integer, Integer>> off =
                DataMapPreparseHelper.parseAll(inputs, false);
        DataMapPreparseHelper.Batch<DataMapFile<Integer, Integer>> on =
                DataMapPreparseHelper.parseAll(inputs, true);

        assertNull(off.outcomes.get(0).error);
        assertNull(on.outcomes.get(0).error);
        assertEquals(off.outcomes.get(0).value, on.outcomes.get(0).value,
                "ON and OFF must decode omitted-replace int data maps with #tag keys identically");
    }
}

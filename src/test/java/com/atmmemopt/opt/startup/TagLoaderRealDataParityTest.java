package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.JsonOps;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.tags.TagEntry;
import net.minecraft.tags.TagFile;
import net.minecraft.tags.TagLoader;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.Reader;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 28: real-data fixture parity tests for Module 48 (tags), derived from the
 * ATM10 v8.6 corpus (6,460 real tag JSON files across 50 sources; see REAL_DATA_SHAPES.md).
 */
class TagLoaderRealDataParityTest {
    private static final String DIRECTORY = "tags/wave28_real";

    private static final Method WITH_REQUIRED;

    static {
        try {
            WITH_REQUIRED = TagEntry.class.getDeclaredMethod("withRequired", boolean.class);
            WITH_REQUIRED.setAccessible(true);
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }

    private static TagEntry withRequired(TagEntry entry, boolean required) {
        try {
            return (TagEntry) WITH_REQUIRED.invoke(entry, required);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String file(String name) {
        return "wave28:" + DIRECTORY + "/" + name + ".json";
    }

    /** Exact test-side mirror of M48's four mixin hooks + unchanged vanilla TagLoader.load loop. */
    private static Map<ResourceLocation, List<TagLoader.EntryWithSource>> replayLoad(
            TagLoaderTestFixtures.FakeResourceManager manager,
            TagLoaderPreparseSession session) throws Exception {
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> map = new HashMap<>();
        FileToIdConverter converter = FileToIdConverter.json(DIRECTORY);
        Map<ResourceLocation, List<Resource>> fresh =
                manager.listResourceStacks(DIRECTORY, location -> true);
        Map<ResourceLocation, List<Resource>> listing =
                session == null ? fresh : session.replayListingOr(fresh);
        for (Map.Entry<ResourceLocation, List<Resource>> entry : listing.entrySet()) {
            ResourceLocation fileLocation = entry.getKey();
            ResourceLocation tagId = converter.fileToId(fileLocation);
            for (Resource resource : entry.getValue()) {
                try (BufferedReader raw = resource.openAsReader();
                     Reader reader = session == null ? raw : session.markReader(resource, raw)) {
                    JsonElement json = TagLoaderPreparseSession.replayJson(
                            session, reader, () -> JsonParser.parseReader(reader));
                    List<TagLoader.EntryWithSource> list =
                            map.computeIfAbsent(tagId, id -> new ArrayList<>());
                    Dynamic<JsonElement> dynamic = new Dynamic<>(JsonOps.INSTANCE, json);
                    TagFile tagFile = TagLoaderPreparseSession.replayTagFileOrNull(
                            session, TagFile.CODEC, dynamic);
                    if (tagFile == null) {
                        tagFile = TagFile.CODEC.parse(dynamic).getOrThrow();
                    }
                    if (tagFile.replace()) {
                        list.clear();
                    }
                    String source = resource.sourcePackId();
                    tagFile.entries().forEach(value -> list.add(
                            new TagLoader.EntryWithSource(value, source)));
                    tagFile.remove().forEach(value -> list.add(
                            new TagLoader.EntryWithSource(withRequired(value, false), source, true)));
                } catch (Exception skippedExactlyLikeVanilla) {
                    // Vanilla catch (Exception) -> error log + skip that resource.
                }
            }
        }
        return map;
    }

    private static List<String> render(List<TagLoader.EntryWithSource> entries) {
        List<String> rendered = new ArrayList<>(entries.size());
        for (TagLoader.EntryWithSource entry : entries) {
            TagEntry tagEntry = entry.entry();
            rendered.add((tagEntry.isTag() ? "#" : "")
                    + tagEntry.getId()
                    + (tagEntry.isRequired() ? "" : "?")
                    + "@" + entry.source()
                    + (entry.remove() ? "/remove" : ""));
        }
        return rendered;
    }

    @Test
    void realCorpusTagShapesAndMultiPackMergeMatchVanillaExactly() throws Exception {
        TagLoaderTestFixtures.FakePack modA = new TagLoaderTestFixtures.FakePack("mod_a");
        TagLoaderTestFixtures.FakePack modB = new TagLoaderTestFixtures.FakePack("mod_b");
        TagLoaderTestFixtures.FakePack kubejs = new TagLoaderTestFixtures.FakePack("kubejs_override");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);

        // 1. Optional direct entries (1,114 in corpus) + optional #tag entries (280) + explicit required:true (46)
        manager.add(file("optional_mix"),
                new TagLoaderTestFixtures.FileSpec(modA, """
                        {
                          "replace": false,
                          "values": [
                            "wave28:present_a",
                            {"id": "wave28:missing_opt_item", "required": false},
                            {"id": "#wave28:missing_opt_tag", "required": false},
                            {"id": "wave28:present_b", "required": true}
                          ]
                        }
                        """));

        // 2. Empty values array (115 files in corpus)
        manager.add(file("empty_values"),
                new TagLoaderTestFixtures.FileSpec(modA, "{\"values\":[]}"));

        // 3. Base tag referenced by #tag removal (16 #tag removals + 71 direct removals across 38 files)
        manager.add(file("removable_group"),
                new TagLoaderTestFixtures.FileSpec(modA, "{\"values\":[\"wave28:present_a\",\"wave28:present_b\"]}"));

        // 4. Multi-pack merge: base -> additive (replace:false) -> #tag + direct remove
        manager.add(file("merged_with_tag_remove"),
                new TagLoaderTestFixtures.FileSpec(modA,
                        "{\"values\":[\"wave28:present_a\",\"wave28:present_b\",\"wave28:present_c\"]}"),
                new TagLoaderTestFixtures.FileSpec(modB,
                        "{\"replace\":false,\"values\":[\"wave28:present_d\"]}"),
                new TagLoaderTestFixtures.FileSpec(kubejs,
                        "{\"values\":[],\"remove\":[\"#wave28:removable_group\",\"wave28:present_d\"]}"));

        // 5. KubeJS replace:true override (72 replace:true files in corpus)
        manager.add(file("kubejs_replace"),
                new TagLoaderTestFixtures.FileSpec(modA,
                        "{\"values\":[\"wave28:present_a\",\"wave28:present_b\"]}"),
                new TagLoaderTestFixtures.FileSpec(kubejs,
                        "{\"replace\":true,\"values\":[\"wave28:present_c\"]}"));

        // Pad past MIN_ENTRIES so M48 builds a parallel session.
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            manager.add(file("pad_" + i),
                    new TagLoaderTestFixtures.FileSpec(modA,
                            "{\"values\":[\"wave28:present_a\"]}"));
        }

        // Lookup resolves only "present_*" IDs so optional missing entries are genuinely exercised in build().
        TagLoader<String> loader = new TagLoader<>(
                id -> id.getPath().startsWith("present_") ? Optional.of(id.toString()) : Optional.empty(),
                DIRECTORY);

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> vanillaLoaded = loader.load(manager);
        TagLoaderPreparseSession.Build build = TagLoaderPreparseSession.build(
                FileToIdConverter.json(DIRECTORY), manager, true);
        assertNotNull(build.session, "session must be built above MIN_ENTRIES");
        assertTrue(build.session.preParsedCount() >= TagLoaderPreparseHelper.MIN_ENTRIES + 5);

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> onLoaded = replayLoad(manager, build.session);

        assertEquals(vanillaLoaded.keySet(), onLoaded.keySet(), "loaded tag ID set must match");
        for (ResourceLocation id : vanillaLoaded.keySet()) {
            assertEquals(render(vanillaLoaded.get(id)), render(onLoaded.get(id)),
                    "loaded entries must match vanilla for " + id);
        }

        Map<ResourceLocation, Collection<String>> vanillaBuilt = loader.build(vanillaLoaded);
        Map<ResourceLocation, Collection<String>> onBuilt = loader.build(onLoaded);
        assertEquals(vanillaBuilt.keySet(), onBuilt.keySet(), "built tag ID set must match");
        for (ResourceLocation id : vanillaBuilt.keySet()) {
            assertEquals(new ArrayList<>(vanillaBuilt.get(id)), new ArrayList<>(onBuilt.get(id)),
                    "built values must match vanilla for " + id);
        }
        // Verify #tag removal and replace:true actually took effect identically.
        assertEquals(List.of("wave28:present_c"),
                new ArrayList<>(onBuilt.get(ResourceLocation.fromNamespaceAndPath("wave28", "merged_with_tag_remove"))));
        assertEquals(List.of("wave28:present_c"),
                new ArrayList<>(onBuilt.get(ResourceLocation.fromNamespaceAndPath("wave28", "kubejs_replace"))));
        assertEquals(List.of("wave28:present_a", "wave28:present_b"),
                new ArrayList<>(onBuilt.get(ResourceLocation.fromNamespaceAndPath("wave28", "optional_mix"))));
        assertEquals(List.of(),
                new ArrayList<>(onBuilt.get(ResourceLocation.fromNamespaceAndPath("wave28", "empty_values"))));
    }
}

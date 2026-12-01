package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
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
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.Reader;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Module 48: ON/OFF parity for the {@code TagLoader.load} file preparse.
 *
 * <p>Plain JUnit cannot apply the Mixin transformation, so the OFF path is the real
 * {@link TagLoader#load} body on a Minecraft-real {@code ResourceManager}. The ON path is a
 * test-side exact mirror of the mixin's four hooks that consumes only the production
 * {@link TagLoaderPreparseSession} decision methods ({@code replayListingOr}, {@code markReader},
 * {@code replayJson}, {@code replayTagFileOrNull}) and otherwise runs the same vanilla
 * replace/remove/append loop. Both paths are then fed through the real, untouched
 * {@link TagLoader#build}.
 */
class TagLoaderLoadPreparseParityTest {
    private static final String DIRECTORY = "tags/test";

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

    private static TagLoader<String> newLoader() {
        return new TagLoader<>(id -> Optional.of(id.toString()), DIRECTORY);
    }

    private static String file(String name) {
        return "test:" + DIRECTORY + "/" + name + ".json";
    }

    private static Map<ResourceLocation, List<TagLoader.EntryWithSource>> vanillaLoad(
            TagLoaderTestFixtures.FakeResourceManager manager) {
        return newLoader().load(manager);
    }

    private static BufferedReader openMarked(TagLoaderPreparseSession session, Resource resource)
            throws Exception {
        BufferedReader reader = resource.openAsReader();
        return session == null ? reader : session.markReader(resource, reader);
    }

    /** Exact test-side mirror of the four mixin hooks + the unchanged vanilla load loop. */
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
                try (Reader reader = openMarked(session, resource)) {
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

    private static String render(TagLoader.EntryWithSource entry) {
        TagEntry tagEntry = entry.entry();
        return (tagEntry.isTag() ? "#" : "")
                + tagEntry.getId()
                + (tagEntry.isRequired() ? "" : "?")
                + "@" + entry.source()
                + (entry.remove() ? "/remove" : "");
    }

    private static List<String> render(List<TagLoader.EntryWithSource> entries) {
        List<String> rendered = new ArrayList<>(entries.size());
        for (TagLoader.EntryWithSource entry : entries) {
            rendered.add(render(entry));
        }
        return rendered;
    }

    private static void assertLoadParity(
            Map<ResourceLocation, List<TagLoader.EntryWithSource>> expected,
            Map<ResourceLocation, List<TagLoader.EntryWithSource>> actual) {
        assertEquals(expected.keySet(), actual.keySet(), "tag id set");
        for (ResourceLocation id : expected.keySet()) {
            assertEquals(render(expected.get(id)), render(actual.get(id)),
                    "entry order/content for tag " + id);
        }
    }

    private static Map<ResourceLocation, Collection<String>> built(
            TagLoader<String> loader,
            Map<ResourceLocation, List<TagLoader.EntryWithSource>> loaded) {
        return loader.build(loaded);
    }

    private static void assertBuildParity(
            Map<ResourceLocation, Collection<String>> expected,
            Map<ResourceLocation, Collection<String>> actual) {
        assertEquals(expected.keySet(), actual.keySet(), "built tag id set");
        for (ResourceLocation id : expected.keySet()) {
            assertEquals(new ArrayList<>(expected.get(id)), new ArrayList<>(actual.get(id)),
                    "built value order for tag " + id);
        }
    }

    private static TagLoaderTestFixtures.FakeResourceManager mixedManager() {
        TagLoaderTestFixtures.FakePack low = new TagLoaderTestFixtures.FakePack("pack_low");
        TagLoaderTestFixtures.FakePack high = new TagLoaderTestFixtures.FakePack("pack_high");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);

        // Plain tag overridden by a higher-priority replace=true file.
        manager.add(file("override"),
                new TagLoaderTestFixtures.FileSpec(low, TagLoaderTestFixtures.tagFile("test:a")),
                new TagLoaderTestFixtures.FileSpec(high,
                        TagLoaderTestFixtures.tagFileWithRemove(true, List.of("test:c"), List.of())));
        // Lower-priority values plus a higher-priority removal entry.
        manager.add(file("removal"),
                new TagLoaderTestFixtures.FileSpec(low,
                        TagLoaderTestFixtures.tagFile("test:x", "test:y")),
                new TagLoaderTestFixtures.FileSpec(high,
                        TagLoaderTestFixtures.tagFileWithRemove(false, List.of(), List.of("test:x"))));
        // A malformed higher-priority file must be logged/skipped, never hide the lower file.
        manager.add(file("malformed"),
                new TagLoaderTestFixtures.FileSpec(low, TagLoaderTestFixtures.tagFile("test:good")),
                new TagLoaderTestFixtures.FileSpec(high, "{\"values\":["));
        // A tag reference exercises the untouched build dependency ordering.
        manager.add(file("base"),
                new TagLoaderTestFixtures.FileSpec(low,
                        TagLoaderTestFixtures.tagFile("test:a", "test:b")));
        manager.add(file("tagref"),
                new TagLoaderTestFixtures.FileSpec(high,
                        TagLoaderTestFixtures.tagFile("#test:base")));
        // A required reference to a missing tag makes the untouched build log and omit the tag;
        // both paths must produce the same validation outcome (omitted, not crashed).
        manager.add(file("missing_ref"),
                new TagLoaderTestFixtures.FileSpec(high,
                        TagLoaderTestFixtures.tagFile("#test:nope")));
        // Multi-chunk volume: > 2 * CHUNK_SIZE generated files.
        int generated = TagLoaderPreparseHelper.CHUNK_SIZE * 2 + 40;
        for (int i = 0; i < generated; i++) {
            manager.add(file("gen_" + i),
                    new TagLoaderTestFixtures.FileSpec(i % 2 == 0 ? low : high,
                            TagLoaderTestFixtures.tagFile("test:item_" + i)));
        }
        return manager;
    }

    @Test
    void offPathIsTheExactVanillaLoadAndSmallLoadsNeverBuildASession() {
        TagLoaderTestFixtures.FakeResourceManager small =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES - 1; i++) {
            small.add(file("small_" + i), new TagLoaderTestFixtures.FileSpec(pack,
                    TagLoaderTestFixtures.tagFile("test:s" + i)));
        }
        TagLoaderPreparseHelper.resetDiag();
        TagLoaderPreparseSession.Build below = TagLoaderPreparseSession.build(
                FileToIdConverter.json(DIRECTORY), small, true);
        assertNull(below.session);
        assertEquals(0L, TagLoaderPreparseHelper.getWorkerTasks(),
                "below MIN_ENTRIES the load must not submit a worker task");

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = vanillaLoad(small);
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES - 1, off.size(),
                "the off path is the unmodified vanilla load");
    }

    @Test
    void onMirrorMatchesOffIncludingReplaceRemovalMalformedFilesAndBuildOrder() throws Exception {
        TagLoaderTestFixtures.FakeResourceManager manager = mixedManager();
        TagLoader<String> loader = newLoader();

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = loader.load(manager);

        TagLoaderPreparseSession.Build build = TagLoaderPreparseSession.build(
                FileToIdConverter.json(DIRECTORY), manager, true);
        TagLoaderPreparseSession session = build.session;
        assertNotNull(session, "the mixed load is well above the parallel minimum");
        assertEquals(9 + (TagLoaderPreparseHelper.CHUNK_SIZE * 2 + 40), session.totalResources(),
                "mixed files + generated files are all pre-scanned");
        assertEquals(1, session.failedCount(), "only the malformed file fails");

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on = replayLoad(manager, session);
        assertLoadParity(off, on);
        assertEquals(1, session.listingChecks(), "the listing must have been compared exactly");
        assertEquals(0, session.listingMismatches(), "the listing must have matched exactly");
        assertFalse(session.replayDisabled());

        // Every well-formed file is replayed; the malformed file was redone with the stock body.
        assertEquals(session.totalResources() - 1, session.replayedCount());
        assertEquals(1, session.redoneCount());
        assertEquals(0, session.misses());

        // build() is untouched: same dependency order and same replace/removal effect.
        Map<ResourceLocation, Collection<String>> offBuilt = built(loader, off);
        Map<ResourceLocation, Collection<String>> onBuilt = built(loader, on);
        assertBuildParity(offBuilt, onBuilt);
        assertEquals(List.of("test:c"), new ArrayList<>(offBuilt.get(ResourceLocation.parse("test:override"))));
        assertEquals(List.of("test:y"), new ArrayList<>(offBuilt.get(ResourceLocation.parse("test:removal"))));
        assertEquals(List.of("test:good"), new ArrayList<>(offBuilt.get(ResourceLocation.parse("test:malformed"))));
        assertEquals(List.of("test:a", "test:b"),
                new ArrayList<>(offBuilt.get(ResourceLocation.parse("test:tagref"))));
        assertFalse(offBuilt.containsKey(ResourceLocation.parse("test:missing_ref")),
                "a missing required tag reference must be omitted by the untouched build");
        assertFalse(onBuilt.containsKey(ResourceLocation.parse("test:missing_ref")),
                "ON must keep the exact same validation outcome as OFF");
    }

    @Test
    void perItemExceptionIsRedoneWithTheStockPathWithoutLosingOtherFiles() throws Exception {
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            manager.add(file("ok_" + i), new TagLoaderTestFixtures.FileSpec(pack,
                    TagLoaderTestFixtures.tagFile("test:ok" + i)));
        }
        manager.add(file("broken"), new TagLoaderTestFixtures.FileSpec(pack, "{\"values\":["));
        Map<ResourceLocation, List<Resource>> listing = manager.listOnce();
        TagLoaderPreparseSession session = TagLoaderPreparseSession.build(
                listing, true, TagLoaderPreparseSession::parseTagFile).session;
        assertNotNull(session);
        assertEquals(1, session.failedCount());
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES, session.preParsedCount());

        Resource broken = listing.get(ResourceLocation.parse(file("broken"))).get(0);
        BufferedReader reader = broken.openAsReader();
        BufferedReader markedOrPlain = session.markReader(broken, reader);
        assertEquals(reader, markedOrPlain,
                "the malformed file must keep the exact stock reader and be re-decoded");
        assertEquals(1, session.redoneCount());

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = vanillaLoad(manager);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on = replayLoad(manager, session);
        assertLoadParity(off, on);
        assertTrue(on.containsKey(ResourceLocation.parse("test:ok_0")),
                "a per-file exception must not filter or drop the other files");
        assertFalse(on.containsKey(ResourceLocation.parse("test:broken")),
                "the malformed tag must be skipped exactly like vanilla");
    }

    @Test
    void listingMismatchFallsBackToTheFreshStockListingForEveryItem() throws Exception {
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            manager.add(file("m_" + i), new TagLoaderTestFixtures.FileSpec(pack,
                    TagLoaderTestFixtures.tagFile("test:m" + i)));
        }
        TagLoaderPreparseHelper.resetDiag();
        TagLoaderPreparseSession session = TagLoaderPreparseSession.build(
                FileToIdConverter.json(DIRECTORY), manager, true).session;
        assertNotNull(session);

        // Mutating the fake manager between the pre-scan and the replay simulates a listing
        // that is no longer identity/order-exact: the session must refuse every substitution.
        TagLoaderTestFixtures.FakePack other = new TagLoaderTestFixtures.FakePack("other_pack");
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            manager.add(file("m_" + i), new TagLoaderTestFixtures.FileSpec(other,
                    TagLoaderTestFixtures.tagFile("test:changed" + i)));
        }
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = vanillaLoad(manager);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on = replayLoad(manager, session);
        assertLoadParity(off, on);
        assertTrue(session.replayDisabled());
        assertEquals(1, session.listingMismatches());
        assertEquals(0, session.replayedCount());
        assertTrue(TagLoaderPreparseHelper.getRedoneFiles() >= TagLoaderPreparseHelper.MIN_ENTRIES);
    }

    @Test
    void callerInterruptionDiscardsTheSessionAndVanillaStillCompletesTheLoad() throws Exception {
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            manager.add(file("i_" + i), new TagLoaderTestFixtures.FileSpec(pack,
                    TagLoaderTestFixtures.tagFile("test:i" + i)));
        }
        Map<ResourceLocation, List<Resource>> listing = manager.listOnce();

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread testThread = Thread.currentThread();
        Thread.interrupted();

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
        }, "m48-test-interrupter");

        TagLoaderPreparseSession.Build build;
        try {
            interrupter.start();
            build = TagLoaderPreparseSession.build(listing, true, resource -> {
                started.countDown();
                release.await(10, TimeUnit.SECONDS);
                return TagLoaderPreparseSession.parseTagFile(resource);
            });
        } finally {
            release.countDown();
            interrupter.join(5000);
            Thread.interrupted();
        }

        assertTrue(interrupted.get(), "the harness must actually interrupt the caller");
        assertNull(build.session, "caller interruption must discard the session");
        assertTrue(build.restoreInterrupt);
        assertFalse(Thread.currentThread().isInterrupted(),
                "the flag must be clear while the vanilla fallback runs");

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = vanillaLoad(manager);
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES, off.size(),
                "vanilla must still complete the whole load after interruption");
    }

    @Test
    void pinnedTargetShapeWrapsOnlyTheLoadCallSitesAndNeverBuild() throws Exception {
        // 1. The vanilla load body has exactly the call sites the mixin names.
        try (InputStream in = TagLoaderLoadPreparseParityTest.class.getClassLoader()
                .getResourceAsStream("net/minecraft/tags/TagLoader.class")) {
            assertNotNull(in, "TagLoader.class must be on the test classpath");
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
            MethodNode load = method(node, "load",
                    "(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;");
            assertNotNull(load, "the pinned TagLoader.load target is gone");
            boolean directoryField = false;
            for (FieldNode field : node.fields) {
                if ("directory".equals(field.name) && "Ljava/lang/String;".equals(field.desc)) {
                    directoryField = true;
                }
            }
            assertTrue(directoryField, "the shadowed TagLoader.directory field is gone");
            assertInvokeCount(load, "net/minecraft/resources/FileToIdConverter",
                    "listMatchingResourceStacks",
                    "(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;", 1);
            assertInvokeCount(load, "net/minecraft/server/packs/resources/Resource",
                    "openAsReader", "()Ljava/io/BufferedReader;", 1);
            assertInvokeCount(load, "com/google/gson/JsonParser", "parseReader",
                    "(Ljava/io/Reader;)Lcom/google/gson/JsonElement;", 1);
            assertInvokeCount(load, "com/mojang/serialization/Codec", "parse",
                    "(Lcom/mojang/serialization/Dynamic;)"
                            + "Lcom/mojang/serialization/DataResult;", 1);

            for (String untouched : List.of("build", "loadAndBuild")) {
                for (MethodNode method : node.methods) {
                    if (!untouched.equals(method.name)) {
                        continue;
                    }
                    assertNoInvoke(method, "net/minecraft/resources/FileToIdConverter",
                            "listMatchingResourceStacks");
                    assertNoInvoke(method, "net/minecraft/server/packs/resources/Resource",
                            "openAsReader");
                    assertNoInvoke(method, "com/google/gson/JsonParser", "parseReader");
                    assertNoInvoke(method, "com/mojang/serialization/Codec", "parse");
                }
            }
        }

        // 2. The mixin itself declares only load-targeted hooks with the exact descriptors.
        try (InputStream in = TagLoaderLoadPreparseParityTest.class.getClassLoader()
                .getResourceAsStream("com/atmmemopt/mixin/tags/TagLoaderLoadPreparseMixin.class")) {
            assertNotNull(in);
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, ClassReader.SKIP_FRAMES);
            boolean mixinTarget = false;
            List<AnnotationNode> classAnnotations = new ArrayList<>();
            if (node.visibleAnnotations != null) {
                classAnnotations.addAll(node.visibleAnnotations);
            }
            if (node.invisibleAnnotations != null) {
                classAnnotations.addAll(node.invisibleAnnotations);
            }
            {
                for (AnnotationNode annotation : classAnnotations) {
                    if ("Lorg/spongepowered/asm/mixin/Mixin;".equals(annotation.desc)) {
                        Object value = annotationValue(annotation, "value");
                        List<?> targets = value instanceof List<?> list ? list : List.of(value);
                        for (Object target : targets) {
                            String descriptor = target instanceof Type type
                                    ? type.getDescriptor() : String.valueOf(target);
                            if ("Lnet/minecraft/tags/TagLoader;".equals(descriptor)) {
                                mixinTarget = true;
                            }
                        }
                    }
                }
            }
            assertTrue(mixinTarget, "the @Mixin target must remain net.minecraft.tags.TagLoader");
            boolean shadowedDirectory = false;
            for (FieldNode field : node.fields) {
                if ("directory".equals(field.name) && "Ljava/lang/String;".equals(field.desc)
                        && field.visibleAnnotations != null) {
                    for (AnnotationNode annotation : field.visibleAnnotations) {
                        if ("Lorg/spongepowered/asm/mixin/Shadow;".equals(annotation.desc)) {
                            shadowedDirectory = true;
                        }
                    }
                }
            }
            assertTrue(shadowedDirectory, "the @Shadow directory field must remain declared");
            String load = "load(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;";
            Set<String> wraps = new LinkedHashSet<>();
            int injects = 0;
            int wrapMethods = 0;
            for (MethodNode method : node.methods) {
                if (method.visibleAnnotations == null) {
                    continue;
                }
                for (AnnotationNode annotation : method.visibleAnnotations) {
                    if ("Lorg/spongepowered/asm/mixin/injection/Inject;".equals(annotation.desc)) {
                        assertEquals(load, annotationString(annotation, "method"),
                                "@Inject must target load only");
                        AnnotationNode at = annotationAnnotation(annotation, "at");
                        assertNotNull(at, "@Inject must declare @At");
                        assertEquals("HEAD", annotationString(at, "value"),
                                "@Inject must target HEAD only");
                        injects++;
                    } else if ("Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;"
                            .equals(annotation.desc)) {
                        assertEquals(load, annotationString(annotation, "method"),
                                "@WrapMethod must target load only");
                        wrapMethods++;
                    } else if ("Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;"
                            .equals(annotation.desc)) {
                        assertEquals(load, annotationString(annotation, "method"),
                                "@WrapOperation must target load only");
                        AnnotationNode at = annotationAnnotation(annotation, "at");
                        assertNotNull(at);
                        wraps.add(annotationString(at, "target"));
                    }
                }
            }
            assertEquals(1, injects, "HEAD @Inject + @WrapMethod only (single HEAD @Inject)");
            assertEquals(1, wrapMethods, "HEAD @Inject + @WrapMethod only (single @WrapMethod)");
            assertEquals(Set.of(
                    "Lnet/minecraft/resources/FileToIdConverter;listMatchingResourceStacks"
                            + "(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;",
                    "Lnet/minecraft/server/packs/resources/Resource;openAsReader()"
                            + "Ljava/io/BufferedReader;",
                    "Lcom/google/gson/JsonParser;parseReader(Ljava/io/Reader;)"
                            + "Lcom/google/gson/JsonElement;",
                    "Lcom/mojang/serialization/Codec;parse(Lcom/mojang/serialization/Dynamic;)"
                            + "Lcom/mojang/serialization/DataResult;"
            ), wraps, "the four pinned call sites");
        }
    }

    private static MethodNode method(ClassNode node, String name, String descriptor) {
        for (MethodNode method : node.methods) {
            if (name.equals(method.name) && descriptor.equals(method.desc)) {
                return method;
            }
        }
        return null;
    }

    private static void assertInvokeCount(MethodNode method, String owner, String name,
                                          String descriptor, int expected) {
        int count = 0;
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call
                    && owner.equals(call.owner) && name.equals(call.name)
                    && descriptor.equals(call.desc)) {
                count++;
            }
        }
        assertEquals(expected, count, "pinned " + owner + "#" + name + descriptor + " invoke count");
    }

    private static void assertNoInvoke(MethodNode method, String owner, String name) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call
                    && owner.equals(call.owner) && name.equals(call.name)) {
                throw new AssertionError("unexpected wrapped invoke " + owner + "#" + name
                        + " in untouched method " + method.name);
            }
        }
    }

    private static String annotationString(AnnotationNode annotation, String key) {
        Object value = annotationValue(annotation, key);
        if (value instanceof List<?> list) {
            return list.isEmpty() ? null : String.valueOf(list.get(0));
        }
        return value == null ? null : String.valueOf(value);
    }

    private static AnnotationNode annotationAnnotation(AnnotationNode annotation, String key) {
        Object value = annotationValue(annotation, key);
        if (value instanceof List<?> list) {
            return list.isEmpty() ? null : (AnnotationNode) list.get(0);
        }
        return value instanceof AnnotationNode node ? node : null;
    }

    private static Object annotationValue(AnnotationNode annotation, String key) {
        if (annotation.values == null) {
            return null;
        }
        for (int i = 0; i < annotation.values.size(); i += 2) {
            if (key.equals(annotation.values.get(i))) {
                return annotation.values.get(i + 1);
            }
        }
        return null;
    }

    @Test
    void buildIsOrderSensitiveAndTheMixinNeverTargetsIt() {
        // Explicit dependency order + insertion order guard for the untouched build stage.
        TagLoader<String> loader = newLoader();
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> loaded = new TreeMap<>();
        ResourceLocation base = ResourceLocation.parse("test:base");
        ResourceLocation dependent = ResourceLocation.parse("test:dependent");
        loaded.put(dependent, List.of(
                new TagLoader.EntryWithSource(TagEntry.tag(base), "pack")));
        loaded.put(base, List.of(
                new TagLoader.EntryWithSource(TagEntry.element(ResourceLocation.parse("test:a")), "pack"),
                new TagLoader.EntryWithSource(TagEntry.element(ResourceLocation.parse("test:b")), "pack")));

        Map<ResourceLocation, Collection<String>> built = loader.build(loaded);
        assertEquals(List.of("test:a", "test:b"),
                new ArrayList<>(built.get(dependent)),
                "dependency order and insertion order must be preserved by the untouched build");
    }

    @Test
    void sequentialHelperPathStartsNoWorkersAndKeepsPerItemOutcomes() {
        TagLoaderPreparseHelper.resetDiag();
        List<TagLoaderPreparseHelper.Input<String>> inputs = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            int index = i;
            inputs.add(new TagLoaderPreparseHelper.Input<>("f" + i, () -> "v" + index));
        }
        TagLoaderPreparseHelper.Batch<String> batch =
                TagLoaderPreparseHelper.parseAll(inputs, false);
        assertEquals(0L, TagLoaderPreparseHelper.getWorkerTasks());
        assertEquals(inputs.size(), batch.outcomes.size());
        for (int i = 0; i < inputs.size(); i++) {
            assertFalse(batch.outcomes.get(i).parallelAttempted);
            assertEquals("v" + i, batch.outcomes.get(i).value);
        }

        // One failing item must not hide the others in the sequential path.
        List<TagLoaderPreparseHelper.Input<String>> mixed = new ArrayList<>();
        mixed.add(new TagLoaderPreparseHelper.Input<>("ok1", () -> "a"));
        mixed.add(new TagLoaderPreparseHelper.Input<>("bad", () -> {
            throw new IllegalStateException("synthetic");
        }));
        mixed.add(new TagLoaderPreparseHelper.Input<>("ok2", () -> "b"));
        TagLoaderPreparseHelper.Batch<String> outcomes =
                TagLoaderPreparseHelper.parseAll(mixed, false);
        assertEquals("a", outcomes.outcomes.get(0).value);
        assertNotNull(outcomes.outcomes.get(1).error);
        assertEquals("b", outcomes.outcomes.get(2).value);
    }

    @Test
    void conditionBearingFilesArePrescreenedAndNeverDecodedOnWorkers() throws Exception {
        // Verify recursive condition detection, including depth cap fail-closed.
        assertFalse(AdvancementPredecodeSession.containsConditionsKey(
                JsonParser.parseString("{\"values\":[\"test:a\"]}")));
        assertTrue(AdvancementPredecodeSession.containsConditionsKey(
                JsonParser.parseString("{\"neoforge:conditions\":[{\"type\":\"neoforge:true\"}],\"values\":[\"test:a\"]}")));
        assertTrue(AdvancementPredecodeSession.containsConditionsKey(
                JsonParser.parseString("{\"values\":[{\"id\":\"test:a\",\"neoforge:conditions\":[]}]}")));

        JsonObject deep = new JsonObject();
        JsonObject cursor = deep;
        for (int i = 0; i <= AdvancementPredecodeSession.MAX_CONDITION_SCAN_DEPTH + 2; i++) {
            JsonObject next = new JsonObject();
            cursor.add("nested", next);
            cursor = next;
        }
        assertTrue(AdvancementPredecodeSession.containsConditionsKey(deep),
                "JSON deeper than MAX_CONDITION_SCAN_DEPTH must fail closed to condition-bearing");

        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        int normalCount = TagLoaderPreparseHelper.MIN_ENTRIES;
        for (int i = 0; i < normalCount; i++) {
            manager.add(file("plain_" + i), new TagLoaderTestFixtures.FileSpec(pack,
                    TagLoaderTestFixtures.tagFile("test:plain_" + i)));
        }
        // Top-level neoforge:conditions
        manager.add(file("cond_top"), new TagLoaderTestFixtures.FileSpec(pack,
                "{\"neoforge:conditions\":[{\"type\":\"neoforge:true\"}],\"values\":[\"test:cond_a\"]}"));
        // Nested neoforge:conditions inside a values entry object
        manager.add(file("cond_nested"), new TagLoaderTestFixtures.FileSpec(pack,
                "{\"values\":[{\"id\":\"test:cond_b\",\"required\":false,\"neoforge:conditions\":[{\"type\":\"neoforge:true\"}]}]}"));

        TagLoaderPreparseHelper.resetDiag();
        AtomicInteger workerCodecCalls = new AtomicInteger();
        Map<ResourceLocation, List<Resource>> listing = manager.listOnce();
        TagLoaderPreparseSession session = TagLoaderPreparseSession.build(
                listing, true, resource -> TagLoaderPreparseSession.parseTagFile(resource, json -> {
                    workerCodecCalls.incrementAndGet();
                    return TagFile.CODEC.parse(new Dynamic<>(JsonOps.INSTANCE, json)).getOrThrow();
                })).session;

        assertNotNull(session);
        assertEquals(normalCount, workerCodecCalls.get(),
                "TagFile.CODEC must never be invoked on workers for condition-bearing files");
        assertEquals(normalCount, session.preParsedCount());
        assertEquals(2, session.conditionFallbacksCount());
        assertEquals(2L, TagLoaderPreparseHelper.getConditionFallbacks());
        assertEquals(0, session.failedCount(),
                "condition-bearing files are pre-screened, not worker failures");

        TagLoader<String> loader = newLoader();
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = loader.load(manager);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on = replayLoad(manager, session);
        assertLoadParity(off, on);
        assertBuildParity(built(loader, off), built(loader, on));
        assertEquals(normalCount, session.replayedCount());
        assertEquals(2, session.redoneCount());
    }

    @Test
    void multiFileMergeWithoutReplaceOptionalEntriesAndDuplicatesMatchVanilla() throws Exception {
        TagLoaderTestFixtures.FakePack low = new TagLoaderTestFixtures.FakePack("pack_low");
        TagLoaderTestFixtures.FakePack high = new TagLoaderTestFixtures.FakePack("pack_high");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);

        // Single-file tag
        manager.add(file("single"), new TagLoaderTestFixtures.FileSpec(low,
                TagLoaderTestFixtures.tagFile("test:only")));
        // Multi-file merge WITHOUT replace:true, including duplicate entries across packs
        manager.add(file("merged"),
                new TagLoaderTestFixtures.FileSpec(low, TagLoaderTestFixtures.tagFile("test:a", "test:b")),
                new TagLoaderTestFixtures.FileSpec(high, TagLoaderTestFixtures.tagFile("test:b", "test:c")));
        // Optional entries: one present, one missing element, one missing tag reference
        manager.add(file("optional"), new TagLoaderTestFixtures.FileSpec(low,
                "{\"values\":[{\"id\":\"test:opt_present\",\"required\":false},"
                        + "{\"id\":\"test:opt_missing\",\"required\":false},"
                        + "{\"id\":\"#test:opt_missing_tag\",\"required\":false}]}"));
        // Pad above MIN_ENTRIES
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            manager.add(file("pad_" + i), new TagLoaderTestFixtures.FileSpec(low,
                    TagLoaderTestFixtures.tagFile("test:p_" + i)));
        }

        // Loader that treats test:opt_missing as absent so optional resolution is exercised.
        TagLoader<String> loader = new TagLoader<>(
                id -> "test:opt_missing".equals(id.toString()) ? Optional.empty() : Optional.of(id.toString()),
                DIRECTORY);

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = loader.load(manager);
        TagLoaderPreparseSession session = TagLoaderPreparseSession.build(
                FileToIdConverter.json(DIRECTORY), manager, true).session;
        assertNotNull(session);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on = replayLoad(manager, session);

        assertLoadParity(off, on);
        Map<ResourceLocation, Collection<String>> offBuilt = built(loader, off);
        Map<ResourceLocation, Collection<String>> onBuilt = built(loader, on);
        assertBuildParity(offBuilt, onBuilt);
        assertEquals(List.of("test:a", "test:b", "test:c"),
                new ArrayList<>(onBuilt.get(ResourceLocation.parse("test:merged"))));
        assertEquals(List.of("test:opt_present"),
                new ArrayList<>(onBuilt.get(ResourceLocation.parse("test:optional"))));
    }

    @Test
    void emptyInputsSubmitNoWorkersAndMatchVanilla() throws Exception {
        TagLoaderTestFixtures.FakeResourceManager empty =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        TagLoaderPreparseHelper.resetDiag();

        TagLoaderPreparseSession.Build build = TagLoaderPreparseSession.build(
                FileToIdConverter.json(DIRECTORY), empty, true);
        assertNull(build.session);
        assertFalse(build.restoreInterrupt);
        assertEquals(0L, TagLoaderPreparseHelper.getWorkerTasks());

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = vanillaLoad(empty);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on = replayLoad(empty, build.session);
        assertTrue(off.isEmpty());
        assertLoadParity(off, on);
    }

    @Test
    void workerExceptionInjectionFallsBackPerFileAndMatchesVanilla() throws Exception {
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            manager.add(file("e_" + i), new TagLoaderTestFixtures.FileSpec(pack,
                    TagLoaderTestFixtures.tagFile("test:e_" + i)));
        }
        Map<ResourceLocation, List<Resource>> listing = manager.listOnce();
        Resource target = listing.get(ResourceLocation.parse(file("e_0"))).get(0);

        TagLoaderPreparseSession session = TagLoaderPreparseSession.build(listing, true, resource -> {
            if (resource == target) {
                throw new RuntimeException("synthetic worker failure");
            }
            return TagLoaderPreparseSession.parseTagFile(resource);
        }).session;
        assertNotNull(session);
        assertEquals(1, session.failedCount());
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES - 1, session.preParsedCount());

        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off = vanillaLoad(manager);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on = replayLoad(manager, session);
        assertLoadParity(off, on);
        assertEquals(TagLoaderPreparseHelper.MIN_ENTRIES - 1, session.replayedCount());
        assertEquals(1, session.redoneCount());
    }

    @Test
    void twoConsecutiveReloadsCarryNoStaleStateAndMatchVanilla() throws Exception {
        TagLoaderTestFixtures.FakePack pack = new TagLoaderTestFixtures.FakePack("pack");
        TagLoaderTestFixtures.FakeResourceManager manager =
                new TagLoaderTestFixtures.FakeResourceManager(DIRECTORY);
        for (int i = 0; i < TagLoaderPreparseHelper.MIN_ENTRIES; i++) {
            manager.add(file("r_" + i), new TagLoaderTestFixtures.FileSpec(pack,
                    TagLoaderTestFixtures.tagFile("test:r_" + i)));
        }
        manager.add(file("changing"), new TagLoaderTestFixtures.FileSpec(pack,
                TagLoaderTestFixtures.tagFile("test:v1")));
        manager.add(file("removed"), new TagLoaderTestFixtures.FileSpec(pack,
                TagLoaderTestFixtures.tagFile("test:gone")));

        TagLoader<String> loader = newLoader();

        // Reload 1
        TagLoaderPreparseSession session1 = TagLoaderPreparseSession.build(
                FileToIdConverter.json(DIRECTORY), manager, true).session;
        assertNotNull(session1);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off1 = loader.load(manager);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on1 = replayLoad(manager, session1);
        assertLoadParity(off1, on1);
        assertEquals(List.of("test:v1"),
                new ArrayList<>(built(loader, on1).get(ResourceLocation.parse("test:changing"))));

        // Mutate resources between reloads
        manager.add(file("changing"), new TagLoaderTestFixtures.FileSpec(pack,
                TagLoaderTestFixtures.tagFile("test:v2")));
        manager.remove(file("removed"));
        manager.add(file("added"), new TagLoaderTestFixtures.FileSpec(pack,
                TagLoaderTestFixtures.tagFile("test:new")));

        // Reload 2: fresh session, zero stale state from reload 1
        TagLoaderPreparseSession session2 = TagLoaderPreparseSession.build(
                FileToIdConverter.json(DIRECTORY), manager, true).session;
        assertNotNull(session2);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> off2 = loader.load(manager);
        Map<ResourceLocation, List<TagLoader.EntryWithSource>> on2 = replayLoad(manager, session2);
        assertLoadParity(off2, on2);
        Map<ResourceLocation, Collection<String>> on2Built = built(loader, on2);
        assertBuildParity(built(loader, off2), on2Built);
        assertEquals(List.of("test:v2"),
                new ArrayList<>(on2Built.get(ResourceLocation.parse("test:changing"))));
        assertEquals(List.of("test:new"),
                new ArrayList<>(on2Built.get(ResourceLocation.parse("test:added"))));
        assertFalse(on2Built.containsKey(ResourceLocation.parse("test:removed")));
    }
}

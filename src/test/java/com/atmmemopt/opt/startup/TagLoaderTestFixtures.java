package com.atmmemopt.opt.startup;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.metadata.MetadataSectionSerializer;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Shared, Minecraft-real fixtures for the Module 48 tests. */
final class TagLoaderTestFixtures {
    private TagLoaderTestFixtures() {
    }

    /** Minimal PackResources whose identity is the stable "source pack" token. */
    static final class FakePack implements PackResources {
        private final String id;

        FakePack(String id) {
            this.id = id;
        }

        @Override
        public String packId() {
            return id;
        }

        @Override
        public IoSupplier<InputStream> getRootResource(String... path) {
            return null;
        }

        @Override
        public IoSupplier<InputStream> getResource(PackType type, ResourceLocation location) {
            return null;
        }

        @Override
        public void listResources(PackType type, String namespace, String path, ResourceOutput output) {
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            return Set.of();
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T getMetadataSection(MetadataSectionSerializer<T> serializer) {
            return null;
        }

        @Override
        public PackLocationInfo location() {
            return null;
        }

        @Override
        public Optional<KnownPack> knownPackInfo() {
            return Optional.empty();
        }

        @Override
        public void close() {
        }
    }

    /** One pack's contribution to one tag file: pack identity + exact UTF-8 bytes. */
    static final class FileSpec {
        final PackResources pack;
        final byte[] bytes;

        FileSpec(PackResources pack, String json) {
            this.pack = pack;
            this.bytes = json.getBytes(StandardCharsets.UTF_8);
        }

        Resource newResource() {
            // A fresh Resource wrapper per listing call, exactly like vanilla
            // FallbackResourceManager; source() remains the shared PackResources instance.
            return new Resource(pack, () -> new ByteArrayInputStream(bytes));
        }
    }

    /**
     * ResourceManager that returns fresh Resource wrappers on every listResourceStacks call,
     * ordered like vanilla (TreeMap by file location, packs in insertion order).
     */
    static final class FakeResourceManager implements ResourceManager {
        private final String directoryPrefix;
        private final TreeMap<ResourceLocation, List<FileSpec>> files = new TreeMap<>();
        int listingCalls;

        FakeResourceManager(String directoryPrefix) {
            this.directoryPrefix = directoryPrefix;
        }

        FakeResourceManager add(String fileLocation, FileSpec... specs) {
            files.put(ResourceLocation.parse(fileLocation), List.of(specs));
            return this;
        }

        FakeResourceManager remove(String fileLocation) {
            files.remove(ResourceLocation.parse(fileLocation));
            return this;
        }

        Map<ResourceLocation, List<Resource>> listOnce() {
            return listResourceStacks(directoryPrefix, location -> true);
        }

        @Override
        public Set<String> getNamespaces() {
            return Set.of("test");
        }

        @Override
        public List<Resource> getResourceStack(ResourceLocation location) {
            List<FileSpec> specs = files.get(location);
            return specs == null ? List.of() : specs.stream().map(FileSpec::newResource).toList();
        }

        @Override
        public Map<ResourceLocation, Resource> listResources(String directory, Predicate<ResourceLocation> predicate) {
            return Map.of();
        }

        @Override
        public Map<ResourceLocation, List<Resource>> listResourceStacks(
                String directory, Predicate<ResourceLocation> predicate) {
            listingCalls++;
            TreeMap<ResourceLocation, List<Resource>> result = new TreeMap<>();
            if (!directoryPrefix.equals(directory)) {
                return result;
            }
            for (Map.Entry<ResourceLocation, List<FileSpec>> entry : files.entrySet()) {
                if (!predicate.test(entry.getKey())) {
                    continue;
                }
                result.put(entry.getKey(), entry.getValue().stream().map(FileSpec::newResource).toList());
            }
            return result;
        }

        @Override
        public Stream<PackResources> listPacks() {
            return Stream.of();
        }

        @Override
        public Optional<Resource> getResource(ResourceLocation location) {
            return Optional.empty();
        }
    }

    static String tagFile(String... values) {
        StringBuilder json = new StringBuilder("{\"values\":[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append('"').append(values[i]).append('"');
        }
        return json.append("]}").toString();
    }

    static String tagFileWithRemove(boolean replace, List<String> values, List<String> remove) {
        StringBuilder json = new StringBuilder("{\"values\":[");
        appendStrings(json, values);
        json.append(']');
        if (replace) {
            json.append(",\"replace\":true");
        }
        if (!remove.isEmpty()) {
            json.append(",\"remove\":[");
            appendStrings(json, remove);
            json.append(']');
        }
        return json.append('}').toString();
    }

    private static void appendStrings(StringBuilder json, List<String> values) {
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                json.append(',');
            }
            json.append('"').append(values.get(i)).append('"');
        }
    }
}

package com.atmmemopt.opt.startup;

import com.mojang.serialization.Lifecycle;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Module 48 diagnostics: the merged tag fingerprint must be deterministic and order-sensitive. */
class TagLoaderPreparseFingerprintTest {

    private static MappedRegistry<String> registry(ResourceLocation registryId) {
        return new MappedRegistry<>(ResourceKey.createRegistryKey(registryId), Lifecycle.stable());
    }

    private static Holder.Reference<String> register(
            MappedRegistry<String> registry, String path, String value) {
        return registry.register(
                ResourceKey.create(registry.key(), ResourceLocation.fromNamespaceAndPath("test", path)),
                value, RegistrationInfo.BUILT_IN);
    }

    private static TagKey<String> tagKey(MappedRegistry<String> registry, String path) {
        return TagKey.create(registry.key(),
                ResourceLocation.fromNamespaceAndPath("test", path));
    }

    @Test
    void digestIsOrderSensitiveAndStable() {
        String a = TagLoaderPreparseFingerprint.digest(List.of("reg|tag=test:a,test:b"));
        String same = TagLoaderPreparseFingerprint.digest(List.of("reg|tag=test:a,test:b"));
        String reordered = TagLoaderPreparseFingerprint.digest(List.of("reg|tag=test:b,test:a"));
        String other = TagLoaderPreparseFingerprint.digest(List.of("reg|tag=test:a"));
        assertEquals(a, same);
        assertNotEquals(a, reordered, "holder order inside a tag must change the fingerprint");
        assertNotEquals(a, other);
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                TagLoaderPreparseFingerprint.digest(List.of()), "SHA-256 of the empty input");
    }

    @Test
    void computeSortsRegistriesAndTagsAndReportsCounts() {
        MappedRegistry<String> things = registry(ResourceLocation.fromNamespaceAndPath("test", "things"));
        Holder.Reference<String> a = register(things, "a", "a");
        Holder.Reference<String> b = register(things, "b", "b");
        Holder.Reference<String> c = register(things, "c", "c");
        things.bindTags(Map.of(
                tagKey(things, "zulu"), List.of(c, a),
                tagKey(things, "alpha"), List.of(b)));
        RegistryAccess access = new RegistryAccess.ImmutableRegistryAccess(List.of(things));

        TagLoaderPreparseFingerprint.Summary summary = TagLoaderPreparseFingerprint.compute(access);
        assertEquals(1, summary.registries);
        assertEquals(2, summary.tags);
        assertEquals(3, summary.entries);
        assertEquals(List.of(
                "test:things|test:alpha=test:b",
                "test:things|test:zulu=test:c,test:a"), summary.lines,
                "tags are sorted by id and holder order is preserved");
        assertNotNull(TagLoaderPreparseFingerprint.digest(summary.lines));

        // Empty access is valid and yields the empty digest.
        TagLoaderPreparseFingerprint.Summary empty =
                TagLoaderPreparseFingerprint.compute(RegistryAccess.EMPTY);
        assertEquals(0, empty.registries);
        assertEquals(0, empty.tags);
        assertEquals(0, empty.entries);
        assertTrue(empty.lines.isEmpty());
    }

    @Test
    void nullInputsAreHandledDefensively() {
        assertEquals("[null]", TagLoaderPreparseFingerprint.holderName(null),
                "a null holder in a tag must not break the diagnostic fingerprint");
        TagLoaderPreparseFingerprint.Summary empty =
                TagLoaderPreparseFingerprint.compute(null);
        assertEquals(0, empty.registries);
        assertEquals(0, empty.tags);
        assertEquals(0, empty.entries);
        assertTrue(empty.lines.isEmpty());
    }

    @Test
    void fingerprintListenerIsDiagnosticOnlyAndDefaultOff() throws Exception {
        Field enabled = TagLoaderPreparseFingerprint.class.getDeclaredField("enabled");
        enabled.setAccessible(true);
        Object previous = enabled.get(null);
        try {
            enabled.set(null, false);
            TagLoaderPreparseFingerprint.resetDiag();
            TagLoaderPreparseFingerprint.onTagsUpdated(RegistryAccess.EMPTY);
            assertEquals(0L, TagLoaderPreparseFingerprint.getUpdates(),
                    "disabled diagnostics must not compute or retain a fingerprint");
            assertFalse(TagLoaderPreparseFingerprint.status().contains("fp=0123"));
            assertTrue(TagLoaderPreparseFingerprint.status().contains("fp=off"));

            enabled.set(null, true);
            TagLoaderPreparseFingerprint.onTagsUpdated(RegistryAccess.EMPTY);
            assertEquals(1L, TagLoaderPreparseFingerprint.getUpdates());
            assertEquals(TagLoaderPreparseFingerprint.digest(List.of()),
                    TagLoaderPreparseFingerprint.getFingerprint());
            assertTrue(TagLoaderPreparseFingerprint.status().contains("updates=1"));
        } finally {
            enabled.set(null, previous);
            TagLoaderPreparseFingerprint.resetDiag();
        }
    }
}

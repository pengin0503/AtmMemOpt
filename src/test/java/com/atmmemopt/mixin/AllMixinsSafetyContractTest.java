package com.atmmemopt.mixin;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whole-mod Mixin architectural contract suite: inspects every entry in
 * {@code atmmemopt.mixins.json} via ASM to guarantee modpack compatibility invariants.
 */
class AllMixinsSafetyContractTest {

    private static Set<String> registeredMixins() throws Exception {
        try (InputStream in = AllMixinsSafetyContractTest.class.getClassLoader()
                .getResourceAsStream("atmmemopt.mixins.json")) {
            assertNotNull(in, "atmmemopt.mixins.json must be on classpath");
            JsonObject root = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), JsonObject.class);
            Set<String> all = new LinkedHashSet<>();
            for (String key : List.of("mixins", "client", "server")) {
                JsonArray arr = root.getAsJsonArray(key);
                if (arr != null) {
                    for (JsonElement el : arr) {
                        all.add(el.getAsString());
                    }
                }
            }
            return all;
        }
    }

    @Test
    void everyRegisteredMixinCompilesAndUsesNoOverwrite() throws Exception {
        Set<String> mixins = registeredMixins();
        assertFalse(mixins.isEmpty(), "atmmemopt.mixins.json must list mixins");

        List<String> missing = new ArrayList<>();
        List<String> overwrites = new ArrayList<>();

        for (String rel : mixins) {
            String path = "com/atmmemopt/mixin/" + rel.replace('.', '/') + ".class";
            try (InputStream in = AllMixinsSafetyContractTest.class.getClassLoader().getResourceAsStream(path)) {
                if (in == null) {
                    missing.add(rel);
                    continue;
                }
                ClassNode node = new ClassNode();
                new ClassReader(in).accept(node, ClassReader.SKIP_CODE);
                for (MethodNode m : node.methods) {
                    if (m.visibleAnnotations != null) {
                        for (AnnotationNode ann : m.visibleAnnotations) {
                            if ("Lorg/spongepowered/asm/mixin/Overwrite;".equals(ann.desc)) {
                                overwrites.add(rel + "#" + m.name);
                            }
                        }
                    }
                }
            }
        }

        assertTrue(missing.isEmpty(), "Registered mixins missing compiled class: " + missing);
        assertTrue(overwrites.isEmpty(),
                "@Overwrite destroys mod compatibility and is forbidden in AtmMemOpt: " + overwrites);
    }
}

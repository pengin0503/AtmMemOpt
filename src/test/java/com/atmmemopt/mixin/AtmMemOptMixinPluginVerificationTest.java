package com.atmmemopt.mixin;

import com.atmmemopt.command.AtmMemOptServerCommands;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M-06: postApply verification of the scoped require=0 injector cluster. */
class AtmMemOptMixinPluginVerificationTest {
    private static final String APPLY_DESC =
            "(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;"
                    + "Lnet/minecraft/util/profiling/ProfilerFiller;)V";
    private static final String GET_BIOME_DESC = "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;";

    @SuppressWarnings("unchecked")
    private static Set<String> moduleSet(String fieldName) throws Exception {
        Field field = AtmMemOptMixinPlugin.class.getDeclaredField(fieldName);
        field.setAccessible(true);
        return (Set<String>) field.get(null);
    }

    private static ClassNode classWith(String... nameAndDesc) {
        ClassNode node = new ClassNode();
        for (int i = 0; i < nameAndDesc.length; i += 2) {
            node.methods.add(new MethodNode(0, nameAndDesc[i], nameAndDesc[i + 1], null, null));
        }
        return node;
    }

    @Test
    void missingTargetMethodsDegradeOnlyEnabledModules() throws Exception {
        Set<String> applied = moduleSet("APPLIED_MODULES");
        Set<String> degraded = moduleSet("DEGRADED_MODULES");
        List<String> modules = List.of("M32", "M35", "M33", "M34", "M45", "M47", "M48", "M8a");
        try {
            applied.addAll(modules);
            degraded.clear();
            AtmMemOptMixinPlugin plugin = new AtmMemOptMixinPlugin();

            plugin.postApply("net/minecraft/world/item/crafting/RecipeManager", new ClassNode(),
                    "com.atmmemopt.mixin.recipe.RecipeManagerMixin", null);
            plugin.postApply("mezz/jei/library/startup/JeiStarter", new ClassNode(),
                    "com.atmmemopt.mixin.jei.JeiRegistrationWindowMixin", null);
            plugin.postApply("net/minecraft/world/level/biome/BiomeManager", new ClassNode(),
                    "com.atmmemopt.mixin.tick.BiomeManagerCacheMixin", null);
            plugin.postApply("net/minecraft/server/ServerAdvancementManager", new ClassNode(),
                    "com.atmmemopt.mixin.startup.AdvancementPredecodeMixin", null);
            plugin.postApply("net/minecraft/tags/TagLoader", new ClassNode(),
                    "com.atmmemopt.mixin.tags.TagLoaderLoadPreparseMixin", null);

            assertTrue(AtmMemOptMixinPlugin.isModuleDegraded("M32"));
            assertTrue(AtmMemOptMixinPlugin.isModuleDegraded("M35"));
            assertTrue(AtmMemOptMixinPlugin.isModuleDegraded("M33"));
            assertTrue(AtmMemOptMixinPlugin.isModuleDegraded("M34"));
            assertTrue(AtmMemOptMixinPlugin.isModuleDegraded("M45"));
            assertTrue(AtmMemOptMixinPlugin.isModuleDegraded("M47"));
            assertTrue(AtmMemOptMixinPlugin.isModuleDegraded("M48"));
            assertFalse(AtmMemOptMixinPlugin.isModuleDegraded("M8a"), "unrelated module must stay unchanged");
            assertEquals("ON (DEGRADED)", AtmMemOptServerCommands.formatModuleState("M45", true));
        } finally {
            applied.removeAll(modules);
            degraded.clear();
        }
    }

    @Test
    void resolvedTargetMethodsDoNotDegrade() throws Exception {
        Set<String> applied = moduleSet("APPLIED_MODULES");
        Set<String> degraded = moduleSet("DEGRADED_MODULES");
        List<String> modules = List.of("M32", "M35", "M33", "M34", "M45", "M47", "M48");
        try {
            applied.addAll(modules);
            degraded.clear();
            AtmMemOptMixinPlugin plugin = new AtmMemOptMixinPlugin();

            plugin.postApply("net/minecraft/world/item/crafting/RecipeManager",
                    classWith("apply", APPLY_DESC),
                    "com.atmmemopt.mixin.recipe.RecipeManagerMixin", null);
            plugin.postApply("mezz/jei/library/startup/JeiStarter",
                    classWith("start", "()V", "stop", "()V"),
                    "com.atmmemopt.mixin.jei.JeiRegistrationWindowMixin", null);
            plugin.postApply("net/minecraft/world/level/biome/BiomeManager",
                    classWith("getBiome", GET_BIOME_DESC),
                    "com.atmmemopt.mixin.tick.BiomeManagerCacheMixin", null);
            plugin.postApply("net/minecraft/server/ServerAdvancementManager",
                    classWith("apply", APPLY_DESC, "lambda$apply$0", "()V"),
                    "com.atmmemopt.mixin.startup.AdvancementPredecodeMixin", null);
            plugin.postApply("net/minecraft/tags/TagLoader",
                    classWith("load", "(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;"),
                    "com.atmmemopt.mixin.tags.TagLoaderLoadPreparseMixin", null);

            for (String module : modules) {
                assertFalse(AtmMemOptMixinPlugin.isModuleDegraded(module), module + " should not degrade");
            }
            assertEquals("ON", AtmMemOptServerCommands.formatModuleState("M45", true));
        } finally {
            applied.removeAll(modules);
            degraded.clear();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void tagLoaderLoadPreparseMixinGatesOnItsOwnDefaultOnFlag() throws Exception {
        java.lang.reflect.Field early =
                com.atmmemopt.config.AtmMemOptConfig.class.getDeclaredField("earlyValues");
        early.setAccessible(true);
        Object previous = early.get(null);
        Set<String> applied = moduleSet("APPLIED_MODULES");
        java.lang.reflect.Field byCategoryField =
                AtmMemOptMixinPlugin.class.getDeclaredField("APPLIED_BY_CATEGORY");
        byCategoryField.setAccessible(true);
        java.util.Map<com.atmmemopt.OptCategory, Set<String>> byCategory =
                (java.util.Map<com.atmmemopt.OptCategory, Set<String>>) byCategoryField.get(null);
        String mixin = "com.atmmemopt.mixin.tags.TagLoaderLoadPreparseMixin";
        try {
            early.set(null, java.util.Map.of("enableTagLoaderLoadPreparse", "false"));
            AtmMemOptMixinPlugin plugin = new AtmMemOptMixinPlugin();
            assertFalse(plugin.shouldApplyMixin("net/minecraft/tags/TagLoader", mixin),
                    "flag OFF must inject no tag-load code at all");
            assertFalse(AtmMemOptMixinPlugin.isModuleApplied("M48"));
            assertFalse(AtmMemOptMixinPlugin.isModuleApplied("M16"),
                    "the generic tags.* M16 branch must not claim M48");

            // Absent key uses the default (ON).
            early.set(null, java.util.Map.of());
            assertTrue(plugin.shouldApplyMixin("net/minecraft/tags/TagLoader", mixin),
                    "default (absent config key) must apply M48");
            assertTrue(AtmMemOptMixinPlugin.isModuleApplied("M48"));

            early.set(null, java.util.Map.of("enableTagLoaderLoadPreparse", "true"));
            assertTrue(plugin.shouldApplyMixin("net/minecraft/tags/TagLoader", mixin));
            assertTrue(AtmMemOptMixinPlugin.isModuleApplied("M48"));
            assertEquals(com.atmmemopt.OptCategory.LOAD,
                    com.atmmemopt.OptCategory.ofModule("M48"));
        } finally {
            applied.remove("M48");
            Set<String> load = byCategory.get(com.atmmemopt.OptCategory.LOAD);
            if (load != null) {
                load.remove("M48");
            }
            early.set(null, previous);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void directlyAppliedIoModulesAreCounted() throws Exception {
        Set<String> applied = moduleSet("APPLIED_MODULES");
        Field byCategory = AtmMemOptMixinPlugin.class.getDeclaredField("APPLIED_BY_CATEGORY");
        byCategory.setAccessible(true);
        java.util.Map<com.atmmemopt.OptCategory, Set<String>> categories =
                (java.util.Map<com.atmmemopt.OptCategory, Set<String>>) byCategory.get(null);
        Set<String> io = categories.get(com.atmmemopt.OptCategory.IO);
        // Manual JVM route has no FMLPaths; supply the early-read value directly.
        Field early = com.atmmemopt.config.AtmMemOptConfig.class.getDeclaredField("earlyValues");
        early.setAccessible(true);
        Object previous = early.get(null);
        early.set(null, java.util.Map.of("enableIoOptimizations", "true"));
        int before = AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.IO);
        try {
            AtmMemOptMixinPlugin.recordDirectlyApplied("M38a");
            AtmMemOptMixinPlugin.recordDirectlyApplied("M38b");
            assertTrue(AtmMemOptMixinPlugin.isModuleApplied("M38a"));
            assertTrue(AtmMemOptMixinPlugin.isModuleApplied("M38b"));
            assertEquals(before + 2, AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.IO));
        } finally {
            io.remove("M38a");
            io.remove("M38b");
            applied.remove("M38a");
            applied.remove("M38b");
            early.set(null, previous);
        }
    }

    @Test
    void degradedMarkerIsAppendedAndKeepsExistingFormats() throws Exception {
        Set<String> applied = moduleSet("APPLIED_MODULES");
        Set<String> degraded = moduleSet("DEGRADED_MODULES");
        try {
            degraded.clear();
            applied.remove("M32");
            assertEquals("OFF", AtmMemOptServerCommands.formatModuleState("M32", false));
            applied.add("M32");
            assertEquals("ON", AtmMemOptServerCommands.formatModuleState("M32", true));

            degraded.add("M32");
            assertEquals("ON (DEGRADED)", AtmMemOptServerCommands.formatModuleState("M32", true));
            applied.remove("M32");
            assertEquals("OFF (DEGRADED)", AtmMemOptServerCommands.formatModuleState("M32", false));
        } finally {
            applied.remove("M32");
            degraded.clear();
        }
    }

    @Test
    void contextAwareReloadListenerInvokerGateMatrix() throws Exception {
        String target = "net.neoforged.neoforge.resource.ContextAwareReloadListener";
        String invoker = "com.atmmemopt.mixin.recipe.ContextAwareReloadListenerInvoker";
        Field early = com.atmmemopt.config.AtmMemOptConfig.class.getDeclaredField("earlyValues");
        early.setAccessible(true);
        Object previous = early.get(null);
        AtmMemOptMixinPlugin plugin = new AtmMemOptMixinPlugin();
        try {
            // All four off -> false
            early.set(null, java.util.Map.of(
                    "enableParallelRecipeDecode", "false",
                    "enableRecipeMemoization", "false",
                    "enableDataMapPreparse", "false",
                    "enableAdvancementPredecode", "false"));
            assertFalse(plugin.shouldApplyMixin(target, invoker),
                    "invoker must not apply when M32, M35, M46 and M47 are all OFF");

            // M32 only -> true
            early.set(null, java.util.Map.of(
                    "enableParallelRecipeDecode", "true",
                    "enableRecipeMemoization", "false",
                    "enableDataMapPreparse", "false",
                    "enableAdvancementPredecode", "false"));
            assertTrue(plugin.shouldApplyMixin(target, invoker), "invoker must apply for M32");

            // M35 only -> true
            early.set(null, java.util.Map.of(
                    "enableParallelRecipeDecode", "false",
                    "enableRecipeMemoization", "true",
                    "enableDataMapPreparse", "false",
                    "enableAdvancementPredecode", "false"));
            assertTrue(plugin.shouldApplyMixin(target, invoker), "invoker must apply for M35");

            // M32+M35 OFF + M46 ON -> true
            early.set(null, java.util.Map.of(
                    "enableParallelRecipeDecode", "false",
                    "enableRecipeMemoization", "false",
                    "enableDataMapPreparse", "true",
                    "enableAdvancementPredecode", "false"));
            assertTrue(plugin.shouldApplyMixin(target, invoker),
                    "invoker must apply when M32+M35 are OFF and M46 is ON");

            // M32+M35 OFF + M47 ON -> true
            early.set(null, java.util.Map.of(
                    "enableParallelRecipeDecode", "false",
                    "enableRecipeMemoization", "false",
                    "enableDataMapPreparse", "false",
                    "enableAdvancementPredecode", "true"));
            assertTrue(plugin.shouldApplyMixin(target, invoker),
                    "invoker must apply when M32+M35 are OFF and M47 is ON");

            // All four ON -> true
            early.set(null, java.util.Map.of(
                    "enableParallelRecipeDecode", "true",
                    "enableRecipeMemoization", "true",
                    "enableDataMapPreparse", "true",
                    "enableAdvancementPredecode", "true"));
            assertTrue(plugin.shouldApplyMixin(target, invoker), "invoker must apply when all four are ON");
        } finally {
            early.set(null, previous);
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void m5NativeImageDiagnosticsOffDoesNotMarkTrackerApplied() throws Exception {
        Field early = com.atmmemopt.config.AtmMemOptConfig.class.getDeclaredField("earlyValues");
        early.setAccessible(true);
        Object previousEarly = early.get(null);

        Field mixinAppliedField = com.atmmemopt.diag.NativeImageTracker.class.getDeclaredField("mixinApplied");
        mixinAppliedField.setAccessible(true);
        boolean previousMixinApplied = mixinAppliedField.getBoolean(null);

        Field runtimeEnabledField = com.atmmemopt.diag.NativeImageTracker.class.getDeclaredField("runtimeEnabled");
        runtimeEnabledField.setAccessible(true);
        boolean previousRuntimeEnabled = runtimeEnabledField.getBoolean(null);

        Set<String> applied = moduleSet("APPLIED_MODULES");
        Field byCategoryField = AtmMemOptMixinPlugin.class.getDeclaredField("APPLIED_BY_CATEGORY");
        byCategoryField.setAccessible(true);
        java.util.Map<com.atmmemopt.OptCategory, Set<String>> byCategory =
                (java.util.Map<com.atmmemopt.OptCategory, Set<String>>) byCategoryField.get(null);

        String target = "com/mojang/blaze3d/platform/NativeImage";
        String mixin = "com.atmmemopt.mixin.diag.NativeImageDiagMixin";
        try {
            mixinAppliedField.setBoolean(null, false);
            runtimeEnabledField.setBoolean(null, false);
            applied.remove("M5");

            // Diagnostics category OFF + M5 flag ON -> must NOT apply and must NOT mark tracker applied.
            early.set(null, java.util.Map.of(
                    "enableDiagnostics", "false",
                    "enableNativeImageDiagnostics", "true"));
            AtmMemOptMixinPlugin plugin = new AtmMemOptMixinPlugin();
            assertFalse(plugin.shouldApplyMixin(target, mixin),
                    "M5 must not apply when enableDiagnostics is false");
            assertFalse(AtmMemOptMixinPlugin.isModuleApplied("M5"),
                    "M5 must not be recorded as applied when enableDiagnostics is false");
            assertFalse(com.atmmemopt.diag.NativeImageTracker.isMixinApplied(),
                    "NativeImageTracker.isMixinApplied() must remain false when diagnostics category is OFF");
            assertFalse(com.atmmemopt.diag.NativeImageTracker.isRuntimeEnabled(),
                    "NativeImageTracker.isRuntimeEnabled() must remain false when diagnostics category is OFF");

            // Diagnostics category ON + M5 flag ON -> applies and marks tracker applied.
            early.set(null, java.util.Map.of(
                    "enableDiagnostics", "true",
                    "enableNativeImageDiagnostics", "true"));
            assertTrue(plugin.shouldApplyMixin(target, mixin),
                    "M5 must apply when both enableDiagnostics and enableNativeImageDiagnostics are true");
            assertTrue(AtmMemOptMixinPlugin.isModuleApplied("M5"));
            assertTrue(com.atmmemopt.diag.NativeImageTracker.isMixinApplied());
            assertTrue(com.atmmemopt.diag.NativeImageTracker.isRuntimeEnabled());
        } finally {
            mixinAppliedField.setBoolean(null, previousMixinApplied);
            runtimeEnabledField.setBoolean(null, previousRuntimeEnabled);
            applied.remove("M5");
            Set<String> diag = byCategory.get(com.atmmemopt.OptCategory.DIAG);
            if (diag != null) {
                diag.remove("M5");
            }
            early.set(null, previousEarly);
        }
    }
}

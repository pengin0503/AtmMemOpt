package com.atmmemopt.mixin;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bytecode contract regression test for {@code RecipeManagerMixin}:
 * prevents reintroducing the v0.1.0/v0.1.1 recipe-loss bug where default priority (1000) +
 * {@code ci.cancel()} at HEAD bypassed KubeJS (1100), AlmostUnified (1099), KubeJS Tweaks (1098),
 * Deimos (1100), Sawmill, Cucumber, EnderIO, owo-lib, and Bookshelf.
 */
class RecipeManagerMixinContractTest {

    private static ClassNode readMixinClass() throws Exception {
        String resource = "com/atmmemopt/mixin/recipe/RecipeManagerMixin.class";
        try (InputStream in = RecipeManagerMixinContractTest.class.getClassLoader().getResourceAsStream(resource)) {
            assertNotNull(in, "Compiled RecipeManagerMixin.class must be on test classpath");
            ClassNode node = new ClassNode();
            new ClassReader(in).accept(node, 0);
            return node;
        }
    }

    @Test
    void recipeManagerMixinRunsAfterModHeadHooksAndNeverCancelsApply() throws Exception {
        ClassNode node = readMixinClass();

        // 1. @Mixin priority must be >= 2000 so KubeJS (1100), AlmostUnified (1099),
        //    KubeJS Tweaks (1098), Deimos (1100), SuperMartijn642CoreLib (1000) run first.
        Integer priority = null;
        if (node.invisibleAnnotations != null) {
            for (AnnotationNode ann : node.invisibleAnnotations) {
                if ("Lorg/spongepowered/asm/mixin/Mixin;".equals(ann.desc) && ann.values != null) {
                    for (int i = 0; i < ann.values.size() - 1; i += 2) {
                        if ("priority".equals(ann.values.get(i)) && ann.values.get(i + 1) instanceof Integer p) {
                            priority = p;
                        }
                    }
                }
            }
        }
        assertNotNull(priority, "@Mixin on RecipeManagerMixin must declare an explicit priority");
        assertTrue(priority >= 2000,
                "RecipeManagerMixin priority must be >= 2000 to run after KubeJS/AlmostUnified HEAD hooks, got " + priority);

        // 2. No method may call CallbackInfo.cancel() (would skip Sawmill/Cucumber/EnderIO/owo/KubeJS TAIL).
        boolean foundWrapOperation = false;
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode call) {
                    assertFalse(
                            "org/spongepowered/asm/mixin/injection/callback/CallbackInfo".equals(call.owner)
                                    && "cancel".equals(call.name),
                            "RecipeManagerMixin." + method.name + " must NEVER call CallbackInfo.cancel()");
                }
            }
            List<AnnotationNode> visible = method.visibleAnnotations;
            if (visible != null) {
                for (AnnotationNode ann : visible) {
                    if ("Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;".equals(ann.desc)) {
                        foundWrapOperation = true;
                    }
                }
            }
        }
        assertTrue(foundWrapOperation,
                "RecipeManagerMixin must use @WrapOperation on Codec.parse instead of replacing apply()");
    }

    @Test
    void atm10TunedCacheDefaultsStayInSyncWithSpec() {
        org.junit.jupiter.api.Assertions.assertEquals(
                131072, com.atmmemopt.config.AtmMemOptConfig.VOXEL_SHAPE_MAX_CACHE_ENTRIES.getDefault());
        org.junit.jupiter.api.Assertions.assertEquals(
                65536, com.atmmemopt.config.AtmMemOptConfig.VOXEL_SHAPE_DOUBLE_LIST_MAX_ENTRIES.getDefault());
        org.junit.jupiter.api.Assertions.assertEquals(
                32768, com.atmmemopt.config.AtmMemOptConfig.DISCRETE_SHAPE_MAX_CACHE_ENTRIES.getDefault());
        org.junit.jupiter.api.Assertions.assertEquals(
                262144, com.atmmemopt.config.AtmMemOptConfig.RESOURCE_LOCATION_MAX_CACHE_ENTRIES.getDefault());
        org.junit.jupiter.api.Assertions.assertEquals(
                131072, com.atmmemopt.config.AtmMemOptConfig.BAKED_QUAD_MAX_CACHE_ENTRIES.getDefault());
        // Wave 16 / M17: match the vertex cap; v0.1.2 measured quad capRej=18,684 while
        // the vertex side had capRej=0.
        org.junit.jupiter.api.Assertions.assertEquals(
                131072, com.atmmemopt.config.AtmMemOptConfig.BAKED_QUAD_MAX_QUAD_ENTRIES.getDefault());
        org.junit.jupiter.api.Assertions.assertEquals(
                com.atmmemopt.config.AtmMemOptConfig.BAKED_QUAD_MAX_CACHE_ENTRIES.getDefault(),
                com.atmmemopt.config.AtmMemOptConfig.BAKED_QUAD_MAX_QUAD_ENTRIES.getDefault());
        org.junit.jupiter.api.Assertions.assertEquals(
                262144, com.atmmemopt.config.AtmMemOptConfig.JEI_TYPED_ITEM_STACK_MAX_CACHE_ENTRIES.getDefault());
    }
}

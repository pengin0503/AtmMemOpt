package com.atmmemopt.mixin.recipe;

import com.google.gson.JsonElement;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition.IContext;
import net.neoforged.neoforge.resource.ContextAwareReloadListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Invokers for the condition context members declared on ContextAwareReloadListener. */
@Mixin(ContextAwareReloadListener.class)
public interface ContextAwareReloadListenerInvoker {
    @Invoker("makeConditionalOps")
    ConditionalOps<JsonElement> atmmemopt$makeConditionalOps();

    @Invoker("getContext")
    IContext atmmemopt$getConditionContext();
}

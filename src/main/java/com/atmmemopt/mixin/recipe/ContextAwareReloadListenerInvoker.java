package com.atmmemopt.mixin.recipe;

import com.google.gson.JsonElement;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.resource.ContextAwareReloadListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Invoker for the ConditionalOps factory declared on ContextAwareReloadListener. */
@Mixin(ContextAwareReloadListener.class)
public interface ContextAwareReloadListenerInvoker {
    @Invoker("makeConditionalOps")
    ConditionalOps<JsonElement> atmmemopt$makeConditionalOps();
}

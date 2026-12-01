package com.atmmemopt.opt.startup;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.conditions.ICondition;

import java.util.Collection;
import java.util.Map;

/**
 * Module 46 fail-closed condition context for pre-parse workers.
 *
 * <p>The reload's shared {@link net.neoforged.neoforge.common.conditions.ConditionContext}
 * must NOT be warmed during a listener prepare: its {@code loadedTags} field is populated
 * once from {@code TagManager.getResult()}, and during prepare that result is still the
 * previous reload's (or empty). Because NeoForge shares one context instance with every
 * context-aware listener, warming it here would also make {@code RecipeManager.apply}'s
 * condition decode see stale tags later in the same reload.
 *
 * <p>Instead, workers receive this context. Any tag-based condition evaluation throws, is
 * captured as an ordinary per-file failure, and makes the containing unit fall back to the
 * exact vanilla sequential {@code readData} (with the real shared context, in vanilla order).
 * Condition-free files never touch an {@code ICondition.IContext} at all.
 */
public final class DataMapPreparseGuardContext implements ICondition.IContext {
    public static final DataMapPreparseGuardContext INSTANCE = new DataMapPreparseGuardContext();

    private static final String MESSAGE =
            "M46 guard: tag-based conditions are not evaluated on data-map preparse workers";

    private DataMapPreparseGuardContext() {
    }

    @Override
    public <T> Map<ResourceLocation, Collection<Holder<T>>> getAllTags(
            ResourceKey<? extends Registry<T>> registry) {
        throw new UnsupportedOperationException(MESSAGE);
    }
}

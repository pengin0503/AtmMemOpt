package com.atmmemopt.mixin.startup;

import com.atmmemopt.AtmMemOpt;
import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.mixin.recipe.ContextAwareReloadListenerInvoker;
import com.atmmemopt.opt.startup.AdvancementPredecodeSession;
import com.google.gson.JsonElement;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DynamicOps;
import net.minecraft.advancements.Advancement;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.WithConditions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;
import java.util.Optional;

/**
 * Module 47 (default ON): {@code ServerAdvancementManager.apply} apply-window pre-decode.
 *
 * <p>Priority 2000 makes the apply {@code HEAD} hook run after other mods' HEAD hooks, so it
 * sees the same final input map the vanilla loop is about to iterate. Nothing is cancelled:
 * the unmodified vanilla loop remains the only code that validates, inserts into the
 * {@code ImmutableMap.Builder}, assigns {@code advancements}/{@code tree}, or builds and
 * positions the {@code AdvancementTree}.
 *
 * <p>At HEAD this mixin pre-decodes condition-free entries on the shared bounded worker pool
 * and stores the per-apply session in a thread-local. The {@code @WrapOperation} around the
 * single {@code ICondition.getWithWithConditionsCodec} call inside the synthetic
 * {@code lambda$apply$0} serves the cached {@link Optional} (or rethrows the exact cached
 * {@link RuntimeException}/{@link Error}); every eligibility doubt falls back to
 * {@code original.call(...)}. The synthetic lambda target is version-pinned, so the injector
 * uses {@code require = 0}: a future rename makes the feature a logged no-op, never a crash.
 */
@Mixin(value = ServerAdvancementManager.class, priority = 2000)
public abstract class AdvancementPredecodeMixin {
    @Unique
    private static final String ATMMEMOPT$APPLY =
            "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;"
                    + "Lnet/minecraft/util/profiling/ProfilerFiller;)V";

    @Unique
    private static final ThreadLocal<AdvancementPredecodeSession> ATMMEMOPT$ACTIVE_PREDECODE =
            new ThreadLocal<>();

    /**
     * Per-thread "a caller interrupt was cleared and must be restored" flag. Kept in a
     * {@link ThreadLocal} like {@link #ATMMEMOPT$ACTIVE_PREDECODE}: the same manager's
     * {@code apply} may be entered from more than one thread, so an instance field could be
     * clobbered by another thread or restored on the wrong thread.
     */
    @Unique
    private static final ThreadLocal<Boolean> ATMMEMOPT$RESTORE_INTERRUPT =
            ThreadLocal.withInitial(() -> false);

    @Inject(method = ATMMEMOPT$APPLY, at = @At("HEAD"), require = 0)
    private void atmmemopt$predecodeApply(
            Map<ResourceLocation, JsonElement> input,
            ResourceManager resourceManager,
            ProfilerFiller profiler,
            CallbackInfo ci
    ) {
        // Clear any stale session left by an uncaught Error in an earlier apply.
        ATMMEMOPT$ACTIVE_PREDECODE.remove();
        // Also clear the per-thread interrupt-restore flag before the early flag check can
        // return, so stale state from an earlier apply on this thread never leaks into this one.
        ATMMEMOPT$RESTORE_INTERRUPT.remove();

        // The mixin is only applied when the early-read flag was true at startup; re-checking
        // keeps a manually constructed manager (or a test) on the exact vanilla path.
        if (!AtmMemOptConfig.getEarlyBoolean("enableAdvancementPredecode", true)) {
            return;
        }

        try {
            ContextAwareReloadListenerInvoker invoker =
                    (ContextAwareReloadListenerInvoker) (Object) this;
            // Warm the shared ConditionContext tag map on the calling thread before submitting
            // work to the pool, matching M32 (RecipeManagerMixin). Any RuntimeException fails
            // closed to the exact vanilla loop.
            invoker.atmmemopt$getConditionContext().getAllTags(Registries.ITEM);
            ConditionalOps<JsonElement> ops = invoker.atmmemopt$makeConditionalOps();
            AdvancementPredecodeSession.Build build =
                    AdvancementPredecodeSession.build(input, ops, true);
            if (build.session != null) {
                ATMMEMOPT$ACTIVE_PREDECODE.set(build.session);
            }
            ATMMEMOPT$RESTORE_INTERRUPT.set(build.restoreInterrupt);
        } catch (RuntimeException setupFailure) {
            // Any setup doubt: discard the session, let the exact vanilla loop decode live.
            ATMMEMOPT$ACTIVE_PREDECODE.remove();
            AdvancementPredecodeSession.recordAbortedSession();
            AtmMemOpt.LOGGER.debug(
                    "[AtmMemOpt] M47: advancement pre-decode setup failed; using the exact vanilla loop.",
                    setupFailure);
        }
    }

    @WrapOperation(
            method = "lambda$apply$0",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/neoforged/neoforge/common/conditions/ICondition;"
                            + "getWithWithConditionsCodec(Lcom/mojang/serialization/Codec;"
                            + "Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Ljava/util/Optional;"
            ),
            require = 0
    )
    private Optional<Advancement> atmmemopt$usePredecodedAdvancement(
            Codec<Optional<WithConditions<Advancement>>> codec,
            DynamicOps<JsonElement> ops,
            Object elements,
            Operation<Optional<Advancement>> original
    ) {
        AdvancementPredecodeSession session = ATMMEMOPT$ACTIVE_PREDECODE.get();
        if (session == null) {
            return original.call(codec, ops, elements);
        }
        session.recordHookCall();

        // Fail closed on a changed codec or a non-JsonElement call site.
        if (codec != Advancement.CONDITIONAL_CODEC || !(elements instanceof JsonElement json)) {
            session.recordLiveFallback();
            return original.call(codec, ops, elements);
        }
        AdvancementPredecodeSession.Outcome outcome = session.lookup(json);
        if (outcome == null) {
            session.recordLiveFallback();
            return original.call(codec, ops, elements);
        }

        session.recordReplay();
        return AdvancementPredecodeSession.valueOrRethrow(outcome);
    }

    @WrapMethod(method = ATMMEMOPT$APPLY, require = 0)
    private void atmmemopt$ensurePredecodeCleanup(
            Map<ResourceLocation, JsonElement> input,
            ResourceManager resourceManager,
            ProfilerFiller profiler,
            Operation<Void> original
    ) {
        try {
            original.call(input, resourceManager, profiler);
        } finally {
            atmmemopt$cleanupAfterApply();
        }
    }

    @Unique
    private static void atmmemopt$cleanupAfterApply() {
        AdvancementPredecodeSession session = ATMMEMOPT$ACTIVE_PREDECODE.get();
        ATMMEMOPT$ACTIVE_PREDECODE.remove();
        if (session != null) {
            AtmMemOpt.LOGGER.info(
                    "[AtmMemOpt] M47 advancement predecode: inputs={} eligible={} conditionBearing={} "
                            + "predecoded={} errors={} replayed={} liveFallbacks={} hookCalls={}",
                    session.inputCount(), session.eligibleCount(), session.conditionBearingCount(),
                    session.predecodedCount(), session.errorCount(), session.replayedCount(),
                    session.liveFallbacks(), session.hookCalls());
            if (session.hookCalls() == 0) {
                AtmMemOpt.LOGGER.warn(
                        "[AtmMemOpt] M47 advancement predecode hooked 0 vanilla decode calls; "
                                + "the lambda$apply$0 target was not found, so this reload decoded normally "
                                + "(the feature is a no-op until the pinned target is updated).");
            }
        }
        // Restore the interrupt on exactly the thread whose clear was recorded, and always
        // remove the value so nothing leaks into a later apply on the same thread. This runs
        // regardless of whether a session was published.
        boolean restoreInterrupt = ATMMEMOPT$RESTORE_INTERRUPT.get();
        ATMMEMOPT$RESTORE_INTERRUPT.remove();
        if (restoreInterrupt) {
            Thread.currentThread().interrupt();
        }
    }
}

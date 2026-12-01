package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiParallelAddRecipesHelper;
import com.atmmemopt.opt.jei.JeiTypedItemStackOptHelper;
import com.atmmemopt.opt.jei.JeiUidMemoizationHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Modules 33/34 (Client, JEI): makes registration-window cleanup exception-safe.
 *
 * <p>{@code JeiStarter.start()} contains no {@code athrow} of its own - exceptions escape from
 * methods it calls - so injecting at RETURN alone skips cleanup when startup fails. JEI's
 * {@code StartEventObserver.transitionState} invokes start/stop via {@code Runnable.run()};
 * wrapping those calls in try/finally guarantees the window is closed on both paths.
 */
@SuppressWarnings("rawtypes")
@Mixin(targets = "mezz.jei.neoforge.startup.StartEventObserver", remap = false)
public class JeiStartObserverWindowMixin {
    @WrapOperation(
            method = "transitionState",
            at = @At(value = "INVOKE", target = "Ljava/lang/Runnable;run()V", remap = false),
            require = 0
    )
    private void atmmemopt$closeWindowAfterRun(Runnable runnable, Operation<Void> original) {
        try {
            original.call(runnable);
        } finally {
            JeiParallelAddRecipesHelper.endRegistration();
            JeiUidMemoizationHelper.endRegistration();
            JeiTypedItemStackOptHelper.endRegistration();
            // M28: same registration-end trim + cold-entry shrink on the exceptional/stop path.
            JeiTypedItemStackOptHelper.trimClearedEntries();
            JeiTypedItemStackOptHelper.shrinkColdEntries();
        }
    }
}

package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiUidMemoizationHelper;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.common.util.StackHelper;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Module 33 (Client, JEI): memoizes the two ItemStackHelper#getUid entry points.
 *
 * Every heavy registration path (ingredient list, blacklist, recipe UIDs, catalysts)
 * reaches the UID through these methods. The original call is kept verbatim as the
 * cache-miss supplier, so computed values are exactly stock JEI's values.
 */
@Mixin(targets = "mezz.jei.library.plugins.vanilla.ingredients.ItemStackHelper", remap = false)
public class JeiItemStackUidCacheMixin {
    @Shadow(remap = false)
    private StackHelper stackHelper;

    @Inject(
            method = "getUid(Lnet/minecraft/world/item/ItemStack;Lmezz/jei/api/ingredients/subtypes/UidContext;)Ljava/lang/Object;",
            at = @At("HEAD"), cancellable = true, require = 0
    )
    private void atmmemopt$memoizeStackUid(ItemStack ingredient, UidContext context, CallbackInfoReturnable<Object> cir) {
        if (ingredient == null || context == null) {
            return; // keep the original null checks / exception behaviour
        }
        // JEI 19.70 bytecode: StackHelper#hasSubtypes checks SubtypeInterpreters#contains(ITEM_STACK, stack)
        // which tests map.containsKey(stack.getItem()). When false, getSubtypeData returns null and
        // getUidForStack returns stack.getItem() directly in O(1) with zero allocations.
        // Bypass memoization completely (no key allocation, no cache lookup, no CACHE.size() check).
        if (!ingredient.isEmpty() && !stackHelper.hasSubtypes(ingredient)) {
            Object uid = stackHelper.getUidForStack(ingredient, context);
            JeiUidMemoizationHelper.recordDirect(context, uid);
            cir.setReturnValue(uid);
            return;
        }
        cir.setReturnValue(JeiUidMemoizationHelper.memoize(
                ingredient, context, JeiUidMemoizationHelper.PATH_STACK,
                () -> stackHelper.getUidForStack(ingredient, context)));
    }

    @Inject(
            method = "getUid(Lmezz/jei/api/ingredients/ITypedIngredient;Lmezz/jei/api/ingredients/subtypes/UidContext;)Ljava/lang/Object;",
            at = @At("HEAD"), cancellable = true, require = 0
    )
    @SuppressWarnings("unchecked")
    private void atmmemopt$memoizeTypedUid(ITypedIngredient<?> typedIngredient, UidContext context, CallbackInfoReturnable<Object> cir) {
        if (typedIngredient == null || context == null) {
            return;
        }
        // Unknown ITypedIngredient implementations are defensively copied by JEI's
        // TypedIngredientUtil before the subtype lookup. Only short-circuit the known
        // mezz.jei implementations, whose getIngredient() is the exact value used by JEI.
        String type = typedIngredient.getClass().getName();
        if (!type.startsWith("mezz.jei.") || !(typedIngredient.getIngredient() instanceof ItemStack stack)) {
            return;
        }
        // The known JEI implementations are TypedIngredient / TypedItemStack subtypes;
        // StackHelper uses exactly this typed instance for the subtype lookup, so passing
        // the same instance to the original call keeps the result byte-for-byte stock.
        ITypedIngredient<ItemStack> knownIngredient = (ITypedIngredient<ItemStack>) (ITypedIngredient<?>) typedIngredient;
        // JEI 19.70 bytecode: SubtypeManager#getSubtypeData(ITEM_STACK, ITypedIngredient, UidContext)
        // extracts base = typedIngredient.getBaseIngredient(ITEM_STACK) (= stack.getItem()) and calls
        // SubtypeInterpreters#getFromBase(ITEM_STACK, base). When hasSubtypes(stack) is false,
        // map.containsKey(item) is false, so getFromBase returns null and getUidForStack returns item.
        if (!stack.isEmpty() && !stackHelper.hasSubtypes(stack)) {
            Object uid = stackHelper.getUidForStack(knownIngredient, context);
            JeiUidMemoizationHelper.recordDirect(context, uid);
            cir.setReturnValue(uid);
            return;
        }
        cir.setReturnValue(JeiUidMemoizationHelper.memoize(
                stack, context, JeiUidMemoizationHelper.PATH_TYPED,
                () -> stackHelper.getUidForStack(knownIngredient, context)));
    }
}

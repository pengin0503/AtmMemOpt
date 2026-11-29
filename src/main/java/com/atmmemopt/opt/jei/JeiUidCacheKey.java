package com.atmmemopt.opt.jei;

import net.minecraft.world.item.ItemStack;

import java.util.Objects;

/**
 * Module 33 (Client, JEI): cache key for one JEI UID computation.
 *
 * Deliberately pure and independent of the cache itself so that key equality can be
 * unit-tested without a game environment. The key deliberately includes:
 * <ul>
 *     <li>the {@link Item} by identity (registry entries are singletons),</li>
 *     <li>the stack's full component state, snapshotted as an immutable
 *         {@code DataComponentPatch} (the prototype is implied by the item identity),</li>
 *     <li>the stack count, and</li>
 *     <li>the {@code UidContext} plus the call path (plain stack vs typed ingredient).</li>
 * </ul>
 * Using the exact stack state means two different stacks are NEVER conflated even if a
 * third-party subtype interpreter is stateful or uses components beyond the item id.
 */
public final class JeiUidCacheKey {
    /** UID call path; a stateful interpreter may distinguish these even for the same stack. */
    public final int path;
    public final Object item;
    public final Object components;
    public final int count;
    public final Object context;

    public JeiUidCacheKey(int path, Object item, Object components, int count, Object context) {
        this.path = path;
        this.item = item;
        this.components = components;
        this.count = count;
        this.context = context;
    }

    /**
     * Builds a key from a live stack. Returns {@code null} for empty stacks; those bypass
     * memoization entirely so their exact JEI behaviour (including any exception) is kept.
     */
    public static JeiUidCacheKey fromStack(ItemStack stack, int path, Object context) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        // MC 1.21.1: ItemStack#getComponentsPatch() returns an immutable snapshot of the
        // effective patch. PatchedDataComponentMap#asPatch() flips copy-on-write, so a later
        // mutation of the live stack cannot change this key's hashCode in the CHM.
        // Item identity fixes the prototype, so (item, patch) is full component equality.
        return new JeiUidCacheKey(path, stack.getItem(), stack.getComponentsPatch(), stack.getCount(), context);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof JeiUidCacheKey key)) {
            return false;
        }
        return path == key.path
                && count == key.count
                && item == key.item
                && Objects.equals(components, key.components)
                && Objects.equals(context, key.context);
    }

    @Override
    public int hashCode() {
        int hash = System.identityHashCode(item);
        hash = 31 * hash + (components == null ? 0 : components.hashCode());
        hash = 31 * hash + count;
        hash = 31 * hash + path;
        hash = 31 * hash + (context == null ? 0 : context.hashCode());
        return hash;
    }
}

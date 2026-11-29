package com.atmmemopt.mixin.startup;

import com.atmmemopt.opt.startup.OracleIndexOptHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Module 44 (Client Startup CPU + RAM, Oracle Index): Lazily defers starting the background
 * ONNX Runtime / AllMiniLmL6V2 embedding thread in {@code rearth.oracle.SemanticSearch.<init>}
 * until {@code isReady()} or {@code search(String)} is actually called by the search UI.
 */
@Mixin(targets = "rearth.oracle.SemanticSearch", remap = false)
public class OracleSemanticSearchMixin {
    @Unique
    private final AtomicReference<Thread> atmmemopt$deferredThread = new AtomicReference<>();

    @WrapOperation(
            method = "<init>",
            at = @At(value = "INVOKE", target = "Ljava/lang/Thread;start()V"),
            require = 0
    )
    private void atmmemopt$deferEmbeddingThreadStart(Thread thread, Operation<Void> original) {
        if (thread != null) {
            this.atmmemopt$deferredThread.set(thread);
            OracleIndexOptHelper.recordDeferred();
        }
    }

    @Inject(method = "isReady", at = @At("HEAD"), require = 0)
    private void atmmemopt$startOnIsReady(CallbackInfoReturnable<Boolean> cir) {
        atmmemopt$ensureStarted();
    }

    @Inject(method = "search", at = @At("HEAD"), require = 0)
    private void atmmemopt$startOnSearch(String query, CallbackInfoReturnable<?> cir) {
        atmmemopt$ensureStarted();
    }

    @Unique
    private void atmmemopt$ensureStarted() {
        Thread thread = this.atmmemopt$deferredThread.getAndSet(null);
        if (thread != null) {
            OracleIndexOptHelper.recordTriggeredOnDemand();
            thread.start();
        }
    }
}

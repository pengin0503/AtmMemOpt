package com.atmmemopt.opt.render;

import net.irisshaders.iris.shadows.ShadowRenderingState;
import net.neoforged.fml.ModList;

/**
 * Zero-overhead bridge to Iris's ShadowRenderingState.
 * Only loads ShadowRenderingState when Iris is actually present in ModList.
 */
public final class IrisShadowStateBridge {
    private static volatile int irisLoaded = -1; // -1 = unknown, 0 = absent, 1 = present

    private IrisShadowStateBridge() {
    }

    public static boolean isShadowPassActive() {
        int state = irisLoaded;
        if (state == 0) {
            return false;
        }
        if (state == -1) {
            try {
                ModList list = ModList.get();
                if (list == null) {
                    return false;
                }
                state = list.isLoaded("iris") ? 1 : 0;
                irisLoaded = state;
            } catch (Throwable ignored) {
                irisLoaded = 0;
                return false;
            }
            if (state == 0) {
                return false;
            }
        }
        try {
            return IrisImpl.areShadowsRendering();
        } catch (Throwable ignored) {
            irisLoaded = 0;
            return false;
        }
    }

    public static boolean isShaderPackInUse() {
        int state = irisLoaded;
        if (state == 0) {
            return false;
        }
        if (state == -1) {
            try {
                ModList list = ModList.get();
                if (list == null) {
                    return false;
                }
                state = list.isLoaded("iris") ? 1 : 0;
                irisLoaded = state;
            } catch (Throwable ignored) {
                irisLoaded = 0;
                return false;
            }
            if (state == 0) {
                return false;
            }
        }
        try {
            return IrisImpl.isShaderPackInUse();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class IrisImpl {
        private static boolean areShadowsRendering() {
            return ShadowRenderingState.areShadowsCurrentlyBeingRendered();
        }

        private static boolean isShaderPackInUse() {
            return net.irisshaders.iris.api.v0.IrisApi.getInstance().isShaderPackInUse();
        }
    }
}

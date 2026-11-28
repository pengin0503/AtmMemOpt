package com.atmmemopt.mixin.model;

import com.atmmemopt.opt.model.BakedQuadOptHelper;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.ItemOverrides;
import net.minecraft.client.renderer.block.model.ItemTransforms;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.core.Direction;
import net.neoforged.neoforge.client.RenderTypeGroup;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Module 15/17 extension: Deduplicates BakedQuad instances (and their vertex int[] arrays)
 * in SimpleBakedModel at construction TAIL, covering modded model loaders that bypass
 * FaceBakery#bakeQuad. Also trims over-allocated ArrayList backing arrays from SimpleBakedModel.Builder.
 */
@Mixin(SimpleBakedModel.class)
public class SimpleBakedModelMixin {
    @Shadow
    @Final
    protected List<BakedQuad> unculledFaces;

    @Shadow
    @Final
    protected Map<Direction, List<BakedQuad>> culledFaces;

    @Inject(
            method = "<init>(Ljava/util/List;Ljava/util/Map;ZZZLnet/minecraft/client/renderer/texture/TextureAtlasSprite;Lnet/minecraft/client/renderer/block/model/ItemTransforms;Lnet/minecraft/client/renderer/block/model/ItemOverrides;Lnet/neoforged/neoforge/client/RenderTypeGroup;)V",
            at = @At("TAIL")
    )
    private void atmmemopt$dedupAndTrimModelQuads(
            List<BakedQuad> unculledFaces,
            Map<Direction, List<BakedQuad>> culledFaces,
            boolean hasAmbientOcclusion,
            boolean usesBlockLight,
            boolean isGui3d,
            TextureAtlasSprite particleIcon,
            ItemTransforms transforms,
            ItemOverrides overrides,
            RenderTypeGroup renderTypes,
            CallbackInfo ci
    ) {
        internAndTrimList(this.unculledFaces);
        if (this.culledFaces != null) {
            for (List<BakedQuad> faceList : this.culledFaces.values()) {
                internAndTrimList(faceList);
            }
        }
    }

    /** Vanilla 1.21.1 8-arg constructor (the 9-arg one above is NeoForge's). */
    @Inject(
            method = "<init>(Ljava/util/List;Ljava/util/Map;ZZZLnet/minecraft/client/renderer/texture/TextureAtlasSprite;Lnet/minecraft/client/renderer/block/model/ItemTransforms;Lnet/minecraft/client/renderer/block/model/ItemOverrides;)V",
            at = @At("TAIL")
    )
    private void atmmemopt$dedupAndTrimVanillaModelQuads(
            List<BakedQuad> unculledFaces,
            Map<Direction, List<BakedQuad>> culledFaces,
            boolean hasAmbientOcclusion,
            boolean usesBlockLight,
            boolean isGui3d,
            TextureAtlasSprite particleIcon,
            ItemTransforms transforms,
            ItemOverrides overrides,
            CallbackInfo ci
    ) {
        internAndTrimList(this.unculledFaces);
        if (this.culledFaces != null) {
            for (List<BakedQuad> faceList : this.culledFaces.values()) {
                internAndTrimList(faceList);
            }
        }
    }

    private static void internAndTrimList(List<BakedQuad> list) {
        if (!(list instanceof ArrayList<BakedQuad> arrayList)) {
            return;
        }
        int size = arrayList.size();
        for (int i = 0; i < size; i++) {
            BakedQuad quad = arrayList.get(i);
            if (quad != null) {
                BakedQuad interned = BakedQuadOptHelper.internPostBake(quad);
                if (interned != quad) {
                    arrayList.set(i, interned);
                }
            }
        }
        arrayList.trimToSize();
    }
}

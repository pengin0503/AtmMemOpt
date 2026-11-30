package com.atmmemopt.opt;

import com.atmmemopt.opt.climate.ClimateParameterOptHelper;
import com.atmmemopt.opt.jei.JeiTypedItemStackOptHelper;
import com.atmmemopt.opt.model.ModelVertexOptHelper;
import com.atmmemopt.opt.nbt.NbtInternOptHelper;
import com.atmmemopt.opt.patch.DataComponentPatchOptHelper;
import com.atmmemopt.opt.resloc.ResourceLocationOptHelper;
import com.atmmemopt.opt.shapes.VoxelShapeOptHelper;
import com.atmmemopt.opt.text.LiteralContentsOptHelper;
import com.atmmemopt.opt.text.StyleOptHelper;
import com.mojang.serialization.Codec;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.biome.Climate;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P3 (CACHE TRANSPARENCY). Guards the intern-cache invariant behind PR #30/#31-style recipe
 * state: interning may share instances but must never change equals()/hashCode() or any other
 * observable value. Each helper is exercised with cache cold, warm and after clear().
 */
class PropertyInterningTransparencyTest {

    @BeforeAll
    static void allowMinecraftComponentsWithoutFullBootstrap() throws Exception {
        Field flag = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        flag.setAccessible(true);
        flag.set(null, true);
    }

    @Test
    void p3ResourceLocationInterningColdWarmClearKeepsEqualsAndHashCode() {
        for (int iteration = 0; iteration < 220; iteration++) {
            ResourceLocationOptHelper.clearWeakCache();
            String namespace = "p3_ns_" + (iteration % 17);
            String path = "path_" + iteration;
            ResourceLocation input = ResourceLocation.fromNamespaceAndPath(namespace, path);
            ResourceLocation cold = ResourceLocationOptHelper.intern(input);
            assertEquals(input, cold);
            assertEquals(input.hashCode(), cold.hashCode());

            ResourceLocation equalCopy = ResourceLocation.fromNamespaceAndPath(
                    new String(namespace), new String(path));
            ResourceLocation warm = ResourceLocationOptHelper.intern(equalCopy);
            assertSame(cold, warm, "warm interning must return the canonical instance");
            assertEquals(input, warm);
            assertEquals(input.hashCode(), warm.hashCode());

            ResourceLocationOptHelper.clearWeakCache();
            ResourceLocation afterClear = ResourceLocationOptHelper.intern(
                    ResourceLocation.fromNamespaceAndPath(namespace, path));
            assertNotSame(cold, afterClear, "a cleared cache must not leak the old instance");
            assertEquals(input, afterClear);
            assertEquals(input.hashCode(), afterClear.hashCode());
        }
        ResourceLocationOptHelper.clearWeakCache();
    }

    @Test
    void p3NbtInterningColdWarmClearKeepsEqualsAndHashCode() {
        for (int iteration = 0; iteration < 220; iteration++) {
            NbtInternOptHelper.clearCache();
            String text = "p3_nbt_" + iteration;
            StringTag input = StringTag.valueOf(text);
            StringTag cold = NbtInternOptHelper.internStringTag(input);
            assertEquals(input, cold);
            assertEquals(input.hashCode(), cold.hashCode());
            StringTag warm = NbtInternOptHelper.internStringTag(StringTag.valueOf(new String(text)));
            assertSame(cold, warm);
            assertEquals(input, warm);
            assertEquals(input.hashCode(), warm.hashCode());

            String key = new String("p3_key_" + (iteration % 37));
            String coldKey = NbtInternOptHelper.internKey(key);
            String warmKey = NbtInternOptHelper.internKey(new String("p3_key_" + (iteration % 37)));
            assertEquals(key, coldKey);
            assertEquals(key.hashCode(), coldKey.hashCode());
            assertSame(coldKey, warmKey);
            NbtInternOptHelper.clearCache();
            StringTag afterClear = NbtInternOptHelper.internStringTag(StringTag.valueOf(new String(text)));
            assertNotSame(cold, afterClear);
            assertEquals(input, afterClear);
            assertEquals(input.hashCode(), afterClear.hashCode());
        }
        NbtInternOptHelper.clearCache();
    }

    @Test
    void p3ClimateParameterInterningColdWarmClearKeepsEqualsAndHashCode() {
        Random random = new Random(0x5EED_0000_0000_3303L);
        for (int iteration = 0; iteration < 220; iteration++) {
            ClimateParameterOptHelper.clearCache();
            long min = random.nextInt(2_000) - 1_000L;
            long max = min + random.nextInt(1_000);
            Climate.Parameter param = new Climate.Parameter(min, max);
            Climate.Parameter cold = ClimateParameterOptHelper.intern(param);
            assertEquals(param, cold);
            assertEquals(param.hashCode(), cold.hashCode());
            Climate.Parameter warm = ClimateParameterOptHelper.intern(new Climate.Parameter(min, max));
            assertSame(cold, warm);
            assertEquals(param.hashCode(), warm.hashCode());

            Climate.Parameter[] array = {
                    new Climate.Parameter(min, max), new Climate.Parameter(max, max + 1)
            };
            Climate.Parameter[] coldArray = ClimateParameterOptHelper.internArray(array);
            Climate.Parameter[] warmArray = ClimateParameterOptHelper.internArray(array.clone());
            assertTrue(Arrays.equals(coldArray, warmArray));
            assertEquals(Arrays.hashCode(coldArray), Arrays.hashCode(warmArray));
            assertEquals(Arrays.hashCode(array), Arrays.hashCode(coldArray));

            ClimateParameterOptHelper.clearCache();
            Climate.Parameter afterClear = ClimateParameterOptHelper.intern(new Climate.Parameter(min, max));
            assertNotSame(cold, afterClear);
            assertEquals(param, afterClear);
            assertEquals(param.hashCode(), afterClear.hashCode());
        }
        ClimateParameterOptHelper.clearCache();
    }

    @Test
    void p3DataComponentPatchInterningColdWarmClearKeepsEqualsAndHashCode() {
        DataComponentType<Integer> type = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
        for (int iteration = 0; iteration < 180; iteration++) {
            DataComponentPatchOptHelper.clearCache();
            int value = iteration % 31;
            DataComponentPatch input = DataComponentPatch.builder().set(type, value).build();
            DataComponentPatch cold = DataComponentPatchOptHelper.intern(input);
            assertEquals(input, cold);
            assertEquals(input.hashCode(), cold.hashCode());
            DataComponentPatch warm = DataComponentPatchOptHelper.intern(
                    DataComponentPatch.builder().set(type, value).build());
            assertSame(cold, warm, "warm interning must return the canonical patch");
            assertEquals(input, warm);
            assertEquals(input.hashCode(), warm.hashCode());

            DataComponentPatchOptHelper.clearCache();
            DataComponentPatch afterClear = DataComponentPatchOptHelper.intern(
                    DataComponentPatch.builder().set(type, value).build());
            assertNotSame(cold, afterClear, "a cleared cache must not leak the old patch");
            assertEquals(input, afterClear);
            assertEquals(input.hashCode(), afterClear.hashCode());
        }
        DataComponentPatchOptHelper.clearCache();
    }

    @Test
    void p3SmallValueInterningColdWarmClearKeepsEqualsAndHashCode() {
        Random random = new Random(0x5EED_0000_0000_3333L);
        for (int iteration = 0; iteration < 200; iteration++) {
            // Vector3f: exact float bits are the interning key.
            float x = random.nextInt(9) - 4f;
            float y = random.nextInt(9) - 4f;
            float z = random.nextInt(9) - 4f;
            ModelVertexOptHelper.clearCache();
            Vector3f coldVec = ModelVertexOptHelper.internVector3f(x, y, z);
            Vector3f warmVec = ModelVertexOptHelper.internVector3f(x, y, z);
            assertEquals(new Vector3f(x, y, z), coldVec);
            assertEquals(coldVec.hashCode(), warmVec.hashCode());
            assertSame(coldVec, warmVec);
            ModelVertexOptHelper.clearCache();
            Vector3f afterClearVec = ModelVertexOptHelper.internVector3f(x, y, z);
            assertNotSame(coldVec, afterClearVec);
            assertEquals(coldVec, afterClearVec);
            assertEquals(coldVec.hashCode(), afterClearVec.hashCode());

            // PlainTextContents.LiteralContents: bounded weak interning by string.
            String text = "p3_literal_" + (iteration % 41);
            LiteralContentsOptHelper.clearCache();
            PlainTextContents coldText = LiteralContentsOptHelper.intern(new PlainTextContents.LiteralContents(text));
            PlainTextContents warmText = LiteralContentsOptHelper.intern(new PlainTextContents.LiteralContents(text));
            assertSame(coldText, warmText);
            assertEquals(new PlainTextContents.LiteralContents(text), warmText);
            assertEquals(coldText.hashCode(), warmText.hashCode());
            LiteralContentsOptHelper.clearCache();
            PlainTextContents afterClearText =
                    LiteralContentsOptHelper.intern(new PlainTextContents.LiteralContents(text));
            assertNotSame(coldText, afterClearText);
            assertEquals(coldText, afterClearText);
            assertEquals(coldText.hashCode(), afterClearText.hashCode());

            // DoubleArrayList coordinate lists: cached by exact double bits.
            // Four entries avoids the static 2/3-element sentinel lists in the helper.
            double[] coords = {0.125d, random.nextInt(4) * 0.25d, 0.625d, 0.875d};
            VoxelShapeOptHelper.clearWeakCaches();
            DoubleList coldList = VoxelShapeOptHelper.internDoubleList(new DoubleArrayList(coords.clone()));
            DoubleList warmList = VoxelShapeOptHelper.internDoubleList(new DoubleArrayList(coords.clone()));
            assertSame(coldList, warmList);
            assertEquals(new DoubleArrayList(coords), warmList);
            assertEquals(coldList.hashCode(), warmList.hashCode());
            VoxelShapeOptHelper.clearWeakCaches();
            DoubleList afterClearList = VoxelShapeOptHelper.internDoubleList(new DoubleArrayList(coords.clone()));
            assertNotSame(coldList, afterClearList);
            assertEquals(coldList, afterClearList);
            assertEquals(coldList.hashCode(), afterClearList.hashCode());
        }
        ModelVertexOptHelper.clearCache();
        LiteralContentsOptHelper.clearCache();
        VoxelShapeOptHelper.clearWeakCaches();
    }

    @Test
    void p3StyleAndJeiPlainInterningDoNotChangeObservableValues() {
        for (int iteration = 0; iteration < 200; iteration++) {
            // Without the mixin accessor, StyleOptHelper deliberately degrades to no-op.
            Style style = Style.EMPTY.withBold(iteration % 2 == 0).withItalic(iteration % 3 == 0);
            StyleOptHelper.clearCache();
            Style coldStyle = StyleOptHelper.intern(style);
            Style warmStyle = StyleOptHelper.intern(style);
            assertSame(style, coldStyle);
            assertSame(style, warmStyle);
            assertEquals(style, warmStyle);
            assertEquals(style.hashCode(), warmStyle.hashCode());
            StyleOptHelper.clearCache();
            assertSame(style, StyleOptHelper.intern(style));

            Holder<Item> holder = Holder.direct(null);
            String value = new String("p3-jei-typed-" + (iteration % 23));
            JeiTypedItemStackOptHelper.clearCache();
            String cold = JeiTypedItemStackOptHelper.internPlain(holder, value);
            String warm = JeiTypedItemStackOptHelper.internPlain(holder, new String(value));
            assertSame(cold, warm);
            assertEquals(value, warm);
            assertEquals(value.hashCode(), warm.hashCode());
            JeiTypedItemStackOptHelper.clearCache();
            String afterClear = JeiTypedItemStackOptHelper.internPlain(holder, new String(value));
            assertNotSame(cold, afterClear);
            assertEquals(value, afterClear);
            assertEquals(value.hashCode(), afterClear.hashCode());
        }
        StyleOptHelper.clearCache();
        JeiTypedItemStackOptHelper.clearCache();
    }
}

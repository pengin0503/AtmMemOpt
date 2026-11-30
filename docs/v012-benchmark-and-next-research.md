# AtmMemOpt v0.1.2 実機ベンチマーク比較 ＆ 次期軽量化調査レポート

- **計測日**: 2026-11-30
- **対象環境**: ATM10 v8.6 (Minecraft 1.21.1 / NeoForge 21.1.266 / Java 21 Generational ZGC, `-Xmx12G`)
- **比較対象**:
  - **MOD なし (OFF)**: `2026-11-30-3.log`（19:32 起動 / 20:49 Spark Heap Summary）
  - **AtmMemOpt v0.1.2 ON**: `latest.log`（21:27 起動 / 21:33 Spark Heap Summary、`fix/m32-m35-non-cancelling-apply` `eb3d970` + `atmmemopt-common.toml` 新上限適用）

---

## 1. 正確性検証（レシピ消失バグの完全解決）

| 項目 | MOD なし (`2026-11-30-3.log`) | AtmMemOpt v0.1.2 ON (`latest.log`) | 判定 |
|---|---:|---:|---|
| `Loaded N recipes` | `99,250`（2回目 `99,249`） | **`99,251`** | **完全復旧（消失 0 件）** |
| `Cucumber Library` | `Registered 88 recipes in 112 ms` | **`Registered 88 recipes in 4 ms`** | **完全復旧** |
| `KubeJS Tweaks` | `Dumping erroring recipes!` 実行 | **`Dumping erroring recipes!` 実行** | **KubeJS 完全動作** |
| `M29 (KubeJS SkipLog)` | — | **`suppressedInfoSkip=11037`** | **KubeJS 実行復活＋1.1万回の同期ログ削減** |
| `Parsing error loading recipe` | `0` 件 | **`0` 件** | **完全一致** |
| `M32/M35 apply` 出力 | — | `inputs=76301 predecoded=76301 finalLoaded=99251 workerEmpties=0 recovered=0 confirmedSkips=0 fallbackRetries=0 blocklistedTypes=0 liveFallbacks=0` | **エラー 0 / フォールバック 0 / ブロックリスト 0 / 動的追加 +22,950 件完全合流** |

---

## 2. パフォーマンス・メモリ・GC 比較（実測）

### 2.1 起動・JEI・リロード時間

| 指標 | MOD なし | AtmMemOpt v0.1.2 ON | 差分 |
|---|---:|---:|---:|
| **JEI フィルタ構築** (`Building ingredient filter`) | `18.79 秒`（2回目 `15.24 秒`） | **`1.273 秒`** | **-17.5 秒（約 14.8 倍高速化）** |
| **JEI 起動合計** (`Starting JEI`) | `51.23 秒`（2回目 `39.15 秒`） | **`33.55 秒`** | **-17.7 秒（34.5% 短縮）** |
| JEI レシピ登録 (`Registering recipes`) | `20.15 秒`（2回目 `16.93 秒`） | `20.53 秒` | ほぼ同等 |
| JEI 素材登録 (`Registering ingredients`) | `6.02 秒`（2回目 `3.29 秒`） | `5.25 秒` | -0.77 秒 |
| クライアントリソースリロード（129 listeners） | — | `18,541 ms` | M36/M44 含む |
| サーバーデータパックリロード（136 listeners） | — | `23,791 ms` (`AuxRecipeManager apply=18,402 ms`) | ※初回 `sawmill-sawmill_recipes.zip` 再生成含む |

### 2.2 Spark Heap Summary / GC 比較

| 指標 | MOD なし（20:49） | AtmMemOpt v0.1.2 ON（21:33） | 改善幅 |
|---|---:|---:|---:|
| **Heap Used** | `8.9 GB / 11.7 GB` | **`7.6 GB / 11.7 GB`** | **-1.3 GB** |
| **ZGC Old Generation** | `6.4 GB` | **`5.4 GB`** | **-1.0 GB** |
| **ZGC Minor Cycles (during)** | `43` 回（平均間隔 `2.5s`） | **`24` 回（平均間隔 `5.2s`）** | **GC 頻度ほぼ半減** |
| **ZGC Major Cycles (during)** | `6` 回（平均間隔 `12.1s`） | **`5` 回（平均間隔 `19.5s`）** | **約 1.6 倍長寿命化** |
| **Swap 使用量** | `40.8 GB / 61.2 GB` | **`38.5 GB / 61.2 GB`** | **-2.3 GB** |

### 2.3 Spark Heap 上位オブジェクトの変化

| 型 | MOD なし | AtmMemOpt v0.1.2 ON | 変化 |
|---|---:|---:|---:|
| `java.lang.Object[]` | `811.3 MB` | `642.1 MB` | **-169.2 MB** |
| `java.lang.String` | `295.0 MB` | `221.8 MB` | **-73.2 MB** |
| `PatchedDataComponentMap` | `170.8 MB` | `130.4 MB` | **-40.4 MB** |
| `ResourceLocation` | `72.9 MB` | `38.2 MB` | **-34.7 MB** |
| `DerivedComponentMap` (M1) | `58.2 MB` | **圏外（消滅）** | **~-58 MB** |
| `DoubleArrayList` (M7) | `23.0 MB` | **圏外** | **~-23 MB** |
| `Climate$Parameter` (M13) | `21.9 MB` | **圏外** | **~-22 MB** |
| `DataComponentPatch` (M10) | `20.8 MB` | **圏外** | **~-21 MB** |
| `CommonToken` (M4) | `19.1 MB` | **圏外** | **~-19 MB** |
| `ArrayVoxelShape` (M7) | `18.8 MB` | **圏外** | **~-19 MB** |
| `BitSetDiscreteVoxelShape` (M7) | `17.4 MB` | **圏外** | **~-17 MB** |
| `NormalizedTypedItemStack` (M28) | `27.7 MB` | `21.1 MB` | **-6.6 MB** |
| `ItemStack` | `165.7 MB` (`1.91M`) | `225.1 MB` (`2.95M`) | `+59.4 MB`（※後述の調査項目） |

### 2.4 `/atmmemopt status` 主要実測値（v0.1.2 ON）

- **M7 (`VoxelShape`)**: `shapeHits=6,593,766`, `cacheSize=110,871/131,072`, **`capRej=0`**（旧上限 65,536 時は `4,971,405`）, `dlCapRej=243,228`（旧 `2,281,190`）
- **M12 (`ResourceLocation`)**: `nsHits=7,451,373`, `instHits=7,906,589`, `cacheSize=262,144/262,144`, `capRej=3,823,761`
- **M14 (`SpriteMipmap`)**: `spritesTrimmed=69,827`, `mipImagesClosed=279,308`, **`estFreed=77.8 MB`**
- **M15/17 (`BakedQuad`)**: `vertex=27,886/131,072 (capRej=0)`, `quad=27,907/65,536 (capRej=18,684)`, `estSaved=10.5 MB`
- **M28 (`JEI TypedItemStack`)**: `plainHits=9,799,269`, `patchedHits=326,118`, `cache=62,841+217,657/262,144`, `capRej=546,807`
- **M33 (`JEI UID memo`)**: `hits=1,647,477`, `misses=123,971`, `capRej=0`, `uidComputations=12,118,093`, `distinctUid[Ingredient=91212,Recipe=95164]`
- **M34 (`JEI addRecipes parallel`)**: `batches=385`, `precomputed=340,043`, `redone=0`, `failed=0`, `droppedMerge=0`

---

## 3. さらに軽量化・品質改善できる余地の調査結果（未実装・次期候補）

実測ログと v0.1.2 Spark Heap Summary から抽出した、費用対効果・安全性の観点で検討価値のある次期候補を優先度順に整理する。

### 優先度 A（低リスク・確実な効果）

1. **M12 / M28 / M15 キャッシュ自体のオーバーヘッド圧縮（潜在削減: 40〜80 MB RAM）**
   - v0.1.2 の Spark Heap Summary で AtmMemOpt 自身のキャッシュ管理構造が上位に出現している：
     - `#15 ConcurrentHashMap$Node`: `45.3 MB`（`1,167,729` 個）
     - `#22 ConcurrentHashMap$Node[]`: `34.7 MB`
     - `#30 ResourceLocationOptHelper$KeyedResLocRef`: `15.9 MB`（`260,713` 個）
     - `#36 JeiTypedItemStackOptHelper$KeyedPatchedRef`: `13.3 MB`（`237,457` 個）
   - **背景**: ワールド起動・JEI 登録時の一過性の `ResourceLocation` / `NormalizedTypedItemStack` がキャッシュ枠を埋め、ゲームプレイ中も `CHM$Node` + `WeakReference` として約 80〜100 MB のメタデータを保持している。
   - **改善案**:
     - `M12` の `CACHE` に「起動/リロード完了後のアイドル自動トリム（または保守モード既定検討）」、あるいは `M28` の `PATCHED_CACHE` を JEI 登録完了後に一度 `drainQueue()`＋統計確認する。
     - `M17` (`bakedQuadMaxQuadEntries`) の上限を `65,536 → 131,072` に揃える（現状 `vertex` は `capRej=0` だが `quad` 側が `capRej=18,684`）。

2. **M35 (`RecipeMemoizationHelper`) のメモリ保持コストと `clears=1` の調査（潜在削減: 50〜120 MB RAM または `/reload` 高速化）**
   - `latest.log` L11287-11288 で `M32 recipes=0`、`M35 stores=51485 clears=1 cache=0/131072` となっていた。`clearWorldScopedCaches()`（またはメモリ圧迫ガード）がどのタイミングで 1 回発火してリセットしたかを特定する必要がある。
   - また、M35 がキャッシュを保持している間は 5〜7 万件の `Recipe<?>`（内部の `Ingredient` / `ItemStack[]`）を強参照し続けるため、**`SoftReference` 化または `/reload` を使わない通常プレイ向けの自動タイムアウト解放** を入れると、`ItemStack` 増加（`+59.4 MB`）を抑えつつ `/reload` 高速化も両立できる。
   - 併せて `/atmmemopt status` で M35 行が 2 回出力される軽微な表示重複（L11288 / L11308）を整理する。

3. **M33 (`JeiUidMemoizationHelper`) の `DistinctTracker` 診断オプトイン化（JEI 起動 1〜3 秒短縮見込み）**
   - 現在 JEI 起動中に **`12,118,093` 回** `trackUid()` が呼ばれ、`DISTINCT_INGREDIENT` / `DISTINCT_RECIPE`（約 18.6 万件の強参照 `ConcurrentHashMap`）を毎回探索している。
   - ON/OFF 検証が完了した通常運用では `DistinctTracker` を診断モード時のみ有効にする（`UID_COMPUTATIONS` の `LongAdder` のみ常時維持）ことで、JEI 起動時のロックフリー探索 1,211 万回と一時 18.6 万件の強参照を丸ごと削減できる。

### 優先度 B（中リスク・要バイトコード監査）

4. **M34 (`jeiParallelCategoryAllowlist`) の安全カテゴリ追加監査（JEI 起動 2〜5 秒短縮見込み）**
   - 現状は 579 カテゴリ中 13 名前空間（`340,043 / 426,443` レシピ）を並列化しており、`failed=0 / redone=0 / droppedMerge=0` で完全安定している。
   - 残り約 86,400 レシピ（`Registering recipes` 20.53秒のうち未並列化プラグイン群）をバイトコード監査し、スレッド安全な大規模 Mod 名前空間を追加すればさらなる短縮余地がある。
   - ただし `create:jei_plugin` 等のプラグイン側レシピ生成処理自体は `addRecipes` 呼び出し前に走るため、M34 だけでは削れない上限がある点に注意。

5. **M38b / リソース読み込み・データパック読み込みの残り上位リスナー**
   - `DataMapLoader`（`2,877 ms`）、`TagManager`（`2,724 ms`）、`ServerAdvancementManager`（`2,306 ms`）。
   - 特に `TagManager` / `DataMapLoader` は `prep` がほぼ 100% を占めており、JSON 読込部分が `SimpleJsonResourceReloadListener` 経由でないため M37 の恩恵を受けていない。個別並列化は可能だが、他 Mod のタグ注入（KubeJS 等）との順序保証を慎重に検証する必要がある。

### 優先度 C（高リスク・非推奨）

6. **`ModelManager`（`11.86 秒`）・`ClientModLoader`（`12.97 秒`）への介入**
   - ModernFix (`dynamic_resources`)・Sodium・Iris・FerriteCore と密結合しており、描画欠損やモデル崩壊のリスクが高く、本 Mod の方針（「正常なものを絶対に壊さない」）に照らして非推奨。
7. **`NativeImage` 残存分（`20.2 MB` 相当）の調査**
   - M14 ですでに静止ミップマップ `77.8 MB` を解放済み。残りを追う場合は一度だけ `enableNativeImageDiagnostics = true` で起動し `/atmmemopt diag nativeimage` で呼び出し元 TOP20 を実測してから判断すべき。

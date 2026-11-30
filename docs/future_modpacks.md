# 将来の他 Modpack 対応展望 (`docs/future_modpacks.md`)

- **作成日:** 2026-11-30
- **調査時点の基準環境:** Minecraft 1.21.1 / NeoForge 21.1.266 / Java 21（ATM10 向け）
- **目的:** 現在の `AtmMemOpt` の実装資産を、ATM11・BMC6 をはじめとする他 Modpack の軽量化へ展開する際の対応可否・技術的ハードル・推奨ステップを整理する。

---

## 1. 現状アーキテクチャの汎用性

`AtmMemOpt` は ATM10 向けにチューニングされているが、実装構造はすでに汎用展開に適した形になっている。

- **Vanilla（Minecraft + NeoForge）対象モジュールが過半数（25 以上）:**
  - **RAM:** `M2` (`PatchedDataComponentMap`), `M6` (`ItemEnchantments`), `M7` (`VoxelShape`), `M10` (`DataComponentPatch`), `M11` (`PalettedContainer`), `M12` (`ResourceLocation`), `M13`/`M18` (`Climate.Parameter`/`RTree`), `M14` (`SpriteContents` mipmap), `M15`/`M17` (`BakedQuad`), `M16` (`TagEntry`), `M22` (`Style`), `M27` (`ModelPart.Vertex`), `M40` (`CompoundTag`/`StringTag`), `M40c` (`LiteralContents`), `MemoryPressureGuard`
  - **GPU:** `M9a` (BER カリング), `M9b` (非フォーカス FPS 制限), `M9c` (パーティクルカリング), `M9d` (エンティティ・ネームプレートカリング), `M39a` (`LightTexture`), `M42` (Sky/Fog `CubicSampler`)
  - **CPU:** `M20` (Mob AI スロットリング), `M21` (ドロップ/XP マージ), `M30` (ホッパー最適化), `M41` (`pushEntities` スロットリング), `M45` (`BiomeManager` キャッシュ)
  - **LOAD / IO / DIAG:** `M32`/`M35` (レシピ並列デコード/メモ化), `M37` (並列 JSON リロード), `M38a` (リージョン圧縮), `M38b` (ログスパム抑制), `M5`/`M8c`/`M24`/`M25`/`M26`/`M31`
- **Mod 固有モジュールは全件ゲート済み:**
  - `owo` (`M1`), `irons_spellbooks` (`M3`), `iris` (`M4`), `jei` (`M8a`, `M28`, `M33`, `M34`), `jeistuff` (`M8b`), `kubejs` (`M29`, `M36`), `aether` (`M43`), `oracle_index` (`M44`) はすべて `AtmMemOptMixinPlugin` の `isModPresent(...)` と `AtmMemOpt` の `ModList.get().isLoaded(...)` で保護されており、対象 Mod が存在しない環境では自動的にスキップされる。
- **純粋ロジック層の分離:**
  - `com.atmmemopt.opt.*` 配下のキャッシュ・並列処理・ポリシーは Minecraft クラスへの依存が薄く（JUnit 5 単体テストで検証済み）、別バージョン・別ローダーへの移植時に 7〜8 割をそのまま流用できる。

---

## 2. 対応候補 Modpack 一覧（3 段階）

### Tier 1: 現行ビルドがほぼそのまま動作する層（MC 1.21.1 / NeoForge 21.1）

同一 MC バージョン・同一ローダーのため、**コード改変なしで JAR を投入して検証可能**な最優先ターゲット。

| Modpack | ジャンル / 特徴 | 環境 | 期待される効果 | 主な注意点 |
|---|---|---|---|---|
| **Better MC [NEOFORGE] BMC5** | Vanilla+ 冒険・RPG（3M+ DL） | 1.21.1 / NeoForge 21.1 | RAM 削減、カリング、CPU/TPS、ロード短縮 | 既存最適化 Mod（Sodium/Lithium/ModernFix 等）との重複確認、固有ボスを `entityCullingWhitelist` へ追加 |
| **ATM10 派生パック**<br>(ATM10-TTS / ATM10 Lite / ATM10 Aeronautics) | 大規模テック・魔術・スカイブロック | 1.21.1 / NeoForge 21.1 | ATM10 と同等レベルの効果 | 一部 Mod の有無・バージョン差のみ確認 |
| **FTB Evolution** | 大規模テック・クエスト | 1.21.1 / NeoForge 21.1 | RAM / JEI / レシピ並列化 / KubeJS 最適化 | 同梱の独自最適化 Mod との競合確認 |
| **Craftoria** | 500+ Mod 大規模キッチンシンク | 1.21.1 / NeoForge 21.1 | ATM10 に近い大規模パックのため RAM/LOAD 効果大 | `irons_spellbooks` 等のマイナーバージョン差確認 |
| **Medieval MC [NEOFORGE] MMC5** | 中世 RPG・探索 | 1.21.1 / NeoForge 21.1 | RAM 削減、エンティティ/BER カリング、Mob AI 制御 | 独自ボス・ダンジョン系エンティティのホワイトリスト調整 |

#### Tier 1 展開時の確認・改善ポイント
1. **既存最適化 Mod との競合回避:** `ModernFix`, `FerriteCore`, `EntityCulling`, `Lithium`, `ImmediatelyFast`, `AllTheLeaks` 等との重複（特に `M9a/M9d`, `M15/M17`, `M30`）を検証し、必要に応じて `AtmMemOptMixinPlugin` に自動競合検出（自動オフ＋ログ警告）を追加する。
2. **Mod バージョン依存の吸収:** `SpellContainerMixin`（`irons_spellbooks 3.16.3` の `lambda$static$4`/`7` 依存）のように特定ビルド依存の箇所は、`require=0` + `postApply` のデグレード警告によりクラッシュは防げているが、他パックで有効化したい場合は対象バージョンの確認が必要。
3. **ATM10 向けデフォルト値の汎用化:**
   - `AtmMemOptConfig`: `berCullingWhitelist` / `entityCullingWhitelist` に汎用ボス・マルチブロック判定を拡充
   - `JeiParallelAddRecipesHelper`: `DEFAULT_ALLOWLIST`（ATM10 監査済み 13 名前空間）の拡張・設定運用
   - `StartupLogSpamFilter`: `potionsmaster` 等 ATM10 固有ログに加え、他パック向けの設定可能化

---

### Tier 2: 26.1.2 移植で同時カバーできる次世代主力層（MC 26.1.2 / NeoForge 26.1）

**ATM11 と BMC6 はどちらも Minecraft 26.1.2 + NeoForge ベース**であるため、26.1.2 NeoForge 版を 1 つ作成すれば両方の主力パックをカバーできる。

| Modpack | ジャンル / 特徴 | 環境 | 26.1.2 での状況（2026-11 時点） | 期待される主戦力モジュール |
|---|---|---|---|---|
| **All the Mods 11 (ATM11)** | 次世代 ATM 本編（1.3M+ DL） | 26.1.2 / NeoForge | 初期アルファ〜ベータ（0.15.0-beta 前後）。`KubeJS` ではなく `KubeGroovy` 採用。`Mekanism`/`Create`/`Ars Nouveau` 等は未移植のものあり。JEI は 29.x 系。 | Vanilla 全般（RAM/GPU/CPU/LOAD/IO）＋ JEI 29.x 系 ＋ Iris 系 ＋ 26.1.2 新規プロファイルで特定するボトルネック |
| **Better MC [BMC6]** | 次世代 Vanilla+ 冒険・RPG | 26.1.2 / NeoForge<br>（※NeoForge + Fabric Mod 混在） | 26.1.2 対応で更新中。Mod 数は BMC4/5 より少なめだが地形生成・探索要素が重い。 | Vanilla 全般（RAM/GPU/CPU/IO）＋ Iris 系（Mod 固有モジュールは多くがスキップ） |

#### 1.21.1 → 26.1.2 移植における主な技術的ハードル
1. **Java 21 → Java 25:** MC 26.1 より JDK 25 が必須（Vanilla も JEP 447 等を使用）。
2. **難読化の撤廃（Unobfuscated）:** MC 26.1 から Mojang 公式名そのままになった。`AtmMemOpt` は元々 Mojang mappings ベースのため親和性は高いが、NeoForge 26.1 / ModDevGradle の更新と全面再ビルドが必要。
3. **Vanilla 内部 API の破壊的変更（1.21.2〜1.21.11 + 26.1 の累積）:**
   - `net.minecraft.resources.ResourceLocation` → **`Identifier`** へのリネーム（`M12` および全参照箇所）
   - **レンダリング基盤の大改修:** `EntityRenderState`（1.21.2〜）、`BlockEntityRenderState` / Submit パイプライン（1.21.9〜）、モデル・`BakedQuad` 周りの構造変更
   - **レシピ・データパック読み込みの変更:** `RecipeManager` / ルートテーブル / リロード関連の構造変化
   - **将来の Vulkan 移行（26.2 以降予定）:** 生 OpenGL 呼び出しは非推奨化が進むため、GPU 系は Blaze3D / 上位ディスパッチャ層に留めるのが安全。

#### 26.1.2 向けモジュール別・移植難度と優先度
| 区分 | 対象モジュール例 | 移植難度 | 方針 |
|---|---|---|---|
| **純粋ロジック基盤** | `opt/` 配下のキャッシュ・並列ワーカー・`MemoryPressureGuard`・診断集計 | **極低** | 7〜8 割そのまま流用 |
| **コア最適化（第 1 陣）** | `M2`, `M6`, `M7`, `M10`, `M12` (`Identifier`), `M13`, `M14`, `M16`, `M20`, `M21`, `M22`, `M30`, `M38a`, `M40`, `M41`, `M45` | **低〜中** | 最小コストで RAM / CPU / IO に広く効くため最初に移植 |
| **診断・プロファイラ** | `M5`, `M8c`, `M25`, `M31` | **低〜中** | ATM11 / BMC6 実環境で 26.1.2 特有のボトルネックを計測するために早期移植 |
| **描画・モデル系（第 2 陣）** | `M9a/b/c/d`, `M15/17`, `M27`, `M39a`, `M42` | **中〜高** | RenderState / Submit 系パイプラインに合わせて Mixin を再設計 |
| **ロード・Mod 固有（第 3 陣）** | `M32`/`M35` (`RecipeManager`), `M8a`/`M28`/`M33`/`M34` (JEI 29.x), `M4` (Iris), KubeGroovy 等の新規対象 | **高** | 実測プロファイルで効果が確認できたものから選択的に対応 |

---

### Tier 3: 他ローダー・旧バージョン（将来検討 / 非推奨）

| 対象 | 環境 | 評価 | 理由 |
|---|---|---|---|
| **Fabric 系 Modpack（26.1.2 以降）** | 26.1.2+ / Fabric | **中長期で有望** | MC 26.1 から Fabric も Yarn を廃止し Mojang 公式名（Unobfuscated）へ統一されたため、MultiLoader / Stonecutter 構成で NeoForge + Fabric 両対応するコストが従来より大幅に低下している。 |
| **Cobblemon Official [Fabric] / Aged 等** | 1.21.1 / Fabric | **優先度低** | 1.21.1 はまだ難読化・マッピング差（Mojang vs Intermediary/Yarn）や Fabric API 差異が大きく、労力対効果が 26.1.2 に劣る。 |
| **BMC4 / ATM9 / Prominence II 等** | 1.20.1 Forge / Fabric | **バックポート非推奨** | 1.20.1 には `DataComponent`（M1/M2/M6/M10 の前提）が存在せず NBT ベースであり、既存の最適化 Mod 群（FerriteCore + ModernFix + Canary/Radium 等）もすでに成熟しているため費用対効果が低い。 |

---

## 3. 推奨ロードマップ（段階的アプローチ）

1. **Step 1 — 1.21.1 他パックでの汎用化検証（最小コスト）**
   - 現行 JAR を **BMC5**・**Craftoria**・**FTB Evolution** 等へ投入し、クラッシュ・競合・効果を確認する。
   - 競合する他軽量化 Mod を検出して自動で該当モジュールを無効化／警告する仕組みを `AtmMemOptMixinPlugin` に追加する。
2. **Step 2 — 26.1.2 (NeoForge) 最小コア＋診断版の立ち上げ（ATM11 & BMC6 両対応）**
   - Java 25 / NeoForge 26.1 / `Identifier` 対応を行い、まず **診断モジュール＋ RAM/CPU/IO のコア系** のみを移植する。
3. **Step 3 — ATM11・BMC6 実環境プロファイリング**
   - `spark` と自前診断コマンド（`/atmmemopt status`, `diag`）を両パックで実行し、**26.1.2 特有の新しいホットスポット**（新 Mod・KubeGroovy・新レンダラー等）を特定する。
4. **Step 4 — 効果の高い領域から順次移植・新規実装**
   - 実測でボトルネックと確認できた Render 系・JEI 29.x 系・26.1.2 固有 Mod 最適化を追加する。
   - 汎用化が進んだ段階で、必要に応じてプロジェクト名の汎用化や MultiLoader（26.1.2+ NeoForge & Fabric）化を検討する。

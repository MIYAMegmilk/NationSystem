package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

public class ConfigManager {
   public final NationPlugin plugin;
   public double nationCreateCost;
   public double warDeclareCost;
   public double contributionRatio;
   public double lootShare1st;
   public double lootShare2nd;
   public double lootShare3rd;
   public double indepRequiredMoney;
   public int minDistanceChunks;
   public int warPrepMinutes;
   public int warCoreHealth;
   public int indepMinMinutes;
   public int indepProtectionMinutes;
   public int maxLevel;
   public int confidentialFileModelData;
   public Material coreBlockType;
   /** コア（nexus）の移設1回あたりに国庫から引く金額。 */
   public double nexusMoveCost;
   /** {@code /nation home} の詠唱時間（秒）。この間に動くかダメージを受けると中断する。 */
   public int homeWarmupSeconds;
   /** true にすると、その国の国民が着火したTNTだけ領土内のブロックを壊せる。false なら国民でも壊せない。 */
   public boolean allowCitizenTnt;
   /** true にすると、領土内のチェスト類・額縁・チェスト付きトロッコを国民以外が開けなくなる。 */
   public boolean protectContainers;
   /** true にすると、領土内の非敵対MOBを国民以外が殺す・刈る・連れ去ることができなくなる。敵対MOBは常に対象外。 */
   public boolean protectMobs;
   /** {@code /nation name} で国名を変えたあと、次に変えられるようになるまでの日数。 */
   public int renameCooldownDays;
   /** 何回逃げ切ったら指名手配になるか。 */
   public int crimeWantedEscapeCount;
   /** 逃走歴が1回以上ある者に付く基礎賞金。 */
   public double crimeInitialBounty;
   /** 逃走1回あたりの賞金加算額。 */
   public double crimeIncreasePerEscape;
   /** 盗賊状態が続く秒数。 */
   public int crimeCriminalDurationSeconds;
   /** false にすると /n admin を丸ごと止める（/n admin reload だけは袋小路防止のため常に通す）。キー {@code admin.enabled}。 */
   public boolean adminEnabled;
   /** true にすると、コアの国家管理メニューに代表向けレベルアップボタンを出す。キー {@code features.nexus-levelup}。 */
   public boolean nexusLevelupEnabled;
   /** true にすると、nation.admin.nexus 保持者が他国のコアから管理画面を開ける。キー {@code features.visitor-nexus}。 */
   public boolean visitorNexusEnabled;
   /** true にすると国家ロール（役職と権限）機能を有効にする。false なら従来の「代表のみ」判定。キー {@code features.nation-roles}。 */
   public boolean nationRolesEnabled;
   // ---- 戦争システム再設計（1.5）の機能フラグ。war-logging 以外は既定 false（全OFFで現行 1.4 と同一挙動） ----
   /** true なら戦争の全遷移を {@code {war_events}} に記録する。キー {@code features.war-logging}。 */
   public boolean warLoggingEnabled;
   /** true なら開戦事由（casus belli）による一方的宣戦を有効にする。キー {@code features.war-justification}。 */
   public boolean warJustificationEnabled;
   /** true なら宣戦時のルール GUI と新しい宣戦フロー（提案・予約開戦）を有効にする。false なら旧フローのまま。キー {@code features.war-rules-gui}。 */
   public boolean warRulesGuiEnabled;
   /** true なら領土占領（旗）による勝利条件を有効にする。キー {@code features.war-occupation}。 */
   public boolean warOccupationEnabled;
   /** true なら戦争中の保護解除（ルールで選択した場合）を有効にする。キー {@code features.war-protection-break}。 */
   public boolean warProtectionBreakEnabled;
   /** true なら終戦後に CoreProtect で建築を自動復元する。キー {@code features.war-auto-rollback}。 */
   public boolean warAutoRollbackEnabled;
   /** true なら戦争中の PvP 連動（Main の安全地帯解除など）を有効にする。キー {@code features.war-pvp-override}。 */
   public boolean warPvpOverrideEnabled;
   /**
    * true なら国家の領土（クレーム済みチャンク）の中で PvP を禁止する（1.6.1）。既定 true。
    * 戦闘タグ（CombatLogX）が付いた者同士と、戦争中の敵対当事国は例外で殴り合える。
    * {@code features.war-pvp-override} が false ならこの値に関係なく PvP へ介入しない。
    * キー {@code war.pvp.protect-territory}。
    */
   public boolean warProtectTerritory;
   // ---- 戦争の数値（全部 config。演習で調整する前提の初期値） ----
   /** 戦闘の上限時間（分）。時間切れは防衛側勝利。キー {@code war.combat-minutes}。 */
   public int warCombatMinutes;
   /** コアが破壊されるまでのヒット数。キー {@code war.core-max-hits}。 */
   public int warCoreMaxHits;
   /** コアが無被弾でこの秒数経つと毎秒1ヒットずつ回復する。キー {@code war.core-regen-idle-seconds}。 */
   public int warCoreRegenIdleSeconds;
   /** 同一プレイヤーのコアヒットを数える最短間隔（ミリ秒）。キー {@code war.core-hit-throttle-millis}。 */
   public int warCoreHitThrottleMillis;
   /** 宣戦提案の有効時間（時間）。過ぎたら費用を返金して流す。キー {@code war.proposal-expire-hours}。 */
   public int warProposalExpireHours;
   /** 敗戦国に付く免疫（宣戦されない）日数。キー {@code war.defeat-immune-days}。 */
   public int warDefeatImmuneDays;
   /** 同じ組み合わせで再戦できるまでの日数。キー {@code war.rematch-cooldown-days}。 */
   public int warRematchCooldownDays;
   /** 予約開戦の最短リード時間（時間）。キー {@code war.schedule-min-hours}。 */
   public int warScheduleMinHours;
   /** 予約開戦の最長リード時間（時間）。キー {@code war.schedule-max-hours}。 */
   public int warScheduleMaxHours;
   /** 開戦時刻に指定できる時間帯の開始時（JST の時）。キー {@code war.schedule-window-start-hour}。 */
   public int warScheduleWindowStartHour;
   /** 開戦時刻に指定できる時間帯の終了時（この時ちょうどまで可）。キー {@code war.schedule-window-end-hour}。 */
   public int warScheduleWindowEndHour;
   /**
    * 開戦予約の時刻をどのタイムゾーンの壁時計で扱うか。キー {@code war.schedule-timezone}（既定 {@code Asia/Tokyo}）。
    *
    * <p><b>本番コンテナのタイムゾーンは UTC。</b> 以前は開戦時刻の計算・検証・発火のすべてが
    * {@code LocalDateTime.now()}（＝UTC）で動いていたため、「19〜23時」の枠が UTC で評価され、
    * 実際の開戦が日本時間の午前4〜8時になっていた（2026-08-10 に3件の戦争が該当）。
    * 開戦時刻に関わる箇所はすべてこのタイムゾーンで揃えること。
    *
    * <p><b>ここを他のタイムスタンプに流用しないこと。</b> {@code immune_until} や
    * {@code expires_at} などは今までどおりサーバー時刻で書かれているので、
    * JST の「今」と突き合わせると9時間ぶんずれる。
    */
   public java.time.ZoneId warScheduleZone;
   // ---- 宣戦GUIの数値ルール（1.6）。プレイヤーが戦争ごとに選ぶ値の範囲を OP が管理する ----
   /** 旗の占有時間（秒）。キー {@code war.limits.flag-capture-seconds}。 */
   public ConfigManager.RuleLimit warLimitFlagCaptureSeconds;
   /** 戦闘時間の上限（分）。キー {@code war.limits.combat-minutes}。 */
   public ConfigManager.RuleLimit warLimitCombatMinutes;
   /** 旗の同時本数。キー {@code war.limits.flag-max-active}。 */
   public ConfigManager.RuleLimit warLimitFlagMaxActive;
   /** 旗の再設置クールダウン（秒）。キー {@code war.limits.flag-cooldown-seconds}。 */
   public ConfigManager.RuleLimit warLimitFlagCooldownSeconds;
   /** 必要占有量（割合モード・%）。キー {@code war.limits.occupation-ratio-percent}。 */
   public ConfigManager.RuleLimit warLimitOccupationRatioPercent;
   /** 必要占有量（定数モード・チャンク数）。キー {@code war.limits.occupation-constant}。 */
   public ConfigManager.RuleLimit warLimitOccupationConstant;
   /**
    * KeepInventory の既定値。他の limits と違い min/max を持たない単一の ON/OFF で、
    * 事由による一方的宣戦ではこの値で固定される。キー {@code war.limits.keep-inventory-default}。
    */
   public boolean warKeepInventoryDefault;
   private final Map<Integer, Double> levelCosts = new HashMap<>();
   private final Map<Integer, Integer> levelSizes = new HashMap<>();
   /** レベル -> 領有できるチャンク数の上限。config の {@code levels.<lv>.max-chunks}。 */
   private final Map<Integer, Integer> levelMaxChunks = new HashMap<>();

   /** /n admin config set が書く上書きファイル。config.yml には一切書き戻さない。 */
   private static final String OVERRIDES_FILE = "admin-overrides.yml";

   /**
    * {@code /n admin config set} で変更を許すキーと、その値の型。
    *
    * <p>ここに無いキーは set も get もできない。意図的に外してあるもの:
    * <ul>
    *   <li>{@code database.*} — 本番の MySQL 接続情報。設定変更の副作用で壊す先が
    *       DB 認証情報になるのは許容できないため対象外。</li>
    *   <li>{@code levels.*} — config.yml ではインラインフロー記法のネスト構造で、
    *       部分上書きの整合を取るのが難しく壊れやすい。第1弾では見送り。</li>
    * </ul>
    */
   private static final Map<String, Class<?>> OVERRIDABLE_KEYS = createOverridableKeys();

   private static Map<String, Class<?>> createOverridableKeys() {
      // LinkedHashMap で列挙順を固定する（listKeys のタブ補完で毎回同じ並びにするため）
      Map<String, Class<?>> keys = new LinkedHashMap<>();
      keys.put("admin.enabled", Boolean.class);
      keys.put("features.nexus-levelup", Boolean.class);
      keys.put("features.visitor-nexus", Boolean.class);
      keys.put("features.nation-roles", Boolean.class);
      // 戦争システム再設計（1.5）。admin-overrides.yml はサーバーごとなので、変更は3台で実行して突き合わせる
      keys.put("features.war-logging", Boolean.class);
      keys.put("features.war-justification", Boolean.class);
      keys.put("features.war-rules-gui", Boolean.class);
      keys.put("features.war-occupation", Boolean.class);
      keys.put("features.war-protection-break", Boolean.class);
      keys.put("features.war-auto-rollback", Boolean.class);
      keys.put("features.war-pvp-override", Boolean.class);
      keys.put("nation.min-distance-chunks", Integer.class);
      keys.put("nation.setup-cost", Double.class);
      keys.put("nation.nexus-move-cost", Double.class);
      keys.put("nation.home-warmup-seconds", Integer.class);
      keys.put("nation.rename-cooldown-days", Integer.class);
      keys.put("protection.allow-citizen-tnt", Boolean.class);
      keys.put("protection.protect-containers", Boolean.class);
      keys.put("protection.protect-mobs", Boolean.class);
      keys.put("war.prep-minutes", Integer.class);
      // 領土内 PvP 禁止（1.6.1）。運用中に切り戻せるよう /n admin config set の対象に入れてある
      keys.put("war.pvp.protect-territory", Boolean.class);
      keys.put("war.core-health", Integer.class);
      keys.put("war.declare-cost", Double.class);
      keys.put("economy.contribution-ratio", Double.class);
      keys.put("crime.wanted-escape-count", Integer.class);
      keys.put("crime.initial-bounty", Double.class);
      keys.put("crime.increase-per-escape", Double.class);
      keys.put("crime.criminal-duration", Integer.class);
      return keys;
   }

   /**
    * タイムゾーン名を読む。読めなければ Asia/Tokyo に落として警告する。
    *
    * <p>ここで例外を投げると config の打ち間違いだけでプラグインが起動しなくなる。
    * 開戦時刻がずれるより起動しないほうが痛いので、既定へ落として続行する。
    */
   private java.time.ZoneId readZone(String raw) {
      String name = raw == null ? "" : raw.trim();
      if (!name.isEmpty()) {
         try {
            return java.time.ZoneId.of(name);
         } catch (java.time.DateTimeException e) {
            this.plugin.getLogger().warning(
               "war.schedule-timezone が不正です（" + name + "）。Asia/Tokyo として扱います: " + e.getMessage()
            );
         }
      }

      return java.time.ZoneId.of("Asia/Tokyo");
   }

   public ConfigManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
   }

   public void load() {
      this.plugin.saveDefaultConfig();
      this.plugin.reloadConfig();
      FileConfiguration config = this.plugin.getConfig();
      // admin-overrides.yml があれば、ホワイトリストのキーだけメモリ上の config に重ねる。
      // config.yml 本体には書き戻さない（saveConfig は誰も呼ばないことを確認済み）。
      this.applyOverrides(config);
      this.nationCreateCost = config.getDouble("nation.setup-cost", 10000.0);
      this.nexusMoveCost = Math.max(0.0, config.getDouble("nation.nexus-move-cost", 50000.0));
      this.homeWarmupSeconds = Math.max(1, config.getInt("nation.home-warmup-seconds", 5));
      this.minDistanceChunks = config.getInt("nation.min-distance-chunks", 5);
      this.coreBlockType = Material.matchMaterial(config.getString("nation.core-block", "BEACON"));
      if (this.coreBlockType == null) {
         this.coreBlockType = Material.BEACON;
      }

      this.confidentialFileModelData = config.getInt("nation.confidential-file-model-data", 1002);
      this.allowCitizenTnt = config.getBoolean("protection.allow-citizen-tnt", true);
      this.protectContainers = config.getBoolean("protection.protect-containers", true);
      this.protectMobs = config.getBoolean("protection.protect-mobs", true);
      // 0 以下なら「クールタイム無し」。負の日数で plusDays が過去を指すのを避けるため下限を 0 にする
      this.renameCooldownDays = Math.max(0, config.getInt("nation.rename-cooldown-days", 7));
      this.warPrepMinutes = config.getInt("war.prep-minutes", 1);
      this.warCoreHealth = config.getInt("war.core-health", 10);
      this.warDeclareCost = config.getDouble("war.declare-cost", 5000.0);
      this.indepRequiredMoney = config.getDouble("independence.required-money", 500000.0);
      this.indepMinMinutes = config.getInt("independence.min-minutes-as-colony", 1);
      this.indepProtectionMinutes = config.getInt("independence.protection-minutes-after-win", 14);
      this.crimeWantedEscapeCount = Math.max(1, config.getInt("crime.wanted-escape-count", 3));
      this.crimeInitialBounty = config.getDouble("crime.initial-bounty", 10000.0);
      this.crimeIncreasePerEscape = config.getDouble("crime.increase-per-escape", 25000.0);
      this.crimeCriminalDurationSeconds = Math.max(1, config.getInt("crime.criminal-duration", 300));
      this.contributionRatio = config.getDouble("economy.contribution-ratio", 1.0);
      this.lootShare1st = config.getDouble("economy.loot-share-1st", 0.1);
      this.lootShare2nd = config.getDouble("economy.loot-share-2nd", 0.05);
      this.lootShare3rd = config.getDouble("economy.loot-share-3rd", 0.03);
      this.levelCosts.clear();
      this.levelSizes.clear();
      this.levelMaxChunks.clear();
      ConfigurationSection levelsSection = config.getConfigurationSection("levels");
      if (levelsSection != null) {
         for (String key : levelsSection.getKeys(false)) {
            try {
               int lv = Integer.parseInt(key);
               ConfigurationSection lvSec = levelsSection.getConfigurationSection(key);
               if (lvSec != null) {
                  this.levelCosts.put(lv, lvSec.getDouble("cost"));
                  this.levelSizes.put(lv, lvSec.getInt("size"));
                  if (lvSec.contains("max-chunks")) {
                     this.levelMaxChunks.put(lv, Math.max(1, lvSec.getInt("max-chunks")));
                  }
               } else {
                  this.levelCosts.put(lv, levelsSection.getDouble(key + ".cost"));
                  this.levelSizes.put(lv, levelsSection.getInt(key + ".size"));
                  if (levelsSection.contains(key + ".max-chunks")) {
                     this.levelMaxChunks.put(lv, Math.max(1, levelsSection.getInt(key + ".max-chunks")));
                  }
               }
            } catch (NumberFormatException var7) {
            }
         }
      }

      this.maxLevel = 10;
      this.adminEnabled = config.getBoolean("admin.enabled", true);
      this.nexusLevelupEnabled = config.getBoolean("features.nexus-levelup", false);
      this.visitorNexusEnabled = config.getBoolean("features.visitor-nexus", false);
      this.nationRolesEnabled = config.getBoolean("features.nation-roles", false);
      this.warLoggingEnabled = config.getBoolean("features.war-logging", true);
      this.warJustificationEnabled = config.getBoolean("features.war-justification", false);
      this.warRulesGuiEnabled = config.getBoolean("features.war-rules-gui", false);
      this.warOccupationEnabled = config.getBoolean("features.war-occupation", false);
      this.warProtectionBreakEnabled = config.getBoolean("features.war-protection-break", false);
      this.warAutoRollbackEnabled = config.getBoolean("features.war-auto-rollback", false);
      this.warPvpOverrideEnabled = config.getBoolean("features.war-pvp-override", false);
      this.warProtectTerritory = config.getBoolean("war.pvp.protect-territory", true);
      this.warCombatMinutes = Math.max(1, config.getInt("war.combat-minutes", 30));
      this.warCoreMaxHits = Math.max(1, config.getInt("war.core-max-hits", 150));
      this.warCoreRegenIdleSeconds = Math.max(1, config.getInt("war.core-regen-idle-seconds", 15));
      this.warCoreHitThrottleMillis = Math.max(0, config.getInt("war.core-hit-throttle-millis", 500));
      this.warProposalExpireHours = Math.max(1, config.getInt("war.proposal-expire-hours", 24));
      this.warDefeatImmuneDays = Math.max(0, config.getInt("war.defeat-immune-days", 7));
      this.warRematchCooldownDays = Math.max(0, config.getInt("war.rematch-cooldown-days", 14));
      this.warScheduleMinHours = Math.max(0, config.getInt("war.schedule-min-hours", 6));
      this.warScheduleMaxHours = Math.max(1, config.getInt("war.schedule-max-hours", 48));
      this.warScheduleWindowStartHour = Math.min(23, Math.max(0, config.getInt("war.schedule-window-start-hour", 19)));
      this.warScheduleWindowEndHour = Math.min(23, Math.max(0, config.getInt("war.schedule-window-end-hour", 23)));
      this.warScheduleZone = this.readZone(config.getString("war.schedule-timezone", "Asia/Tokyo"));
      // 宣戦GUIの数値ルールの範囲（1.6）。キー省略時の既定はここに書いた4値
      this.warLimitFlagCaptureSeconds = readLimit(config, "war.limits.flag-capture-seconds", 300, 60, 600, 60);
      this.warLimitCombatMinutes = readLimit(config, "war.limits.combat-minutes", 30, 10, 60, 5);
      this.warLimitFlagMaxActive = readLimit(config, "war.limits.flag-max-active", 2, 1, 4, 1);
      this.warLimitFlagCooldownSeconds = readLimit(config, "war.limits.flag-cooldown-seconds", 60, 10, 300, 30);
      this.warLimitOccupationRatioPercent = readLimit(config, "war.limits.occupation-ratio-percent", 25, 25, 100, 25);
      this.warLimitOccupationConstant = readLimit(config, "war.limits.occupation-constant", 5, 1, 20, 1);
      this.warKeepInventoryDefault = config.getBoolean("war.limits.keep-inventory-default", false);
   }

   /**
    * {@code war.limits.<項目>} の default / min / max / step を読む。
    * 手書きで壊れた値（min &gt; max、範囲外の default、0 以下の step）は
    * 起動不能にせず、矛盾しない形へ寄せて読む。
    */
   private static ConfigManager.RuleLimit readLimit(FileConfiguration config, String key, int def, int min, int max, int step) {
      int loadedMin = Math.max(0, config.getInt(key + ".min", min));
      int loadedMax = Math.max(loadedMin, config.getInt(key + ".max", max));
      int loadedDef = Math.max(loadedMin, Math.min(loadedMax, config.getInt(key + ".default", def)));
      int loadedStep = Math.max(1, config.getInt(key + ".step", step));
      return new ConfigManager.RuleLimit(loadedDef, loadedMin, loadedMax, loadedStep);
   }

   /**
    * 宣戦GUIの数値ルール1項目の範囲。config の {@code war.limits.*} の4値（1.6）。
    *
    * <p>プレイヤーが選ぶのは [min, max] の間だけで、GUI のクリック1回で step ずつ動く。
    * GUI 以外の経路から範囲外の値が来ても、{@link #clamp} で丸める（エラーにしない）。
    */
   public static final class RuleLimit {
      /** 既定値。GUI を開いたときの初期値で、事由による一方的宣戦ではこの値に固定される。 */
      public final int def;
      public final int min;
      public final int max;
      /** クリック1回あたりの増減幅。 */
      public final int step;

      RuleLimit(int def, int min, int max, int step) {
         this.def = def;
         this.min = min;
         this.max = max;
         this.step = step;
      }

      /** 値を [min, max] へ丸める。 */
      public int clamp(int value) {
         return Math.max(this.min, Math.min(this.max, value));
      }
   }

   /**
    * admin-overrides.yml の内容を、メモリ上の config に重ねる。
    *
    * <p>ホワイトリスト（{@link #OVERRIDABLE_KEYS}）にあるキーだけを対象にする。
    * ファイルが無ければ何もしない。手書きで壊れた値が混ざっていても、
    * 型が合わないものは無視して警告を出すだけに留める（起動不能にはしない）。
    */
   private void applyOverrides(FileConfiguration config) {
      File file = new File(this.plugin.getDataFolder(), OVERRIDES_FILE);
      if (!file.isFile()) {
         return;
      }

      YamlConfiguration overrides = YamlConfiguration.loadConfiguration(file);

      for (Map.Entry<String, Class<?>> entry : OVERRIDABLE_KEYS.entrySet()) {
         String key = entry.getKey();
         if (!overrides.contains(key, true)) {
            continue;
         }

         Object value = overrides.get(key);
         Class<?> type = entry.getValue();
         if (type == Boolean.class && value instanceof Boolean
            || type == Integer.class && value instanceof Number
            || type == Double.class && value instanceof Number) {
            config.set(key, value);
         } else {
            this.plugin.getLogger().warning(OVERRIDES_FILE + " の " + key + " は " + type.getSimpleName() + " ではないため無視しました: " + value);
         }
      }
   }

   /**
    * 設定の上書き値を admin-overrides.yml に書いて保存し、{@link #load()} を呼び直す。
    *
    * <p><b>config.yml には書かない。</b>config.yml は levels: のインラインフロー記法・
    * 運用コメント・DB接続情報を含み、保存すると壊れるため（2026-08-07 設計書参照）。
    * この上書きは実行したサーバーにしか効かない。
    *
    * @param key      ホワイトリストにあるキー（{@link #listKeys()} 参照）
    * @param rawValue コマンド引数そのままの文字列
    * @return 失敗理由。成功なら null
    */
   public String setOverride(String key, String rawValue) {
      Class<?> type = key == null ? null : OVERRIDABLE_KEYS.get(key);
      if (type == null || rawValue == null) {
         return "このキーは変更できません: " + key + "（/n admin config list で一覧を確認）";
      }

      Object value;
      if (type == Boolean.class) {
         if (rawValue.equalsIgnoreCase("true")) {
            value = Boolean.TRUE;
         } else if (rawValue.equalsIgnoreCase("false")) {
            value = Boolean.FALSE;
         } else {
            return key + " は true か false で指定してください: " + rawValue;
         }
      } else if (type == Integer.class) {
         try {
            value = Integer.parseInt(rawValue);
         } catch (NumberFormatException e) {
            return key + " は整数で指定してください: " + rawValue;
         }
      } else {
         try {
            double parsed = Double.parseDouble(rawValue);
            if (Double.isNaN(parsed) || Double.isInfinite(parsed)) {
               return key + " は数値で指定してください: " + rawValue;
            }

            value = parsed;
         } catch (NumberFormatException e) {
            return key + " は数値で指定してください: " + rawValue;
         }
      }

      File file = new File(this.plugin.getDataFolder(), OVERRIDES_FILE);
      YamlConfiguration overrides = YamlConfiguration.loadConfiguration(file);
      overrides.set(key, value);

      try {
         overrides.save(file);
      } catch (IOException e) {
         return OVERRIDES_FILE + " の保存に失敗しました: " + e.getMessage();
      }

      this.load();
      return null;
   }

   /**
    * overrides 適用後の実効値を文字列で返す。
    *
    * @return 実効値。ホワイトリストに無いキーなら null
    */
   public String getEffective(String key) {
      if (!OVERRIDABLE_KEYS.containsKey(key)) {
         return null;
      }

      // load() が overrides を重ねた後のメモリ上の config をそのまま読む
      return String.valueOf(this.plugin.getConfig().get(key));
   }

   /** {@code /n admin config set} で変更できるキーの一覧（タブ補完用）。並びは固定。 */
   public List<String> listKeys() {
      return new ArrayList<>(OVERRIDABLE_KEYS.keySet());
   }

   public double getLevelUpCost(int lv) {
      if (this.levelCosts.containsKey(lv)) {
         return this.levelCosts.get(lv);
      } else {
         return switch (lv) {
            case 1 -> 0.0;
            case 2 -> 50000.0;
            case 3 -> 100000.0;
            case 4 -> 250000.0;
            case 5 -> 500000.0;
            case 6 -> 750000.0;
            case 7 -> 1000000.0;
            case 8 -> 1250000.0;
            case 9 -> 1500000.0;
            case 10 -> 2000000.0;
            default -> 9.9999999E7;
         };
      }
   }

   /**
    * そのレベルで領有できるチャンク数の上限。
    *
    * <p>{@code levels.<lv>.max-chunks} が書かれていればその値。
    * 書かれていなければ、従来の「コア中心・半径 {@code size} の正方形」と同じ総数
    * （{@code (2×size+1)²}）にフォールバックする。Lv1 なら 9。
    */
   public int getLevelMaxChunks(int lv) {
      Integer explicit = this.levelMaxChunks.get(lv);
      if (explicit != null) {
         return explicit;
      }

      int side = 2 * this.getLevelSize(lv) + 1;
      return side * side;
   }

   public int getLevelSize(int lv) {
      if (this.levelSizes.containsKey(lv)) {
         return this.levelSizes.get(lv);
      } else {
         return switch (lv) {
            case 1 -> 1;
            case 2 -> 2;
            case 3 -> 3;
            case 4 -> 4;
            case 5 -> 5;
            case 6 -> 6;
            case 7 -> 7;
            case 8 -> 8;
            case 9 -> 9;
            case 10 -> 10;
            default -> 1;
         };
      }
   }
}

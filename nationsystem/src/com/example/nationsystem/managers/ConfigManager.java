package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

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
   /** true にすると、その国の国民が着火したTNTだけ領土内のブロックを壊せる。false なら国民でも壊せない。 */
   public boolean allowCitizenTnt;
   /** 何回逃げ切ったら指名手配になるか。 */
   public int crimeWantedEscapeCount;
   /** 逃走歴が1回以上ある者に付く基礎賞金。 */
   public double crimeInitialBounty;
   /** 逃走1回あたりの賞金加算額。 */
   public double crimeIncreasePerEscape;
   /** 盗賊状態が続く秒数。 */
   public int crimeCriminalDurationSeconds;
   private final Map<Integer, Double> levelCosts = new HashMap<>();
   private final Map<Integer, Integer> levelSizes = new HashMap<>();
   /** レベル -> 領有できるチャンク数の上限。config の {@code levels.<lv>.max-chunks}。 */
   private final Map<Integer, Integer> levelMaxChunks = new HashMap<>();

   public ConfigManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
   }

   public void load() {
      this.plugin.saveDefaultConfig();
      this.plugin.reloadConfig();
      FileConfiguration config = this.plugin.getConfig();
      this.nationCreateCost = config.getDouble("nation.setup-cost", 10000.0);
      this.nexusMoveCost = Math.max(0.0, config.getDouble("nation.nexus-move-cost", 50000.0));
      this.minDistanceChunks = config.getInt("nation.min-distance-chunks", 5);
      this.coreBlockType = Material.matchMaterial(config.getString("nation.core-block", "BEACON"));
      if (this.coreBlockType == null) {
         this.coreBlockType = Material.BEACON;
      }

      this.confidentialFileModelData = config.getInt("nation.confidential-file-model-data", 1002);
      this.allowCitizenTnt = config.getBoolean("protection.allow-citizen-tnt", true);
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

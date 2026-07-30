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
   private final Map<Integer, Double> levelCosts = new HashMap<>();
   private final Map<Integer, Integer> levelSizes = new HashMap<>();

   public ConfigManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.load();
   }

   public void load() {
      this.plugin.saveDefaultConfig();
      this.plugin.reloadConfig();
      FileConfiguration config = this.plugin.getConfig();
      this.nationCreateCost = config.getDouble("nation.setup-cost", 10000.0);
      this.minDistanceChunks = config.getInt("nation.min-distance-chunks", 5);
      this.coreBlockType = Material.matchMaterial(config.getString("nation.core-block", "BEACON"));
      if (this.coreBlockType == null) {
         this.coreBlockType = Material.BEACON;
      }

      this.confidentialFileModelData = config.getInt("nation.confidential-file-model-data", 1002);
      this.warPrepMinutes = config.getInt("war.prep-minutes", 1);
      this.warCoreHealth = config.getInt("war.core-health", 10);
      this.warDeclareCost = config.getDouble("war.declare-cost", 5000.0);
      this.indepRequiredMoney = config.getDouble("independence.required-money", 500000.0);
      this.indepMinMinutes = config.getInt("independence.min-minutes-as-colony", 1);
      this.indepProtectionMinutes = config.getInt("independence.protection-minutes-after-win", 14);
      this.contributionRatio = config.getDouble("economy.contribution-ratio", 1.0);
      this.lootShare1st = config.getDouble("economy.loot-share-1st", 0.1);
      this.lootShare2nd = config.getDouble("economy.loot-share-2nd", 0.05);
      this.lootShare3rd = config.getDouble("economy.loot-share-3rd", 0.03);
      this.levelCosts.clear();
      this.levelSizes.clear();
      ConfigurationSection levelsSection = config.getConfigurationSection("levels");
      if (levelsSection != null) {
         for (String key : levelsSection.getKeys(false)) {
            try {
               int lv = Integer.parseInt(key);
               ConfigurationSection lvSec = levelsSection.getConfigurationSection(key);
               if (lvSec != null) {
                  this.levelCosts.put(lv, lvSec.getDouble("cost"));
                  this.levelSizes.put(lv, lvSec.getInt("size"));
               } else {
                  this.levelCosts.put(lv, levelsSection.getDouble(key + ".cost"));
                  this.levelSizes.put(lv, levelsSection.getInt(key + ".size"));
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

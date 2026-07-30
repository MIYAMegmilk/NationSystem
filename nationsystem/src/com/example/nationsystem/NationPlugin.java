package com.example.nationsystem;

import com.example.nationsystem.api.EconomyHook;
import com.example.nationsystem.commands.AllianceCommand;
import com.example.nationsystem.commands.NationCommand;
import com.example.nationsystem.commands.TreatyCommand;
import com.example.nationsystem.database.DatabaseManager;
import com.example.nationsystem.listeners.ChatListener;
import com.example.nationsystem.listeners.CombatListener;
import com.example.nationsystem.listeners.CrimeListener;
import com.example.nationsystem.listeners.GUIListener;
import com.example.nationsystem.listeners.NPCListener;
import com.example.nationsystem.listeners.ProtectionListener;
import com.example.nationsystem.listeners.TerritoryListener;
import com.example.nationsystem.listeners.WarListener;
import com.example.nationsystem.managers.AllianceManager;
import com.example.nationsystem.managers.ConfigManager;
import com.example.nationsystem.managers.CrimeManager;
import com.example.nationsystem.managers.GUIManager;
import com.example.nationsystem.managers.LogManager;
import com.example.nationsystem.managers.NationManager;
import com.example.nationsystem.managers.TerritoryManager;
import com.example.nationsystem.managers.TreatyManager;
import com.example.nationsystem.managers.WarManager;
import org.bukkit.plugin.java.JavaPlugin;

public class NationPlugin extends JavaPlugin {
   private static NationPlugin instance;
   private DatabaseManager databaseManager;
   private ConfigManager configManager;
   private NationManager nationManager;
   private TerritoryManager territoryManager;
   private CrimeManager crimeManager;
   private AllianceManager allianceManager;
   private WarManager warManager;
   private TreatyManager treatyManager;
   private GUIManager guiManager;
   private LogManager logManager;

   @Override
   public void onEnable() {
      instance = this;
      if (!EconomyHook.setupEconomy()) {
         this.getLogger().severe("Vault not found! Disabling plugin.");
         this.getServer().getPluginManager().disablePlugin(this);
      } else {
         this.configManager = new ConfigManager(this);
         this.databaseManager = new DatabaseManager();
         this.databaseManager.setup(this.getDataFolder().getAbsolutePath());
         this.logManager = new LogManager(this);
         this.territoryManager = new TerritoryManager(this);
         this.nationManager = new NationManager(this);
         this.crimeManager = new CrimeManager(this);
         this.allianceManager = new AllianceManager(this);
         this.warManager = new WarManager(this);
         this.treatyManager = new TreatyManager(this);
         this.guiManager = new GUIManager(this);
         this.getCommand("nation").setExecutor(new NationCommand(this));
         this.getCommand("alliance").setExecutor(new AllianceCommand(this));
         this.getCommand("treaty").setExecutor(new TreatyCommand(this));
         this.getServer().getPluginManager().registerEvents(new TerritoryListener(this), this);
         this.getServer().getPluginManager().registerEvents(new ProtectionListener(this), this);
         this.getServer().getPluginManager().registerEvents(new CrimeListener(this), this);
         this.getServer().getPluginManager().registerEvents(new CombatListener(this), this);
         this.getServer().getPluginManager().registerEvents(new WarListener(this), this);
         this.getServer().getPluginManager().registerEvents(new GUIListener(this), this);
         this.getServer().getPluginManager().registerEvents(new NPCListener(this), this);
         this.getServer().getPluginManager().registerEvents(new ChatListener(this), this);
         this.getLogger().info("NationSystem enabled successfully with Dynamic Level Cap and Core Protection.");
      }
   }

   @Override
   public void onDisable() {
      if (this.warManager != null) {
         this.warManager.cleanupAllCores();
      }

      if (this.databaseManager != null) {
         this.databaseManager.close();
      }
   }

   public static NationPlugin getInstance() {
      return instance;
   }

   public DatabaseManager getDatabaseManager() {
      return this.databaseManager;
   }

   public ConfigManager getConfigManager() {
      return this.configManager;
   }

   public NationManager getNationManager() {
      return this.nationManager;
   }

   public TerritoryManager getTerritoryManager() {
      return this.territoryManager;
   }

   public CrimeManager getCrimeManager() {
      return this.crimeManager;
   }

   public AllianceManager getAllianceManager() {
      return this.allianceManager;
   }

   public WarManager getWarManager() {
      return this.warManager;
   }

   public TreatyManager getTreatyManager() {
      return this.treatyManager;
   }

   public GUIManager getGuiManager() {
      return this.guiManager;
   }

   public LogManager getLogManager() {
      return this.logManager;
   }
}

package com.example.nationsystem;

import com.example.nationsystem.api.EconomyHook;
import com.example.nationsystem.commands.AllianceCommand;
import com.example.nationsystem.commands.NationCommand;
import com.example.nationsystem.commands.TreatyCommand;
import com.example.nationsystem.database.DatabaseManager;
import com.example.nationsystem.listeners.ChatListener;
import com.example.nationsystem.listeners.CombatListener;
import com.example.nationsystem.listeners.CoreBlockListener;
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
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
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
         if (!this.databaseManager.setup(this.getDataFolder().getAbsolutePath(), this.getLogger(), this.getConfig())) {
            // 保存先に繋がらないまま起動すると、遊べてしまうのに何も保存されない。
            // 建国も領土も消えるので、起動を止めて気づかせる。
            this.getLogger().severe("データベースに接続できませんでした。config.yml の database を確認してください。プラグインを停止します。");
            this.getServer().getPluginManager().disablePlugin(this);
            return;
         }

         this.logManager = new LogManager(this);
         this.territoryManager = new TerritoryManager(this);
         this.nationManager = new NationManager(this);
         this.crimeManager = new CrimeManager(this);
         this.allianceManager = new AllianceManager(this);
         this.warManager = new WarManager(this);
         this.treatyManager = new TreatyManager(this);
         this.guiManager = new GUIManager(this);
         // 3つとも TabExecutor を実装しているのに setTabCompleter を呼んでおらず、
         // タブ補完が一度も効いていなかった。setExecutor は補完側を登録しない。
         this.registerCommand("nation", new NationCommand(this));
         this.registerCommand("alliance", new AllianceCommand(this));
         this.registerCommand("treaty", new TreatyCommand(this));
         this.getServer().getPluginManager().registerEvents(new TerritoryListener(this), this);
         this.getServer().getPluginManager().registerEvents(new ProtectionListener(this), this);
         this.getServer().getPluginManager().registerEvents(new CrimeListener(this), this);
         this.getServer().getPluginManager().registerEvents(new CombatListener(this), this);
         this.getServer().getPluginManager().registerEvents(new WarListener(this), this);
         this.getServer().getPluginManager().registerEvents(new GUIListener(this), this);
         this.getServer().getPluginManager().registerEvents(new NPCListener(this), this);
         this.getServer().getPluginManager().registerEvents(new ChatListener(this), this);
         this.getServer().getPluginManager().registerEvents(new CoreBlockListener(this), this);
         // 起動時点で読み込み済みのチャンクぶんを補う。以降は CoreBlockListener の ChunkLoadEvent が拾う。
         this.nationManager.placeMissingCoreBlocks();
         this.getLogger().info("NationSystem enabled successfully with Dynamic Level Cap and Core Protection.");
      }
   }

   /**
    * コマンドに実行部と補完部の両方を登録する。
    *
    * <p>{@code plugin.yml} に宣言が無いコマンドでは {@code getCommand} が null を返すので、
    * その場で NPE にせず何が足りないかを残す。
    */
   private void registerCommand(String name, TabExecutor handler) {
      PluginCommand command = this.getCommand(name);
      if (command == null) {
         this.getLogger().warning("コマンド /" + name + " が plugin.yml に宣言されていないため登録できませんでした。");
         return;
      }

      command.setExecutor(handler);
      command.setTabCompleter(handler);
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

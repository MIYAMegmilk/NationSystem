package com.example.nationsystem;

import com.example.nationsystem.api.EconomyHook;
import com.example.nationsystem.commands.AdminCommand;
import com.example.nationsystem.commands.AllianceCommand;
import com.example.nationsystem.commands.NationCommand;
import com.example.nationsystem.commands.TreatyCommand;
import com.example.nationsystem.database.DatabaseManager;
import com.example.nationsystem.listeners.ChatListener;
import com.example.nationsystem.listeners.CombatListener;
import com.example.nationsystem.listeners.ContainerProtectionListener;
import com.example.nationsystem.listeners.CoreBlockListener;
import com.example.nationsystem.listeners.CrimeListener;
import com.example.nationsystem.listeners.FlagListener;
import com.example.nationsystem.listeners.GUIListener;
import com.example.nationsystem.listeners.MobProtectionListener;
import com.example.nationsystem.listeners.NPCListener;
import com.example.nationsystem.listeners.ProtectionListener;
import com.example.nationsystem.listeners.PvpListener;
import com.example.nationsystem.listeners.TerritoryListener;
import com.example.nationsystem.listeners.WarListener;
import com.example.nationsystem.listeners.WarZoneListener;
import com.example.nationsystem.managers.AdminAudit;
import com.example.nationsystem.managers.AllianceManager;
import com.example.nationsystem.managers.CasusBelliManager;
import com.example.nationsystem.managers.ConfigManager;
import com.example.nationsystem.managers.CrimeManager;
import com.example.nationsystem.managers.GUIManager;
import com.example.nationsystem.managers.LogManager;
import com.example.nationsystem.managers.NationManager;
import com.example.nationsystem.managers.OccupationManager;
import com.example.nationsystem.managers.RoleManager;
import com.example.nationsystem.managers.TerritoryManager;
import com.example.nationsystem.managers.TreatyManager;
import com.example.nationsystem.managers.WarGuardManager;
import com.example.nationsystem.managers.WarManager;
import com.example.nationsystem.managers.WarRestoreManager;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabExecutor;
import org.bukkit.plugin.java.JavaPlugin;

public class NationPlugin extends JavaPlugin {
   private static NationPlugin instance;
   private DatabaseManager databaseManager;
   private ConfigManager configManager;
   private NationManager nationManager;
   private RoleManager roleManager;
   private TerritoryManager territoryManager;
   private CrimeManager crimeManager;
   private AllianceManager allianceManager;
   private WarManager warManager;
   private CasusBelliManager casusBelliManager;
   private WarGuardManager warGuardManager;
   private OccupationManager occupationManager;
   private WarRestoreManager warRestoreManager;
   private TreatyManager treatyManager;
   private GUIManager guiManager;
   private LogManager logManager;
   private AdminAudit adminAudit;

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
         this.roleManager = new RoleManager(this);
         this.crimeManager = new CrimeManager(this);
         this.allianceManager = new AllianceManager(this);
         this.warManager = new WarManager(this);
         // 戦争事由。ステートレスなので生成順は WarManager の後でよい
         this.casusBelliManager = new CasusBelliManager(this);
         // freeze 状態と参戦タグ。WarManager が isFrozen() を見に来るので先に作る
         this.warGuardManager = new WarGuardManager(this);
         // 旗・占領と戦後復元。どちらもコンストラクタで WarManager の終戦フックへ登録するので WarManager の後
         this.occupationManager = new OccupationManager(this);
         this.warRestoreManager = new WarRestoreManager(this);
         this.treatyManager = new TreatyManager(this);
         this.guiManager = new GUIManager(this);
         this.adminAudit = new AdminAudit(this);
         // 3つとも TabExecutor を実装しているのに setTabCompleter を呼んでおらず、
         // タブ補完が一度も効いていなかった。setExecutor は補完側を登録しない。
         // /n admin は独立コマンドではなく、NationCommand から AdminCommand へ委譲する。
         this.registerCommand("nation", new NationCommand(this, new AdminCommand(this)));
         this.registerCommand("alliance", new AllianceCommand(this));
         this.registerCommand("treaty", new TreatyCommand(this));
         this.getServer().getPluginManager().registerEvents(new TerritoryListener(this), this);
         this.getServer().getPluginManager().registerEvents(new ProtectionListener(this), this);
         this.getServer().getPluginManager().registerEvents(new ContainerProtectionListener(this), this);
         this.getServer().getPluginManager().registerEvents(new MobProtectionListener(this), this);
         this.getServer().getPluginManager().registerEvents(new CrimeListener(this), this);
         this.getServer().getPluginManager().registerEvents(new CombatListener(this), this);
         this.getServer().getPluginManager().registerEvents(new WarListener(this), this);
         this.getServer().getPluginManager().registerEvents(new GUIListener(this), this);
         this.getServer().getPluginManager().registerEvents(new NPCListener(this), this);
         this.getServer().getPluginManager().registerEvents(new ChatListener(this), this);
         this.getServer().getPluginManager().registerEvents(new CoreBlockListener(this), this);
         // 戦争 1.5 系のリスナー。旗（占領）・戦時ドロップ抑制・戦争 PvP・転送拒否
         this.getServer().getPluginManager().registerEvents(new FlagListener(this, this.occupationManager), this);
         this.getServer().getPluginManager().registerEvents(new WarZoneListener(this), this);
         this.getServer().getPluginManager().registerEvents(this.warGuardManager, this);
         this.getServer().getPluginManager().registerEvents(new PvpListener(this, this.warGuardManager), this);
         // 起動時点で読み込み済みのチャンクぶんを補う。以降は CoreBlockListener の ChunkLoadEvent が拾う。
         this.nationManager.placeMissingCoreBlocks();
         // /nation home の詠唱を見張る。国民数の監視（startCapCheckTask）と同じくここで回し始める。
         this.nationManager.startHomeWarmupTask();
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

      if (this.nationManager != null) {
         // 詠唱中のものは捨てる。永続化しないので、停止をまたいでテレポートが起きることはない。
         this.nationManager.homeWarmups.clear();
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

   public RoleManager getRoleManager() {
      return this.roleManager;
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

   public CasusBelliManager getCasusBelliManager() {
      return this.casusBelliManager;
   }

   public WarGuardManager getWarGuardManager() {
      return this.warGuardManager;
   }

   public OccupationManager getOccupationManager() {
      return this.occupationManager;
   }

   public WarRestoreManager getWarRestoreManager() {
      return this.warRestoreManager;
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

   public AdminAudit getAdminAudit() {
      return this.adminAudit;
   }
}

package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.gui.NationGuiHolder;
import com.example.nationsystem.models.Alliance;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.NationRole;
import com.example.nationsystem.models.RolePermission;
import com.example.nationsystem.models.War;
import com.example.nationsystem.models.WarProposal;
import com.example.nationsystem.models.WarRules;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;

public class GUIManager {
   private final NationPlugin plugin;
   public final String MAIN_MENU_TITLE = "国家管理メニュー";
   public final String WAR_MENU_TITLE = "宣戦布告対象を選択";
   public final String WAR_REQ_TITLE = "宣戦布告の受諾確認";
   public final String TREATY_SEL_TITLE = "講和条件の選択";
   public final String TREATY_DEC_TITLE = "提示された条約への回答";
   public final String OFFICE_MENU_TITLE = "役所窓口";
   public final String TREASURY_MENU_TITLE = "国家金庫マネージャー";
   public final String RANKING_MENU_TITLE = "国家勢力ランキング";
   public final String CONTRIB_RANK_TITLE = "国内寄付貢献ランキング";
   public final String LOG_MENU_TITLE = "国家史跡ログ";
   public final String ALLIANCE_MENU_TITLE = "連合管理メニュー";
   public final String ALLIANCE_JOIN_TITLE = "届いている招待から選択";
   public final String ALLIANCE_LIST_TITLE = "連合国一覧 (サーバー全体)";
   public final String ALLIANCE_MEMBER_TITLE = "連合加盟国一覧";
   public final String ALLIANCE_PENDING_TITLE = "招待送信中の国家一覧";
   public final String ALLIANCE_INVITE_TITLE = "連合に招待する国を選択";
   public final String CITIZEN_INVITE_TITLE = "国民を勧誘する";
   public final String CITIZEN_LIST_TITLE = "国民一覧";
   public final String INDEP_REQ_TITLE = "独立申請の可否判断";
   public final String COLONY_MANAGE_TITLE = "支配下の属領一覧";
   public final String COLONY_CONFIRM_TITLE = "属領解放の最終確認";
   public final String NATION_CONFIRM_TITLE = "ここで建国しますか？";
   public final String REINFORCE_REQ_TITLE = "援軍要請の送信対象国";
   public final String REINFORCE_INV_TITLE = "届いている援軍要請一覧";
   public final String REINFORCE_DEC_TITLE = "援軍要請の可否判断";
   public final String ADMIN_NATION_TITLE = "国家管理（管理者）";
   public final String ROLE_LIST_TITLE = "役職管理";
   public final String ROLE_EDIT_TITLE = "役職の編集";
   public final String ROLE_ASSIGN_TITLE = "役職の割当";
   public final String ROLE_DELETE_TITLE = "役職削除の確認";
   public final String WAR_RULES_TITLE = "宣戦ルールの設定";
   public final String WAR_PROPOSAL_TITLE = "宣戦提案の確認";

   /**
    * ロール管理画面のアイテムに載せる目印。
    *
    * <p>ロール画面は表示名や Material ではなく、この PDC の値で押された対象を決める。
    * ロール名は改名で変わり、Material は7種の権限トグルで使い回すので、
    * 既存画面のような「表示名・Material で分岐」がそのままでは成立しない。
    * {@link com.example.nationsystem.listeners.GUIListener} が読む側なので名前を変えないこと。
    */
   public final NamespacedKey roleIdKey;
   public final NamespacedKey memberUuidKey;
   public final NamespacedKey roleActionKey;
   public final NamespacedKey permNameKey;
   /**
    * 宣戦ルール設定画面のアイテムに載せる操作名。
    *
    * <p>この画面はトグルのたびに作り直すので、Material や表示名で分岐すると
    * ON/OFF で見た目を変えた瞬間に分岐が壊れる。ロール画面と同じく PDC の値で受ける。
    * {@link com.example.nationsystem.listeners.GUIListener} が読む側なので名前を変えないこと。
    */
   public final NamespacedKey warActionKey;
   /**
    * 宣戦ルールの編集途中の値。プレイヤーごとに1つ。
    *
    * <p>確定して {@link WarRules} になるまでの一時置き場で、DB には書かない。
    * 確定・取りやめで消し、対象国が変わったら作り直す。
    */
   private final Map<UUID, WarRulesDraft> warRulesDrafts = new HashMap<>();

   public GUIManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.roleIdKey = new NamespacedKey(plugin, "role_id");
      this.memberUuidKey = new NamespacedKey(plugin, "member_uuid");
      this.roleActionKey = new NamespacedKey(plugin, "role_action");
      this.permNameKey = new NamespacedKey(plugin, "perm_name");
      this.warActionKey = new NamespacedKey(plugin, "war_action");
   }

   /**
    * 宣戦ルールの下書き。フィールドは {@link WarRules} の同名項目に対応する。
    *
    * <p>{@link com.example.nationsystem.listeners.GUIListener} がクリックのたびに書き換え、
    * {@link #openWarDeclareRulesMenu} が表示に使う。record にしないのは編集途中の入れ物だから。
    */
   public static final class WarRulesDraft {
      /** 宣戦の相手国。下書きの寿命はこの国への宣戦1回分。 */
      public final int targetNationId;
      public WarRules.VictoryCondition victory = WarRules.VictoryCondition.CORE;
      public boolean protectionOff = false;
      public boolean lootingAllowed = false;
      /** 参戦人数の上限。0 は無制限。 */
      public int maxCombatants = 0;
      /** 開戦までの時間（時間）。null は即時開戦（相手の同意が要る）。 */
      public Integer startHours = 24;
      public boolean practiceMode = false;
      /**
       * 最後に画面を作った時点で、使える事由があったか。確定ボタンの表示に使う。
       * 表示と実際に呼ぶ経路がずれないよう、確定時には必ず引き直して突き合わせること。
       */
      public boolean casus = false;
      // ---- 数値ルール（1.6）。初期値は config（war.limits.* の default）から
      //      openWarDeclareRulesMenu が下書き作成時に入れる（この入れ物は config を知らない） ----
      /** 旗の占有時間（秒）。 */
      public int flagCaptureSeconds;
      /** 戦闘時間の上限（分）。 */
      public int combatMinutes;
      /** 旗の同時本数。 */
      public int flagMaxActive;
      /** 旗の再設置クールダウン（秒）。 */
      public int flagCooldownSeconds;
      /** 必要占有量のモード。シフトクリックで RATIO ⇔ CONSTANT を切り替える。 */
      public WarRules.OccupationRequirement.Mode occupationMode = WarRules.OccupationRequirement.Mode.RATIO;
      /** 必要占有量（割合モードの %）。モードを往復しても値が残るよう定数側と別に持つ。 */
      public int occupationRatioPercent;
      /** 必要占有量（定数モードのチャンク数）。 */
      public int occupationConstant;
      /**
       * KeepInventory。ON なら交戦者は戦争中の死亡で持ち物・経験値を落とさない。
       * 初期値は config（war.limits.keep-inventory-default）から入れる。
       */
      public boolean keepInventory;

      public WarRulesDraft(int targetNationId) {
         this.targetNationId = targetNationId;
      }

      /** いま選んでいるモード側の必要占有量。確定時に {@link WarRules.OccupationRequirement} へ固める。 */
      public int occupationValue() {
         return this.occupationMode == WarRules.OccupationRequirement.Mode.CONSTANT ? this.occupationConstant : this.occupationRatioPercent;
      }
   }

   /** プレイヤーの宣戦ルール下書き。無ければ null。 */
   public WarRulesDraft getWarRulesDraft(UUID player) {
      return this.warRulesDrafts.get(player);
   }

   /** 宣戦ルール下書きを破棄する。確定・取りやめの両方で呼ぶ。 */
   public void clearWarRulesDraft(UUID player) {
      this.warRulesDrafts.remove(player);
   }

   /**
    * NationSystem のGUIを1枚作る。
    * 必ずこれを通すこと。{@link NationGuiHolder} が付いていないインベントリは
    * {@link com.example.nationsystem.listeners.GUIListener} が本物として扱わない。
    */
   private Inventory createGui(int size, Component title) {
      NationGuiHolder holder = new NationGuiHolder();
      Inventory inv = Bukkit.createInventory(holder, size, title);
      holder.setInventory(inv);
      return inv;
   }

   /**
    * 画面種別と対象国IDを holder に載せて作る版。
    *
    * <p>管理者用画面は「開いた本人の所属国」と「操作対象の国」が別物なので、
    * 対象国IDをタイトル文字列に埋めるのではなく holder に持たせて
    * {@link com.example.nationsystem.listeners.GUIListener} に渡す。
    * 既存画面（{@link NationGuiHolder.Screen#GENERIC}）はこのオーバーロードを使わない。
    */
   private Inventory createGui(int size, Component title, NationGuiHolder.Screen screen, int targetNationId) {
      NationGuiHolder holder = new NationGuiHolder();
      holder.setScreen(screen);
      holder.setTargetNationId(targetNationId);
      Inventory inv = Bukkit.createInventory(holder, size, title);
      holder.setInventory(inv);
      return inv;
   }

   public ItemStack getConfidentialFile(String nationName) {
      ItemStack item = new ItemStack(Material.KNOWLEDGE_BOOK);
      ItemMeta m = item.getItemMeta();
      if (m != null) {
         m.displayName(
            ((TextComponent)Component.text(nationName + "の機密情報ファイル", NamedTextColor.RED).decorate(TextDecoration.BOLD))
               .decoration(TextDecoration.ITALIC, false)
         );
         m.lore(
            List.of(
               Component.text("右クリックで管理メニューを開く", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
               Component.text(" "),
               ((TextComponent)Component.text("【重要】再発行はできません。", NamedTextColor.RED).decorate(TextDecoration.BOLD)).decoration(TextDecoration.ITALIC, false),
               ((TextComponent)Component.text("紛失しないよう厳重に保管してください。", NamedTextColor.RED).decorate(TextDecoration.BOLD))
                  .decoration(TextDecoration.ITALIC, false)
            )
         );
         m.setCustomModelData(this.plugin.getConfigManager().confidentialFileModelData);
         item.setItemMeta(m);
      }

      return item;
   }

   public ItemStack getConfidentialFile() {
      return this.getConfidentialFile("国家");
   }

   /**
    * 建国用ビーコンを1個作る。<b>作るだけで、誰かに渡す判断はしていない。</b>
    *
    * <p>これは呼ぶたびに新品を作るファクトリなので、「返す」つもりで呼ぶと
    * その場で1個増える。所持しているかどうかは {@link #isFoundingBeacon} で見ること。
    */
   public ItemStack getFoundingBeacon() {
      ItemStack item = new ItemStack(Material.BEACON);
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.displayName(
            ((TextComponent)Component.text("国家建国用ビーコン", NamedTextColor.AQUA).decorate(TextDecoration.BOLD)).decoration(TextDecoration.ITALIC, false)
         );
         meta.lore(
            List.of(
               Component.text("地面に設置して建国を開始します。", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
               Component.text("設置した場所が国家のコアになります。", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
               Component.text("コアは右クリックで管理メニューを開けます。", NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false),
               Component.text("※設置すると消費されます。", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false)
            )
         );
         meta.setCustomModelData(1001);
         item.setItemMeta(meta);
      }

      return item;
   }

   /**
    * そのアイテムが建国用ビーコンかどうか。
    *
    * <p>判定を {@link #getFoundingBeacon} と同じ場所に置いてある。
    * 以前は CustomModelData の 1001 が生成側・設置側・消費側の3箇所に散っていて、
    * 「持っているか」を見ずに新品を渡す処理が紛れ込んでいた。
    */
   public boolean isFoundingBeacon(ItemStack item) {
      return item != null
         && item.getType() == Material.BEACON
         && item.hasItemMeta()
         && item.getItemMeta().hasCustomModelData()
         && item.getItemMeta().getCustomModelData() == 1001;
   }

   public void openMainMenu(Player player) {
      Inventory inv = this.createGui(36, MiniMessage.miniMessage().deserialize("<dark_gray><bold>国家管理メニュー</bold></dark_gray>"));
      Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
      // 代表かどうかは「getNationByLeader で取れたか」で判定する。
      // 下の fallback（国民として取得）で n が埋まった場合と区別しないと、
      // 一般国民にもレベルアップボタンが出てしまう（押しても upgradeNation が弾くが、出さないのが筋）。
      boolean isLeader = n != null;
      if (n == null) {
         int nid = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
         if (nid != -1) {
            n = this.plugin.getNationManager().getNation(nid);
         }
      }

      if (n != null) {
         int members = this.plugin.getNationManager().getMemberCount(n.getId());
         String status = n.getParentNationId() == -1 ? "<aqua>独立国家</aqua>" : "<gray>\ud83d\udd17 属領</gray>";
         inv.setItem(
            4,
            this.createItem(
               Material.ENCHANTED_BOOK,
               "<gold><bold>✦ " + n.getName() + " ✦</bold></gold>",
               List.of(
                  "<dark_gray>════════════════════════</dark_gray>",
                  "  <white>\ud83d\udcc8 レベル: <green>Lv." + n.getLevel() + "</green></white>",
                  "  <white>\ud83d\udc65 国民: <light_purple>" + members + " 名</light_purple></white>",
                  "  <white>\ud83d\udcb0 国庫: <gold>" + String.format("%,.0f", n.getBalance()) + "円</gold></white>",
                  "  <white>\ud83d\udcb8 借金: <red>" + String.format("%,.0f", n.getDebt()) + "円</red></white>",
                  "  <white>⚔ 勝利: <gold>" + n.getWarWins() + " 勝</gold></white>",
                  "  <white>\ud83d\udee1 状態: " + status + "</white>",
                  "<dark_gray>════════════════════════</dark_gray>"
               )
            )
         );
         // ネクサスからのレベルアップ。フラグで殺せるようにしてあり、false なら置かない（＝旧挙動）。
         // 属領はレベルアップさせない（独立国のみ）。GUIListener は Material で分岐するため、
         // この画面で未使用の EXPERIENCE_BOTTLE を使う。
         if (this.plugin.getConfigManager().nexusLevelupEnabled && isLeader && n.getParentNationId() == -1) {
            List<String> lvLore;
            if (n.getLevel() >= this.plugin.getConfigManager().maxLevel) {
               // 最大レベルでも BARRIER に差し替えない。Material を変えると GUIListener の分岐先が変わってしまうので、
               // 同じ瓶のまま lore だけで伝える（押しても upgradeNation 側が弾く）。
               lvLore = List.of(
                  "<gold>最大レベルです</gold>",
                  "<white>現在: <green>Lv." + n.getLevel() + "</green></white>"
               );
            } else {
               lvLore = List.of(
                  "<white>次レベル: <green>Lv." + (n.getLevel() + 1) + "</green></white>",
                  "<white>費用: <yellow>" + String.format("%,.0f", this.plugin.getConfigManager().getLevelUpCost(n.getLevel() + 1)) + "円</yellow></white>",
                  "<white>現在の国庫: <gold>" + String.format("%,.0f", n.getBalance()) + "円</gold></white>"
               );
            }

            inv.setItem(13, this.createItem(Material.EXPERIENCE_BOTTLE, "<green><bold>⬆ 国家レベルアップ</bold></green>", lvLore));
         }

         Integer attId = this.plugin.getWarManager().getPendingAttackerId(n.getId());
         if (attId != null) {
            inv.setItem(
               17,
               this.createItem(
                  Material.WRITABLE_BOOK,
                  "<red><bold>⚔ 戦争申請の確認</bold></red>",
                  List.of("<yellow>" + this.plugin.getNationManager().getNation(attId).getName() + "</yellow> <white>から宣戦布告中</white>")
               )
            );
         }

         List<Nation> colonies = this.plugin.getNationManager().getColonies(n.getId());
         if (!colonies.isEmpty()) {
            inv.setItem(26, this.createItem(Material.IRON_BARS, "<red><bold>⛓ 属領解放</bold></red>", List.of("<gray>支配している国を解放します</gray>")));
         }

         War myWar = this.plugin.getWarManager().getWarAsMember(n.getId());
         if (myWar != null && myWar.getStatus() != War.WarStatus.ENDED) {
            inv.setItem(10, this.createItem(Material.GOLDEN_HELMET, "<gold><bold>⚔ 援軍を要請する</bold></gold>", List.of("<gray>連合国のメンバーに援軍を要請します</gray>")));
         }

         Set<Integer> reqs = this.plugin.getWarManager().getPendingReinforcementRequests().get(n.getId());
         if (reqs != null && !reqs.isEmpty()) {
            inv.setItem(
               11, this.createItem(Material.WRITABLE_BOOK, "<light_purple><bold>✉ 届いている援軍要請</bold></light_purple>", List.of("<gray>連合国からの援軍要請を確認します</gray>"))
            );
         }
      }

      inv.setItem(19, this.createItem(Material.PAPER, "<aqua><bold>\ud83d\udcdc 国家リスト</bold></aqua>", List.of("<gray>チャットに一覧を表示</gray>")));
      inv.setItem(20, this.createItem(Material.EMERALD, "<green><bold>\ud83c\udfc6 ランキング</bold></green>", List.of("<gray>勢力ランキング</gray>")));
      inv.setItem(21, this.createItem(Material.SHIELD, "<green><bold>\ud83e\udd1d 連合管理</bold></green>", List.of("<gray>連合の作成・加入・招待</gray>")));
      inv.setItem(22, this.createItem(Material.PLAYER_HEAD, "<blue><bold>\ud83d\udc65 国民勧誘</bold></blue>", List.of("<gray>他者を招待する</gray>")));
      inv.setItem(23, this.createItem(Material.GOLD_BLOCK, "<gold><bold>\ud83d\udcb0 国庫・借金</bold></gold>", List.of("<gray>寄付・返済・貢献度</gray>")));
      inv.setItem(24, this.createItem(Material.IRON_SWORD, "<red><bold>⚔ 戦争メニュー</bold></red>", List.of("<gray>宣戦布告を行う</gray>")));
      if (n != null && n.getParentNationId() != -1) {
         boolean can = this.plugin.getNationManager().canRequestIndependence(n);
         inv.setItem(
            25,
            can
               ? this.createItem(Material.NETHER_STAR, "<aqua><bold>\ud83d\udea9 独立宣言</bold></aqua>", List.of(""))
               : this.createItem(Material.STRUCTURE_VOID, "<gray>\ud83d\udd12 独立申請</gray>", List.of(""))
         );
      } else {
         boolean canT = n != null && this.plugin.getTreatyManager().hasPendingWin(n.getId());
         inv.setItem(
            25,
            canT
               ? this.createItem(Material.GOLDEN_HORSE_ARMOR, "<gold><bold>\ud83c\udfc6 講和会議</bold></gold>", List.of(""))
               : this.createItem(Material.LIGHTNING_ROD, "<gray>\ud83d\udd12 講和会議</gray>", List.of(""))
         );
      }

      inv.setItem(28, this.createItem(Material.BOOK, "<aqua><bold>\ud83d\udc65 国民一覧</bold></aqua>", List.of("")));
      // 役職管理への導線。国に属していて、かつロール機能が有効な鯖でだけ置く
      // （フラグOFFならロールは全く効かないので、押せる入口も作らない）。
      // GUIListener は Material で分岐するため、この画面で未使用の NAME_TAG を使う。
      // 国主以外にも出すが、開いた先で編集系のボタンは置かれない（閲覧のみ）。
      if (n != null && this.plugin.getRoleManager().isEnabled()) {
         List<String> roleLore = isLeader
            ? List.of("<gray>役職の作成・権限設定・国民への割当</gray>")
            : List.of("<gray>国の役職と権限を確認します</gray>", "<yellow>閲覧のみ（変更は国主のみ）</yellow>");
         inv.setItem(29, this.createItem(Material.NAME_TAG, "<light_purple><bold>\ud83c\udff7 役職管理</bold></light_purple>", roleLore));
      }

      inv.setItem(31, this.createItem(Material.BOOKSHELF, "<blue><bold>\ud83d\udcda 国家ログ</bold></blue>", List.of("")));
      inv.setItem(32, this.createItem(Material.GLOBE_BANNER_PATTERN, "<green><bold>\ud83c\udf0d 連合国一覧</bold></green>", List.of("")));
      inv.setItem(35, this.createItem(Material.TNT, "<red><bold>\ud83d\udca3 国家解散</bold></red>", List.of("<red>※取り消し不可</red>")));
      player.openInventory(inv);
   }

   /**
    * 管理者用の国家操作メニュー。非国民（op / nation.admin.nexus）がネクサスから開く画面。
    *
    * <p>代表専用の既存ボタン（解散・独立・講和・属領解放）は<b>最初から置かない</b>。
    * それらの処理は「押した本人の国」を getNationByLeader で引く前提なので、
    * 非国民が押すと全部無反応になる。置かなければその問題は構造的に起きない。
    *
    * <p>金額入力はチャット待ち（awaiting 系 Map + ChatListener）を使わず、コマンドへ誘導するだけにする。
    * ChatListener は冒頭で pendingDisband を無条件に消す作りで、追加の待ち受けを安全に足せない。
    */
   public void openAdminNationMenu(Player admin, int nationId) {
      // 開く直前に DB から読み直す。他鯖で金額やレベルが変わっていても、この画面は最新値を見せる。
      Nation n = this.plugin.getNationManager().reloadNation(nationId);
      if (n == null) {
         admin.sendMessage(MiniMessage.miniMessage().deserialize("<red>対象の国家が見つかりません（ID: " + nationId + "）。既に解散した可能性があります。</red>"));
         return;
      }

      Inventory inv = this.createGui(
         27,
         MiniMessage.miniMessage().deserialize("<dark_red><bold>" + this.ADMIN_NATION_TITLE + "</bold></dark_red>"),
         NationGuiHolder.Screen.ADMIN_NATION,
         nationId
      );
      int members = this.plugin.getNationManager().getMemberCount(nationId);
      int chunks = this.plugin.getTerritoryManager().getChunkCount(nationId);
      String parent;
      if (n.getParentNationId() == -1) {
         parent = "<aqua>独立国家</aqua>";
      } else {
         Nation parentNation = this.plugin.getNationManager().getNation(n.getParentNationId());
         parent = "<gray>" + (parentNation != null ? parentNation.getName() : "不明 (ID: " + n.getParentNationId() + ")") + " の属領</gray>";
      }

      String leaderName = Bukkit.getOfflinePlayer(n.getLeaderUUID()).getName();
      inv.setItem(
         4,
         this.createItem(
            Material.ENCHANTED_BOOK,
            "<gold><bold>✦ " + n.getName() + " ✦</bold></gold>",
            List.of(
               "<dark_gray>════════════════════════</dark_gray>",
               "  <white>\ud83d\udcc8 レベル: <green>Lv." + n.getLevel() + "</green></white>",
               "  <white>\ud83d\udcb0 国庫: <gold>" + String.format("%,.0f", n.getBalance()) + "円</gold></white>",
               "  <white>\ud83d\udcb8 借金: <red>" + String.format("%,.0f", n.getDebt()) + "円</red></white>",
               "  <white>\ud83d\udc65 国民: <light_purple>" + members + " 名</light_purple></white>",
               "  <white>\ud83d\uddfa 領土: <yellow>" + chunks + " チャンク</yellow></white>",
               "  <white>\ud83d\udee1 親国: " + parent + "</white>",
               "  <white>\ud83d\udc51 代表: <yellow>" + (leaderName != null ? leaderName : "不明") + "</yellow></white>",
               "<dark_gray>════════════════════════</dark_gray>"
            )
         )
      );
      inv.setItem(
         10,
         this.createItem(
            Material.GOLD_INGOT,
            "<gold><bold>\ud83d\udcb0 国庫を操作</bold></gold>",
            List.of("<gray>/n admin treasury give|take|set <国名> <額></gray>", "<gray>クリックでコマンドを案内</gray>")
         )
      );
      inv.setItem(
         12,
         this.createItem(
            Material.EXPERIENCE_BOTTLE,
            "<green><bold>\ud83d\udcc8 レベル変更</bold></green>",
            List.of("<gray>/n admin setlevel <国名> <1-10></gray>", "<gray>クリックでコマンドを案内</gray>")
         )
      );
      inv.setItem(
         14,
         this.createItem(
            Material.PLAYER_HEAD,
            "<blue><bold>\ud83d\udc51 代表を変更</bold></blue>",
            List.of("<gray>/n admin setleader <国名> <プレイヤー></gray>", "<gray>クリックでコマンドを案内</gray>")
         )
      );
      inv.setItem(
         16,
         this.createItem(
            Material.TNT,
            "<red><bold>\ud83d\udca3 強制解散</bold></red>",
            List.of("<gray>/n admin disband <国名></gray>", "<red>実行前に mysqldump を取ること</red>")
         )
      );
      inv.setItem(22, this.createItem(Material.BARRIER, "<red><bold>閉じる</bold></red>", List.of("")));
      admin.openInventory(inv);
   }

   public void openTreasuryMenu(Player p) {
      int nid = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
      if (nid != -1) {
         Nation n = this.plugin.getNationManager().getNation(nid);
         Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<gold><bold>国家金庫マネージャー</bold></gold>"));
         inv.setItem(
            4,
            this.createItem(
               Material.GOLD_INGOT,
               "<gold><bold>財政状況</bold></gold>",
               List.of(
                  "<white>国庫: <green>" + String.format("%,.0f", n.getBalance()) + "円</green></white>",
                  "<white>借金: <red>" + String.format("%,.0f", n.getDebt()) + "円</red></white>"
               )
            )
         );
         inv.setItem(10, this.createItem(Material.CHEST_MINECART, "<green><bold>寄付する</bold></green>", List.of("<gray>クリックで金額入力</gray>")));
         inv.setItem(12, this.createItem(Material.GOLD_NUGGET, "<yellow><bold>国庫から引き出す</bold></yellow>", List.of("<gray>クリックで金額入力 (代表・引き出し権限を持つ役職)</gray>")));
         inv.setItem(14, this.createItem(Material.NETHER_STAR, "<light_purple><bold>国内寄付貢献ランキング</bold></light_purple>", List.of("<gray>クリックで貢献者を表示</gray>")));
         inv.setItem(16, this.createItem(Material.RAW_GOLD, "<red><bold>借金を返済</bold></red>", List.of("<gray>クリックで金額入力</gray>")));
         p.openInventory(inv);
      }
   }

   public void openContributionRanking(Player p) {
      int nid = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
      if (nid != -1) {
         Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<light_purple><bold>国内寄付貢献ランキング</bold></light_purple>"));
         List<NationManager.Contributor> list = this.plugin.getNationManager().getTopContributors(nid, 10);

         for (int i = 0; i < list.size(); i++) {
            OfflinePlayer op = Bukkit.getOfflinePlayer(list.get(i).uuid());
            inv.addItem(
               this.createHeadItem(
                  op,
                  "<yellow>" + (i + 1) + "位: <white>" + (op.getName() != null ? op.getName() : "不明") + "</white></yellow>",
                  List.of("<gray>貢献度: <green>" + String.format("%,.0f", list.get(i).score()) + "</green></gray>")
               )
            );
         }

         p.openInventory(inv);
      }
   }

   public void openAllianceMenu(Player p) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<green><bold>連合管理メニュー</bold></green>"));
      inv.setItem(10, this.createItem(Material.ANVIL, "<white><bold>連合結成</bold></white>", List.of("<gray>名前をチャットで入力</gray>")));
      inv.setItem(11, this.createItem(Material.WRITABLE_BOOK, "<green><bold>他国招待</bold></green>", List.of("")));
      inv.setItem(12, this.createItem(Material.BOOKSHELF, "<aqua><bold>加盟国一覧</bold></aqua>", List.of("")));
      inv.setItem(13, this.createItem(Material.SPYGLASS, "<yellow><bold>招待送信中の国</bold></yellow>", List.of("")));
      inv.setItem(14, this.createItem(Material.ENCHANTED_BOOK, "<light_purple><bold>届いた招待</bold></light_purple>", List.of("")));
      inv.setItem(16, this.createItem(Material.BARRIER, "<red><bold>連合脱退</bold></red>", List.of("")));
      p.openInventory(inv);
   }

   public void openWarMenu(Player p) {
      // 旧来はタイトル連鎖（GENERIC）で捌いて即 requestWar していたが、宣戦はルール設定を
      // 挟む形に変わったので holder の Screen で受ける。タイトル連鎖側の同名分岐には
      // もう到達しない（連鎖そのものには手を入れない）。
      Inventory inv = this.createGui(
         54, MiniMessage.miniMessage().deserialize("<red><bold>宣戦布告対象を選択</bold></red>"), NationGuiHolder.Screen.WAR_TARGET_SELECT, -1
      );
      Nation my = this.plugin.getNationManager().getNationByLeader(p.getUniqueId());

      for (Nation n : this.plugin.getNationManager().getAllNations()) {
         if (my == null || n.getId() != my.getId()) {
            inv.addItem(this.createItem(Material.RED_BANNER, "<yellow>" + n.getName() + "</yellow>", List.of("<gray>クリックで戦争ルールの設定に進みます</gray>")));
         }
      }

      p.openInventory(inv);
   }

   public void openRankingMenu(Player p) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<dark_gray><bold>国家勢力ランキング</bold></dark_gray>"));
      List<Nation> all = new ArrayList<>(this.plugin.getNationManager().getAllNations());
      all.sort(Comparator.comparingDouble(Nation::getBalance).reversed());
      inv.setItem(10, this.createRankingItem(Material.GOLD_INGOT, "<gold><bold>国庫ランキング</bold></gold>", all, "BALANCE"));
      all.sort(Comparator.comparingDouble(Nation::getDebt).reversed());
      inv.setItem(12, this.createRankingItem(Material.RAW_GOLD, "<red><bold>借金ランキング</bold></red>", all, "DEBT"));
      all.sort(Comparator.comparingInt(Nation::getWarWins).reversed());
      inv.setItem(14, this.createRankingItem(Material.DIAMOND_SWORD, "<red><bold>勝利数ランキング</bold></red>", all, "WINS"));
      all.sort(
         (n1, n2) -> Integer.compare(this.plugin.getNationManager().getMemberCount(n2.getId()), this.plugin.getNationManager().getMemberCount(n1.getId()))
      );
      inv.setItem(16, this.createRankingItem(Material.PLAYER_HEAD, "<green><bold>人数ランキング</bold></green>", all, "MEMBERS"));
      p.openInventory(inv);
   }

   public void openOfficeMenu(Player p) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<blue><bold>役所窓口</bold></blue>"));
      Nation n = this.plugin.getNationManager().getNationByLeader(p.getUniqueId());
      if (n != null) {
         inv.setItem(11, this.createItem(Material.BOOK, "<aqua>Lvステータス</aqua>", List.of("現在: Lv" + n.getLevel())));
         inv.setItem(
            15,
            this.createItem(
               Material.EXPERIENCE_BOTTLE, "<gold>レベルアップ</gold>", List.of("費用: " + this.plugin.getConfigManager().getLevelUpCost(n.getLevel() + 1) + "円")
            )
         );
      } else {
         inv.setItem(
            13,
            this.createItem(
               Material.BEACON,
               "<aqua><bold>建国用ビーコンを購入</bold></aqua>",
               List.of("価格: <yellow>" + this.plugin.getConfigManager().nationCreateCost + "円</yellow>")
            )
         );
      }

      p.openInventory(inv);
   }

   public void openCitizenInviteMenu(Player leader) {
      Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<blue><bold>国民を勧誘する</bold></blue>"));

      for (Player p : Bukkit.getOnlinePlayers()) {
         if (!p.getUniqueId().equals(leader.getUniqueId()) && this.plugin.getNationManager().getPlayerNationId(p.getUniqueId()) == -1) {
            inv.addItem(this.createHeadItem(p, "<yellow>" + p.getName() + "</yellow>", List.of("<gray>クリックで招待送信</gray>")));
         }
      }

      leader.openInventory(inv);
   }

   public void openColonyConfirmGUI(Player p, Nation colony) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<red><bold>属領解放の最終確認</bold></red>"));
      inv.setItem(4, this.createItem(Material.PAPER, "<white>対象国: <yellow>" + colony.getName() + "</yellow></white>", List.of("<gray>本当に解放しますか？</gray>")));
      inv.setItem(11, this.createItem(Material.LIME_WOOL, "<green><bold>解放する</bold></green>", List.of("")));
      inv.setItem(15, this.createItem(Material.RED_WOOL, "<red><bold>やめる</bold></red>", List.of("")));
      p.openInventory(inv);
   }

   public void openReinforceRequestMenu(Player player) {
      Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
      if (n != null) {
         Integer aid = this.plugin.getAllianceManager().getNationAllianceId(n.getId());
         if (aid != null) {
            Alliance alliance = this.plugin.getAllianceManager().getAlliance(aid);
            Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<gold><bold>援軍要請の送信対象国</bold></gold>"));

            for (int mid : alliance.getMemberNationIds()) {
               if (mid != n.getId()) {
                  Nation member = this.plugin.getNationManager().getNation(mid);
                  if (member != null) {
                     inv.addItem(this.createItem(Material.SHIELD, "<yellow>" + member.getName() + "</yellow>", List.of("<gray>クリックでこの国に援軍要請を送信</gray>")));
                  }
               }
            }

            player.openInventory(inv);
         }
      }
   }

   public void openReinforceInvitesMenu(Player player) {
      Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
      if (n != null) {
         Set<Integer> reqs = this.plugin.getWarManager().getPendingReinforcementRequests().get(n.getId());
         Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<light_purple><bold>届いている援軍要請一覧</bold></light_purple>"));
         if (reqs != null) {
            for (int rid : reqs) {
               Nation requester = this.plugin.getNationManager().getNation(rid);
               if (requester != null) {
                  inv.addItem(this.createItem(Material.RED_BANNER, "<yellow>" + requester.getName() + "</yellow>", List.of("<gray>クリックで援軍要請への回答GUIを開く</gray>")));
               }
            }
         }

         player.openInventory(inv);
      }
   }

   public void openReinforceDecisionGUI(Player player, Nation requester) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<red><bold>援軍要請の可否判断</bold></red>"));
      inv.setItem(
         4,
         this.createItem(
            Material.PAPER,
            "<white>要請国: <yellow>" + requester.getName() + "</yellow></white>",
            List.of("<gray>援軍を派遣しますか？</gray>", "<red>※敗北した場合、宗主国（勝者）から敗戦国と同等の処分を受けます。</red>")
         )
      );
      inv.setItem(11, this.createItem(Material.LIME_WOOL, "<green><bold>承諾</bold></green>", List.of("")));
      inv.setItem(15, this.createItem(Material.RED_WOOL, "<red><bold>拒否</bold></red>", List.of("")));
      player.openInventory(inv);
   }

   public void openWarRequestGUI(Player d, Nation a) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<red>宣戦布告の受諾確認</red>"));
      inv.setItem(4, this.createItem(Material.PAPER, "<white>申請国: <yellow>" + a.getName() + "</yellow></white>", List.of("")));
      inv.setItem(11, this.createItem(Material.LIME_WOOL, "<green>受諾</green>", List.of("")));
      inv.setItem(15, this.createItem(Material.RED_WOOL, "<red>拒否</red>", List.of("")));
      d.openInventory(inv);
   }

   /**
    * 宣戦ルールの設定画面（{@link NationGuiHolder.Screen#WAR_DECLARE_RULES}）。
    * 宣戦対象を選んだあとに開き、トグルのたびに作り直す。
    *
    * <p>選べない項目（4チャンク以下の国への占領・事由戦での略奪と即時開戦）は
    * ガラス板に差し替えて PDC を載せない。押しても何も起きないので、
    * リスナー側に「選べないはずの操作」の分岐を持たなくて済む。
    *
    * <p>事由の有無は開くたびに引き直す。編集中に他鯖で付与・消費されても、
    * 確定ボタンの表示（一方的/提案）と実際に呼ぶ経路がずれないようにするため
    * （最終的な突き合わせは確定クリック時にもう一度行う）。
    */
   public void openWarDeclareRulesMenu(Player player, int targetNationId) {
      int myNationId = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (myNationId == -1) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>国家に所属していません。</red>"));
         return;
      }

      Nation target = this.plugin.getNationManager().getNation(targetNationId);
      if (target == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>対象の国家が見つかりません。既に解散した可能性があります。</red>"));
         return;
      }

      ConfigManager cfg = this.plugin.getConfigManager();
      WarRulesDraft draft = this.warRulesDrafts.get(player.getUniqueId());
      if (draft == null || draft.targetNationId != targetNationId) {
         draft = new WarRulesDraft(targetNationId);
         // 数値ルールの初期値は limits の default（1.6）
         draft.flagCaptureSeconds = cfg.warLimitFlagCaptureSeconds.def;
         draft.combatMinutes = cfg.warLimitCombatMinutes.def;
         draft.flagMaxActive = cfg.warLimitFlagMaxActive.def;
         draft.flagCooldownSeconds = cfg.warLimitFlagCooldownSeconds.def;
         draft.occupationRatioPercent = cfg.warLimitOccupationRatioPercent.def;
         draft.occupationConstant = cfg.warLimitOccupationConstant.def;
         draft.keepInventory = cfg.warKeepInventoryDefault;
         this.warRulesDrafts.put(player.getUniqueId(), draft);
      }

      draft.casus = this.plugin.getCasusBelliManager().hasUsable(myNationId, targetNationId);
      if (draft.casus) {
         // 略奪ありは承諾戦争のみ。即時開戦は相手の同意が前提なので、どちらも事由戦では選べない
         draft.lootingAllowed = false;
         if (draft.startHours == null) {
            draft.startHours = 24;
         }

         // 一方的宣戦では5つの数値ルールも変更不可。編集途中に事由が付与された場合も既定へ戻す
         draft.flagCaptureSeconds = cfg.warLimitFlagCaptureSeconds.def;
         draft.combatMinutes = cfg.warLimitCombatMinutes.def;
         draft.flagMaxActive = cfg.warLimitFlagMaxActive.def;
         draft.flagCooldownSeconds = cfg.warLimitFlagCooldownSeconds.def;
         draft.occupationMode = WarRules.OccupationRequirement.Mode.RATIO;
         draft.occupationRatioPercent = cfg.warLimitOccupationRatioPercent.def;
         draft.occupationConstant = cfg.warLimitOccupationConstant.def;
         draft.keepInventory = cfg.warKeepInventoryDefault;
      }

      // 4チャンク以下の国は占領を選べない。編集中に相手の領土が減った場合もここで戻す
      int targetChunks = this.plugin.getTerritoryManager().getChunkCount(targetNationId);
      boolean occupationAvailable = targetChunks > 4;
      if (!occupationAvailable && draft.victory == WarRules.VictoryCondition.OCCUPATION) {
         draft.victory = WarRules.VictoryCondition.CORE;
      }

      // 1.6 で数値ルール5項目が増えたので 36 → 45 に拡張。クリックの分岐は PDC（war_action）
      // なので、スロット番号が動いても GUIListener 側の挙動は変わらない
      Inventory inv = this.createGui(
         45,
         MiniMessage.miniMessage().deserialize("<red><bold>" + this.WAR_RULES_TITLE + "</bold></red>"),
         NationGuiHolder.Screen.WAR_DECLARE_RULES,
         targetNationId
      );
      inv.setItem(
         4,
         this.createItem(
            Material.PAPER,
            "<white>宣戦対象: <yellow>" + target.getName() + "</yellow></white>",
            List.of(
               "<gray>領土: <white>" + targetChunks + " チャンク</white></gray>",
               draft.casus
                  ? "<red>事由あり: 一方的に宣戦できます（相手は拒否できません）</red>"
                  : "<gray>事由なし: 相手代表の承諾が必要です</gray>",
               "<dark_gray>確定するまで相手には何も送られません</dark_gray>"
            )
         )
      );

      // 勝利条件（10・11）。選択中は光らせる
      boolean coreSelected = draft.victory == WarRules.VictoryCondition.CORE;
      ItemStack core = this.tagString(
         this.createItem(
            Material.BEACON,
            "<gold><bold>勝利条件: コア破壊</bold></gold>",
            List.of(
               "<gray>相手国のコアを破壊すれば勝利です。</gray>",
               coreSelected ? "<green>現在: 選択中</green>" : "<yellow>クリックで選択</yellow>"
            )
         ),
         this.warActionKey,
         "victory_core"
      );
      if (coreSelected) {
         this.glint(core);
      }

      inv.setItem(10, core);
      if (occupationAvailable) {
         ItemStack occ = this.tagString(
            this.createItem(
               Material.WHITE_BANNER,
               "<gold><bold>勝利条件: 領土占領</bold></gold>",
               List.of(
                  "<gray>相手のチャンクに旗を立てて守り切ると占領できます。</gray>",
                  "<gray>規定数を占領すれば勝利です。占領地は戦後あなたの国のものになります。</gray>",
                  coreSelected ? "<yellow>クリックで選択</yellow>" : "<green>現在: 選択中</green>"
               )
            ),
            this.warActionKey,
            "victory_occupation"
         );
         if (!coreSelected) {
            this.glint(occ);
         }

         inv.setItem(11, occ);
      } else {
         inv.setItem(
            11,
            this.createItem(
               Material.GRAY_STAINED_GLASS_PANE,
               "<gray><s>勝利条件: 領土占領</s></gray>",
               List.of("<red>相手の領土が4チャンク以下のため選べません</red>")
            )
         );
      }

      // 保護解除（13）。ロール画面のトグルと同じ LIME_DYE / GRAY_DYE の見せ方
      inv.setItem(
         13,
         this.tagString(
            this.createItem(
               draft.protectionOff ? Material.LIME_DYE : Material.GRAY_DYE,
               draft.protectionOff ? "<green><bold>✔ 保護解除</bold></green>" : "<gray>✖ 保護解除</gray>",
               List.of(
                  "<gray>戦争中、両国の領土でブロック保護を解除します。</gray>",
                  "<gray>壊された建築は戦後に自動で復元されます。</gray>",
                  draft.protectionOff ? "<green>現在: 解除する</green>" : "<dark_gray>現在: 解除しない</dark_gray>",
                  "<yellow>クリックで切り替え</yellow>"
               )
            ),
            this.warActionKey,
            "toggle_protection"
         )
      );

      // 略奪（14）。事由による一方的宣戦では OFF 固定で触れない
      if (draft.casus) {
         inv.setItem(
            14,
            this.createItem(
               Material.GRAY_STAINED_GLASS_PANE,
               "<gray><s>略奪（コンテナ）</s></gray>",
               List.of("<red>事由による一方的宣戦では選べません</red>", "<gray>略奪ありにできるのは承諾を得る戦争だけです。</gray>")
            )
         );
      } else {
         inv.setItem(
            14,
            this.tagString(
               this.createItem(
                  draft.lootingAllowed ? Material.LIME_DYE : Material.GRAY_DYE,
                  draft.lootingAllowed ? "<green><bold>✔ 略奪（コンテナ）</bold></green>" : "<gray>✖ 略奪（コンテナ）</gray>",
                  List.of(
                     "<gray>チェストなどのコンテナ保護も解除します。</gray>",
                     "<red>持ち出された中身は戦後も戻りません。</red>",
                     draft.lootingAllowed ? "<green>現在: あり</green>" : "<dark_gray>現在: なし</dark_gray>",
                     "<yellow>クリックで切り替え</yellow>"
                  )
               ),
               this.warActionKey,
               "toggle_looting"
            )
         );
      }

      // 演習モード（15）
      inv.setItem(
         15,
         this.tagString(
            this.createItem(
               draft.practiceMode ? Material.LIME_DYE : Material.GRAY_DYE,
               draft.practiceMode ? "<green><bold>✔ 演習モード</bold></green>" : "<gray>✖ 演習モード</gray>",
               List.of(
                  "<gray>費用なし・領土移転なし・すべて復元・戦績に残りません。</gray>",
                  draft.practiceMode ? "<green>現在: 演習</green>" : "<dark_gray>現在: 通常の戦争</dark_gray>",
                  "<yellow>クリックで切り替え</yellow>"
               )
            ),
            this.warActionKey,
            "toggle_practice"
         )
      );

      // 参戦人数の上限（16）。クリックで 無制限 → 8 → 5 → 3 → 無制限 と巡回
      inv.setItem(
         16,
         this.tagString(
            this.createItem(
               Material.PLAYER_HEAD,
               "<blue><bold>参戦人数の上限</bold></blue>",
               List.of(
                  "<gray>現在: <white>" + (draft.maxCombatants == 0 ? "無制限" : draft.maxCombatants + "人") + "</white></gray>",
                  "<yellow>クリックで切り替え（無制限 → 8 → 5 → 3）</yellow>"
               )
            ),
            this.warActionKey,
            "max_combatants"
         )
      );

      // KeepInventory（17）。事由による一方的宣戦では config 既定で固定して触れない
      if (draft.casus) {
         inv.setItem(
            17,
            this.createItem(
               Material.GRAY_STAINED_GLASS_PANE,
               "<gray><s>KeepInventory</s></gray>",
               List.of(
                  "<red>一方的宣戦では変更できません</red>",
                  "<gray>サーバー既定の <white>" + (cfg.warKeepInventoryDefault ? "ON" : "OFF") + "</white> で固定されます。</gray>"
               )
            )
         );
      } else {
         inv.setItem(
            17,
            this.tagString(
               this.createItem(
                  draft.keepInventory ? Material.TOTEM_OF_UNDYING : Material.GRAY_DYE,
                  draft.keepInventory ? "<green><bold>✔ KeepInventory</bold></green>" : "<gray>✖ KeepInventory</gray>",
                  List.of(
                     "<gray>ONにすると交戦者は戦争中の死亡で持ち物を落としません。</gray>",
                     draft.keepInventory ? "<green>現在: ON（落とさない）</green>" : "<dark_gray>現在: OFF（落とす）</dark_gray>",
                     "<yellow>クリックで切り替え</yellow>"
                  )
               ),
               this.warActionKey,
               "toggle_keepinv"
            )
         );
      }

      // 開戦日時（19〜23）。時刻の 19〜23時JST への丸めは開戦処理側が行う
      this.setStartTimeItem(inv, 19, draft, 6, "start_6");
      this.setStartTimeItem(inv, 20, draft, 12, "start_12");
      this.setStartTimeItem(inv, 21, draft, 24, "start_24");
      this.setStartTimeItem(inv, 22, draft, 48, "start_48");
      if (draft.casus) {
         inv.setItem(
            23,
            this.createItem(
               Material.GRAY_STAINED_GLASS_PANE,
               "<gray><s>即時開戦</s></gray>",
               List.of("<red>即時開戦には相手の同意が必要なため、</red>", "<red>事由による一方的宣戦では選べません</red>")
            )
         );
      } else {
         boolean nowSelected = draft.startHours == null;
         ItemStack now = this.tagString(
            this.createItem(
               Material.CLOCK,
               "<red><bold>即時開戦</bold></red>",
               List.of(
                  "<gray>相手代表が承諾するとすぐに開戦します。</gray>",
                  nowSelected ? "<green>現在: 選択中</green>" : "<yellow>クリックで選択</yellow>"
               )
            ),
            this.warActionKey,
            "start_now"
         );
         if (nowSelected) {
            this.glint(now);
         }

         inv.setItem(23, now);
      }

      // 数値ルール5項目（28〜32・1.6）。範囲（min/max/step）は OP が war.limits.* で管理する。
      // 事由による一方的宣戦では5項目とも既定値で固定。占領系の3項目（占有時間・
      // 再設置クールダウン・必要占有量）は勝利条件がコア破壊のときも使われないのでグレー
      boolean occupationRules = draft.victory == WarRules.VictoryCondition.OCCUPATION;
      this.setRuleNumberItem(
         inv, 28, draft, occupationRules, Material.RED_BANNER, "旗の占有時間",
         draft.flagCaptureSeconds, "秒", cfg.warLimitFlagCaptureSeconds, "rule_flag_capture",
         "<gray>旗を立て切るまでの秒数です。</gray>"
      );
      this.setRuleNumberItem(
         inv, 29, draft, true, Material.CLOCK, "戦闘時間の上限",
         draft.combatMinutes, "分", cfg.warLimitCombatMinutes, "rule_combat_minutes",
         "<gray>時間切れは防衛側の勝利です。</gray>"
      );
      this.setRuleNumberItem(
         inv, 30, draft, occupationRules, Material.ORANGE_BANNER, "旗の同時本数",
         draft.flagMaxActive, "本", cfg.warLimitFlagMaxActive, "rule_flag_max",
         "<gray>攻撃側が同時に立てられる旗の本数です。</gray>"
      );
      this.setRuleNumberItem(
         inv, 31, draft, occupationRules, Material.REPEATER, "旗の再設置クールダウン",
         draft.flagCooldownSeconds, "秒", cfg.warLimitFlagCooldownSeconds, "rule_flag_cooldown",
         "<gray>旗が折られたチャンクへ再設置できるまでの秒数です。</gray>"
      );
      this.setOccupationRequirementItem(inv, 32, draft, occupationRules, cfg);

      // 確定（40）。事由の有無でボタンの意味が変わる
      if (draft.casus) {
         inv.setItem(
            40,
            this.tagString(
               this.createItem(
                  Material.RED_WOOL,
                  "<red><bold>⚔ 一方的に宣戦する</bold></red>",
                  List.of("<gray>事由を1つ消費します。相手は開戦もルールも拒否できません。</gray>", "<red>※取り消し不可</red>")
               ),
               this.warActionKey,
               "confirm"
            )
         );
      } else {
         inv.setItem(
            40,
            this.tagString(
               this.createItem(
                  Material.LIME_WOOL,
                  "<green><bold>✉ 提案を送る</bold></green>",
                  List.of("<gray>このルールで相手代表に宣戦を提案します。</gray>", "<gray>相手が承諾すると成立します。</gray>")
               ),
               this.warActionKey,
               "confirm"
            )
         );
      }

      inv.setItem(44, this.tagString(this.createItem(Material.BARRIER, "<red><bold>やめる</bold></red>", List.of("")), this.warActionKey, "cancel"));
      player.openInventory(inv);
   }

   /**
    * 数値ルール1項目の枠（1.6）。左クリックで +step、右クリックで −step、min / max で止まる。
    *
    * <p>事由による一方的宣戦では既定値のままグレー（PDC なし＝押しても何も起きない）。
    * 占領のときだけ意味を持つ項目（{@code usable=false}）も同じくグレーにする。
    */
   private void setRuleNumberItem(
      Inventory inv, int slot, WarRulesDraft draft, boolean usable, Material material,
      String name, int value, String unit, ConfigManager.RuleLimit limit, String action, String description
   ) {
      if (draft.casus) {
         inv.setItem(
            slot,
            this.createItem(
               Material.GRAY_STAINED_GLASS_PANE,
               "<gray><s>" + name + "</s></gray>",
               List.of(
                  "<red>一方的宣戦では変更できません</red>",
                  "<gray>サーバー既定の <white>" + limit.def + unit + "</white> で固定されます。</gray>"
               )
            )
         );
         return;
      }

      if (!usable) {
         inv.setItem(
            slot,
            this.createItem(
               Material.GRAY_STAINED_GLASS_PANE,
               "<gray><s>" + name + "</s></gray>",
               List.of("<red>勝利条件がコア破壊のため使いません</red>", "<gray>領土占領を選ぶと設定できます。</gray>")
            )
         );
         return;
      }

      inv.setItem(
         slot,
         this.tagString(
            this.createItem(
               material,
               "<gold><bold>" + name + "</bold></gold>",
               List.of(
                  description,
                  "<gray>現在: <white>" + value + unit + "</white></gray>",
                  "<gray>範囲: <white>" + limit.min + "〜" + limit.max + unit + "</white>（1回 ±" + limit.step + unit + "）</gray>",
                  "<yellow>左クリックで増やす / 右クリックで減らす</yellow>"
               )
            ),
            this.warActionKey,
            action
         )
      );
   }

   /**
    * 必要占有量の枠（1.6）。シフトクリックで割合モード ⇔ 定数モードを切り替え、
    * 通常の左右クリックでいま選んでいるモードの値を step ずつ動かす。
    */
   private void setOccupationRequirementItem(Inventory inv, int slot, WarRulesDraft draft, boolean usable, ConfigManager cfg) {
      boolean ratio = draft.occupationMode == WarRules.OccupationRequirement.Mode.RATIO;
      if (draft.casus) {
         inv.setItem(
            slot,
            this.createItem(
               Material.GRAY_STAINED_GLASS_PANE,
               "<gray><s>必要占有量</s></gray>",
               List.of(
                  "<red>一方的宣戦では変更できません</red>",
                  "<gray>サーバー既定の <white>割合 " + cfg.warLimitOccupationRatioPercent.def + "%</white> で固定されます。</gray>"
               )
            )
         );
         return;
      }

      if (!usable) {
         inv.setItem(
            slot,
            this.createItem(
               Material.GRAY_STAINED_GLASS_PANE,
               "<gray><s>必要占有量</s></gray>",
               List.of("<red>勝利条件がコア破壊のため使いません</red>", "<gray>領土占領を選ぶと設定できます。</gray>")
            )
         );
         return;
      }

      ConfigManager.RuleLimit limit = ratio ? cfg.warLimitOccupationRatioPercent : cfg.warLimitOccupationConstant;
      String unit = ratio ? "%" : "チャンク";
      inv.setItem(
         slot,
         this.tagString(
            this.createItem(
               Material.TARGET,
               "<gold><bold>必要占有量</bold></gold>",
               List.of(
                  ratio
                     ? "<gray>防衛側の領土数 × この割合（切り上げ）が必要数になります。</gray>"
                     : "<gray>このチャンク数を占領すれば勝利です。</gray>",
                  "<gray>モード: <white>" + (ratio ? "割合（%）" : "定数（チャンク数）") + "</white></gray>",
                  "<gray>現在: <white>" + draft.occupationValue() + unit + "</white></gray>",
                  "<gray>範囲: <white>" + limit.min + "〜" + limit.max + unit + "</white>（1回 ±" + limit.step + unit + "）</gray>",
                  "<gray>※必要数は最終的にサーバーの下限〜上限へ丸められます。</gray>",
                  "<yellow>左クリックで増やす / 右クリックで減らす</yellow>",
                  "<yellow>シフトクリックでモード切替</yellow>"
               )
            ),
            this.warActionKey,
            "rule_occupation"
         )
      );
   }

   /** 開戦日時の選択肢1枠。選択中は光らせる。 */
   private void setStartTimeItem(Inventory inv, int slot, WarRulesDraft draft, int hours, String action) {
      boolean selected = draft.startHours != null && draft.startHours == hours;
      ItemStack item = this.tagString(
         this.createItem(
            Material.CLOCK,
            "<aqua><bold>開戦: " + hours + "時間後</bold></aqua>",
            List.of(
               "<gray>実際の開戦時刻は 19〜23時（JST）の枠に調整されます。</gray>",
               selected ? "<green>現在: 選択中</green>" : "<yellow>クリックで選択</yellow>"
            )
         ),
         this.warActionKey,
         action
      );
      if (selected) {
         this.glint(item);
      }

      inv.setItem(slot, item);
   }

   /**
    * 届いている宣戦提案の確認画面（{@link NationGuiHolder.Screen#WAR_PROPOSAL_REVIEW}）。
    * 防衛側の代表が /n accept か通知から開く。ルール全項目を読める形で並べる。
    *
    * <p>提案の中身はアイテムに埋めず、承諾・拒否のクリック時に WarManager 側が
    * 改めて現在の提案を引く。画面を開いてから提案が失効・差し替えになっても、
    * 古い表示のまま別の提案を承諾してしまうことはない（失敗して戻るだけ）。
    */
   public void openWarProposalReviewMenu(Player player) {
      Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
      if (n == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>宣戦提案への回答は国家代表のみ可能です。</red>"));
         return;
      }

      WarProposal proposal = this.plugin.getWarManager().getPendingProposal(n.getId());
      if (proposal == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>届いている宣戦提案はありません。</red>"));
         return;
      }

      Nation attacker = this.plugin.getNationManager().getNation(proposal.getAttackerNationId());
      String attackerName = attacker != null ? attacker.getName() : "不明 (ID: " + proposal.getAttackerNationId() + ")";
      WarRules rules = proposal.getRules();
      Inventory inv = this.createGui(
         36,
         MiniMessage.miniMessage().deserialize("<red><bold>" + this.WAR_PROPOSAL_TITLE + "</bold></red>"),
         NationGuiHolder.Screen.WAR_PROPOSAL_REVIEW,
         n.getId()
      );
      inv.setItem(
         4,
         this.createItem(
            Material.PAPER,
            "<white>申請国: <yellow>" + attackerName + "</yellow></white>",
            List.of(
               "<gray>以下のルールでの開戦を提案されています。</gray>",
               "<gray>回答期限: <white>" + String.valueOf(proposal.getExpiresAt()) + "</white></gray>"
            )
         )
      );

      boolean core = rules.victory() == WarRules.VictoryCondition.CORE;
      inv.setItem(
         10,
         this.createItem(
            core ? Material.BEACON : Material.WHITE_BANNER,
            "<gold><bold>勝利条件: " + (core ? "コア破壊" : "領土占領") + "</bold></gold>",
            core
               ? List.of("<gray>先に相手のコアを破壊した側が勝利します。</gray>")
               : List.of("<gray>旗による占領で決着します。</gray>", "<red>負けると占領されたチャンクは相手のものになります。</red>")
         )
      );
      inv.setItem(
         11,
         this.createItem(
            rules.protectionOff() ? Material.LIME_DYE : Material.GRAY_DYE,
            rules.protectionOff() ? "<green><bold>✔ 保護解除</bold></green>" : "<gray>✖ 保護解除</gray>",
            rules.protectionOff()
               ? List.of("<gray>戦争中はブロック保護が解除されます。</gray>", "<gray>壊された建築は戦後に自動で復元されます。</gray>")
               : List.of("<gray>戦争中もブロック保護は残ります。</gray>")
         )
      );
      inv.setItem(
         12,
         this.createItem(
            rules.lootingAllowed() ? Material.LIME_DYE : Material.GRAY_DYE,
            rules.lootingAllowed() ? "<green><bold>✔ 略奪（コンテナ）</bold></green>" : "<gray>✖ 略奪（コンテナ）</gray>",
            rules.lootingAllowed()
               ? List.of("<gray>コンテナ保護も解除されます。</gray>", "<red>持ち出された中身は戦後も戻りません。</red>")
               : List.of("<gray>チェストなどのコンテナ保護は残ります。</gray>")
         )
      );
      inv.setItem(
         13,
         this.createItem(
            Material.PLAYER_HEAD,
            "<blue><bold>参戦人数の上限</bold></blue>",
            List.of("<gray>" + (rules.maxCombatants() == 0 ? "無制限" : "各国 " + rules.maxCombatants() + "人まで") + "</gray>")
         )
      );
      inv.setItem(
         14,
         this.createItem(
            Material.CLOCK,
            "<aqua><bold>開戦日時</bold></aqua>",
            rules.scheduledStart() == null
               ? List.of("<red>即時開戦</red>", "<gray>承諾するとすぐに開戦します。</gray>")
               : List.of("<gray>" + rules.scheduledStart().replace('T', ' ') + "</gray>", "<gray>実際の時刻は 19〜23時（JST）の枠に調整されます。</gray>")
         )
      );
      inv.setItem(
         15,
         this.createItem(
            rules.practiceMode() ? Material.LIME_DYE : Material.GRAY_DYE,
            rules.practiceMode() ? "<green><bold>✔ 演習モード</bold></green>" : "<gray>✖ 演習モード</gray>",
            rules.practiceMode()
               ? List.of("<gray>費用なし・領土移転なし・すべて復元・戦績に残りません。</gray>")
               : List.of("<gray>通常の戦争です。</gray>")
         )
      );
      inv.setItem(
         16,
         this.createItem(
            rules.keepInventory() ? Material.TOTEM_OF_UNDYING : Material.GRAY_DYE,
            rules.keepInventory() ? "<green><bold>✔ KeepInventory</bold></green>" : "<gray>✖ KeepInventory</gray>",
            rules.keepInventory()
               ? List.of("<gray>交戦者は戦争中の死亡で持ち物・経験値を落としません。</gray>")
               : List.of("<gray>戦争中の死亡で持ち物を落とします（通常どおり）。</gray>")
         )
      );

      // 数値ルール5項目（19〜23・1.6）。防衛側が全条件を見てから承諾できるようにする。
      // 承諾・拒否ボタンのスロット（29 / 33）は GUIListener が番号で見ているので動かさない
      String occupationNote = core ? "<dark_gray>（この提案はコア破壊なので使われません）</dark_gray>" : "<gray>占領戦で使われる値です。</gray>";
      inv.setItem(
         19,
         this.createItem(
            Material.RED_BANNER,
            "<gold><bold>旗の占有時間</bold></gold>",
            List.of("<gray>現在: <white>" + rules.flagCaptureSeconds() + "秒</white></gray>", occupationNote)
         )
      );
      inv.setItem(
         20,
         this.createItem(
            Material.CLOCK,
            "<gold><bold>戦闘時間の上限</bold></gold>",
            List.of("<gray>現在: <white>" + rules.combatMinutes() + "分</white></gray>", "<gray>時間切れは防衛側の勝利です。</gray>")
         )
      );
      inv.setItem(
         21,
         this.createItem(
            Material.ORANGE_BANNER,
            "<gold><bold>旗の同時本数</bold></gold>",
            List.of("<gray>現在: <white>" + rules.flagMaxActive() + "本</white></gray>", occupationNote)
         )
      );
      inv.setItem(
         22,
         this.createItem(
            Material.REPEATER,
            "<gold><bold>旗の再設置クールダウン</bold></gold>",
            List.of("<gray>現在: <white>" + rules.flagCooldownSeconds() + "秒</white></gray>", occupationNote)
         )
      );
      boolean occupationRatio = rules.occupation() == null || rules.occupation().mode() != WarRules.OccupationRequirement.Mode.CONSTANT;
      int occupationValue = rules.occupation() != null ? rules.occupation().value() : 0;
      inv.setItem(
         23,
         this.createItem(
            Material.TARGET,
            "<gold><bold>必要占有量</bold></gold>",
            List.of(
               occupationRatio
                  ? "<gray>現在: <white>割合 " + occupationValue + "%</white>（防衛側の領土数に対して）</gray>"
                  : "<gray>現在: <white>定数 " + occupationValue + "チャンク</white></gray>",
               "<gray>※必要数は最終的にサーバーの下限〜上限へ丸められます。</gray>",
               occupationNote
            )
         )
      );

      inv.setItem(
         29,
         this.createItem(Material.LIME_WOOL, "<green><bold>承諾する</bold></green>", List.of("<gray>このルールで戦争が成立します。</gray>"))
      );
      inv.setItem(33, this.createItem(Material.RED_WOOL, "<red><bold>拒否する</bold></red>", List.of("<gray>この提案を断ります。</gray>")));
      player.openInventory(inv);
   }

   public void openTreatySelectionGUI(Player w, Nation l, TreatyManager.TreatySession s) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<gold>講和条件の選択</gold>"));
      if (s.indemnityRefused) {
         inv.setItem(11, this.createItem(Material.BARRIER, "<gray><s>\ud83d\udcb0 賠償金</s></gray>", List.of("<red>拒否済み</red>")));
      } else {
         inv.setItem(11, this.createItem(Material.GOLD_INGOT, "<gold><bold>\ud83d\udcb0 賠償金</bold></gold>", List.of("")));
      }

      if (s.colonizationRefused) {
         inv.setItem(15, this.createItem(Material.BARRIER, "<gray><s>\ud83d\udd17 植民地</s></gray>", List.of("<red>拒否済み</red>")));
      } else {
         inv.setItem(15, this.createItem(Material.IRON_BARS, "<yellow><bold>\ud83d\udd17 植民地</bold></yellow>", List.of("")));
      }

      w.openInventory(inv);
   }

   public void openTreatyDecisionGUI(Player l, TreatyManager.TreatySession s) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<red>提示された条約への回答</red>"));
      String r = s.colonyRequest ? "植民地化" : String.format("%,.0f", s.moneyRequest) + "円";
      inv.setItem(4, this.createItem(Material.PAPER, "<white>条件: <yellow>" + r + "</yellow></white>", List.of("")));
      inv.setItem(11, this.createItem(Material.LIME_WOOL, "<green>受諾</green>", List.of("")));
      if (s.refusalCount == 0) {
         inv.setItem(15, this.createItem(Material.RED_WOOL, "<red>拒否</red>", List.of("")));
      } else {
         inv.setItem(15, this.createItem(Material.GRAY_STAINED_GLASS_PANE, "<gray>拒否不可</gray>", List.of("")));
      }

      l.openInventory(inv);
   }

   public void openLogMenu(Player p) {
      int nid = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
      if (nid != -1) {
         Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<blue><bold>国家史跡ログ</bold></blue>"));

         for (String log : this.plugin.getLogManager().getNationLogs(nid, 45)) {
            inv.addItem(this.createItem(Material.PAPER, "<white>活動記録</white>", List.of(log)));
         }

         p.openInventory(inv);
      }
   }

   public void openAllianceJoinMenu(Player p) {
      Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<green><bold>届いている招待から選択</bold></green>"));
      int nid = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
      if (nid != -1) {
         for (int aid : this.plugin.getAllianceManager().getInvitesForNation(nid)) {
            Alliance a = this.plugin.getAllianceManager().getAlliance(aid);
            if (a != null) {
               inv.addItem(this.createItem(Material.ENCHANTED_BOOK, "<aqua>" + a.getName() + "</aqua>", List.of("")));
            }
         }
      }

      p.openInventory(inv);
   }

   public void openAllAlliancesList(Player p) {
      Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<green><bold>連合国一覧 (サーバー全体)</bold></green>"));

      for (Alliance a : this.plugin.getAllianceManager().getAllAlliances()) {
         inv.addItem(this.createItem(Material.SHIELD, "<green>連合: " + a.getName() + "</green>", List.of("加盟: " + a.getMemberNationIds().size())));
      }

      p.openInventory(inv);
   }

   public void openAllianceMembersList(Player p) {
      int nid = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
      Integer aid = this.plugin.getAllianceManager().getNationAllianceId(nid);
      if (aid != null) {
         Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<green><bold>連合加盟国一覧</bold></green>"));

         for (int mid : this.plugin.getAllianceManager().getAlliance(aid).getMemberNationIds()) {
            Nation m = this.plugin.getNationManager().getNation(mid);
            if (m != null) {
               inv.addItem(this.createItem(Material.WHITE_BANNER, "<white>" + m.getName() + "</white>", List.of("")));
            }
         }

         p.openInventory(inv);
      }
   }

   public void openAllianceInvitesList(Player p) {
      int nid = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
      Integer aid = this.plugin.getAllianceManager().getNationAllianceId(nid);
      if (aid != null) {
         Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<green><bold>招待送信中の国家一覧</bold></green>"));

         for (Entry<Integer, Set<Integer>> e : this.plugin.getAllianceManager().getAllInvites().entrySet()) {
            if (e.getValue().contains(aid)) {
               Nation t = this.plugin.getNationManager().getNation(e.getKey());
               if (t != null) {
                  inv.addItem(this.createItem(Material.YELLOW_BANNER, "<yellow>" + t.getName() + "</yellow>", List.of("")));
               }
            }
         }

         p.openInventory(inv);
      }
   }

   public void openAllianceInviteMenu(Player p) {
      Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<green><bold>連合に招待する国を選択</bold></green>"));
      Nation my = this.plugin.getNationManager().getNationByLeader(p.getUniqueId());

      for (Nation n : this.plugin.getNationManager().getAllNations()) {
         if (my == null || n.getId() != my.getId()) {
            inv.addItem(this.createItem(Material.GREEN_BANNER, "<green>" + n.getName() + "</green>", List.of("")));
         }
      }

      p.openInventory(inv);
   }

   public void openCitizenListMenu(Player p) {
      int nid = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
      if (nid != -1) {
         Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<blue><bold>国民一覧</bold></blue>"));

         for (UUID u : this.plugin.getNationManager().getNationMembers(nid)) {
            OfflinePlayer op = Bukkit.getOfflinePlayer(u);
            inv.addItem(this.createHeadItem(op, "<white>" + op.getName() + "</white>", List.of("")));
         }

         p.openInventory(inv);
      }
   }

   public void openColonyManagementMenu(Player p) {
      Nation n = this.plugin.getNationManager().getNationByLeader(p.getUniqueId());
      if (n != null) {
         Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<red><bold>支配下の属領一覧</bold></red>"));

         for (Nation colony : this.plugin.getNationManager().getColonies(n.getId())) {
            inv.addItem(this.createItem(Material.WHITE_BANNER, "<yellow>" + colony.getName() + "</yellow>", List.of("<gray>クリックで解放確認へ</gray>")));
         }

         p.openInventory(inv);
      }
   }

   public void openIndepRequestGUI(Player suz, Nation col) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<red>独立申請の可否判断</red>"));
      inv.setItem(4, this.createItem(Material.PAPER, "<white>申請国: <yellow>" + col.getName() + "</yellow></white>", List.of("")));
      inv.setItem(11, this.createItem(Material.LIME_WOOL, "<green><bold>承認</bold></green>", List.of("")));
      inv.setItem(15, this.createItem(Material.RED_WOOL, "<red><bold>拒否</bold></red>", List.of("")));
      suz.openInventory(inv);
   }

   public void openCreationConfirmGUI(Player p) {
      Inventory inv = this.createGui(27, MiniMessage.miniMessage().deserialize("<blue><bold>ここで建国しますか？</bold></blue>"));
      inv.setItem(4, this.createItem(Material.BEACON, "<aqua><bold>建国の最終確認</bold></aqua>", List.of("")));
      inv.setItem(11, this.createItem(Material.LIME_WOOL, "<green><bold>はい</bold></green>", List.of("")));
      inv.setItem(15, this.createItem(Material.RED_WOOL, "<red><bold>いいえ</bold></red>", List.of("")));
      p.openInventory(inv);
   }

   /**
    * 役職の一覧。国民なら誰でも開ける。
    *
    * <p>並びは {@link RoleManager#listRoles} の返り順（優先度の降順）をそのまま使う。
    * 18番の国主の頭は序列の頂点を示すアンカーで、PDC を載せていないので押しても何も起きない。
    *
    * <p>作成系のボタンは国主にしか置かない（管理者画面と同じ考え方で、
    * 置かなければ「押したのに無反応」が構造的に起きない）。
    */
   public void openRoleListMenu(Player player) {
      int nid = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (nid == -1) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>国家に所属していません。</red>"));
         return;
      }

      Nation n = this.plugin.getNationManager().getNation(nid);
      if (n == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>所属している国家が見つかりません。</red>"));
         return;
      }

      boolean isLeader = n.getLeaderUUID().equals(player.getUniqueId());
      List<NationRole> roles = this.plugin.getRoleManager().listRoles(nid);
      Map<Integer, NationRole> validRoles = this.roleById(roles);
      Map<Integer, Integer> counts = this.countMembersByRole(nid, validRoles);
      Inventory inv = this.createGui(
         54,
         MiniMessage.miniMessage().deserialize("<light_purple><bold>" + this.ROLE_LIST_TITLE + "</bold></light_purple>"),
         NationGuiHolder.Screen.ROLE_LIST,
         nid
      );
      inv.setItem(
         4,
         this.createItem(
            Material.WRITTEN_BOOK,
            "<gold><bold>役職とは</bold></gold>",
            List.of(
               "<gray>国民に役職を付けると、引き出し・招待などを</gray>",
               "<gray>役職ごとに許可できます。</gray>",
               "<gray>序列は上にあるものほど強く、除名は自分より</gray>",
               "<gray>下の序列にしか行えません。</gray>",
               "<yellow>国主は役職に関係なく常に全権限を持ちます。</yellow>"
            )
         )
      );
      inv.setItem(8, this.createItem(Material.BARRIER, "<red><bold>閉じる</bold></red>", List.of("")));
      String leaderName = Bukkit.getOfflinePlayer(n.getLeaderUUID()).getName();
      inv.setItem(
         18,
         this.createHeadItem(
            Bukkit.getOfflinePlayer(n.getLeaderUUID()),
            "<gold><bold>\ud83d\udc51 国主: " + (leaderName != null ? leaderName : "不明") + "</bold></gold>",
            List.of("<gray>序列の頂点・全権限</gray>", "<dark_gray>この枠は操作できません</dark_gray>")
         )
      );

      // 19〜28 の10枠。1国あたりのロール上限が10なのでちょうど収まる。
      for (int i = 0; i < roles.size() && i < 10; i++) {
         NationRole role = roles.get(i);
         ItemStack item = this.createItem(
            Material.NAME_TAG,
            "<yellow><bold>" + role.name() + "</bold></yellow>",
            List.of(
               "<gray>優先度: <white>" + role.priority() + "</white></gray>",
               "<gray>できること: <white>" + this.permSummary(role) + "</white></gray>",
               "<gray>いま <light_purple>" + counts.getOrDefault(role.id(), 0) + "</light_purple> 人</gray>",
               isLeader ? "<dark_gray>クリックで編集</dark_gray>" : "<dark_gray>変更できるのは国主だけです</dark_gray>"
            )
         );
         inv.setItem(19 + i, this.tagInt(item, this.roleIdKey, role.id()));
      }

      if (roles.isEmpty()) {
         inv.setItem(
            22,
            this.createItem(
               Material.PAPER,
               "<gray>まだ役職がありません</gray>",
               List.of(isLeader ? "<yellow>下の「プリセット作成」から始められます</yellow>" : "<gray>国主が作るまで何もありません</gray>")
            )
         );
      }

      if (isLeader) {
         inv.setItem(
            49,
            this.createItem(
               Material.ANVIL, "<green><bold>＋ 新規作成</bold></green>", List.of("<gray>クリックで作成に進みます</gray>", "<dark_gray>1国あたり10個まで</dark_gray>")
            )
         );
         inv.setItem(
            51,
            this.createItem(
               Material.LECTERN,
               "<aqua><bold>プリセット作成</bold></aqua>",
               List.of("<gray>大臣(90) / 騎士(50) / 市民(10) をまとめて作ります</gray>", "<dark_gray>同名の役職がある分はスキップされます</dark_gray>")
            )
         );
      }

      player.openInventory(inv);
   }

   /**
    * 役職1つの編集画面。権限のON/OFFは19〜25の7枠に {@link RolePermission#values()} の順で固定して並べる。
    *
    * <p>編集系（改名・優先度・割当・削除）は国主にしか置かない。トグルは国主以外にも見せるが、
    * 押されたときの拒否は {@link com.example.nationsystem.listeners.GUIListener} の責務。
    */
   public void openRoleEditMenu(Player player, int roleId) {
      int nid = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (nid == -1) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>国家に所属していません。</red>"));
         return;
      }

      Nation n = this.plugin.getNationManager().getNation(nid);
      if (n == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>所属している国家が見つかりません。</red>"));
         return;
      }

      NationRole role = this.plugin.getRoleManager().getRoleById(nid, roleId);
      if (role == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>その役職は見つかりません。既に削除された可能性があります。</red>"));
         return;
      }

      boolean isLeader = n.getLeaderUUID().equals(player.getUniqueId());
      int holders = this.countHolders(nid, roleId);
      Inventory inv = this.createGui(
         45,
         MiniMessage.miniMessage().deserialize("<light_purple><bold>" + this.ROLE_EDIT_TITLE + "</bold></light_purple>"),
         NationGuiHolder.Screen.ROLE_EDIT,
         nid
      );
      ((NationGuiHolder)inv.getHolder()).setTargetRoleId(roleId);
      inv.setItem(
         4,
         this.createItem(
            Material.NAME_TAG,
            "<yellow><bold>" + role.name() + "</bold></yellow>",
            List.of(
               "<gray>優先度: <white>" + role.priority() + "</white></gray>",
               "<gray>割当: <light_purple>" + holders + "</light_purple> 人</gray>",
               "<dark_gray>優先度は数字が大きいほど上位</dark_gray>"
            )
         )
      );

      RolePermission[] perms = RolePermission.values();

      for (int i = 0; i < perms.length; i++) {
         int slot = 19 + i;
         // 権限を8個目以降に増やしても枠から溢れないようにする（増やすときは枠の設計から見直すこと）。
         if (slot > 25) {
            break;
         }

         RolePermission perm = perms[i];
         boolean on = role.has(perm);
         ItemStack item = this.createItem(
            on ? Material.LIME_DYE : Material.GRAY_DYE,
            on ? "<green><bold>✔ " + perm.jp() + "</bold></green>" : "<gray>✖ " + perm.jp() + "</gray>",
            List.of(
               "<gray>" + this.permDescription(perm) + "</gray>",
               on ? "<green>現在: 許可</green>" : "<dark_gray>現在: 不許可</dark_gray>",
               isLeader ? "<yellow>クリックで切り替え</yellow>" : "<dark_gray>変更できるのは国主だけです</dark_gray>"
            )
         );
         this.tagString(item, this.roleActionKey, "toggle");
         this.tagString(item, this.permNameKey, perm.name());
         if (on) {
            this.glint(item);
         }

         inv.setItem(slot, item);
      }

      inv.setItem(36, this.createItem(Material.ARROW, "<white><bold>← 一覧に戻る</bold></white>", List.of("")));
      if (isLeader) {
         inv.setItem(
            38,
            this.tagString(
               this.createItem(Material.ANVIL, "<aqua><bold>改名</bold></aqua>", List.of("<gray>クリックで名前の変更に進みます</gray>")), this.roleActionKey, "rename"
            )
         );
         inv.setItem(
            40,
            this.tagString(
               this.createItem(
                  Material.LADDER,
                  "<aqua><bold>優先度を変更</bold></aqua>",
                  List.of("<gray>現在: <white>" + role.priority() + "</white></gray>", "<gray>クリックで変更に進みます</gray>")
               ),
               this.roleActionKey,
               "priority"
            )
         );
         inv.setItem(
            42,
            this.tagString(
               this.createItem(Material.PLAYER_HEAD, "<blue><bold>国民に割当</bold></blue>", List.of("<gray>この役職を付ける国民を選びます</gray>")),
               this.roleActionKey,
               "assign"
            )
         );
         inv.setItem(
            44,
            this.tagString(
               this.createItem(Material.TNT, "<red><bold>削除</bold></red>", List.of("<gray>付いている " + holders + " 人は無役に戻ります</gray>", "<red>※取り消し不可</red>")),
               this.roleActionKey,
               "delete"
            )
         );
      }

      player.openInventory(inv);
   }

   /**
    * 役職を付ける国民を選ぶ画面。9〜44 の36枠に国民の頭を並べる。
    *
    * <p>国主は {@link NationManager#getNationMembers} に含まれるが、役職の対象外なので除外する。
    * この役職の保持者を先頭に寄せて光らせ、外す操作も同じ枠から行えるようにしてある。
    */
   public void openRoleAssignMenu(Player player, int roleId) {
      int nid = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (nid == -1) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>国家に所属していません。</red>"));
         return;
      }

      Nation n = this.plugin.getNationManager().getNation(nid);
      if (n == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>所属している国家が見つかりません。</red>"));
         return;
      }

      NationRole role = this.plugin.getRoleManager().getRoleById(nid, roleId);
      if (role == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>その役職は見つかりません。既に削除された可能性があります。</red>"));
         return;
      }

      Map<Integer, NationRole> validRoles = this.roleById(this.plugin.getRoleManager().listRoles(nid));
      Map<UUID, Integer> assignments = this.plugin.getRoleManager().getRoleAssignments(nid);
      List<UUID> holders = new ArrayList<>();
      List<UUID> others = new ArrayList<>();

      for (UUID u : this.plugin.getNationManager().getNationMembers(nid)) {
         if (!u.equals(n.getLeaderUUID())) {
            NationRole current = this.currentRole(assignments, validRoles, u);
            if (current != null && current.id() == roleId) {
               holders.add(u);
            } else {
               others.add(u);
            }
         }
      }

      List<UUID> ordered = new ArrayList<>(holders);
      ordered.addAll(others);
      Inventory inv = this.createGui(
         54,
         MiniMessage.miniMessage().deserialize("<light_purple><bold>" + this.ROLE_ASSIGN_TITLE + "</bold></light_purple>"),
         NationGuiHolder.Screen.ROLE_ASSIGN,
         nid
      );
      ((NationGuiHolder)inv.getHolder()).setTargetRoleId(roleId);
      inv.setItem(0, this.createItem(Material.ARROW, "<white><bold>← 編集に戻る</bold></white>", List.of("")));
      inv.setItem(
         4,
         this.createItem(
            Material.NAME_TAG,
            "<yellow><bold>" + role.name() + "</bold></yellow>",
            List.of("<gray>優先度: <white>" + role.priority() + "</white></gray>", "<gray>この役職を付ける国民を選んでください</gray>")
         )
      );
      inv.setItem(8, this.createItem(Material.BARRIER, "<red><bold>閉じる</bold></red>", List.of("")));

      // 9〜44 の36枠で描画を打ち切る。1国の上限が33人なので通常は溢れない。
      int slot = 9;

      for (UUID u : ordered) {
         if (slot > 44) {
            break;
         }

         OfflinePlayer op = Bukkit.getOfflinePlayer(u);
         NationRole current = this.currentRole(assignments, validRoles, u);
         boolean isHolder = current != null && current.id() == roleId;
         ItemStack head = this.createHeadItem(
            op,
            "<white>" + (op.getName() != null ? op.getName() : "不明") + "</white>",
            List.of(
               "<gray>現在: <yellow>" + (current != null ? current.name() : "無役") + "</yellow></gray>",
               isHolder ? "<red>クリックで役職を外す</red>" : "<green>クリックで「" + role.name() + "」にする</green>"
            )
         );
         this.tagString(head, this.memberUuidKey, u.toString());
         if (isHolder) {
            this.glint(head);
         }

         inv.setItem(slot++, head);
      }

      if (ordered.size() > 36) {
         inv.setItem(
            49,
            this.createItem(
               Material.PAPER,
               "<yellow>表示しきれない国民がいます</yellow>",
               List.of("<gray>残りは /n role set プレイヤー名 役職名 で指定してください</gray>")
            )
         );
      }

      player.openInventory(inv);
   }

   /** 役職削除の最終確認。既存の確認画面（属領解放・宣戦受諾）と同じ LIME / RED の並びに揃えてある。 */
   public void openRoleDeleteConfirm(Player player, int roleId) {
      int nid = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (nid == -1) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>国家に所属していません。</red>"));
         return;
      }

      NationRole role = this.plugin.getRoleManager().getRoleById(nid, roleId);
      if (role == null) {
         player.sendMessage(MiniMessage.miniMessage().deserialize("<red>その役職は見つかりません。既に削除された可能性があります。</red>"));
         return;
      }

      int holders = this.countHolders(nid, roleId);
      Inventory inv = this.createGui(
         27,
         MiniMessage.miniMessage().deserialize("<red><bold>" + this.ROLE_DELETE_TITLE + "</bold></red>"),
         NationGuiHolder.Screen.ROLE_DELETE_CONFIRM,
         nid
      );
      ((NationGuiHolder)inv.getHolder()).setTargetRoleId(roleId);
      inv.setItem(
         4,
         this.createItem(
            Material.NAME_TAG,
            "<white>対象: <yellow>" + role.name() + "</yellow></white>",
            List.of(
               "<gray>優先度: <white>" + role.priority() + "</white></gray>",
               "<gray>付いている <light_purple>" + holders + "</light_purple> 人は無役に戻ります</gray>",
               "<red>※取り消せません</red>"
            )
         )
      );
      inv.setItem(11, this.createItem(Material.LIME_WOOL, "<green><bold>削除する</bold></green>", List.of("")));
      inv.setItem(15, this.createItem(Material.RED_WOOL, "<red><bold>やめる</bold></red>", List.of("")));
      player.openInventory(inv);
   }

   private ItemStack createHeadItem(OfflinePlayer op, String name, List<String> lore) {
      ItemStack item = new ItemStack(Material.PLAYER_HEAD);
      SkullMeta meta = (SkullMeta)item.getItemMeta();
      if (meta != null) {
         meta.setOwningPlayer(op);
         meta.displayName(MiniMessage.miniMessage().deserialize(name).decoration(TextDecoration.ITALIC, false));
         List<Component> loreComp = new ArrayList<>();

         for (String s : lore) {
            loreComp.add(MiniMessage.miniMessage().deserialize(s).decoration(TextDecoration.ITALIC, false));
         }

         meta.lore(loreComp);
         item.setItemMeta(meta);
      }

      return item;
   }

   private ItemStack createItem(Material m, String n, List<String> l) {
      ItemStack i = new ItemStack(m);
      ItemMeta mt = i.getItemMeta();
      if (mt != null) {
         mt.displayName(MiniMessage.miniMessage().deserialize(n).decoration(TextDecoration.ITALIC, false));
         List<Component> lore = new ArrayList<>();

         for (String s : l) {
            lore.add(MiniMessage.miniMessage().deserialize(s).decoration(TextDecoration.ITALIC, false));
         }

         mt.lore(lore);
         i.setItemMeta(mt);
      }

      return i;
   }

   private ItemStack createRankingItem(Material m, String t, List<Nation> s, String ty) {
      List<String> lore = new ArrayList<>();

      for (int i = 0; i < Math.min(s.size(), 10); i++) {
         Nation n = s.get(i);
         String v;
         if (ty.equals("BALANCE")) {
            v = String.format("%,.0f円", n.getBalance());
         } else if (ty.equals("DEBT")) {
            v = String.format("%,.0f円", n.getDebt());
         } else if (ty.equals("WINS")) {
            v = n.getWarWins() + "勝";
         } else {
            v = this.plugin.getNationManager().getMemberCount(n.getId()) + "名";
         }

         lore.add("<white>" + (i + 1) + ". </white><gray>" + n.getName() + " </gray><dark_gray>-</dark_gray> <yellow>" + v + "</yellow>");
      }

      return this.createItem(m, t, lore);
   }

   /** アイテムに整数の目印を付ける。押されたときに GUIListener がこれを読む。 */
   private ItemStack tagInt(ItemStack item, NamespacedKey key, int value) {
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.getPersistentDataContainer().set(key, PersistentDataType.INTEGER, value);
         item.setItemMeta(meta);
      }

      return item;
   }

   /** アイテムに文字列の目印を付ける。押されたときに GUIListener がこれを読む。 */
   private ItemStack tagString(ItemStack item, NamespacedKey key, String value) {
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, value);
         item.setItemMeta(meta);
      }

      return item;
   }

   /** アイテムを光らせる。エンチャントを付けずに見た目だけ変える（付与すると別物になる）。 */
   private ItemStack glint(ItemStack item) {
      ItemMeta meta = item.getItemMeta();
      if (meta != null) {
         meta.setEnchantmentGlintOverride(Boolean.TRUE);
         item.setItemMeta(meta);
      }

      return item;
   }

   /** ロール一覧を ID 引きの Map にする。孤児（実在しない role_id）をはじく突き合わせ用。 */
   private Map<Integer, NationRole> roleById(List<NationRole> roles) {
      Map<Integer, NationRole> map = new HashMap<>();

      for (NationRole role : roles) {
         map.put(role.id(), role);
      }

      return map;
   }

   /**
    * 国民の現在のロール。無役なら null。
    *
    * <p>{@link RoleManager#getRoleAssignments} は player_stats だけを見ているので、
    * 削除済み・他国のロールを指す role_id（孤児）が混ざる。実在するロールに引けなければ
    * 無役として扱う（権限判定側も同じ扱いなので、表示と実挙動がずれない）。
    */
   private NationRole currentRole(Map<UUID, Integer> assignments, Map<Integer, NationRole> validRoles, UUID member) {
      Integer roleId = assignments.get(member);
      return roleId == null ? null : validRoles.get(roleId);
   }

   /** ロールIDごとの割当人数。孤児は数えない。 */
   private Map<Integer, Integer> countMembersByRole(int nationId, Map<Integer, NationRole> validRoles) {
      Map<Integer, Integer> counts = new HashMap<>();

      for (Integer roleId : this.plugin.getRoleManager().getRoleAssignments(nationId).values()) {
         if (roleId != null && validRoles.containsKey(roleId)) {
            counts.merge(roleId, 1, Integer::sum);
         }
      }

      return counts;
   }

   /** そのロールが付いている国民の数。ロールが実在すると確認できている場合だけ使う（孤児は一致しない）。 */
   private int countHolders(int nationId, int roleId) {
      int count = 0;

      for (Integer assigned : this.plugin.getRoleManager().getRoleAssignments(nationId).values()) {
         if (assigned != null && assigned == roleId) {
            count++;
         }
      }

      return count;
   }

   /** ロールの権限を lore 1行分の日本語にまとめる。1つも無ければ「なし」。 */
   private String permSummary(NationRole role) {
      List<String> names = new ArrayList<>();

      for (RolePermission perm : RolePermission.values()) {
         if (role.has(perm)) {
            names.add(perm.jp());
         }
      }

      return names.isEmpty() ? "なし" : String.join("・", names);
   }

   /** 権限1つの説明。トグルの lore に出す。 */
   private String permDescription(RolePermission perm) {
      return switch (perm) {
         case TREASURY_WITHDRAW -> "国のお金を引き出せる";
         case INVITE -> "他のプレイヤーを国に招待できる";
         case KICK -> "自分より下の序列の国民を除名できる";
         case CLAIM -> "国の領土を広げられる";
         case UNCLAIM -> "国の領土を手放せる";
         case CONTAINER_ACCESS -> "領土内のチェストなどを開けられる";
         case WAR_DECLARE -> "他国に宣戦布告できる";
      };
   }
}

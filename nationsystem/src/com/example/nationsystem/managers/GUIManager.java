package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.gui.NationGuiHolder;
import com.example.nationsystem.models.Alliance;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.War;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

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

   public GUIManager(NationPlugin plugin) {
      this.plugin = plugin;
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

   public void openMainMenu(Player player) {
      Inventory inv = this.createGui(36, MiniMessage.miniMessage().deserialize("<dark_gray><bold>国家管理メニュー</bold></dark_gray>"));
      Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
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
      inv.setItem(31, this.createItem(Material.BOOKSHELF, "<blue><bold>\ud83d\udcda 国家ログ</bold></blue>", List.of("")));
      inv.setItem(32, this.createItem(Material.GLOBE_BANNER_PATTERN, "<green><bold>\ud83c\udf0d 連合国一覧</bold></green>", List.of("")));
      inv.setItem(35, this.createItem(Material.TNT, "<red><bold>\ud83d\udca3 国家解散</bold></red>", List.of("<red>※取り消し不可</red>")));
      player.openInventory(inv);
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
         inv.setItem(12, this.createItem(Material.GOLD_NUGGET, "<yellow><bold>国庫から引き出す</bold></yellow>", List.of("<gray>クリックで金額入力 (代表者専用)</gray>")));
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
      Inventory inv = this.createGui(54, MiniMessage.miniMessage().deserialize("<red><bold>宣戦布告対象を選択</bold></red>"));
      Nation my = this.plugin.getNationManager().getNationByLeader(p.getUniqueId());

      for (Nation n : this.plugin.getNationManager().getAllNations()) {
         if (my == null || n.getId() != my.getId()) {
            inv.addItem(this.createItem(Material.RED_BANNER, "<yellow>" + n.getName() + "</yellow>", List.of("<gray>クリックで宣戦布告を申請</gray>")));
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
}

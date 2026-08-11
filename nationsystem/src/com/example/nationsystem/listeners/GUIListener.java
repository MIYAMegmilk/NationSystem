package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.api.EconomyHook;
import com.example.nationsystem.gui.NationGuiHolder;
import com.example.nationsystem.managers.ConfigManager;
import com.example.nationsystem.managers.GUIManager;
import com.example.nationsystem.models.Alliance;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.NationRole;
import com.example.nationsystem.models.RolePermission;
import com.example.nationsystem.models.WarRules;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

public class GUIListener implements Listener {
   private final NationPlugin plugin;

   public GUIListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   @EventHandler(
      priority = EventPriority.NORMAL
   )
   public void onRightClick(PlayerInteractEvent event) {
      ItemStack item = event.getPlayer().getInventory().getItemInMainHand();
      if (item != null && item.getType() == Material.KNOWLEDGE_BOOK) {
         if (item.hasItemMeta()) {
            if (item.getItemMeta().hasCustomModelData()
               && item.getItemMeta().getCustomModelData() == this.plugin.getConfigManager().confidentialFileModelData
               && (event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK)) {
               event.setCancelled(true);
               this.plugin.getGuiManager().openMainMenu(event.getPlayer());
            }
         }
      }
   }

   /**
    * GUIへのドラッグを禁止する。
    * クリックだけ塞いでドラッグを塞ぎ忘れると、表示専用のGUIにアイテムを置けてしまい、
    * 仮想インベントリなので閉じた瞬間にそのアイテムが消える。
    */
   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void onInventoryDrag(InventoryDragEvent event) {
      if (event.getView().getTopInventory().getHolder() instanceof NationGuiHolder) {
         for (int slot : event.getRawSlots()) {
            if (slot < event.getView().getTopInventory().getSize()) {
               event.setCancelled(true);
               return;
            }
         }
      }
   }

   @EventHandler(
      priority = EventPriority.HIGHEST
   )
   public void onInventoryClick(InventoryClickEvent event) {
      // 表示名ではなく holder で判定する。表示名はプレイヤーが金床でシャルカーボックス等に
      // 付けられるため、以前は中身を自作した偽GUIを本物として処理できてしまっていた。
      boolean isOurGUI = event.getView().getTopInventory().getHolder() instanceof NationGuiHolder;
      if (isOurGUI) {
         // 管理者用画面はタイトルではなく holder の Screen で先に分岐する。
         // 下の title.contains 連鎖は部分一致で書かれていて、新タイトルを足すと
         // 既存タイトルとの包含関係を全部見直す必要がある。holder の種別なら
         // 既存画面はすべて Screen.GENERIC のままなので、この早期 return で挙動は一切変わらない。
         NationGuiHolder holder = (NationGuiHolder)event.getView().getTopInventory().getHolder();
         if (holder.getScreen() == NationGuiHolder.Screen.ADMIN_NATION) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
               this.handleAdminNationClick(event, player, holder.getTargetNationId());
            }

            return;
         }

         // ロール管理の4画面も同じ理由でここで捌く。どれも下の title.contains 連鎖には到達しない。
         if (holder.getScreen() == NationGuiHolder.Screen.ROLE_LIST) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
               this.handleRoleListClick(event, player, holder);
            }

            return;
         }

         if (holder.getScreen() == NationGuiHolder.Screen.ROLE_EDIT) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
               this.handleRoleEditClick(event, player, holder);
            }

            return;
         }

         if (holder.getScreen() == NationGuiHolder.Screen.ROLE_ASSIGN) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
               this.handleRoleAssignClick(event, player, holder);
            }

            return;
         }

         if (holder.getScreen() == NationGuiHolder.Screen.ROLE_DELETE_CONFIRM) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
               this.handleRoleDeleteConfirmClick(event, player, holder);
            }

            return;
         }

         // 戦争関連の3画面も同じ理由でここで捌く。対象選択は旧タイトル連鎖と同名のタイトルだが、
         // holder の Screen で先に return するので連鎖側の分岐（即 requestWar）にはもう到達しない。
         if (holder.getScreen() == NationGuiHolder.Screen.WAR_TARGET_SELECT) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
               this.handleWarTargetSelectClick(event, player);
            }

            return;
         }

         if (holder.getScreen() == NationGuiHolder.Screen.WAR_DECLARE_RULES) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
               this.handleWarDeclareRulesClick(event, player, holder);
            }

            return;
         }

         if (holder.getScreen() == NationGuiHolder.Screen.WAR_PROPOSAL_REVIEW) {
            event.setCancelled(true);
            if (event.getWhoClicked() instanceof Player player) {
               this.handleWarProposalReviewClick(event, player);
            }

            return;
         }

         String title = PlainTextComponentSerializer.plainText().serialize(event.getView().title());
         event.setCancelled(true);
         if (event.getWhoClicked() instanceof Player player) {
            ItemStack clicked = event.getCurrentItem();
            if (clicked != null && clicked.getType() != Material.AIR) {
               if (title.contains("国家管理メニュー")) {
                  if (clicked.getType() == Material.IRON_SWORD) {
                     this.plugin.getGuiManager().openWarMenu(player);
                  } else if (clicked.getType() == Material.SHIELD) {
                     this.plugin.getGuiManager().openAllianceMenu(player);
                  } else if (clicked.getType() == Material.GOLD_BLOCK) {
                     this.plugin.getGuiManager().openTreasuryMenu(player);
                  } else if (clicked.getType() == Material.PLAYER_HEAD) {
                     this.plugin.getGuiManager().openCitizenInviteMenu(player);
                  } else if (clicked.getType() == Material.BOOK) {
                     this.plugin.getGuiManager().openCitizenListMenu(player);
                  } else if (clicked.getType() == Material.EMERALD) {
                     this.plugin.getGuiManager().openRankingMenu(player);
                  } else if (clicked.getType() == Material.BOOKSHELF) {
                     this.plugin.getGuiManager().openLogMenu(player);
                  } else if (clicked.getType() == Material.GLOBE_BANNER_PATTERN) {
                     this.plugin.getGuiManager().openAllAlliancesList(player);
                  } else if (clicked.getType() == Material.IRON_BARS) {
                     this.plugin.getGuiManager().openColonyManagementMenu(player);
                  } else if (clicked.getType() == Material.GOLDEN_HELMET) {
                     this.plugin.getGuiManager().openReinforceRequestMenu(player);
                  } else if (clicked.getType() == Material.GOLDEN_HORSE_ARMOR) {
                     player.closeInventory();
                     this.plugin.getTreatyManager().startNegotiationFromGUI(player);
                  } else if (clicked.getType() == Material.PAPER) {
                     player.closeInventory();
                     player.performCommand("nation list");
                  } else if (clicked.getType() == Material.TNT) {
                     player.closeInventory();
                     this.plugin.getNationManager().requestDeleteNation(player);
                  } else if (clicked.getType() == Material.EXPERIENCE_BOTTLE) {
                     // 代表か・費用が足りるか・上限Lvか、のチェックはすべて upgradeNation 側にある。
                     // ここで前置チェックすると判定が二重になり、片方だけ直して食い違う事故のもとになる。
                     this.plugin.getNationManager().upgradeNation(player);
                     player.closeInventory();
                  } else if (clicked.getType() == Material.WRITABLE_BOOK) {
                     String displayName = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName());
                     if (displayName.contains("戦争申請")) {
                        Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
                        if (n != null) {
                           Integer attId = this.plugin.getWarManager().getPendingAttackerId(n.getId());
                           if (attId != null) {
                              player.closeInventory();
                              this.plugin.getGuiManager().openWarRequestGUI(player, this.plugin.getNationManager().getNation(attId));
                           }
                        }
                     } else if (displayName.contains("援軍要請")) {
                        this.plugin.getGuiManager().openReinforceInvitesMenu(player);
                     }
                  } else if (clicked.getType() == Material.NETHER_STAR || clicked.getType() == Material.STRUCTURE_VOID) {
                     Nation n = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
                     if (n != null && n.getParentNationId() != -1) {
                        if (this.plugin.getNationManager().canRequestIndependence(n)) {
                           Nation p = this.plugin.getNationManager().getNation(n.getParentNationId());
                           if (p != null) {
                              Player pL = Bukkit.getPlayer(p.getLeaderUUID());
                              if (pL != null) {
                                 this.plugin.getGuiManager().openIndepRequestGUI(pL, n);
                              }
                           }
                        } else {
                           player.sendMessage(Component.text("条件未達成です。", NamedTextColor.RED));
                        }
                     }

                     player.closeInventory();
                  } else if (clicked.getType() == Material.NAME_TAG) {
                     // ロール管理の入口。連鎖の末尾に足すこと。
                     // 上の分岐は Material の一致だけで決まっており、間に挟むと
                     // 既存の順序に依存した読み方（先に来たものが勝つ）が変わる。
                     this.plugin.getGuiManager().openRoleListMenu(player);
                  }
               } else if (title.contains("援軍要請の送信対象国")) {
                  String name = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName()).trim();
                  player.closeInventory();
                  this.plugin.getWarManager().requestReinforcement(player, name);
               } else if (title.contains("届いている援軍要請一覧")) {
                  String name = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName()).trim();
                  this.plugin.getNationManager().getNationByName(name).ifPresent(req -> {
                     player.closeInventory();
                     this.plugin.getGuiManager().openReinforceDecisionGUI(player, req);
                  });
               } else if (title.contains("援軍要請の可否判断")) {
                  ItemStack paper = event.getInventory().getItem(4);
                  if (paper != null) {
                     String reqName = PlainTextComponentSerializer.plainText().serialize(paper.getItemMeta().displayName()).replace("要請国:", "").trim();
                     this.plugin.getNationManager().getNationByName(reqName).ifPresent(req -> {
                        if (clicked.getType() == Material.LIME_WOOL) {
                           player.closeInventory();
                           this.plugin.getWarManager().acceptReinforcement(player, req.getId());
                        } else if (clicked.getType() == Material.RED_WOOL) {
                           player.closeInventory();
                           this.plugin.getWarManager().refuseReinforcement(player, req.getId());
                        }
                     });
                  }
               } else if (title.contains("宣戦布告対象を選択")) {
                  if (clicked.getType() == Material.RED_BANNER) {
                     String name = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName()).trim();
                     player.closeInventory();
                     this.plugin.getWarManager().requestWar(player, name);
                  }
               } else if (title.contains("連合管理メニュー")) {
                  if (clicked.getType() == Material.ANVIL) {
                     player.closeInventory();
                     this.plugin.getAllianceManager().prepareAllianceCreation(player);
                  } else if (clicked.getType() == Material.WRITABLE_BOOK) {
                     this.plugin.getGuiManager().openAllianceInviteMenu(player);
                  } else if (clicked.getType() == Material.BOOKSHELF) {
                     this.plugin.getGuiManager().openAllianceMembersList(player);
                  } else if (clicked.getType() == Material.SPYGLASS) {
                     this.plugin.getGuiManager().openAllianceInvitesList(player);
                  } else if (clicked.getType() == Material.ENCHANTED_BOOK) {
                     this.plugin.getGuiManager().openAllianceJoinMenu(player);
                  } else if (clicked.getType() == Material.BARRIER) {
                     player.closeInventory();
                     player.performCommand("alliance leave");
                  }
               } else if (title.contains("連合に招待する国を選択")) {
                  String name = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName()).trim();
                  player.closeInventory();
                  this.plugin.getAllianceManager().inviteNation(player, name);
               } else if (title.contains("届いている招待から選択")) {
                  String allianceName = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName()).trim();
                  player.closeInventory();

                  for (Alliance a : this.plugin.getAllianceManager().getAllAlliances()) {
                     if (a.getName().equalsIgnoreCase(allianceName)) {
                        this.plugin.getAllianceManager().joinAlliance(player, a.getId());
                        break;
                     }
                  }
               } else if (title.contains("国家金庫マネージャー")) {
                  int nId = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
                  if (nId != -1) {
                     if (clicked.getType() == Material.CHEST_MINECART) {
                        this.plugin.getNationManager().awaitingDeposit.put(player.getUniqueId(), nId);
                        player.closeInventory();
                        player.sendMessage(Component.text("[寄付] 金額を入力してください。", NamedTextColor.YELLOW));
                     } else if (clicked.getType() == Material.GOLD_NUGGET) {
                        // 金銭が動く入口なので hasPermissionFresh（毎回DB・fail-closed）で判定する。
                        // 代表は常に true、ロール機能OFF時は v1.2 相当（代表のみ）の結果が返る。
                        // 最終防衛線は NationManager.withdrawFromTreasury 側にある。
                        if (!this.plugin.getRoleManager().hasPermissionFresh(player.getUniqueId(), nId, RolePermission.TREASURY_WITHDRAW)) {
                           player.sendMessage(Component.text("国庫からの引き出し権限がありません。", NamedTextColor.RED));
                           player.closeInventory();
                           return;
                        }

                        this.plugin.getNationManager().awaitingWithdraw.put(player.getUniqueId(), nId);
                        player.closeInventory();
                        player.sendMessage(Component.text("[引き出し] 引き出したい金額をチャットに入力してください。", NamedTextColor.YELLOW));
                     } else if (clicked.getType() == Material.RAW_GOLD) {
                        this.plugin.getNationManager().awaitingRepayment.put(player.getUniqueId(), nId);
                        player.closeInventory();
                        player.sendMessage(Component.text("[返済] 金額を入力してください。", NamedTextColor.YELLOW));
                     } else if (clicked.getType() == Material.NETHER_STAR) {
                        this.plugin.getGuiManager().openContributionRanking(player);
                     }
                  }
               } else if (title.contains("役所窓口")) {
                  if (clicked.getType() == Material.BEACON) {
                     double cost = this.plugin.getConfigManager().nationCreateCost;
                     if (EconomyHook.getEconomy().getBalance(player) >= cost) {
                        EconomyHook.getEconomy().withdrawPlayer(player, cost);
                        player.getInventory().addItem(new ItemStack[]{this.plugin.getGuiManager().getFoundingBeacon()});
                        player.sendMessage(Component.text("建国用ビーコンを購入しました。", NamedTextColor.GREEN));
                     } else {
                        player.sendMessage(Component.text("所持金不足です。", NamedTextColor.RED));
                     }

                     player.closeInventory();
                  } else if (clicked.getType() == Material.EXPERIENCE_BOTTLE) {
                     this.plugin.getNationManager().upgradeNation(player);
                     player.closeInventory();
                  }
               } else if (title.contains("ここで建国しますか？")) {
                  if (clicked.getType() == Material.LIME_WOOL) {
                     player.closeInventory();
                     this.plugin.getNationManager().awaitingManualLog.put(player.getUniqueId(), -99);
                     player.sendMessage(Component.text("[建国] 国名をチャットに入力。", NamedTextColor.GREEN));
                  } else if (clicked.getType() == Material.RED_WOOL) {
                     // ビーコンは設置時に消費していない（設置イベントごと取り消している）ので、
                     // ここで返してはいけない。getFoundingBeacon は新品を作るファクトリなので、
                     // 返したつもりでクリックのたびに1個ずつ増えていた。
                     player.closeInventory();
                     this.plugin.getNationManager().pendingFoundingLocations.remove(player.getUniqueId());
                  }
               } else if (title.contains("支配下の属領一覧")) {
                  String name = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName()).trim();
                  this.plugin.getNationManager().getNationByName(name).ifPresent(c -> {
                     player.closeInventory();
                     this.plugin.getGuiManager().openColonyConfirmGUI(player, c);
                  });
               } else if (title.contains("属領解放の最終確認")) {
                  ItemStack paper = event.getInventory().getItem(4);
                  if (paper != null) {
                     String cN = PlainTextComponentSerializer.plainText().serialize(paper.getItemMeta().displayName()).replace("対象国:", "").trim();
                     this.plugin.getNationManager().getNationByName(cN).ifPresent(c -> {
                        if (clicked.getType() == Material.LIME_WOOL) {
                           player.closeInventory();
                           this.plugin.getNationManager().releaseColony(player, c.getId());
                        } else if (clicked.getType() == Material.RED_WOOL) {
                           player.closeInventory();
                           this.plugin.getGuiManager().openColonyManagementMenu(player);
                        }
                     });
                  }
               } else if (title.contains("講和条件の選択")) {
                  if (clicked.getType() == Material.GOLD_INGOT) {
                     this.plugin.getTreatyManager().prepareMoneyProposal(player);
                     player.closeInventory();
                  } else if (clicked.getType() == Material.IRON_BARS) {
                     this.plugin.getTreatyManager().startNegotiation(player, 0.0, true);
                     player.closeInventory();
                  }
               } else if (title.contains("提示された条約への回答")) {
                  // 条約の受諾・拒否は国家代表のみ。以前は所属国IDだけを見ていたため一般国民でも回答できた
                  Nation answering = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
                  if (answering == null) {
                     player.closeInventory();
                     player.sendMessage(Component.text("条約への回答は国家代表のみ可能です。", NamedTextColor.RED));
                  } else if (clicked.getType() == Material.LIME_WOOL) {
                     this.plugin.getTreatyManager().executeTreaty(answering.getId(), true);
                     player.closeInventory();
                  } else if (clicked.getType() == Material.RED_WOOL) {
                     this.plugin.getTreatyManager().executeTreaty(answering.getId(), false);
                     player.closeInventory();
                  }
               } else if (title.contains("国民を勧誘する")) {
                  String name = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName()).trim();
                  Player target = Bukkit.getPlayer(name);
                  if (target != null) {
                     player.closeInventory();
                     this.plugin.getNationManager().sendCitizenInvite(player, target);
                  }
               } else if (title.contains("宣戦布告の受諾確認")) {
                  if (clicked.getType() == Material.LIME_WOOL) {
                     this.plugin.getWarManager().acceptWar(player);
                     player.closeInventory();
                  } else if (clicked.getType() == Material.RED_WOOL) {
                     this.plugin.getWarManager().refuseWar(player);
                     player.closeInventory();
                  }
               }
            }
         }
      }
   }

   /**
    * 管理者用の国家操作メニュー（{@link NationGuiHolder.Screen#ADMIN_NATION}）のクリック処理。
    *
    * <p>金額や名前の入力にチャット待ち（awaiting 系 Map）は使わず、コマンドを案内するだけにする。
    * ChatListener は冒頭で解散待ちを無条件に消す作りなので、待ち受けを増やすと巻き添えが出る。
    * クリックでチャット欄にコマンドが入る（suggestCommand）ので、手打ちの負担はほぼ無い。
    */
   private void handleAdminNationClick(InventoryClickEvent event, Player player, int nationId) {
      ItemStack clicked = event.getCurrentItem();
      if (clicked == null || clicked.getType() == Material.AIR) {
         return;
      }

      if (clicked.getType() == Material.BARRIER) {
         player.closeInventory();
         return;
      }

      // 画面を開いたあとに解散されていることがあるので、コマンドを案内する前に生存確認する
      Nation n = this.plugin.getNationManager().getNation(nationId);
      if (n == null) {
         player.closeInventory();
         player.sendMessage(Component.text("対象の国家は既に存在しません。", NamedTextColor.RED));
         return;
      }

      String cmd;
      Component extra = null;
      if (clicked.getType() == Material.GOLD_INGOT) {
         cmd = "/n admin treasury give " + n.getName() + " ";
         extra = Component.text("give のほか take / set も使えます。", NamedTextColor.GRAY);
      } else if (clicked.getType() == Material.EXPERIENCE_BOTTLE) {
         cmd = "/n admin setlevel " + n.getName() + " ";
      } else if (clicked.getType() == Material.PLAYER_HEAD) {
         cmd = "/n admin setleader " + n.getName() + " ";
      } else if (clicked.getType() == Material.TNT) {
         cmd = "/n admin disband " + n.getName();
         extra = Component.text("実行前に必ず mysqldump を取ること。取り消せません。", NamedTextColor.RED);
      } else {
         // slot 4 の情報ブック等。押しても何も起きない
         return;
      }

      player.closeInventory();
      player.sendMessage(
         Component.text("クリックでチャット欄に入力: ", NamedTextColor.YELLOW)
            .append(Component.text(cmd.trim(), NamedTextColor.AQUA).clickEvent(ClickEvent.suggestCommand(cmd)))
      );
      if (extra != null) {
         player.sendMessage(extra);
      }
   }

   /**
    * ロール一覧（{@link NationGuiHolder.Screen#ROLE_LIST}）のクリック処理。
    *
    * <p>ロールの選択は表示名ではなく PDC の role_id で受ける。改名が割り込んでも指す先がずれない。
    */
   private void handleRoleListClick(InventoryClickEvent event, Player player, NationGuiHolder holder) {
      if (!this.guardRoleScreen(player, holder)) {
         return;
      }

      ItemStack clicked = event.getCurrentItem();
      if (clicked == null || clicked.getType() == Material.AIR || !this.isTopSlot(event)) {
         return;
      }

      Integer roleId = this.readRoleId(clicked);
      if (roleId != null) {
         this.plugin.getGuiManager().openRoleEditMenu(player, roleId);
         return;
      }

      int slot = event.getRawSlot();
      if (slot == 8) {
         player.closeInventory();
      } else if (slot == 49) {
         // 作成はロール名の入力が要るので、管理者用画面と同じくコマンドを案内するだけにする
         // （チャット待ちの Map を増やすと ChatListener の巻き添えが出る）。
         if (!this.guardRoleLeader(player)) {
            return;
         }

         player.closeInventory();
         this.sendSuggest(player, "/n role create ");
      } else if (slot == 51) {
         // プリセットは名前の入力が要らないのでその場で作る。
         // createPresets は成功でも文言を返す（null は返らない）ので、そのまま出す。
         if (!this.guardRoleLeader(player)) {
            return;
         }

         String result = this.plugin.getRoleManager().createPresets(holder.getTargetNationId());
         boolean created = result.startsWith("プリセットロールを作成しました");
         player.sendMessage(Component.text(result, created ? NamedTextColor.GREEN : NamedTextColor.RED));
         this.plugin.getGuiManager().openRoleListMenu(player);
      }
      // slot 18（国主の頭）は表示専用。押しても何も起きない
   }

   /**
    * ロール編集（{@link NationGuiHolder.Screen#ROLE_EDIT}）のクリック処理。
    *
    * <p>{@link com.example.nationsystem.managers.RoleManager} の変更系は全て名前で受けるので、
    * holder が持つ role_id から <b>操作の直前に</b>現在名を引き直してから呼ぶ。
    * 画面を開いたあとに改名・削除が割り込んだ場合は引き直しが null になり、安全に失敗する。
    */
   private void handleRoleEditClick(InventoryClickEvent event, Player player, NationGuiHolder holder) {
      if (!this.guardRoleScreen(player, holder)) {
         return;
      }

      ItemStack clicked = event.getCurrentItem();
      if (clicked == null || clicked.getType() == Material.AIR || !this.isTopSlot(event)) {
         return;
      }

      // 戻るだけはロールが消えていても通す（消えていれば一覧に出ないだけ）
      if (event.getRawSlot() == 36) {
         this.plugin.getGuiManager().openRoleListMenu(player);
         return;
      }

      String action = this.readString(clicked, this.plugin.getGuiManager().roleActionKey);
      if (action == null) {
         return;
      }

      int nationId = holder.getTargetNationId();
      NationRole role = this.requireRole(player, holder);
      if (role == null) {
         return;
      }

      switch (action) {
         case "toggle" -> {
            if (!this.guardRoleLeader(player)) {
               return;
            }

            String permName = this.readString(clicked, this.plugin.getGuiManager().permNameKey);
            RolePermission perm = permName == null ? null : RolePermission.fromInput(permName);
            if (perm == null) {
               return;
            }

            // 今 ON なら外す・OFF なら足す。状態は表示ではなく引き直したロールの perms で見る
            boolean has = role.has(perm);
            String error = has
               ? this.plugin.getRoleManager().removePerm(nationId, role.name(), perm)
               : this.plugin.getRoleManager().addPerm(nationId, role.name(), perm);
            if (error != null) {
               player.sendMessage(Component.text(error, NamedTextColor.RED));
            } else if (has) {
               player.sendMessage(Component.text("ロール「" + role.name() + "」から権限「" + perm.jp() + "」を外しました。", NamedTextColor.GREEN));
            } else {
               player.sendMessage(Component.text("ロール「" + role.name() + "」に権限「" + perm.jp() + "」を追加しました。", NamedTextColor.GREEN));
            }

            this.plugin.getGuiManager().openRoleEditMenu(player, role.id());
         }
         case "rename" -> {
            if (!this.guardRoleLeader(player)) {
               return;
            }

            player.closeInventory();
            this.sendSuggest(player, "/n role rename " + role.name() + " ");
         }
         case "priority" -> {
            if (!this.guardRoleLeader(player)) {
               return;
            }

            player.closeInventory();
            this.sendSuggest(player, "/n role priority " + role.name() + " ");
         }
         case "assign" -> this.plugin.getGuiManager().openRoleAssignMenu(player, role.id());
         case "delete" -> this.plugin.getGuiManager().openRoleDeleteConfirm(player, role.id());
         default -> {
         }
      }
   }

   /**
    * ロールの付与（{@link NationGuiHolder.Screen#ROLE_ASSIGN}）のクリック処理。
    *
    * <p>頭は表示名ではなく PDC の member_uuid で受ける。
    */
   private void handleRoleAssignClick(InventoryClickEvent event, Player player, NationGuiHolder holder) {
      if (!this.guardRoleScreen(player, holder)) {
         return;
      }

      ItemStack clicked = event.getCurrentItem();
      if (clicked == null || clicked.getType() == Material.AIR || !this.isTopSlot(event)) {
         return;
      }

      int slot = event.getRawSlot();
      if (slot == 8) {
         player.closeInventory();
         return;
      }

      if (slot == 0) {
         this.plugin.getGuiManager().openRoleEditMenu(player, holder.getTargetRoleId());
         return;
      }

      String uuidText = this.readString(clicked, this.plugin.getGuiManager().memberUuidKey);
      if (uuidText == null) {
         return;
      }

      UUID target;
      try {
         target = UUID.fromString(uuidText);
      } catch (IllegalArgumentException e) {
         return;
      }

      if (!this.guardRoleLeader(player)) {
         return;
      }

      int nationId = holder.getTargetNationId();
      NationRole role = this.requireRole(player, holder);
      if (role == null) {
         return;
      }

      // 割当は「この画面のロールと一致するか」だけで見る。getRoleAssignments には
      // 存在しないロールを指す孤児の role_id も混ざるが、一致比較なら影響を受けない。
      Map<UUID, Integer> assignments = this.plugin.getRoleManager().getRoleAssignments(nationId);
      Integer current = assignments.get(target);
      boolean assigned = current != null && current.intValue() == role.id();
      String name = this.memberName(target);
      String error = assigned
         ? this.plugin.getRoleManager().unassignRole(nationId, target)
         : this.plugin.getRoleManager().assignRole(nationId, target, role.name());
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
      } else if (assigned) {
         player.sendMessage(Component.text(name + " のロールを解除しました。", NamedTextColor.GREEN));
      } else {
         player.sendMessage(Component.text(name + " にロール「" + role.name() + "」を付与しました。", NamedTextColor.GREEN));
      }

      this.plugin.getGuiManager().openRoleAssignMenu(player, role.id());
   }

   /** ロール削除の最終確認（{@link NationGuiHolder.Screen#ROLE_DELETE_CONFIRM}）のクリック処理。 */
   private void handleRoleDeleteConfirmClick(InventoryClickEvent event, Player player, NationGuiHolder holder) {
      if (!this.guardRoleScreen(player, holder)) {
         return;
      }

      ItemStack clicked = event.getCurrentItem();
      if (clicked == null || clicked.getType() == Material.AIR || !this.isTopSlot(event)) {
         return;
      }

      int slot = event.getRawSlot();
      if (slot == 15 && clicked.getType() == Material.RED_WOOL) {
         this.plugin.getGuiManager().openRoleEditMenu(player, holder.getTargetRoleId());
         return;
      }

      if (slot != 11 || clicked.getType() != Material.LIME_WOOL) {
         return;
      }

      if (!this.guardRoleLeader(player)) {
         return;
      }

      NationRole role = this.requireRole(player, holder);
      if (role == null) {
         return;
      }

      String error = this.plugin.getRoleManager().deleteRole(holder.getTargetNationId(), role.name());
      if (error != null) {
         player.sendMessage(Component.text(error, NamedTextColor.RED));
      } else {
         player.sendMessage(Component.text("ロール「" + role.name() + "」を削除しました。所属していた国民は無役になりました。", NamedTextColor.GREEN));
      }

      this.plugin.getGuiManager().openRoleListMenu(player);
   }

   /**
    * 宣戦対象の選択（{@link NationGuiHolder.Screen#WAR_TARGET_SELECT}）のクリック処理。
    *
    * <p>国を選んでもまだ何も送られない。次のルール設定画面で確定したときに初めて
    * 提案（または事由による宣戦）が飛ぶ。
    */
   private void handleWarTargetSelectClick(InventoryClickEvent event, Player player) {
      ItemStack clicked = event.getCurrentItem();
      if (clicked == null || clicked.getType() == Material.AIR || !this.isTopSlot(event)) {
         return;
      }

      if (clicked.getType() != Material.RED_BANNER) {
         return;
      }

      String name = PlainTextComponentSerializer.plainText().serialize(clicked.getItemMeta().displayName()).trim();
      this.plugin.getNationManager().getNationByName(name).ifPresent(target -> this.plugin.getGuiManager().openWarDeclareRulesMenu(player, target.getId()));
   }

   /**
    * 宣戦ルール設定（{@link NationGuiHolder.Screen#WAR_DECLARE_RULES}）のクリック処理。
    *
    * <p>操作は表示名や Material ではなく PDC の war_action で受ける。トグルのたびに
    * 画面を作り直すので、見た目（LIME_DYE / GRAY_DYE）で分岐すると ON/OFF で分岐先が変わってしまう。
    * 選べない項目はガラス板（PDC なし）として置かれるため、ここには届かない。
    */
   private void handleWarDeclareRulesClick(InventoryClickEvent event, Player player, NationGuiHolder holder) {
      ItemStack clicked = event.getCurrentItem();
      if (clicked == null || clicked.getType() == Material.AIR || !this.isTopSlot(event)) {
         return;
      }

      String action = this.readString(clicked, this.plugin.getGuiManager().warActionKey);
      if (action == null) {
         return;
      }

      int targetNationId = holder.getTargetNationId();
      GUIManager.WarRulesDraft draft = this.plugin.getGuiManager().getWarRulesDraft(player.getUniqueId());
      if (draft == null || draft.targetNationId != targetNationId) {
         // 確定済みの画面を開き直した等で下書きが無い。作り直して見せるだけで、何も送らない
         this.plugin.getGuiManager().openWarDeclareRulesMenu(player, targetNationId);
         return;
      }

      switch (action) {
         case "victory_core" -> draft.victory = WarRules.VictoryCondition.CORE;
         case "victory_occupation" -> draft.victory = WarRules.VictoryCondition.OCCUPATION;
         case "toggle_protection" -> draft.protectionOff = !draft.protectionOff;
         case "toggle_looting" -> draft.lootingAllowed = !draft.lootingAllowed;
         // 演習モードは 2026-08-08 に撤去（GUI に項目が無いので通常は到達しない。保険で常に false）
         case "toggle_practice" -> draft.practiceMode = false;
         case "toggle_keepinv" -> draft.keepInventory = !draft.keepInventory;
         case "max_combatants" -> draft.maxCombatants = switch (draft.maxCombatants) {
            case 0 -> 8;
            case 8 -> 5;
            case 5 -> 3;
            default -> 0;
         };
         case "start_6" -> draft.startHours = 6;
         case "start_12" -> draft.startHours = 12;
         case "start_24" -> draft.startHours = 24;
         case "start_48" -> draft.startHours = 48;
         case "start_now" -> draft.startHours = null;
         // 数値ルール5項目（1.6）。左クリック +step / 右クリック −step。min / max で止まる（ループしない）。
         // 事由戦・コア破壊でのグレー枠はガラス板（PDC なし）なのでここには届かない
         case "rule_flag_capture" -> draft.flagCaptureSeconds = this.stepRuleValue(
            event, draft.flagCaptureSeconds, this.plugin.getConfigManager().warLimitFlagCaptureSeconds
         );
         case "rule_combat_minutes" -> draft.combatMinutes = this.stepRuleValue(
            event, draft.combatMinutes, this.plugin.getConfigManager().warLimitCombatMinutes
         );
         case "rule_flag_max" -> draft.flagMaxActive = this.stepRuleValue(
            event, draft.flagMaxActive, this.plugin.getConfigManager().warLimitFlagMaxActive
         );
         case "rule_flag_cooldown" -> draft.flagCooldownSeconds = this.stepRuleValue(
            event, draft.flagCooldownSeconds, this.plugin.getConfigManager().warLimitFlagCooldownSeconds
         );
         case "rule_occupation" -> {
            if (event.isShiftClick()) {
               // シフトクリックは割合 ⇔ 定数のモード切替。値はモードごとに下書きへ残っている
               draft.occupationMode = draft.occupationMode == WarRules.OccupationRequirement.Mode.RATIO
                  ? WarRules.OccupationRequirement.Mode.CONSTANT
                  : WarRules.OccupationRequirement.Mode.RATIO;
            } else if (draft.occupationMode == WarRules.OccupationRequirement.Mode.RATIO) {
               draft.occupationRatioPercent = this.stepRuleValue(
                  event, draft.occupationRatioPercent, this.plugin.getConfigManager().warLimitOccupationRatioPercent
               );
            } else {
               draft.occupationConstant = this.stepRuleValue(
                  event, draft.occupationConstant, this.plugin.getConfigManager().warLimitOccupationConstant
               );
            }
         }
         case "cancel" -> {
            this.plugin.getGuiManager().clearWarRulesDraft(player.getUniqueId());
            player.closeInventory();
            return;
         }
         case "confirm" -> {
            this.confirmWarDeclare(player, draft, targetNationId);
            return;
         }
         default -> {
            return;
         }
      }

      // トグル・選択はここに落ちてくる。書き換えた下書きで画面を作り直す
      this.plugin.getGuiManager().openWarDeclareRulesMenu(player, targetNationId);
   }

   /**
    * 数値ルールの1段階の増減（1.6）。左クリックで +step、右クリックで −step。
    * min / max で止まり、ループしない。左右以外のクリック（中クリック等）は何もしない。
    */
   private int stepRuleValue(InventoryClickEvent event, int current, ConfigManager.RuleLimit limit) {
      if (event.isLeftClick()) {
         return limit.clamp(current + limit.step);
      }

      if (event.isRightClick()) {
         return limit.clamp(current - limit.step);
      }

      return current;
   }

   /**
    * 宣戦ルールの確定。下書きを {@link WarRules} に固めて、事由の有無で
    * 一方的宣戦（declareWithCasus）か提案（proposeWar）に分ける。
    *
    * <p>資格（代表か・宣戦権限か・戦争中でないか等）の検査はすべて WarManager 側にある。
    * ここで前置チェックすると判定が二重になるので、返ってきたエラーを表示するだけにする
    * （国家管理メニューのレベルアップと同じ考え方）。
    */
   private void confirmWarDeclare(Player player, GUIManager.WarRulesDraft draft, int targetNationId) {
      Nation target = this.plugin.getNationManager().getNation(targetNationId);
      if (target == null) {
         this.plugin.getGuiManager().clearWarRulesDraft(player.getUniqueId());
         player.closeInventory();
         player.sendMessage(Component.text("対象の国家は既に存在しません。", NamedTextColor.RED));
         return;
      }

      int myNationId = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (myNationId == -1) {
         this.plugin.getGuiManager().clearWarRulesDraft(player.getUniqueId());
         player.closeInventory();
         player.sendMessage(Component.text("国家に所属していません。", NamedTextColor.RED));
         return;
      }

      // 画面を開いてから事由が消費・付与されていることがある。ボタンの表示（一方的/提案）と
      // 実際に呼ぶ経路がずれたまま送らないよう、変わっていたら画面を作り直して見せ直す
      boolean casusNow = this.plugin.getCasusBelliManager().hasUsable(myNationId, targetNationId);
      if (casusNow != draft.casus) {
         player.sendMessage(Component.text("事由の状態が変わりました。内容を確認してからもう一度確定してください。", NamedTextColor.YELLOW));
         this.plugin.getGuiManager().openWarDeclareRulesMenu(player, targetNationId);
         return;
      }

      // 「今から何時間後か」から実際の開戦日時を出すのは WarManager の責務。
      // ここで LocalDateTime.now() を使ってはいけない —— 本番コンテナは UTC なので、
      // それだと 19〜23時 の枠が日本時間の午前4〜8時になる（2026-08-10 の不具合）。
      String scheduledStart = this.plugin.getWarManager().computeScheduledStart(draft.startHours);
      // 賠償上限（敗戦国庫30%換算）は開戦処理側で確定する。GUI では扱わないので 0 を渡す。
      // 数値ルール5項目の limits への丸め（と事由戦での既定値固定）は WarManager 側が行う
      WarRules rules = new WarRules(
         draft.victory,
         draft.protectionOff,
         !casusNow && draft.lootingAllowed,
         draft.maxCombatants,
         scheduledStart,
         0L,
         draft.practiceMode,
         draft.flagCaptureSeconds,
         draft.combatMinutes,
         draft.flagMaxActive,
         draft.flagCooldownSeconds,
         new WarRules.OccupationRequirement(draft.occupationMode, draft.occupationValue()),
         draft.keepInventory
      );
      List<String> errors = casusNow
         ? this.plugin.getWarManager().declareWithCasus(player, target.getName(), rules)
         : this.plugin.getWarManager().proposeWar(player, target.getName(), rules);
      if (errors.isEmpty()) {
         // 成立・提案送信の告知は WarManager 側が行う。下書きはもう使わない
         this.plugin.getGuiManager().clearWarRulesDraft(player.getUniqueId());
         player.closeInventory();
      } else {
         // 下書きは残す。直せる項目（開戦日時など）ならそのまま設定し直せる
         player.closeInventory();

         for (String error : errors) {
            player.sendMessage(Component.text(error, NamedTextColor.RED));
         }
      }
   }

   /**
    * 宣戦提案の確認（{@link NationGuiHolder.Screen#WAR_PROPOSAL_REVIEW}）のクリック処理。
    *
    * <p>提案の中身はアイテムに埋めていない。承諾・拒否とも WarManager が
    * 「その時点で届いている提案」を引き直して処理するので、画面を開いたあとに
    * 提案が失効・差し替えになっていても、古い表示のまま別の提案に回答することはない。
    */
   private void handleWarProposalReviewClick(InventoryClickEvent event, Player player) {
      ItemStack clicked = event.getCurrentItem();
      if (clicked == null || clicked.getType() == Material.AIR || !this.isTopSlot(event)) {
         return;
      }

      int slot = event.getRawSlot();
      if (slot == 29 && clicked.getType() == Material.LIME_WOOL) {
         player.closeInventory();
         if (!this.plugin.getWarManager().acceptProposal(player)) {
            player.sendMessage(Component.text("承諾できませんでした。提案が失効したか、既に処理された可能性があります。", NamedTextColor.RED));
         }
      } else if (slot == 33 && clicked.getType() == Material.RED_WOOL) {
         player.closeInventory();
         if (!this.plugin.getWarManager().refuseProposal(player)) {
            player.sendMessage(Component.text("拒否できませんでした。提案が失効したか、既に処理された可能性があります。", NamedTextColor.RED));
         }
      }
   }

   /**
    * ロール管理4画面すべてのクリックの冒頭で呼ぶ生存確認。
    *
    * <p>管理者用画面（{@link #handleAdminNationClick}）と同じ考え方で、
    * 画面を開いたあとに前提が変わっていることがあるためクリックのたびに見る。
    * ここで見るのは全クリックに共通する2つだけ。
    * <ul>
    *   <li>機能フラグ（features.nation-roles）が切られた</li>
    *   <li>脱退・除名・解散で対象国の国民でなくなった</li>
    * </ul>
    *
    * <p>代表かどうか（{@link #guardRoleLeader}）は変更系のクリックだけ、
    * ロールの存在（{@link #requireRole}）はロールを指す画面だけで見る。
    *
    * <p><b>文言は {@link com.example.nationsystem.commands.RoleCommand#handle} と一字一句同じにすること。</b>
    * GUI とコマンドで同じ拒否理由の言い方が割れると、どちらが効いたのか切り分けられなくなる。
    *
    * @return 続行してよければ true
    */
   private boolean guardRoleScreen(Player player, NationGuiHolder holder) {
      // RoleCommand.handle の「機能フラグOFF」と同じ文言
      if (!this.plugin.getRoleManager().isEnabled()) {
         player.closeInventory();
         player.sendMessage(Component.text("この機能は現在無効です。", NamedTextColor.RED));
         return false;
      }

      // RoleCommand.handle の「未所属」と同じ文言。
      // holder 側が -1（対象国を載せ忘れた画面）のときも、無所属と一致してしまわないよう弾く。
      int nationId = holder.getTargetNationId();
      if (nationId == -1 || this.plugin.getNationManager().getPlayerNationId(player.getUniqueId()) != nationId) {
         player.closeInventory();
         player.sendMessage(Component.text("国家に所属していません。", NamedTextColor.RED));
         return false;
      }

      return true;
   }

   /**
    * 変更系のクリックの直前だけ呼ぶ代表確認。画面を開いたあとの代表交代を拾う。
    *
    * <p>判定の形も文言も {@link com.example.nationsystem.commands.RoleCommand#handle} に合わせてある。
    * 所属国の一致は {@link #guardRoleScreen} が見ているので、ここは代表かどうかだけを見る。
    *
    * @return 続行してよければ true
    */
   private boolean guardRoleLeader(Player player) {
      if (this.plugin.getNationManager().getNationByLeader(player.getUniqueId()) != null) {
         return true;
      }

      // RoleCommand.handle の「管理系サブコマンドを代表以外が叩いた」と同じ文言
      player.closeInventory();
      player.sendMessage(Component.text("ロールの管理は国家代表のみ可能です。", NamedTextColor.RED));
      return false;
   }

   /**
    * holder の role_id から現在のロールを引き直す。
    *
    * <p>他鯖・コマンドで消されていれば null になるので、一覧に戻して知らせる。
    * 変更系 API は名前で受けるため、ここで引いた {@code name()} をそのまま渡すこと。
    *
    * @return 現在のロール。無ければ null
    */
   private NationRole requireRole(Player player, NationGuiHolder holder) {
      NationRole role = this.plugin.getRoleManager().getRoleById(holder.getTargetNationId(), holder.getTargetRoleId());
      if (role == null) {
         this.plugin.getGuiManager().openRoleListMenu(player);
         player.sendMessage(Component.text("そのロールは既に存在しません。", NamedTextColor.RED));
      }

      return role;
   }

   /**
    * クリックされたのがGUI側（上のインベントリ）のマスか。
    *
    * <p>ロール管理の画面はスロット番号で分岐するので、これを見ないと
    * プレイヤー自身のインベントリの同じ番号を押したときに誤爆する
    * （{@link #onInventoryDrag} と同じ見方）。
    */
   private boolean isTopSlot(InventoryClickEvent event) {
      int raw = event.getRawSlot();
      return raw >= 0 && raw < event.getView().getTopInventory().getSize();
   }

   /** アイテムに埋めた role_id。無ければ null。 */
   private Integer readRoleId(ItemStack item) {
      if (item == null || !item.hasItemMeta()) {
         return null;
      }

      PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
      return pdc.get(this.plugin.getGuiManager().roleIdKey, PersistentDataType.INTEGER);
   }

   /** アイテムに埋めた文字列。無ければ null。 */
   private String readString(ItemStack item, NamespacedKey key) {
      if (item == null || !item.hasItemMeta()) {
         return null;
      }

      PersistentDataContainer pdc = item.getItemMeta().getPersistentDataContainer();
      return pdc.get(key, PersistentDataType.STRING);
   }

   /** 表示用の国民名。名前が引けないときは UUID をそのまま出す。 */
   private String memberName(UUID uuid) {
      String name = Bukkit.getOfflinePlayer(uuid).getName();
      return name != null ? name : uuid.toString();
   }

   /** コマンドを案内する。管理者用画面（{@link #handleAdminNationClick}）と同じ見た目に揃える。 */
   private void sendSuggest(Player player, String cmd) {
      player.sendMessage(
         Component.text("クリックでチャット欄に入力: ", NamedTextColor.YELLOW)
            .append(Component.text(cmd.trim(), NamedTextColor.AQUA).clickEvent(ClickEvent.suggestCommand(cmd)))
      );
   }
}

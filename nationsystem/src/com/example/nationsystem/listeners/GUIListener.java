package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.api.EconomyHook;
import com.example.nationsystem.gui.NationGuiHolder;
import com.example.nationsystem.models.Alliance;
import com.example.nationsystem.models.Nation;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemStack;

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
                        Nation leaderNation = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
                        if (leaderNation == null) {
                           player.sendMessage(Component.text("国庫からの引き出しは国家代表（リーダー）のみ可能です。", NamedTextColor.RED));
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
                     player.closeInventory();
                     this.plugin.getNationManager().pendingFoundingLocations.remove(player.getUniqueId());
                     player.getInventory().addItem(new ItemStack[]{this.plugin.getGuiManager().getFoundingBeacon()});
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
}

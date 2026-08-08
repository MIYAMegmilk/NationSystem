package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Alliance;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.RolePermission;
import com.example.nationsystem.models.War;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.bossbar.BossBar.Color;
import net.kyori.adventure.bossbar.BossBar.Overlay;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.title.Title.Times;
import org.bukkit.Bukkit;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.FireworkEffect.Type;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

public class WarManager {
   private final NationPlugin plugin;
   private final Map<Integer, War> activeWars = new ConcurrentHashMap<>();
   private final Map<UUID, Integer> coreEntities = new ConcurrentHashMap<>();
   private final Map<Integer, Integer> pendingRequests = new ConcurrentHashMap<>();
   private final Map<Integer, Set<Integer>> pendingReinforcementRequests = new ConcurrentHashMap<>();

   public WarManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.startWarTick();
      this.cleanupAllCores();
   }

   public void requestWar(Player attP, String defN) {
      NationManager nations = this.plugin.getNationManager();
      Nation att = nations.getNation(nations.getPlayerNationId(attP.getUniqueId()));
      if (att == null) {
         attP.sendMessage(Component.text("国家に所属していません。", NamedTextColor.RED));
      } else if (!this.plugin.getRoleManager().hasPermissionFresh(attP.getUniqueId(), att.getId(), RolePermission.WAR_DECLARE)) {
         // 機能フラグ OFF のときの「代表のみ」への切り戻しは判定関数の中で行われるので、ここでは分岐しない。
         attP.sendMessage(Component.text("宣戦布告の権限がありません。", NamedTextColor.RED));
      } else if (att.getParentNationId() == -1) {
         this.plugin
            .getNationManager()
            .getNationByName(defN)
            .ifPresentOrElse(
               def -> {
                  if (att.getId() != def.getId() && def.getParentNationId() == -1) {
                     if (def.getImmuneUntil() != null && LocalDateTime.now().isBefore(def.getImmuneUntil())) {
                        attP.sendMessage(Component.text("保護期間中です。", NamedTextColor.RED));
                     } else if (!this.activeWars.containsKey(att.getId()) && !this.activeWars.containsKey(def.getId())) {
                        double fee = this.plugin.getConfigManager().warDeclareCost;
                        // キャッシュの残高は他鯖の入出金で古いことがあるので、DB の最新値で判定する（lost update 対策）
                        Nation attNow = this.plugin.getNationManager().reloadNation(att.getId());
                        if (attNow == null) {
                           attP.sendMessage(Component.text("国が見つかりません。", NamedTextColor.RED));
                        } else if (attNow.getBalance() < fee) {
                           attP.sendMessage(Component.text("国庫資金不足！", NamedTextColor.RED));
                        } else if (!this.plugin.getNationManager().applyBalanceDelta(att.getId(), -fee)) {
                           // 引き落とせなかったら申請自体を成立させない（費用なしで宣戦だけ通さない）
                           attP.sendMessage(Component.text("布告費用の処理に失敗しました。時間をおいて再度お試しください。", NamedTextColor.RED));
                        } else {
                           this.pendingRequests.put(def.getId(), att.getId());
                           attP.sendMessage(Component.text("[戦争] " + def.getName() + " へ宣戦布告を申請しました。", NamedTextColor.GREEN));
                           Player defL = Bukkit.getPlayer(def.getLeaderUUID());
                           if (defL != null) {
                              defL.sendMessage(
                                 Component.text("【警告】 " + att.getName() + " から宣戦布告が届きました！機密情報ファイルから回答してください。", NamedTextColor.RED)
                                    .decorate(TextDecoration.BOLD)
                              );
                              defL.playSound(defL.getLocation(), Sound.ENTITY_WITHER_SPAWN, 1.0F, 1.0F);
                           }
                        }
                     }
                  }
               },
               () -> attP.sendMessage(Component.text("国が見つかりません。", NamedTextColor.RED))
            );
      } else {
         attP.sendMessage(Component.text("属領は宣戦布告できません。", NamedTextColor.RED));
      }
   }

   public void acceptWar(Player defL) {
      Nation def = this.plugin.getNationManager().getNationByLeader(defL.getUniqueId());
      if (def != null) {
         Integer attId = this.pendingRequests.remove(def.getId());
         if (attId != null) {
            War war = new War(0, attId, def.getId(), this.plugin.getConfigManager().warCoreHealth);
            war.setPrepBossBar(BossBar.bossBar((Component)Component.text("開戦準備中...", NamedTextColor.YELLOW), 1.0F, Color.YELLOW, Overlay.PROGRESS));
            this.activeWars.put(attId, war);
            this.activeWars.put(def.getId(), war);
            Bukkit.broadcast(
               Component.text("【戦争確定】 ", NamedTextColor.RED)
                  .append(Component.text(this.plugin.getNationManager().getNation(attId).getName() + " vs " + def.getName(), NamedTextColor.WHITE))
            );
         }
      }
   }

   public void refuseWar(Player defL) {
      Nation n = this.plugin.getNationManager().getNationByLeader(defL.getUniqueId());
      if (n != null) {
         this.pendingRequests.remove(n.getId());
      }
   }

   public void startIndependenceWar(Nation colony, Nation suzerain) {
      War war = new War(0, colony.getId(), suzerain.getId(), this.plugin.getConfigManager().warCoreHealth);
      war.setPrepBossBar(BossBar.bossBar(Component.text("独立戦争 準備中...", NamedTextColor.RED).decorate(TextDecoration.BOLD), 1.0F, Color.RED, Overlay.PROGRESS));
      this.activeWars.put(colony.getId(), war);
      this.activeWars.put(suzerain.getId(), war);
      Bukkit.broadcast(Component.text("【独立宣言】 ", NamedTextColor.RED).append(Component.text(colony.getName() + " が宗主国に反旗を翻しました！", NamedTextColor.WHITE)));
   }

   public void requestReinforcement(Player leader, String targetName) {
      Nation myNation = this.plugin.getNationManager().getNationByLeader(leader.getUniqueId());
      if (myNation != null) {
         War war = this.getWarAsMember(myNation.getId());
         if (war != null && war.getStatus() != War.WarStatus.ENDED) {
            Integer allianceId = this.plugin.getAllianceManager().getNationAllianceId(myNation.getId());
            if (allianceId == null) {
               leader.sendMessage(Component.text("連合に加入していないため、援軍要請はできません。", NamedTextColor.RED));
            } else {
               Alliance alliance = this.plugin.getAllianceManager().getAlliance(allianceId);
               this.plugin.getNationManager().getNationByName(targetName).ifPresentOrElse(target -> {
                  if (target.getId() != myNation.getId()) {
                     if (!alliance.getMemberNationIds().contains(target.getId())) {
                        leader.sendMessage(Component.text("同じ連合の加盟国ではありません。", NamedTextColor.RED));
                     } else if (this.getWarAsMember(target.getId()) != null) {
                        leader.sendMessage(Component.text("対象国は既に別の戦争に参加しています。", NamedTextColor.RED));
                     } else {
                        this.pendingReinforcementRequests.computeIfAbsent(target.getId(), k -> ConcurrentHashMap.newKeySet()).add(myNation.getId());
                        leader.sendMessage(Component.text("[援軍] " + target.getName() + " に援軍要請を送信しました。", NamedTextColor.GREEN));
                        Player targetL = Bukkit.getPlayer(target.getLeaderUUID());
                        if (targetL != null) {
                           targetL.sendMessage(Component.text("[援軍] 連合加盟国の " + myNation.getName() + " から援軍要請が届きました！機密情報ファイルから確認してください。", NamedTextColor.GOLD));
                        }
                     }
                  }
               }, () -> leader.sendMessage(Component.text("対象の国が見つかりません。", NamedTextColor.RED)));
            }
         } else {
            leader.sendMessage(Component.text("現在戦争中ではないため、援軍要請はできません。", NamedTextColor.RED));
         }
      }
   }

   public void acceptReinforcement(Player targetL, int requesterId) {
      Nation targetNation = this.plugin.getNationManager().getNationByLeader(targetL.getUniqueId());
      if (targetNation != null) {
         Set<Integer> requests = this.pendingReinforcementRequests.get(targetNation.getId());
         if (requests != null && requests.contains(requesterId)) {
            requests.remove(requesterId);
            Nation requester = this.plugin.getNationManager().getNation(requesterId);
            if (requester != null) {
               War war = this.getWarAsMember(requesterId);
               if (war != null && war.getStatus() != War.WarStatus.ENDED) {
                  if (this.getWarAsMember(targetNation.getId()) != null) {
                     targetL.sendMessage(Component.text("あなたは既に別の戦争に参加しています。", NamedTextColor.RED));
                  } else {
                     if (war.getAttackerId() == requesterId) {
                        war.getAttackerHelpers().add(targetNation.getId());
                     } else {
                        if (war.getDefenderId() != requesterId) {
                           return;
                        }

                        war.getDefenderHelpers().add(targetNation.getId());
                     }

                     this.activeWars.put(targetNation.getId(), war);
                     Component reqMsg = Component.text("[援軍] " + targetNation.getName() + " が我々の援軍要請を承諾し、参戦しました！", NamedTextColor.GREEN);
                     Component targetMsg = Component.text("[援軍] 我々は " + requester.getName() + " の援軍要請を承諾し、参戦しました！", NamedTextColor.GREEN);

                     for (Player p : Bukkit.getOnlinePlayers()) {
                        if (this.plugin.getNationManager().isPlayerInNation(p, requesterId)) {
                           p.sendMessage(reqMsg);
                        } else if (this.plugin.getNationManager().isPlayerInNation(p, targetNation.getId())) {
                           p.sendMessage(targetMsg);
                        }
                     }
                  }
               } else {
                  targetL.sendMessage(Component.text("要請元の戦争は既に終了しているか存在しません。", NamedTextColor.RED));
               }
            }
         }
      }
   }

   public void refuseReinforcement(Player targetL, int requesterId) {
      Nation targetNation = this.plugin.getNationManager().getNationByLeader(targetL.getUniqueId());
      if (targetNation != null) {
         Set<Integer> requests = this.pendingReinforcementRequests.get(targetNation.getId());
         if (requests != null && requests.contains(requesterId)) {
            requests.remove(requesterId);
            targetL.sendMessage(Component.text("援軍要請を拒否しました。", NamedTextColor.YELLOW));
            Nation req = this.plugin.getNationManager().getNation(requesterId);
            if (req != null) {
               Player reqL = Bukkit.getPlayer(req.getLeaderUUID());
               if (reqL != null) {
                  reqL.sendMessage(Component.text("[援軍] " + targetNation.getName() + " は我々の援軍要請を拒否しました。", NamedTextColor.RED));
               }
            }
         }
      }
   }

   public void damageCore(Player p, int id, double d) {
      War war = this.activeWars.get(id);
      if (war != null && war.getStatus() == War.WarStatus.ACTIVE) {
         double cur;
         if (id == war.getDefenderId()) {
            war.setDefenderCoreHealth(war.getDefenderCoreHealth() - d);
            cur = war.getDefenderCoreHealth();
         } else {
            war.setAttackerCoreHealth(war.getAttackerCoreHealth() - d);
            cur = war.getAttackerCoreHealth();
         }

         this.updateAllBars(war);
         p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_LAND, 0.5F, 1.5F);
         if (cur <= 0.0) {
            this.endWar(war, id);
         }
      }
   }

   public void updateAllBars(War war) {
      float attP = (float)(war.getAttackerCoreHealth() / war.getMaxHealth());
      float defP = (float)(war.getDefenderCoreHealth() / war.getMaxHealth());
      if (war.getAttackerOwnBar() != null) {
         war.getAttackerOwnBar().progress(Math.max(0.0F, attP));
      }

      if (war.getAttackerEnemyBar() != null) {
         war.getAttackerEnemyBar().progress(Math.max(0.0F, defP));
      }

      if (war.getDefenderOwnBar() != null) {
         war.getDefenderOwnBar().progress(Math.max(0.0F, defP));
      }

      if (war.getDefenderEnemyBar() != null) {
         war.getDefenderEnemyBar().progress(Math.max(0.0F, attP));
      }
   }

   public void endWar(War war, int loserId) {
      int winnerId = war.getAttackerId() == loserId ? war.getDefenderId() : war.getAttackerId();
      Nation winner = this.plugin.getNationManager().getNation(winnerId);
      Nation loser = this.plugin.getNationManager().getNation(loserId);
      this.spawnVictoryEffects(winner, loser);
      this.plugin.getNationManager().addWarWin(winnerId);
      this.cleanupAllCores();
      this.hideBars(war);
      List<Integer> loserHelpers = loserId == war.getAttackerId() ? war.getAttackerHelpers() : war.getDefenderHelpers();
      this.activeWars.remove(war.getAttackerId());
      this.activeWars.remove(war.getDefenderId());

      for (int helperId : war.getAttackerHelpers()) {
         this.activeWars.remove(helperId);
      }

      for (int helperId : war.getDefenderHelpers()) {
         this.activeWars.remove(helperId);
      }

      if (winner.getParentNationId() == loser.getId()) {
         // 独立の後始末は非金銭フィールド（parent_nation_id / colonized_at / immune_until）だけなので saveNationState で書く
         winner.setParentNationId(-1);
         winner.setColonizedAt(null);
         winner.setImmuneUntil(LocalDateTime.now().plusMinutes(this.plugin.getConfigManager().indepProtectionMinutes));
         this.plugin.getNationManager().saveNationState(winner);
         Bukkit.broadcast(Component.text("【独立達成】 ", NamedTextColor.GOLD).append(Component.text(winner.getName() + " は独立を勝ち取りました！", NamedTextColor.WHITE)));
      } else if (loser.getParentNationId() == winner.getId()) {
         Bukkit.broadcast(Component.text("【独立失敗】 ", NamedTextColor.RED).append(Component.text(loser.getName() + " の反乱は鎮圧されました。", NamedTextColor.WHITE)));
      } else {
         this.plugin.getTreatyManager().addPendingWin(winnerId, loserId, loserHelpers);
      }
   }

   private void spawnVictoryEffects(Nation winner, Nation loser) {
      Title winT = Title.title(
         Component.text("★ VICTORY ★", NamedTextColor.GOLD).decorate(TextDecoration.BOLD),
         Component.text("勝利しました！", NamedTextColor.WHITE),
         Times.times(Duration.ofMillis(500L), Duration.ofMillis(5000L), Duration.ofMillis(1000L))
      );
      Title loseT = Title.title(
         Component.text("☠ DEFEAT ☠", NamedTextColor.DARK_RED).decorate(TextDecoration.BOLD),
         Component.text("国家が陥落しました...", NamedTextColor.WHITE),
         Times.times(Duration.ofMillis(500L), Duration.ofMillis(5000L), Duration.ofMillis(1000L))
      );

      for (Player p : Bukkit.getOnlinePlayers()) {
         if (this.plugin.getNationManager().isPlayerInNation(p, winner.getId())) {
            p.showTitle(winT);
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0F, 1.0F);
         } else if (this.plugin.getNationManager().isPlayerInNation(p, loser.getId())) {
            p.showTitle(loseT);
            p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 100, 1));
         }
      }

      this.spawnFireworks(loser.getCoreLocation());
   }

   private void spawnFireworks(Location loc) {
      Firework fw = (Firework)loc.getWorld().spawnEntity(loc.clone().add(0.5, 1.0, 0.5), EntityType.FIREWORK_ROCKET);
      FireworkMeta m = fw.getFireworkMeta();
      m.addEffect(FireworkEffect.builder().withColor(org.bukkit.Color.YELLOW, org.bukkit.Color.RED).with(Type.BALL_LARGE).build());
      fw.setFireworkMeta(m);
   }

   private void startWarTick() {
      Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
         for (War war : this.activeWars.values()) {
            this.updateBossBarVisibility(war);
            if (war.getStatus() == War.WarStatus.PREPARING) {
               long elap = System.currentTimeMillis() - war.getStartTime();
               long tot = this.plugin.getConfigManager().warPrepMinutes * 60000L;
               if (elap >= tot) {
                  this.startActiveWar(war);
               } else if (war.getPrepBossBar() != null) {
                  war.getPrepBossBar().progress(Math.max(0.0F, (float)(tot - elap) / (float)tot));
               }
            }
         }
      }, 20L, 20L);
   }

   private void updateBossBarVisibility(War war) {
      for (Player p : Bukkit.getOnlinePlayers()) {
         boolean isAtt = this.plugin.getNationManager().isPlayerInNation(p, war.getAttackerId());
         boolean isDef = this.plugin.getNationManager().isPlayerInNation(p, war.getDefenderId());
         int playerNationId = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
         boolean isAttHelper = war.getAttackerHelpers().contains(playerNationId);
         boolean isDefHelper = war.getDefenderHelpers().contains(playerNationId);
         if (war.getStatus() == War.WarStatus.PREPARING) {
            if (!isAtt && !isDef && !isAttHelper && !isDefHelper) {
               p.hideBossBar(war.getPrepBossBar());
            } else {
               p.showBossBar(war.getPrepBossBar());
            }
         } else if (war.getStatus() == War.WarStatus.ACTIVE) {
            if (war.getPrepBossBar() != null) {
               p.hideBossBar(war.getPrepBossBar());
            }

            if (isAtt || isAttHelper) {
               p.showBossBar(war.getAttackerOwnBar());
               p.showBossBar(war.getAttackerEnemyBar());
            } else if (isDef || isDefHelper) {
               p.showBossBar(war.getDefenderOwnBar());
               p.showBossBar(war.getDefenderEnemyBar());
            }
         }
      }
   }

   private void startActiveWar(War war) {
      if (war.getStatus() == War.WarStatus.PREPARING) {
         war.setStatus(War.WarStatus.ACTIVE);
         Nation att = this.plugin.getNationManager().getNation(war.getAttackerId());
         Nation def = this.plugin.getNationManager().getNation(war.getDefenderId());
         war.setAttackerOwnBar(BossBar.bossBar(Component.text("自軍コア", NamedTextColor.BLUE).decorate(TextDecoration.BOLD), 1.0F, Color.BLUE, Overlay.PROGRESS));
         war.setAttackerEnemyBar(
            BossBar.bossBar(Component.text("敵軍「" + def.getName() + "」", NamedTextColor.RED).decorate(TextDecoration.BOLD), 1.0F, Color.RED, Overlay.NOTCHED_10)
         );
         war.setDefenderOwnBar(BossBar.bossBar(Component.text("自軍コア", NamedTextColor.BLUE).decorate(TextDecoration.BOLD), 1.0F, Color.BLUE, Overlay.PROGRESS));
         war.setDefenderEnemyBar(
            BossBar.bossBar(Component.text("敵軍「" + att.getName() + "」", NamedTextColor.RED).decorate(TextDecoration.BOLD), 1.0F, Color.RED, Overlay.NOTCHED_10)
         );
         this.spawnCoreEntity(att);
         this.spawnCoreEntity(def);
         Bukkit.broadcast(Component.text("【戦争開始】 拠点コアを攻撃せよ！", NamedTextColor.GOLD).decorate(TextDecoration.BOLD));
      }
   }

   private void spawnCoreEntity(Nation n) {
      if (n != null) {
         Location loc = n.getCoreLocation().clone().add(0.5, 0.0, 0.5);
         ArmorStand c = (ArmorStand)loc.getWorld().spawnEntity(loc, EntityType.ARMOR_STAND);
         c.setGravity(false);
         c.setPersistent(true);
         c.setArms(true);

         for (EquipmentSlot s : EquipmentSlot.values()) {
            c.addDisabledSlots(s);
         }

         c.setCustomNameVisible(true);
         c.customName(Component.text(n.getName() + " のコア", NamedTextColor.GOLD).decorate(TextDecoration.BOLD));
         c.getEquipment().setHelmet(new ItemStack(this.plugin.getConfigManager().coreBlockType));
         c.setMetadata("WarCore", new FixedMetadataValue(this.plugin, n.getId()));
         this.coreEntities.put(c.getUniqueId(), n.getId());
      }
   }

   private void hideBars(War war) {
      for (Player p : Bukkit.getOnlinePlayers()) {
         if (war.getPrepBossBar() != null) {
            p.hideBossBar(war.getPrepBossBar());
         }

         if (war.getAttackerOwnBar() != null) {
            p.hideBossBar(war.getAttackerOwnBar());
         }

         if (war.getAttackerEnemyBar() != null) {
            p.hideBossBar(war.getAttackerEnemyBar());
         }

         if (war.getDefenderOwnBar() != null) {
            p.hideBossBar(war.getDefenderOwnBar());
         }

         if (war.getDefenderEnemyBar() != null) {
            p.hideBossBar(war.getDefenderEnemyBar());
         }
      }
   }

   public void cleanupAllCores() {
      for (World w : Bukkit.getWorlds()) {
         for (Entity e : w.getEntities()) {
            if (e.hasMetadata("WarCore")) {
               e.remove();
            }
         }
      }

      this.coreEntities.clear();
   }

   public void forceEndWar(Player admin, String name) {
      this.forceEndWar((CommandSender)admin, name);
   }

   /**
    * 戦争を管理者権限で強制終了する。勝敗を付けず、講和にも進めない。
    * コンソールからも叩けるように {@link CommandSender} で受ける。
    */
   public void forceEndWar(CommandSender sender, String name) {
      this.plugin.getNationManager().getNationByName(name).ifPresentOrElse(n -> {
         War war = this.activeWars.get(n.getId());
         if (war == null) {
            sender.sendMessage(Component.text("その国は現在戦争していません。", NamedTextColor.RED));
            return;
         }

         // endWar と同じ後始末をたどる。以前は helpers の除去と ENDED 化が漏れていて、
         // 援軍国が activeWars に残ったまま（幽霊参戦）、war 参照側の進行も止まらなかった。
         war.setStatus(War.WarStatus.ENDED);
         this.cleanupAllCores();
         this.hideBars(war);
         this.activeWars.remove(war.getAttackerId());
         this.activeWars.remove(war.getDefenderId());

         for (int helperId : war.getAttackerHelpers()) {
            this.activeWars.remove(helperId);
         }

         for (int helperId : war.getDefenderHelpers()) {
            this.activeWars.remove(helperId);
         }

         sender.sendMessage(Component.text("[戦争] " + n.getName() + " が参加していた戦争を強制終了しました。", NamedTextColor.YELLOW));
      }, () -> sender.sendMessage(Component.text("国が見つかりません。", NamedTextColor.RED)));
   }

   public War getWarAsMember(int id) {
      return this.activeWars.get(id);
   }

   public Integer getPendingAttackerId(int defId) {
      return this.pendingRequests.get(defId);
   }

   public Map<Integer, Set<Integer>> getPendingReinforcementRequests() {
      return this.pendingReinforcementRequests;
   }
}

package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.War;
import com.example.nationsystem.models.WarRules;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;

public class WarListener implements Listener {
   private final NationPlugin plugin;

   public WarListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   /**
    * 代表のログイン時に、承諾待ちの宣戦提案と予約済みの開戦を知らせる。
    *
    * <p>宣戦の瞬間にオフラインだった代表は自分から見に行かない限り気づけず、
    * 提案が24時間で無言のまま流れてしまうため（実戦テストでの指摘）。
    * 通知は参加処理が落ち着いてから（3秒後）に出す。
    */
   @EventHandler
   public void onJoinNotify(PlayerJoinEvent event) {
      Player player = event.getPlayer();
      Bukkit.getScheduler().runTaskLater(this.plugin, () -> {
         if (!player.isOnline()) {
            return;
         }

         Nation nation = this.plugin.getNationManager().getNationByLeader(player.getUniqueId());
         if (nation == null) {
            return;
         }

         if (this.plugin.getWarManager().getPendingProposal(nation.getId()) != null) {
            player.sendMessage(Component.text("[戦争] あなたの国に承諾待ちの宣戦提案が届いています。", NamedTextColor.RED)
               .append(Component.text(" /n war accept で承諾 / /n war refuse で拒否（放置すると24時間で失効）", NamedTextColor.GRAY)));
         }

         War war = this.plugin.getWarManager().getWarAsMember(nation.getId());
         if (war != null && war.getStatus() == War.WarStatus.SCHEDULED) {
            player.sendMessage(Component.text("[戦争] あなたの国が関わる戦争が予告されています。開戦: "
               + (war.getScheduledStart() != null ? war.getScheduledStart().toString().replace('T', ' ') : "（時刻不明）"), NamedTextColor.RED));
         }
      }, 60L);
   }

   /**
    * 戦争ごとの KeepInventory ルール（1.6）。交戦者（両国＋援軍国の国民）が
    * ACTIVE な戦争の最中に死んだとき、KeepInv ありの戦争なら持ち物・経験値を落とさない。
    *
    * <p>演習モードは KeepInv の選択にかかわらず常に落とさない扱いにする
    * （費用0・全復元の演習で持ち物だけ失われるのは体験が悪い）。
    *
    * <p>LOWEST で先に KeepInv と drops のクリアを済ませる。setKeepInventory(true) と
    * drops のクリアは必ずセットで行う（クリアしないとインベントリが残ったうえで
    * drops も落ち、複製になる）。あとから CombatListener（NORMAL）が足す賞金首は
    * クリアの後なので**首だけは落ちる**。持ち物は守られるが、指名手配の賞金と
    * 手配解除（resetCriminalStatus）の整合は崩れない（わざと死んで手配だけ消す
    * 抜け道を作らないため）。
    */
   @EventHandler(
      priority = EventPriority.LOWEST
   )
   public void onWarDeath(PlayerDeathEvent event) {
      Player victim = event.getEntity();
      int nationId = this.plugin.getNationManager().getPlayerNationId(victim.getUniqueId());
      if (nationId == -1) {
         return;
      }

      War war = this.plugin.getWarManager().getWarAsMember(nationId);
      if (war == null || war.getStatus() != War.WarStatus.ACTIVE) {
         return;
      }

      WarRules rules = war.getRules();
      if (rules == null || (!rules.keepInventory() && !rules.practiceMode())) {
         return;
      }

      event.setKeepInventory(true);
      event.getDrops().clear();
      event.setKeepLevel(true);
      event.setDroppedExp(0);
   }

   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = false
   )
   public void onCoreAttack(EntityDamageByEntityEvent event) {
      Entity victim = event.getEntity();
      if (victim.hasMetadata("WarCore")) {
         Player attacker = null;
         if (event.getDamager() instanceof Player p) {
            attacker = p;
         } else if (event.getDamager() instanceof Projectile proj && proj.getShooter() instanceof Player p) {
            attacker = p;
         }

         if (attacker != null) {
            int coreNationId = victim.getMetadata("WarCore").get(0).asInt();
            int attackerNationId = this.plugin.getNationManager().getPlayerNationId(attacker.getUniqueId());
            if (attackerNationId == coreNationId) {
               attacker.sendMessage(Component.text("自軍のコアです！守ってください！", NamedTextColor.RED));
               event.setCancelled(true);
            } else {
               War war = this.plugin.getWarManager().getWarAsMember(coreNationId);
               if (war != null && war.getStatus() == War.WarStatus.ACTIVE) {
                  boolean isAttackerTeam = attackerNationId == war.getAttackerId() || war.getAttackerHelpers().contains(attackerNationId);
                  boolean isDefenderTeam = attackerNationId == war.getDefenderId() || war.getDefenderHelpers().contains(attackerNationId);
                  boolean isCoreAttacker = coreNationId == war.getAttackerId();
                  boolean isCoreDefender = coreNationId == war.getDefenderId();
                  if (!isAttackerTeam && !isDefenderTeam) {
                     attacker.sendMessage(Component.text("あなたはこの戦争に参加していないため、コアを攻撃できません。", NamedTextColor.RED));
                     event.setCancelled(true);
                     return;
                  }

                  if (isCoreAttacker && isAttackerTeam) {
                     attacker.sendMessage(Component.text("味方のコアです！守ってください！", NamedTextColor.RED));
                     event.setCancelled(true);
                     return;
                  }

                  if (isCoreDefender && isDefenderTeam) {
                     attacker.sendMessage(Component.text("味方のコアです！守ってください！", NamedTextColor.RED));
                     event.setCancelled(true);
                     return;
                  }

                  if (war.isDbBacked()) {
                     // 新フロー（1.5）はヒットカウント制。ダメージ量は見ず「殴った回数」を DB で数える。
                     // 同一プレイヤーのスロットル（500ms）は hitDbCore 側で行う
                     event.setDamage(0.0);
                     this.plugin.getWarManager().hitDbCore(attacker, war, coreNationId);
                     return;
                  }

                  double damage = event.getFinalDamage();
                  event.setDamage(0.0);
                  this.plugin.getWarManager().damageCore(attacker, coreNationId, damage);
               } else {
                  event.setCancelled(true);
               }
            }
         }
      }
   }
}

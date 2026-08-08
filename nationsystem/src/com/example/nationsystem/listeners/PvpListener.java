package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.WarGuardManager;
import com.example.nationsystem.models.War;
import com.example.nationsystem.models.WarRules;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;

/**
 * 戦争連動の PvP 制御（確定版 §1-7。ユーザー決定事項）。
 *
 * <ul>
 *   <li>XZ とも ±2000 の<b>外側は常時 PvP オン</b>（このリスナーは何もしない＝バニラに任せる）。</li>
 *   <li>内側は安全地帯としてキャンセルする。例外は <b>Main サーバー</b>で、両者が
 *       ACTIVE かつ保護解除（protectionOff）ルールの同じ戦争の敵対当事国
 *       （本体＋援軍）の国民である場合だけ通す。</li>
 *   <li>{@code features.war-pvp-override} が false の間は一切介入しない（現行 1.4 と同一挙動）。</li>
 * </ul>
 *
 * <h2>WorldGuard との関係（重要）</h2>
 * <p>現在は WorldGuard の {@code __global__ pvp: deny} が生きており、このリスナーが
 * PvP を「許可」した（＝キャンセルしなかった）場合でも WorldGuard 側が別途キャンセルする。
 * <b>WG の {@code pvp: deny} を外して初めてこのリスナーの判定が有効になる。</b>
 * 外す作業は配置時の運用手順（メイン担当）で、このクラスは他プラグインのキャンセルを
 * 解除しない（priority=LOW・ignoreCancelled=true。3者調停を避ける確定版 §2 の方針）。
 *
 * <h2>加害者の解決</h2>
 * <p>直接攻撃と、矢・投擲物（{@link Projectile}）の shooter まで遡る。
 * TNT・ウィザー等の間接ダメージは追わない（既知の制限。combattag.sk と同等の範囲）。
 */
public class PvpListener implements Listener {
   /**
    * 安全地帯の半径（ブロック）。XZ とも -2000..2000 が内側。
    * ユーザー決定事項 #7 の固定値なので config にはしない。
    */
   private static final int SAFE_ZONE_RADIUS = 2000;
   /** 戦争中の内側 PvP を許可するサーバー（config の {@code server-name}）。 */
   private static final String WAR_PVP_SERVER = "main";

   private final NationPlugin plugin;
   private final WarGuardManager warGuardManager;

   public PvpListener(NationPlugin plugin, WarGuardManager warGuardManager) {
      this.plugin = plugin;
      this.warGuardManager = warGuardManager;
   }

   @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
   public void onPlayerDamage(EntityDamageByEntityEvent event) {
      // 1. フラグ OFF → 何もしない（現行挙動）
      if (!this.plugin.getConfigManager().warPvpOverrideEnabled) {
         return;
      }

      // 2. プレイヤー間のダメージ以外は見ない
      if (!(event.getEntity() instanceof Player victim)) {
         return;
      }

      Player attacker = resolveAttacker(event.getDamager());
      if (attacker == null || attacker.getUniqueId().equals(victim.getUniqueId())) {
         return;
      }

      // 3. 安全地帯（±2000）の外側 → 何もしない（=PvP 許可。バニラに任せる）
      Location loc = victim.getLocation();
      if (Math.abs(loc.getBlockX()) > SAFE_ZONE_RADIUS || Math.abs(loc.getBlockZ()) > SAFE_ZONE_RADIUS) {
         return;
      }

      // 4. 内側: Main で、両者が ACTIVE かつ保護解除の同じ戦争の敵対当事国の国民なら許可
      if (this.isWarCombat(attacker, victim)) {
         // 戦闘行為で参戦タグ（転送拒否）を延長する
         this.warGuardManager.markEngaged(attacker);
         this.warGuardManager.markEngaged(victim);
         return;
      }

      // 5. それ以外の内側は安全地帯
      event.setCancelled(true);
   }

   /**
    * 内側 PvP を許可してよい「戦争中の敵対」か。
    *
    * <p>判定はすべてメモリキャッシュ（activeWars / territory は見ない）なので、
    * 毎ダメージ呼ばれても DB には触らない。
    */
   private boolean isWarCombat(Player attacker, Player victim) {
      // Main 以外（sigen / hub）は戦争中でも内側を解除しない（確定版 §1-7）
      if (!WAR_PVP_SERVER.equalsIgnoreCase(this.plugin.getWarManager().getEventLog().serverName())) {
         return false;
      }

      int attackerNation = this.plugin.getNationManager().getPlayerNationId(attacker.getUniqueId());
      int victimNation = this.plugin.getNationManager().getPlayerNationId(victim.getUniqueId());
      if (attackerNation == -1 || victimNation == -1) {
         return false;
      }

      War war = this.plugin.getWarManager().getWarAsMember(attackerNation);
      if (war == null || !war.isDbBacked() || war.getStatus() != War.WarStatus.ACTIVE) {
         return false;
      }

      WarRules rules = war.getRules();
      if (rules == null || !rules.protectionOff()) {
         return false;
      }

      int attackerSide = sideOf(war, attackerNation);
      int victimSide = sideOf(war, victimNation);
      // 敵対＝同じ戦争で側が逆（0 は非当事国。同陣営・非当事は許可しない）
      return attackerSide != 0 && victimSide != 0 && attackerSide != victimSide;
   }

   /** その国が戦争のどちら側か。1=攻撃側（本体＋援軍）、-1=防衛側、0=非当事。 */
   private static int sideOf(War war, int nationId) {
      if (nationId == war.getAttackerId() || war.getAttackerHelpers().contains(nationId)) {
         return 1;
      }

      if (nationId == war.getDefenderId() || war.getDefenderHelpers().contains(nationId)) {
         return -1;
      }

      return 0;
   }

   /** ダメージ元をプレイヤーへ解決する。直接、または矢・投擲物の shooter。それ以外は null。 */
   private static Player resolveAttacker(Entity damager) {
      if (damager instanceof Player player) {
         return player;
      }

      return damager instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter ? shooter : null;
   }
}

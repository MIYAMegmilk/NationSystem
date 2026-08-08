package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.WarGuardManager;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.War;
import com.example.nationsystem.models.WarRules;
import com.github.sirblobman.combatlogx.api.ICombatLogX;
import com.github.sirblobman.combatlogx.api.manager.ICombatManager;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.plugin.Plugin;

/**
 * PvP の制御（戦争連動＝確定版 §1-7、領土内 PvP 禁止＝1.6.1 で追加）。
 *
 * <h2>守るもの</h2>
 * <ul>
 *   <li><b>領土</b>（1.6.1）… どこかの国のクレーム済みチャンクの中では PvP を禁止する。
 *       判定は<b>被害者の現在地</b>で行う。追われた側が自国（や他国）の領土へ
 *       逃げ込めば守られる、という意図。{@code war.pvp.protect-territory} で切れる。</li>
 *   <li><b>安全地帯</b>（XZ とも ±2000 の内側）… 従来どおりキャンセルする。
 *       外側は領土でなければ何もしない＝バニラに任せる。</li>
 * </ul>
 *
 * <h2>例外（＝殴り合える）</h2>
 * <ul>
 *   <li><b>戦争中の敵対当事国同士</b>（Main のみ・ACTIVE かつ保護解除ルール）。1.6 と同じ。</li>
 *   <li><b>両者に戦闘タグ（CombatLogX）が付いている</b>とき（1.6.1）。
 *       始めた喧嘩を領土や安全地帯へ逃げて中断させないための例外。</li>
 * </ul>
 *
 * <p>{@code features.war-pvp-override} が false の間は一切介入しない（1.4 と同一挙動）。
 * 領土保護もこのフラグの下にぶら下がる。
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
   /** 同一加害者へ「領土なので PvP できない」を出す最短間隔（ミリ秒）。連打でチャット欄を埋めないため。 */
   private static final long NOTICE_INTERVAL_MILLIS = 3000L;
   /** {@link #lastNoticeAt} を掃除し始める件数。放っておくと退出済みの UUID が溜まるため。 */
   private static final int NOTICE_MAP_SWEEP_SIZE = 256;

   private final NationPlugin plugin;
   private final WarGuardManager warGuardManager;
   /** 加害者 UUID -> 最後に通知した時刻（ミリ秒）。メインスレッドからしか触らないので同期は要らない。 */
   private final Map<UUID, Long> lastNoticeAt = new HashMap<>();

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

      // 3. 守る対象が無いなら即座に抜ける（荒野での殴り合い。ここが一番よく通る道）。
      //    領土キャッシュの Map 参照1回だけで判定を終える。
      Location loc = victim.getLocation();
      boolean inSafeZone = Math.abs(loc.getBlockX()) <= SAFE_ZONE_RADIUS && Math.abs(loc.getBlockZ()) <= SAFE_ZONE_RADIUS;
      Integer territoryNationId = this.territoryNationAt(loc);
      if (!inSafeZone && territoryNationId == null) {
         return;
      }

      // 4. 戦争の例外: Main で、両者が ACTIVE かつ保護解除の同じ戦争の敵対当事国の国民なら許可。
      //    戦闘タグより先に見るのは、参戦タグ（転送拒否）の延長をここでしか行えないため。
      //    許可という結論は 5. と同じなので、判定順による挙動の差は出ない。
      if (this.isWarCombat(attacker, victim)) {
         // 戦闘行為で参戦タグ（転送拒否）を延長する
         this.warGuardManager.markEngaged(attacker);
         this.warGuardManager.markEngaged(victim);
         return;
      }

      // 5. 戦闘タグの例外: 両者とも CombatLogX の戦闘中なら、領土でも安全地帯でも決着させる
      if (bothInCombat(attacker, victim)) {
         return;
      }

      // 6. 領土内 → キャンセル。逃げ込んだ側を守るので、判定は被害者の位置で行う（1.6.1）
      if (territoryNationId != null) {
         event.setCancelled(true);
         this.noticeTerritory(attacker, territoryNationId);
         return;
      }

      // 7. 残りは安全地帯（±2000 の内側かつ領土外）
      event.setCancelled(true);
   }

   /**
    * その地点を領有している国の id。領土でない、または領土保護が OFF なら null。
    *
    * <p>{@link Location#getChunk()} はチャンクを読み込む可能性があるので使わず、
    * 座標から直接チャンク番号を出して {@link com.example.nationsystem.managers.TerritoryManager}
    * のメモリキャッシュを引く。
    */
   private Integer territoryNationAt(Location loc) {
      if (!this.plugin.getConfigManager().warProtectTerritory || loc.getWorld() == null) {
         return null;
      }

      return this.plugin.getTerritoryManager().getNationAt(loc.getWorld().getName(), loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
   }

   /**
    * 「ここは領土なので PvP できない」を加害者へ知らせる。
    *
    * <p>キャンセルのたびに出すと連打でチャット欄が流れるので、同一加害者につき
    * {@link #NOTICE_INTERVAL_MILLIS} に1回までに絞る。
    */
   private void noticeTerritory(Player attacker, int nationId) {
      long now = System.currentTimeMillis();
      Long last = this.lastNoticeAt.get(attacker.getUniqueId());
      if (last != null && now - last < NOTICE_INTERVAL_MILLIS) {
         return;
      }

      // 溜まりすぎたら、間隔を過ぎた分を落とす（退出したプレイヤーの分が残り続けないように）
      if (this.lastNoticeAt.size() >= NOTICE_MAP_SWEEP_SIZE) {
         this.lastNoticeAt.entrySet().removeIf(entry -> now - entry.getValue() >= NOTICE_INTERVAL_MILLIS);
      }

      this.lastNoticeAt.put(attacker.getUniqueId(), now);
      Nation nation = this.plugin.getNationManager().getNation(nationId);
      String name = nation != null ? nation.getName() : "他国";
      attacker.sendMessage(Component.text("ここは " + name + " の領土です。PvP はできません。", NamedTextColor.RED));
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

   /**
    * 両者に CombatLogX の戦闘タグが付いているか。CombatLogX が居なければ常に false。
    *
    * <p>CombatLogX は softdepend なので、型に触るのは {@link CombatTagBridge} の中だけ。
    * ここでプラグインの有無を確かめてから呼ぶことで、未導入のサーバーでもブリッジが
    * ロードされない（＝NoClassDefFoundError にならない）。
    */
   private static boolean bothInCombat(Player attacker, Player victim) {
      Plugin combatLogX = Bukkit.getPluginManager().getPlugin("CombatLogX");
      return combatLogX != null && combatLogX.isEnabled() && CombatTagBridge.bothInCombat(attacker, victim);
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

   /**
    * CombatLogX の型に触る唯一の場所。
    *
    * <p>CombatLogX は softdepend なので、未導入のサーバーでこのクラスが読み込まれると
    * NoClassDefFoundError になる。呼び出し側は必ず
    * {@code Bukkit.getPluginManager().getPlugin("CombatLogX") != null} を確認してから呼ぶこと
    * （WarRestoreManager の CoreProtectBridge と同じ作法）。
    */
   private static final class CombatTagBridge {
      private CombatTagBridge() {
      }

      /**
       * 両者とも戦闘中（タグが付いている）か。
       *
       * <p>本体クラス {@code CombatPlugin} が {@link ICombatLogX} を実装しているので、
       * Bukkit の Plugin から直接キャストして {@link ICombatManager#isInCombat} を引く。
       */
      static boolean bothInCombat(Player attacker, Player victim) {
         if (!(Bukkit.getPluginManager().getPlugin("CombatLogX") instanceof ICombatLogX combatLogX)) {
            return false;
         }

         ICombatManager manager = combatLogX.getCombatManager();
         return manager != null && manager.isInCombat(attacker) && manager.isInCombat(victim);
      }
   }
}

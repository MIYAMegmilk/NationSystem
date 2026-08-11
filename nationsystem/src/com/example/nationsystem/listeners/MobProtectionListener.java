package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.WarRestoreManager;
import com.example.nationsystem.models.Nation;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Tameable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerLeashEntityEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.projectiles.ProjectileSource;

/**
 * 領土内の<b>非敵対MOB</b>を、その国の国民以外から守る（1.6.3）。
 *
 * <p>{@link ProtectionListener} が見ているのはブロック、{@link ContainerProtectionListener} が
 * 見ているのは中身を持つもの（額縁・アーマースタンド・チェスト付き乗り物）だけで、
 * <b>生き物そのものを守る処理が1つも無かった</b>。そのため他国の領土へ入って
 * 牛・羊・馬・村人・鉄ゴーレム・懐かせたペットを殺す／連れ去るのが素通しだった。
 *
 * <h2>守る対象</h2>
 * <p>{@link Enemy} を実装しない {@link LivingEntity} 全部。牛・羊・馬・オオカミ・猫・
 * ミツバチ・村人・行商人・鉄ゴーレム・スノーゴーレム・イカ・イルカなどが該当する。
 *
 * <p><b>敵対MOBは対象外＝領土内でも誰でも倒せる。</b>ゾンビ・スケルトン・クリーパー・
 * スライム・ファントム・ガスト・シュルカー・ウィザー・エンダードラゴンはすべて
 * {@link Enemy} なので、訪問者が身を守れなくなることはない。
 * ホグリンは {@code Animals} でもあるが {@link Enemy} を実装するため対象外。
 *
 * <h2>塞ぐ経路</h2>
 * <ul>
 *   <li>攻撃（直接・矢や投擲物・残留ポーションの雲・使役したペット）
 *   <li>ハサミでの毛刈り（羊・ムーシュルーム）
 *   <li>リードでの連れ出し
 *   <li>バケツでの捕獲（魚・アホロートル・オタマジャクシ）
 * </ul>
 *
 * <h2>対象外（既知の制限）</h2>
 * <ul>
 *   <li><b>爆発ダメージ</b>… {@link ProtectionListener#onExplosionDamage} が領土内の全エンティティを
 *       無条件で守っており、そちらは戦時解除を見ていない。よって<b>戦争中でもTNTでMOBは殺せない</b>
 *       （直接攻撃・矢なら殺せる）。ここを緩めると領土内 PvP の爆発耐性まで変わるため触っていない。
 *   <li>牛のミルク搾り… MOB が減らないので通す。
 *   <li>MOB 同士の争い、落下・溶岩・窒息などの環境ダメージ… 加害者を人に辿れないので見ない。
 * </ul>
 *
 * <p>OP の例外は作らない。ブロック保護（{@link ProtectionListener}）と同じ扱いで、
 * コンテナ保護の「運営が中身を確認するための OP 例外」とは方針が違う。
 * 運営が領土内の MOB を消したいときは {@code /kill} を使う。
 */
public class MobProtectionListener implements Listener {
   /** 同一加害者へ「領土なので手を出せない」を出す最短間隔（ミリ秒）。連打でチャット欄を埋めないため。 */
   private static final long NOTICE_INTERVAL_MILLIS = 3000L;
   /** {@link #lastNoticeAt} を掃除し始める件数。放っておくと退出済みの UUID が溜まるため。 */
   private static final int NOTICE_MAP_SWEEP_SIZE = 256;

   private final NationPlugin plugin;
   /** 加害者 UUID -> 最後に通知した時刻（ミリ秒）。メインスレッドからしか触らないので同期は要らない。 */
   private final Map<UUID, Long> lastNoticeAt = new HashMap<>();

   public MobProtectionListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   /**
    * 領土内の非敵対MOBへの攻撃を止める。
    *
    * <p>このイベントは MOB を殴るたびに飛ぶので、判定は軽い順に並べる。
    * 荒野での狩り（大半のケース）は、対象MOBか・加害者が人か、を見た時点で抜ける。
    */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onMobDamage(EntityDamageByEntityEvent event) {
      if (!this.plugin.getConfigManager().protectMobs || !isProtectedMob(event.getEntity())) {
         return;
      }

      Player actor = resolveActor(event.getDamager());
      if (actor == null) {
         return;
      }

      Integer nationId = this.deniedNationOf(actor, event.getEntity());
      if (nationId != null) {
         event.setCancelled(true);
         this.deny(actor, nationId);
      }
   }

   /** 羊・ムーシュルームの毛刈りを止める。殺してはいないが、資源の持ち出しであることは変わらない。 */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onShear(PlayerShearEntityEvent event) {
      if (!this.plugin.getConfigManager().protectMobs || !isProtectedMob(event.getEntity())) {
         return;
      }

      Integer nationId = this.deniedNationOf(event.getPlayer(), event.getEntity());
      if (nationId != null) {
         event.setCancelled(true);
         this.deny(event.getPlayer(), nationId);
      }
   }

   /**
    * リードでの連れ出しを止める。
    * 殺さずに領土の外まで歩かせてから始末できるので、塞がないと攻撃の禁止が意味を成さない。
    */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onLeash(PlayerLeashEntityEvent event) {
      if (!this.plugin.getConfigManager().protectMobs || !isProtectedMob(event.getEntity())) {
         return;
      }

      Integer nationId = this.deniedNationOf(event.getPlayer(), event.getEntity());
      if (nationId != null) {
         event.setCancelled(true);
         this.deny(event.getPlayer(), nationId);
      }
   }

   /** バケツでの捕獲（魚・アホロートル・オタマジャクシ）を止める。その場から MOB が消えるので連れ去りと同じ。 */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onBucketEntity(PlayerBucketEntityEvent event) {
      if (!this.plugin.getConfigManager().protectMobs || !isProtectedMob(event.getEntity())) {
         return;
      }

      Integer nationId = this.deniedNationOf(event.getPlayer(), event.getEntity());
      if (nationId != null) {
         event.setCancelled(true);
         this.deny(event.getPlayer(), nationId);
      }
   }

   /**
    * その MOB に手を出せない場合、守っている国家ID。手を出してよいなら null。
    * 判定の順序は {@link ProtectionListener#onBlockBreak} と同じ（領有 → 国民か → 戦時の保護解除）。
    */
   private Integer deniedNationOf(Player actor, Entity mob) {
      Location loc = mob.getLocation();
      if (loc.getWorld() == null) {
         return null;
      }

      // Location#getChunk() は未読込チャンクを読み込んでしまうので、ビット演算でチャンク座標を出す
      Integer nationId = this.plugin.getTerritoryManager().getNationAt(loc.getWorld().getName(), loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
      if (nationId == null || this.plugin.getNationManager().isPlayerInNation(actor, nationId)) {
         return null;
      }

      // 戦時の保護解除（rules.protectionOff）。敵側参戦国の国民だけ通す。
      // ブロックと違い MOB は終戦後に復元されない（CoreProtect のロールバック対象外）ことを承知のうえでの仕様。
      return WarRestoreManager.isBreakSuspended(nationId, actor) ? null : nationId;
   }

   /**
    * 守る対象の MOB か。
    *
    * <p>{@link Enemy} は 1.19.3 で入った「敵対MOB」の印で、{@code Monster} / {@code Slime} /
    * {@code Phantom} / {@code Ghast} / {@code Shulker} / {@code Hoglin} / {@code EnderDragon} が
    * これを実装する（1.21.8 の paper-api で確認済み）。型を1つずつ列挙するより取りこぼしが少ない。
    *
    * <p>プレイヤーは {@link PvpListener} の担当なので除く。
    * アーマースタンドは {@link LivingEntity} なのでここでも守られるが、
    * {@link ContainerProtectionListener} が既に守っているので二重にキャンセルされるだけで害は無い。
    */
   private static boolean isProtectedMob(Entity entity) {
      return entity instanceof LivingEntity && !(entity instanceof Player) && !(entity instanceof Enemy);
   }

   /**
    * ダメージ元を「責任を負うプレイヤー」へ解決する。辿れなければ null。
    *
    * <ul>
    *   <li>直接殴った本人
    *   <li>矢・雪玉・スプラッシュポーションなどの {@link Projectile} を撃った人
    *   <li>残留ポーションの雲（{@link AreaEffectCloud}）を投げた人
    *   <li>使役したペット（懐いたオオカミ等）の飼い主。国外から犬をけしかける抜け道を塞ぐ
    * </ul>
    *
    * <p>TNT・クリーパーなどの爆発は追わない（{@link ProtectionListener#onExplosionDamage} の担当）。
    */
   private static Player resolveActor(Entity damager) {
      if (damager instanceof Player player) {
         return player;
      }

      if (damager instanceof Projectile projectile) {
         return projectile.getShooter() instanceof Player shooter ? shooter : null;
      }

      if (damager instanceof AreaEffectCloud cloud) {
         ProjectileSource source = cloud.getSource();
         return source instanceof Player thrower ? thrower : null;
      }

      if (damager instanceof Tameable pet && pet.isTamed()) {
         AnimalTamer owner = pet.getOwner();
         return owner instanceof Player ownerPlayer ? ownerPlayer : null;
      }

      return null;
   }

   /**
    * 「ここは他国の領土なので MOB に手を出せない」を知らせる。
    *
    * <p>攻撃は連打されるので、同一プレイヤーにつき {@link #NOTICE_INTERVAL_MILLIS} に1回までに絞る
    * （{@link PvpListener#noticeTerritory} と同じ作法）。
    */
   private void deny(Player actor, int nationId) {
      long now = System.currentTimeMillis();
      Long last = this.lastNoticeAt.get(actor.getUniqueId());
      if (last != null && now - last < NOTICE_INTERVAL_MILLIS) {
         return;
      }

      // 溜まりすぎたら、間隔を過ぎた分を落とす（退出したプレイヤーの分が残り続けないように）
      if (this.lastNoticeAt.size() >= NOTICE_MAP_SWEEP_SIZE) {
         this.lastNoticeAt.entrySet().removeIf(entry -> now - entry.getValue() >= NOTICE_INTERVAL_MILLIS);
      }

      this.lastNoticeAt.put(actor.getUniqueId(), now);
      Nation nation = this.plugin.getNationManager().getNation(nationId);
      String name = nation != null ? nation.getName() : "他国";
      actor.sendMessage(Component.text("ここは " + name + " の領土です。MOB に手を出せません。", NamedTextColor.RED));
   }
}

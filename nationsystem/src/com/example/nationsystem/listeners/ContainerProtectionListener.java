package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.RoleManager;
import com.example.nationsystem.managers.WarRestoreManager;
import com.example.nationsystem.models.RolePermission;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Chest;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.ChestBoat;
import org.bukkit.entity.ChestedHorse;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Vehicle;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/**
 * 領土内の「中身を持つもの」を、その国の国民以外から守る。
 *
 * <p>{@link ProtectionListener} が見ているのはブロックの破壊・設置だけなので、
 * 壊さずに右クリックで開けるチェストの類は素通しだった。ここで塞ぐ。
 *
 * <p>塞ぐ経路:
 * <ul>
 *   <li>コンテナブロックの右クリック（チェスト・樽・かまど・ホッパー・書見台・飾り壺など、
 *       {@link InventoryHolder} を持つブロック全部）
 *   <li>領土の境界をまたぐラージチェストの、領土外側の半分
 *   <li>チェスト付きトロッコ／ボート／ロバ、額縁、アーマースタンド
 *   <li>領土外に置いたホッパー・ホッパー付きトロッコによる吸い出し
 * </ul>
 *
 * <p>OP は素通しする。運営が中身を確認できるようにするための例外で、
 * 建築の保護（{@link ProtectionListener}）には無い扱いなので注意。
 */
public class ContainerProtectionListener implements Listener {
   private final NationPlugin plugin;

   public ContainerProtectionListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   /**
    * コンテナブロックを他国民が開くのを止める。
    *
    * <p>優先度 LOW は、この判定を他プラグインの「開いた後」の処理より先に通すため。
    * イベントごとキャンセルするので、オフハンド側のイベントでも開かれることはない。
    */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onContainerOpen(PlayerInteractEvent event) {
      if (!this.plugin.getConfigManager().protectContainers || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
         return;
      }

      Block block = event.getClickedBlock();
      if (block == null || !holdsItems(block)) {
         return;
      }

      Integer nationId = this.protectingNationOf(block);
      if (nationId == null || this.canAccess(event.getPlayer(), nationId)) {
         return;
      }

      if (WarRestoreManager.isLootingSuspended(nationId, event.getPlayer())) {
         return; // 略奪あり（rules.lootingAllowed）の戦争中は、敵側参戦国の国民に開放する。中身は復元しない（確定版 §1-6）
      }

      event.setCancelled(true);
      // 両手ぶんイベントが飛ぶので、メッセージはメインハンドの1回だけにする
      if (event.getHand() == EquipmentSlot.HAND) {
         deny(event.getPlayer());
      }
   }

   /** チェスト付きトロッコ・ボート・ロバ、額縁、アーマースタンドを他国民が開くのを止める。 */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onEntityContainerOpen(PlayerInteractEntityEvent event) {
      if (!this.plugin.getConfigManager().protectContainers || !holdsItems(event.getRightClicked())) {
         return;
      }

      Integer nationId = this.nationAt(event.getRightClicked().getLocation());
      if (nationId == null || this.canAccess(event.getPlayer(), nationId)) {
         return;
      }

      event.setCancelled(true);
      if (event.getHand() == EquipmentSlot.HAND) {
         deny(event.getPlayer());
      }
   }

   /**
    * アーマースタンドの装備の抜き取りを止める。
    *
    * <p>このイベントは {@link PlayerInteractEntityEvent} を継承しているが
    * <b>独自の HandlerList を持つ</b>ため、親クラスのハンドラには流れてこない。
    * ここを消すと、装備だけ抜かれる経路が開く。
    */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onArmorStandManipulate(PlayerArmorStandManipulateEvent event) {
      if (!this.plugin.getConfigManager().protectContainers) {
         return;
      }

      Integer nationId = this.nationAt(event.getRightClicked().getLocation());
      if (nationId == null || this.canAccess(event.getPlayer(), nationId)) {
         return;
      }

      event.setCancelled(true);
      deny(event.getPlayer());
   }

   /**
    * 額縁・アーマースタンド・乗り物への攻撃を止める。
    *
    * <p>額縁は殴ると中身のアイテムだけが落ちる（枠は壊れない）ので、
    * {@link ProtectionListener} のブロック保護では止まらない。
    * 中身を積んだ乗り物やロバも、壊された時点で中身が散らばるので同じ扱いにする。
    */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onPropertyDamage(EntityDamageByEntityEvent event) {
      if (!this.plugin.getConfigManager().protectContainers || !isProtectedProperty(event.getEntity())) {
         return;
      }

      Player attacker = resolvePlayer(event.getDamager());
      if (attacker == null) {
         return;
      }

      Integer nationId = this.nationAt(event.getEntity().getLocation());
      if (nationId == null || this.canAccess(attacker, nationId)) {
         return;
      }

      event.setCancelled(true);
      deny(attacker);
   }

   /** 額縁・絵画の取り外しを止める。矢などで間接的に落とされる経路がここを通る。 */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onHangingBreak(HangingBreakByEntityEvent event) {
      if (!this.plugin.getConfigManager().protectContainers) {
         return;
      }

      Player remover = resolvePlayer(event.getRemover());
      if (remover == null) {
         return;
      }

      Integer nationId = this.nationAt(event.getEntity().getLocation());
      if (nationId == null || this.canAccess(remover, nationId)) {
         return;
      }

      event.setCancelled(true);
      deny(remover);
   }

   /**
    * 領土の外へアイテムが吸い出されるのを止める。
    *
    * <p>領土内にはブロックを置けないが、<b>隣の未領有チャンクにホッパーを置けば
    * 境界チャンクのチェストから吸い出せる</b>。ホッパー付きトロッコも同じ。
    * 取り出し方向だけを見て、外から領土内へ入れる分は通す（盗みではないため）。
    */
   @EventHandler(
      priority = EventPriority.LOW,
      ignoreCancelled = true
   )
   public void onItemMove(InventoryMoveItemEvent event) {
      if (!this.plugin.getConfigManager().protectContainers) {
         return;
      }

      Location from = event.getSource().getLocation();
      Location to = event.getDestination().getLocation();
      if (from == null || to == null || sameChunk(from, to)) {
         // 同じチャンク内で完結する移動が大半。ここで抜けて DB/キャッシュ照会を省く
         return;
      }

      Integer sourceNation = this.protectingNationOf(event.getSource());
      if (sourceNation == null) {
         return;
      }

      if (!Objects.equals(sourceNation, this.protectingNationOf(event.getDestination()))) {
         event.setCancelled(true);
      }
   }

   /**
    * そのブロックを守っている国家ID。守られていなければ null。
    *
    * <p>ラージチェストは<b>半分でも領土に入っていれば領土内扱い</b>にする。
    * 境界をまたいで置かれていると、領土外側の半分を開くだけで中身全部に手が届くため。
    */
   private Integer protectingNationOf(Block block) {
      Integer nationId = this.nationAt(block.getLocation());
      if (nationId != null) {
         return nationId;
      }

      Block pair = pairedChestHalf(block);
      return pair == null ? null : this.nationAt(pair.getLocation());
   }

   /** インベントリを守っている国家ID。ラージチェストの扱いは {@link #protectingNationOf(Block)} と同じ。 */
   private Integer protectingNationOf(Inventory inventory) {
      if (inventory.getHolder(false) instanceof DoubleChest doubleChest) {
         Integer left = this.nationAtHolder(doubleChest.getLeftSide(false));
         return left != null ? left : this.nationAtHolder(doubleChest.getRightSide(false));
      }

      Location location = inventory.getLocation();
      return location == null ? null : this.nationAt(location);
   }

   private Integer nationAtHolder(InventoryHolder holder) {
      return holder instanceof BlockState state ? this.nationAt(state.getLocation()) : null;
   }

   /**
    * その座標のチャンクを領有している国家ID。
    *
    * <p>{@link Location#getChunk()} は未読込チャンクを読み込んでしまうので、
    * ビット演算でチャンク座標を出して照会する。
    */
   private Integer nationAt(Location location) {
      return this.plugin.getTerritoryManager().getNationAt(location.getWorld().getName(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
   }

   /**
    * CONTAINER_ACCESS 権限を持つ国民か、OP なら触れる。OP の例外は運営が中身を確認するためのもの。
    *
    * <p>高頻度パスなのでキャッシュ版 {@link RoleManager#hasPermission} を使う。
    * 既定（無役・機能フラグOFF・DB障害時）は CONTAINER_ACCESS が許可されるため v1.2 と同一挙動になる。
    */
   private boolean canAccess(Player player, int nationId) {
      return player.isOp()
         || this.plugin.getNationManager().isPlayerInNation(player, nationId)
            && this.plugin.getRoleManager().hasPermission(player, nationId, RolePermission.CONTAINER_ACCESS);
   }

   private static void deny(Player player) {
      player.sendMessage(Component.text("他国の領土です。中身に触れません。", NamedTextColor.RED));
   }

   /** 中身を持つブロックか。チェスト・樽・かまど・ホッパー・書見台・ジュークボックス・飾り壺などが該当する。 */
   private static boolean holdsItems(Block block) {
      return block.getState(false) instanceof InventoryHolder;
   }

   /** 中身を持つエンティティか。取引で中身を持つ村人などは対象外にするため、型を列挙している。 */
   private static boolean holdsItems(Entity entity) {
      return entity instanceof StorageMinecart
         || entity instanceof HopperMinecart
         || entity instanceof ChestBoat
         || entity instanceof org.bukkit.entity.ItemFrame
         || entity instanceof ArmorStand
         || entity instanceof ChestedHorse horse && horse.isCarryingChest();
   }

   /** 壊されるとアイテムが落ちる設置物か。プレイヤー同士の戦闘や普通のMOB狩りは巻き込まない。 */
   private static boolean isProtectedProperty(Entity entity) {
      return entity instanceof Hanging
         || entity instanceof ArmorStand
         || entity instanceof Vehicle
         || entity instanceof ChestedHorse horse && horse.isCarryingChest();
   }

   /**
    * ラージチェストの相方のブロック。単独チェストなら null。
    *
    * <p>向きから計算せず、実際に組まれたインベントリの両側から引く。
    * 向きと left / right の対応を取り違えると、静かに保護が抜けるため。
    */
   private static Block pairedChestHalf(Block block) {
      if (!(block.getState(false) instanceof Chest chest) || !(chest.getInventory().getHolder(false) instanceof DoubleChest doubleChest)) {
         return null;
      }

      for (InventoryHolder side : new InventoryHolder[]{doubleChest.getLeftSide(false), doubleChest.getRightSide(false)}) {
         if (side instanceof BlockState state && !state.getBlock().equals(block)) {
            return state.getBlock();
         }
      }

      return null;
   }

   private static boolean sameChunk(Location a, Location b) {
      return a.getWorld() == b.getWorld() && a.getBlockX() >> 4 == b.getBlockX() >> 4 && a.getBlockZ() >> 4 == b.getBlockZ() >> 4;
   }

   /** 実行者となるプレイヤーを取り出す。矢などの場合は撃った人を返す。 */
   private static Player resolvePlayer(Entity entity) {
      if (entity instanceof Player player) {
         return player;
      } else {
         return entity instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter ? shooter : null;
      }
   }
}

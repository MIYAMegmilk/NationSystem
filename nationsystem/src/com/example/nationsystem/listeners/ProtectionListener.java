package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.WarRestoreManager;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

public class ProtectionListener implements Listener {
   /** 国家に所属していない・着火者が特定できない場合の国家ID。どの領土IDとも一致しない。 */
   private static final int NO_NATION = -1;
   /** 設置者を記憶しておくTNTブロックの上限。取りこぼしが積もってもメモリを食い潰さないための蓋。 */
   private static final int MAX_TRACKED_TNT = 4096;

   private final NationPlugin plugin;
   /** 起爆済みTNTに焼き付ける着火者UUID。エンティティに乗るのでチャンクのアンロードや再起動を跨いでも残る。 */
   private final NamespacedKey tntOwnerKey;
   /** 設置されたTNTブロックの位置 → 設置者UUID。レッドストーン等で起爆されたときに着火者を引き当てる。 */
   private final Map<String, UUID> tntPlacers = new LinkedHashMap<String, UUID>() {
      @Override
      protected boolean removeEldestEntry(Map.Entry<String, UUID> eldest) {
         return this.size() > MAX_TRACKED_TNT;
      }
   };

   public ProtectionListener(NationPlugin plugin) {
      this.plugin = plugin;
      this.tntOwnerKey = new NamespacedKey(plugin, "tnt_owner");
   }

   @EventHandler(
      priority = EventPriority.LOWEST
   )
   public void onBeaconPlace(BlockPlaceEvent event) {
      Player player = event.getPlayer();
      ItemStack item = event.getItemInHand();
      // ここでは設置を取り消すだけで手持ちは減らさない。実際に消費するのは建国が成立したとき。
      if (this.plugin.getGuiManager().isFoundingBeacon(item)) {
         event.setCancelled(true);
         if (this.plugin.getNationManager().getPlayerNationId(player.getUniqueId()) != -1) {
            player.sendMessage(Component.text("あなたはすでに国家に所属しています。", NamedTextColor.RED));
            return;
         }

         this.plugin.getNationManager().pendingFoundingLocations.put(player.getUniqueId(), event.getBlock().getLocation());
         this.plugin.getGuiManager().openCreationConfirmGUI(player);
      }
   }

   @EventHandler
   public void onBlockBreak(BlockBreakEvent event) {
      Block b = event.getBlock();
      Integer nid = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
      if (nid != null && !this.plugin.getNationManager().isPlayerInNation(event.getPlayer(), nid)) {
         if (WarRestoreManager.isBreakSuspended(nid, event.getPlayer())) {
            return; // 戦時の保護解除（rules.protectionOff）。壊した分は終戦後に CoreProtect で復元される
         }

         event.setCancelled(true);
         event.getPlayer().sendMessage(Component.text("他国の領土です。", NamedTextColor.RED));
      }
   }

   @EventHandler
   public void onBlockPlace(BlockPlaceEvent event) {
      Block b = event.getBlock();
      Integer nid = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
      if (nid != null && !this.plugin.getNationManager().isPlayerInNation(event.getPlayer(), nid)) {
         if (WarRestoreManager.isBreakSuspended(nid, event.getPlayer())) {
            return; // 戦時の保護解除（rules.protectionOff）。置いた分は終戦後に CoreProtect で撤去される
         }

         event.setCancelled(true);
         event.getPlayer().sendMessage(Component.text("他国の領土です。", NamedTextColor.RED));
      }
   }

   @EventHandler
   public void onLiquidFlow(BlockFromToEvent event) {
      Block from = event.getBlock();
      Block to = event.getToBlock();
      if (from.getType() == Material.LAVA || from.getType() == Material.WATER) {
         Integer nationTo = this.plugin.getTerritoryManager().getNationAt(to.getChunk());
         Integer nationFrom = this.plugin.getTerritoryManager().getNationAt(from.getChunk());
         if (nationTo != null && !Objects.equals(nationFrom, nationTo)) {
            event.setCancelled(true);
         }
      }
   }

   /**
    * TNTブロックの設置者を覚えておく。
    * レッドストーン・ディスペンサー・延焼で起爆された TNTPrimed は getSource() が null になるため、
    * 位置から設置者を引き当てるための台帳。
    */
   @EventHandler(
      priority = EventPriority.MONITOR,
      ignoreCancelled = true
   )
   public void onTntPlace(BlockPlaceEvent event) {
      Block b = event.getBlockPlaced();
      if (b.getType() == Material.TNT) {
         this.tntPlacers.put(blockKey(b), event.getPlayer().getUniqueId());
      }
   }

   /** 設置されたTNTが起爆されずに回収された場合は台帳から外す。 */
   @EventHandler(
      priority = EventPriority.MONITOR,
      ignoreCancelled = true
   )
   public void onTntBreak(BlockBreakEvent event) {
      if (event.getBlock().getType() == Material.TNT) {
         this.tntPlacers.remove(blockKey(event.getBlock()));
      }
   }

   /**
    * 領土内のTNTへの着火そのものを、その国の国民以外に対して禁止する。
    * 火打石・火矢・ファイヤーチャージのいずれも TNTPrimeEvent を経由する。
    * レッドストーンや爆発の連鎖（着火者が人でない）は、領土内に仕掛けを作れるのが
    * 国民だけなので通す。
    */
   @EventHandler(
      priority = EventPriority.LOWEST
   )
   public void onTntPrime(TNTPrimeEvent event) {
      Integer nid = this.plugin.getTerritoryManager().getNationAt(event.getBlock().getChunk());
      if (nid != null) {
         Player igniter = resolvePlayer(event.getPrimingEntity());
         if (igniter != null && !this.plugin.getNationManager().isPlayerInNation(igniter, nid)) {
            event.setCancelled(true);
            igniter.sendMessage(Component.text("他国の領土です。TNTに着火できません。", NamedTextColor.RED));
         }
      }
   }

   /** 領土内での着火（焚き付け全般）を国民以外に対して禁止する。TNT以外の放火避けも兼ねる。 */
   @EventHandler(
      priority = EventPriority.LOWEST
   )
   public void onBlockIgnite(BlockIgniteEvent event) {
      Integer nid = this.plugin.getTerritoryManager().getNationAt(event.getBlock().getChunk());
      if (nid != null) {
         Player igniter = resolvePlayer(event.getIgnitingEntity());
         if (igniter == null) {
            igniter = event.getPlayer();
         }

         if (igniter != null && !this.plugin.getNationManager().isPlayerInNation(igniter, nid)) {
            event.setCancelled(true);
            igniter.sendMessage(Component.text("他国の領土です。火を付けられません。", NamedTextColor.RED));
         }
      }
   }

   /**
    * 起爆済みTNTを釣り竿で引っ掛けたら、そのTNTの持ち主を釣った人に付け替える。
    * 国民が起爆したTNTを国外の人が領土内へ引きずり込む、という抜け道を塞ぐ。
    */
   @EventHandler(
      priority = EventPriority.MONITOR,
      ignoreCancelled = true
   )
   public void onFishHookTnt(PlayerFishEvent event) {
      if (event.getState() == PlayerFishEvent.State.CAUGHT_ENTITY && event.getCaught() instanceof TNTPrimed tnt) {
         tnt.getPersistentDataContainer().set(this.tntOwnerKey, PersistentDataType.STRING, event.getPlayer().getUniqueId().toString());
      }
   }

   /**
    * TNTが起爆した瞬間に着火者を確定させ、エンティティ側へ焼き付ける。
    * ここで確定させておけば、爆発時点で着火者がログアウトしていても、
    * 導火線の途中でチャンクがアンロードされても判定がぶれない。
    */
   @EventHandler(
      priority = EventPriority.LOWEST
   )
   public void onTntSpawn(EntitySpawnEvent event) {
      if (event.getEntity() instanceof TNTPrimed tnt) {
         UUID placer = this.tntPlacers.remove(blockKey(tnt.getLocation().getBlock()));
         UUID owner = tnt.getSource() instanceof Player igniter ? igniter.getUniqueId() : placer;
         if (owner != null) {
            tnt.getPersistentDataContainer().set(this.tntOwnerKey, PersistentDataType.STRING, owner.toString());
         }
      }
   }

   @EventHandler
   public void onBlockExplode(BlockExplodeEvent event) {
      Iterator<Block> iterator = event.blockList().iterator();

      while (iterator.hasNext()) {
         Block b = iterator.next();
         Integer blockNationId = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
         if (blockNationId != null) {
            iterator.remove();
         }
      }
   }

   /**
    * 領土内のブロック破壊を弾く。
    * config の {@code protection.allow-citizen-tnt} が true のときだけ、
    * 着火者がその国の国民であるTNTを通す。既定は false ＝ 国民でも壊せない。
    */
   @EventHandler
   public void onEntityExplode(EntityExplodeEvent event) {
      int ownerNationId = event.getEntity() instanceof TNTPrimed tnt ? this.resolveTntNationId(tnt) : NO_NATION;
      Iterator<Block> iterator = event.blockList().iterator();

      while (iterator.hasNext()) {
         Block b = iterator.next();
         Integer blockNationId = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
         if (blockNationId != null && blockNationId != ownerNationId) {
            if (WarRestoreManager.isExplosionSuspended(blockNationId, event.getEntity())) {
               continue; // 戦時の保護解除（rules.protectionOff）。敵側参戦国の国民が着火したTNTだけ通す
            }

            iterator.remove();
         }
      }
   }

   @EventHandler
   public void onExplosionDamage(EntityDamageByEntityEvent event) {
      if (event.getCause() == DamageCause.BLOCK_EXPLOSION || event.getCause() == DamageCause.ENTITY_EXPLOSION) {
         Entity victim = event.getEntity();
         Integer victimNationId = this.plugin.getTerritoryManager().getNationAt(victim.getLocation().getChunk());
         if (victimNationId != null) {
            int ownerNationId = event.getDamager() instanceof TNTPrimed tnt ? this.resolveTntNationId(tnt) : NO_NATION;
            if (victimNationId != ownerNationId) {
               event.setCancelled(true);
            }
         }
      }
   }

   /**
    * TNTの着火者が所属する国家IDを返す。特定できなければ {@link #NO_NATION}。
    * DB照会が1回で済むよう、ブロックのループの外で1度だけ呼ぶこと。
    */
   private int resolveTntNationId(TNTPrimed tnt) {
      if (!this.plugin.getConfigManager().allowCitizenTnt) {
         // 国民の例外を無効化。領土内では誰が着火してもブロックは壊れない
         return NO_NATION;
      }

      UUID owner = this.readTntOwner(tnt);
      return owner == null ? NO_NATION : this.plugin.getNationManager().getPlayerNationId(owner);
   }

   /** 起爆時に焼き付けたUUIDを読む。無ければ getSource() にフォールバックする。 */
   private UUID readTntOwner(TNTPrimed tnt) {
      PersistentDataContainer container = tnt.getPersistentDataContainer();
      String stored = container.get(this.tntOwnerKey, PersistentDataType.STRING);
      if (stored != null) {
         try {
            return UUID.fromString(stored);
         } catch (IllegalArgumentException var5) {
            this.plugin.getLogger().warning("ProtectionListener: " + var5.getMessage());
         }
      }

      return tnt.getSource() instanceof Player igniter ? igniter.getUniqueId() : null;
   }

   /** 実行者となるプレイヤーを取り出す。矢やファイヤーチャージの場合は撃った人を返す。 */
   private static Player resolvePlayer(Entity entity) {
      if (entity instanceof Player player) {
         return player;
      } else {
         return entity instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter ? shooter : null;
      }
   }

   private static String blockKey(Block b) {
      return b.getWorld().getName() + "," + b.getX() + "," + b.getY() + "," + b.getZ();
   }
}

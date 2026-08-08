package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import java.util.Iterator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * 国家のコアブロックの入口と保護。
 *
 * <p>建国用ビーコンは設置しても消えてしまい、世界に痕跡が残らなかった。
 * いまはコア座標に本物のブロックが残り、
 *
 * <ul>
 *   <li>右クリックで国家管理メニュー（機密情報ファイルと同じ画面）を開く</li>
 *   <li>誰にも壊せない。爆発・延焼・エンダーマンでも消えない</li>
 *   <li>チャンクが読み込まれたときに、無くなっていれば置き直す</li>
 * </ul>
 *
 * を担当する。
 */
public class CoreBlockListener implements Listener {
   private final NationPlugin plugin;

   public CoreBlockListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   /**
    * コアを右クリックすると管理メニューが開く。
    *
    * <p>開けるのはその国の国民と、フラグが有効な場合の管理者（op / nation.admin.nexus）。
    * 国民にはメニューの中身を所属と代表かどうかで {@code GUIManager.openMainMenu} 側が出し分け、
    * 管理者には対象国ID付きの {@code GUIManager.openAdminNationMenu} を開く。
    */
   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onCoreRightClick(PlayerInteractEvent event) {
      if (event.getHand() != EquipmentSlot.HAND || event.getAction() != Action.RIGHT_CLICK_BLOCK) {
         return;
      }

      // スニーク＋手に何か持っている場合はバニラどおりに通す。
      // ここを塞ぐと、コアに向けてブロックを置くという普通の操作ができなくなる。
      // 他国民の設置は ProtectionListener の領土保護が別途弾く。
      if (event.getPlayer().isSneaking() && event.getItem() != null) {
         return;
      }

      Block block = event.getClickedBlock();
      if (block == null) {
         return;
      }

      Integer nationId = this.plugin.getNationManager().getNationAtCore(block.getLocation());
      if (nationId == null) {
         return;
      }

      // バニラのビーコン画面を開かせない。
      event.setCancelled(true);
      Player player = event.getPlayer();
      Nation n = this.plugin.getNationManager().getNation(nationId);

      if (!this.plugin.getNationManager().isPlayerInNation(player, nationId)) {
         // 管理者は非国民でもコアから管理者用メニューを開ける。
         // 一般向けの openMainMenu は「開いた本人の所属国」を引く作りで他国のコアでは意味を成さないため、
         // 対象国IDを直接渡す管理者用画面に振り分ける。フラグ false で従来どおり全拒否に戻る。
         if (this.plugin.getConfigManager().visitorNexusEnabled
               && (player.isOp() || player.hasPermission("nation.admin.nexus"))) {
            this.plugin.getGuiManager().openAdminNationMenu(player, nationId);
            return;
         }

         player.sendMessage(
            Component.text("ここは国家「" + (n != null ? n.getName() : "不明") + "」のコアです。国民でなければ操作できません。", NamedTextColor.RED)
         );
         return;
      }

      this.plugin.getGuiManager().openMainMenu(player);
   }

   /**
    * nexus 設置モード中に置いた最初のブロックの位置へコアを移す。
    *
    * <p>設置自体はキャンセルするので、置こうとしたブロックは手元に残る。
    * 領土保護に弾かれた設置では動かないよう {@code ignoreCancelled} を立ててある。
    *
    * <p><b>実際の移設は次のティックで行う。</b>キャンセルされた {@code BlockPlaceEvent} は
    * 全ハンドラの実行が終わったあとに元のブロックへ戻されるため、このハンドラの中で
    * コアブロックを置くと、直後の復元で打ち消される。
    */
   @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
   public void onNexusPlace(BlockPlaceEvent event) {
      Player player = event.getPlayer();
      if (!this.plugin.getNationManager().isAwaitingNexusMove(player)) {
         return;
      }

      event.setCancelled(true);
      Location target = event.getBlock().getLocation().clone();

      Bukkit.getScheduler().runTask(this.plugin, () -> {
         if (!this.plugin.getNationManager().isAwaitingNexusMove(player)) {
            return;
         }

         String error = this.plugin.getNationManager().moveNexusTo(player, target);
         if (error != null) {
            player.sendMessage(Component.text(error, NamedTextColor.RED));
            // モードは維持する。置く場所を選び直せば済むので、やり直しのたびにコマンドを打たせない。
            return;
         }

         this.plugin.getNationManager().awaitingNexusMove.remove(player.getUniqueId());
      });
   }

   /** コアは誰にも壊させない。解散は管理メニューから行う。 */
   @EventHandler(priority = EventPriority.LOWEST)
   public void onCoreBreak(BlockBreakEvent event) {
      Integer nationId = this.plugin.getNationManager().getNationAtCore(event.getBlock().getLocation());
      if (nationId == null) {
         return;
      }

      event.setCancelled(true);
      Nation n = this.plugin.getNationManager().getNation(nationId);
      event.getPlayer()
         .sendMessage(
            Component.text(
               "国家「" + (n != null ? n.getName() : "不明") + "」のコアは破壊できません。国を解散するとコアも消えます。", NamedTextColor.RED
            )
         );
   }

   /** 爆発の巻き込みからコアを守る。領土の保護をすり抜けた場合の最後の砦。 */
   @EventHandler(priority = EventPriority.LOWEST)
   public void onEntityExplode(EntityExplodeEvent event) {
      this.removeCoresFrom(event.blockList().iterator());
   }

   @EventHandler(priority = EventPriority.LOWEST)
   public void onBlockExplode(BlockExplodeEvent event) {
      this.removeCoresFrom(event.blockList().iterator());
   }

   private void removeCoresFrom(Iterator<Block> blocks) {
      while (blocks.hasNext()) {
         if (this.plugin.getNationManager().getNationAtCore(blocks.next().getLocation()) != null) {
            blocks.remove();
         }
      }
   }

   /** 延焼で消えない。 */
   @EventHandler(priority = EventPriority.LOWEST)
   public void onCoreBurn(BlockBurnEvent event) {
      if (this.plugin.getNationManager().getNationAtCore(event.getBlock().getLocation()) != null) {
         event.setCancelled(true);
      }
   }

   /** 自然消滅（氷が溶ける等）で消えない。コアブロックを変更したときの保険。 */
   @EventHandler(priority = EventPriority.LOWEST)
   public void onCoreFade(BlockFadeEvent event) {
      if (this.plugin.getNationManager().getNationAtCore(event.getBlock().getLocation()) != null) {
         event.setCancelled(true);
      }
   }

   /** エンダーマンが持ち去らない。 */
   @EventHandler(priority = EventPriority.LOWEST)
   public void onEntityChangeBlock(EntityChangeBlockEvent event) {
      if (this.plugin.getNationManager().getNationAtCore(event.getBlock().getLocation()) != null) {
         event.setCancelled(true);
      }
   }

   /**
    * チャンクが読み込まれたとき、そこにコアがあるのに現物が無ければ置き直す。
    *
    * <p>1.1 より前に建国された国はコアブロックを持っていないので、ここで後から入る。
    * プレイヤーが何かを建てている場合は上書きせず、ログに残すだけにする。
    */
   @EventHandler
   public void onChunkLoad(ChunkLoadEvent event) {
      Chunk chunk = event.getChunk();
      Integer nationId = this.plugin.getNationManager().getNationWithCoreInChunk(chunk.getWorld().getName(), chunk.getX(), chunk.getZ());
      if (nationId == null) {
         return;
      }

      Nation n = this.plugin.getNationManager().getNation(nationId);
      if (n != null) {
         this.plugin.getNationManager().ensureCoreBlock(n, false);
      }
   }
}

package com.example.nationsystem.listeners;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.managers.WarRestoreManager;
import org.bukkit.block.Block;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

/**
 * 戦時のドロップ抑制。アイテム複製対策の第二層（確定版 2026-08-08 §5-1）。
 *
 * <p>保護解除中（{@code rules.protectionOff}）の戦争で壊されたブロックは、終戦後に
 * CoreProtect で復元される（{@link WarRestoreManager}）。壊したときのドロップを
 * そのまま持ち帰れると「拾ったアイテム＋復元されたブロック」の二重取りになるため、
 * <b>復元される予定の破壊はドロップさせない</b>。
 *
 * <ul>
 *   <li>手掘り: {@link BlockBreakEvent#setDropItems}(false)。壊した本人が復元対象
 *       （敵側参戦国の国民。演習は両陣営）のときだけ。</li>
 *   <li>爆発: {@link EntityExplodeEvent#setYield}(0)。爆風は着火者以外のブロックも
 *       巻き込むので、復元対象チャンクに触れる爆発はドロップ率ごと 0 にする（安全側）。</li>
 * </ul>
 *
 * <p>判定はすべて {@link WarRestoreManager} の volatile 集合への参照だけで、
 * <b>対象の戦争が無い平時は先頭の1判定で即 return する</b>（保護判定の共通経路には触れない）。
 * 復元されない破壊（features.war-auto-rollback が OFF のときなど）は抑制しない。
 */
public class WarZoneListener implements Listener {
   private final NationPlugin plugin;

   public WarZoneListener(NationPlugin plugin) {
      this.plugin = plugin;
   }

   /**
    * 復元予定チャンクでの手掘りのドロップを止める。
    *
    * <p>HIGHEST なのは、保護側（{@code ProtectionListener}）がキャンセルしなかった＝
    * 実際に壊れることが確定した後で判定するため。
    */
   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void onBlockBreak(BlockBreakEvent event) {
      if (!WarRestoreManager.anyRestorePlanned()) {
         return; // 平時はここで抜ける
      }

      Integer nid = this.plugin.getTerritoryManager().getNationAt(event.getBlock().getChunk());
      if (nid != null && WarRestoreManager.isDropSuppressed(nid, event.getPlayer())) {
         event.setDropItems(false);
      }
   }

   /** 復元予定チャンクに触れる爆発のドロップ率を 0 にする。 */
   @EventHandler(
      priority = EventPriority.HIGHEST,
      ignoreCancelled = true
   )
   public void onEntityExplode(EntityExplodeEvent event) {
      if (!WarRestoreManager.anyRestorePlanned()) {
         return; // 平時はここで抜ける
      }

      // blockList は ProtectionListener が保護分を除去した後の「実際に壊れるブロック」
      for (Block b : event.blockList()) {
         Integer nid = this.plugin.getTerritoryManager().getNationAt(b.getChunk());
         if (nid != null && WarRestoreManager.isRollbackPlanned(nid)) {
            event.setYield(0.0F);
            return;
         }
      }
   }
}

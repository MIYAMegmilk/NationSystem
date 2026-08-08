package com.example.nationsystem.models;

import java.util.UUID;
import org.bukkit.Location;

/**
 * 占領の旗1本。{@code {war_flags}} の1行に対応する表示用キャッシュ。
 *
 * <p>{@link War} と同じ流儀で DB が正。進行（progress_seconds）や状態遷移は
 * 「条件付き UPDATE の影響行数=1」を勝ち取ってからキャッシュへ反映する。
 * setter を呼んだだけでは何も確定しない。
 *
 * <h2>旗ブロックの位置はメモリのみ</h2>
 * <p>{@code {war_flags}} はチャンク座標までしか持たない（テーブルは第1波で確定済み）。
 * 旗のバナーブロックの正確な位置（{@link #getBlockLocation()}）は設置を見たサーバーの
 * メモリにだけあり、再起動後は null に戻る。その場合は OccupationManager がチャンクの
 * タイルエンティティからバナーを探し直す。
 */
public class WarFlag {
   private final int id;
   private final int warId;
   private final String world;
   private final int chunkX;
   private final int chunkZ;
   private final UUID placedBy;
   /** true なら防衛側による奪還の旗（DB の status は RECAPTURING 系）。 */
   private final boolean recapture;
   private WarFlag.FlagStatus status;
   private int progressSeconds;
   /** 旗のバナーブロックの位置。メモリのみ（再起動後は null）。 */
   private Location blockLocation;

   public WarFlag(int id, int warId, String world, int chunkX, int chunkZ, UUID placedBy, boolean recapture) {
      this.id = id;
      this.warId = warId;
      this.world = world;
      this.chunkX = chunkX;
      this.chunkZ = chunkZ;
      this.placedBy = placedBy;
      this.recapture = recapture;
      this.status = recapture ? WarFlag.FlagStatus.RECAPTURING : WarFlag.FlagStatus.RAISING;
   }

   public int getId() {
      return this.id;
   }

   public int getWarId() {
      return this.warId;
   }

   public String getWorld() {
      return this.world;
   }

   public int getChunkX() {
      return this.chunkX;
   }

   public int getChunkZ() {
      return this.chunkZ;
   }

   public UUID getPlacedBy() {
      return this.placedBy;
   }

   /** 防衛側による奪還の旗か。攻撃側の通常の旗なら false。 */
   public boolean isRecapture() {
      return this.recapture;
   }

   public WarFlag.FlagStatus getStatus() {
      return this.status;
   }

   public void setStatus(WarFlag.FlagStatus status) {
      this.status = status;
   }

   public int getProgressSeconds() {
      return this.progressSeconds;
   }

   public void setProgressSeconds(int progressSeconds) {
      this.progressSeconds = progressSeconds;
   }

   public Location getBlockLocation() {
      return this.blockLocation;
   }

   public void setBlockLocation(Location blockLocation) {
      this.blockLocation = blockLocation;
   }

   /**
    * 旗の状態。DB の {@code {war_flags}.status} と同じ綴りで保存する。
    *
    * <pre>
    * RAISING     → CAPTURED（攻撃側の占領完了）/ BROKEN（破壊・終戦）
    * RECAPTURING → RECAPTURED（奪還完了。同時に元の CAPTURED 行を BROKEN へ戻す）/ BROKEN
    * </pre>
    */
   public static enum FlagStatus {
      /** 攻撃側が掲揚中。{@code raising_lock=1}。 */
      RAISING,
      /** 防衛側が CAPTURED チャンクで奪還中。{@code raising_lock=1}。 */
      RECAPTURING,
      /** 占領完了。このチャンクは占領数に数える。{@code raising_lock} は NULL。 */
      CAPTURED,
      /** 破壊・撤去・終戦・奪還による無効化。{@code raising_lock} は NULL。 */
      BROKEN,
      /** 奪還完了した奪還旗そのもの（終端状態。占領数には数えない）。 */
      RECAPTURED;

      /** 進行中（毎秒タスクの対象）か。 */
      public boolean isActive() {
         return this == RAISING || this == RECAPTURING;
      }
   }
}

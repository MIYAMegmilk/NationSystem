package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.War;
import com.example.nationsystem.models.WarFlag;
import com.example.nationsystem.models.WarRules;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 領土占領（旗）の進行を管理する（確定版 §4、第2波ユニット D）。
 *
 * <p>正は {@code {war_flags}}。進行（progress_seconds）は「旗のあるワールドを持つサーバー」だけが
 * 相対 UPDATE（{@code progress_seconds = progress_seconds + 1}）で書く。状態遷移
 * （CAPTURED / BROKEN / RECAPTURED）は条件付き UPDATE の影響行数=1 で排他する。
 *
 * <h2>旗のルール（既定は確定版 §4）</h2>
 * <p>占有時間・攻側の同時本数・再設置クールダウンは 1.6 から<b>戦争ごとのルール</b>
 * （宣戦GUIで設定・{@code {wars}} のスナップショット）。それ以外は config。
 * <ul>
 *   <li>旗 = 任意のバナー。防衛国の領土チャンクにだけ立てられる（コアのチャンクは対象外）</li>
 *   <li>下が固体・チャンク地表高±10以内・1チャンク1本（UNIQUE 制約が最終防衛）・攻側同時本数はルール（既定2本）</li>
 *   <li>破壊後はルールの秒数（既定60秒）同チャンクに再設置できない</li>
 *   <li>攻側在圏（半径20ブロック・生存者）で +1/秒。攻側不在かつ防側在圏で -2/秒（0未満にしない）</li>
 *   <li>ルールの占有時間（既定300秒）到達で CAPTURED。CAPTURED チャンクに防衛側が旗を立てると同ルールで奪還（RECAPTURING）</li>
 *   <li>旗の周囲 3x3x3 はブロック設置不可（埋め殺し禁止）。旗ブロック自体の通常破壊は正規手段</li>
 * </ul>
 *
 * <h2>生成順</h2>
 * <p>終戦フックの登録と再起動リカバリで {@link WarManager} を使うので、
 * <b>WarManager の後に生成すること。</b>
 *
 * <h2>占領勝利の終戦遷移について</h2>
 * <p>{@code {wars}} の勝利遷移は WarManager の管轄。占領数が必要数
 * （戦争ごとの必要占有量ルール。計算は {@link #requiredCaptures}）に達したかの判定はここ
 * （{@link #isOccupationComplete}）が持ち、終戦遷移そのものは
 * {@link WarManager#endByOccupation} へ渡す（到達の記録と放送はここで行う）。
 */
public class OccupationManager {
   private final NationPlugin plugin;
   /** 進行中（RAISING / RECAPTURING）の旗。旗 ID → 旗。このサーバーにワールドがあるものだけ。 */
   private final Map<Integer, WarFlag> activeFlags = new ConcurrentHashMap<>();
   /** 進行中の旗が属する戦争。戦争 ID → War（表示用キャッシュ。正は DB）。 */
   private final Map<Integer, War> flagWars = new ConcurrentHashMap<>();
   /** 占領に必要なチャンク数。戦争 ID → 必要数。初回判定時に防衛側の領土数から確定する。 */
   private final Map<Integer, Integer> requiredByWar = new ConcurrentHashMap<>();
   /** 旗の進行 UPDATE を投げている最中の旗 ID。毎秒 tick から同じ旗へ重ねて投げないため。 */
   private final Set<Integer> flagOpInFlight = ConcurrentHashMap.newKeySet();
   /** 占領目標到達を放送済みの戦争 ID（多重放送の抑止。決着自体は WarManager 側で排他される）。 */
   private final Set<Integer> completeAnnounced = ConcurrentHashMap.newKeySet();
   /** 旗の発光マーカー（BlockDisplay）。旗 ID → マーカーの UUID。ワールドを持つこのサーバーのみ。 */
   private final Map<Integer, UUID> markerUuids = new ConcurrentHashMap<>();
   /** マーカー個体の識別タグ（PDC）。{@code {war_flags}.marker_uuid} 列とあわせて二段構えで迷子を掃除する。 */
   private final NamespacedKey markerKey;
   /**
    * 旗ごとの前回加算時刻（{@link System#nanoTime}）。旗 ID → 前回加算のナノ秒。
    *
    * <p>タイマーは tick 基準（20 tick 周期）なので、{@code /tick rate} でサーバー tick を
    * 速められると tick() の実行間隔が実時間で縮み、+1/秒 のはずの進行が加速してしまう
    * （実戦テストで rate 1000 中に約35倍速を実測）。加算・逆戻りの直前にこの実時間を見て、
    * 前回から {@link #ADVANCE_MIN_INTERVAL_NANOS} 未満なら書かないことで、進行を実時間の
    * 毎秒1回に固定する。
    */
   private final Map<Integer, Long> lastAdvanceNanos = new ConcurrentHashMap<>();
   /** 1秒周期タスク。進行中の旗がある時だけ回す。生成・破棄は {@link #startTaskIfNeeded} と tick() のみ。 */
   private BukkitRunnable task;

   /** 進行 UPDATE の最短間隔（実時間）。tick のわずかな揺らぎで1秒に2回入らないよう 950ms。 */
   private static final long ADVANCE_MIN_INTERVAL_NANOS = 950L * 1000L * 1000L;

   public OccupationManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.markerKey = new NamespacedKey(plugin, "war_flag_marker");
      this.loadActiveFlags();
      this.sweepOrphanMarkers();
      plugin.getWarManager().registerWarEndHook(this::onWarEnd);
      this.startTaskIfNeeded();
   }

   /** バナー設置の判定結果。IGNORED はただのバナー（旗として扱わない）。 */
   public static enum PlaceOutcome {
      IGNORED,
      PLACED,
      DENIED;
   }

   // ==================================================================
   // 設置（FlagListener から呼ばれる）
   // ==================================================================

   /**
    * バナー設置を旗として受理できるか判定し、受理なら {@code {war_flags}} へ登録する。
    *
    * <p>DENIED のときは理由をプレイヤーへ送信済み。IGNORED は占領と無関係な
    * 通常のバナー設置なので、呼び出し側は何もしない。
    */
   public OccupationManager.PlaceOutcome handleBannerPlace(Player player, Block block) {
      if (!this.plugin.getConfigManager().warOccupationEnabled) {
         return OccupationManager.PlaceOutcome.IGNORED;
      }

      if (!Tag.BANNERS.isTagged(block.getType())) {
         return OccupationManager.PlaceOutcome.IGNORED;
      }

      int nid = this.plugin.getNationManager().getPlayerNationId(player.getUniqueId());
      if (nid <= 0) {
         return OccupationManager.PlaceOutcome.IGNORED;
      }

      War war = this.plugin.getWarManager().getWarAsMember(nid);
      if (war == null || !war.isDbBacked() || war.getStatus() != War.WarStatus.ACTIVE) {
         return OccupationManager.PlaceOutcome.IGNORED;
      }

      WarRules rules = war.getRules();
      if (rules == null || rules.victory() != WarRules.VictoryCondition.OCCUPATION) {
         return OccupationManager.PlaceOutcome.IGNORED;
      }

      String world = block.getWorld().getName();
      int cx = block.getX() >> 4;
      int cz = block.getZ() >> 4;

      // 旗は防衛国の領土チャンクにだけ立つ（占領数の分母が防衛側の開戦時領土のため）
      Integer owner = this.plugin.getTerritoryManager().getNationAt(world, cx, cz);
      if (owner == null || owner != war.getDefenderId()) {
         return OccupationManager.PlaceOutcome.IGNORED;
      }

      boolean attackerSide = nid == war.getAttackerId() || war.getAttackerHelpers().contains(nid);
      boolean defenderSide = nid == war.getDefenderId() || war.getDefenderHelpers().contains(nid);
      boolean captured = this.isChunkCaptured(war.getId(), world, cx, cz);
      boolean recapture;
      if (attackerSide) {
         if (captured) {
            return this.deny(player, "このチャンクは既に占領済みです。");
         }

         recapture = false;
      } else if (defenderSide) {
         if (!captured) {
            // 自国領土での通常のバナー設置。奪還は CAPTURED チャンクに限る
            return OccupationManager.PlaceOutcome.IGNORED;
         }

         recapture = true;
      } else {
         return OccupationManager.PlaceOutcome.IGNORED;
      }

      // コアのチャンクは占領対象外（確定版 §4）
      Nation defender = this.plugin.getNationManager().getNation(war.getDefenderId());
      Location core = defender != null ? defender.getCoreLocation() : null;
      if (core != null
         && core.getWorld() != null
         && core.getWorld().getName().equals(world)
         && (core.getBlockX() >> 4) == cx
         && (core.getBlockZ() >> 4) == cz) {
         return this.deny(player, "コアのあるチャンクは占領できません。");
      }

      if (!block.getRelative(BlockFace.DOWN).isSolid()) {
         return this.deny(player, "旗は固体ブロックの上にしか立てられません。");
      }

      // getHighestBlockYAt は RegionAccessor 宣言（World が継承。確定版 §5-7）
      int surface = block.getWorld().getHighestBlockYAt(block.getX(), block.getZ());
      int range = this.surfaceRange();
      if (Math.abs(block.getY() - surface) > range) {
         return this.deny(player, "旗は地表の高さ±" + range + "ブロック以内にしか立てられません。");
      }

      // 既存の旗の 3x3x3 に食い込む位置（隣接チャンクの旗の際）には立てられない
      if (this.isNearActiveFlag(block)) {
         return this.deny(player, "他の旗のすぐそばには設置できません。");
      }

      if (!recapture && this.countRaisingFlags(war.getId()) >= this.maxRaisingFlags(war)) {
         return this.deny(player, "同時に立てられる旗は " + this.maxRaisingFlags(war) + " 本までです。");
      }

      long cooldownLeft = this.replaceCooldownLeft(war, world, cx, cz);
      if (cooldownLeft > 0L) {
         return this.deny(player, "このチャンクは旗が折られた直後です。あと約 " + cooldownLeft + " 秒で再設置できます。");
      }

      int flagId = this.insertFlag(war.getId(), world, cx, cz, player.getUniqueId(), recapture);
      if (flagId <= 0) {
         // UNIQUE(war_id, world, chunk_x, chunk_z, raising_lock) に弾かれた（同時設置の負け）か保存失敗
         return this.deny(player, "このチャンクには既に進行中の旗があります。");
      }

      WarFlag flag = new WarFlag(flagId, war.getId(), world, cx, cz, player.getUniqueId(), recapture);
      flag.setBlockLocation(block.getLocation());
      this.activeFlags.put(flagId, flag);
      this.flagWars.put(war.getId(), war);
      this.ensureMarkerAlive(flag);
      this.startTaskIfNeeded();

      this.logEvent(
         war.getId(),
         recapture ? "FLAG_RECAPTURE_START" : "FLAG_PLACE",
         player.getUniqueId(),
         this.chunkJson(world, cx, cz, null),
         false
      );
      String actorNation = this.nationName(nid);
      Bukkit.broadcast(
         Component.text("【占領】 ", NamedTextColor.RED)
            .append(
               Component.text(
                  recapture
                     ? actorNation + " がチャンク (" + cx + ", " + cz + ") の奪還を開始しました！"
                     : actorNation + " が " + this.nationName(war.getDefenderId()) + " の領土 (" + cx + ", " + cz + ") に旗を立てました！",
                  NamedTextColor.WHITE
               )
            )
      );
      return OccupationManager.PlaceOutcome.PLACED;
   }

   /**
    * そのブロック位置が進行中の旗の周囲 3x3x3（埋め殺し禁止範囲）に入っているか。
    *
    * <p>旗の位置が分からない旗（再起動直後など）は判定できないので対象外。
    * 進行中の旗が1本も無ければ即 false（通常時のコストをゼロにする）。
    */
   public boolean isNearActiveFlag(Block block) {
      if (this.activeFlags.isEmpty()) {
         return false;
      }

      for (WarFlag flag : this.activeFlags.values()) {
         Location loc = flag.getBlockLocation();
         if (loc == null || loc.getWorld() == null || !loc.getWorld().getName().equals(block.getWorld().getName())) {
            continue;
         }

         if (Math.abs(block.getX() - loc.getBlockX()) <= 1
            && Math.abs(block.getY() - loc.getBlockY()) <= 1
            && Math.abs(block.getZ() - loc.getBlockZ()) <= 1) {
            return true;
         }
      }

      return false;
   }

   // ==================================================================
   // 破壊（FlagListener から呼ばれる）
   // ==================================================================

   /**
    * バナー破壊が進行中の旗に対するものなら、旗を BROKEN にする。
    *
    * <p>旗ブロックの通常破壊は防衛側（と、旗を引き揚げたい設置側）の正規手段（確定版 §4。
    * ヒット制はコアだけ）。戦争の当事者でないプレイヤーの破壊は旗として扱わない。
    *
    * @return 旗として処理したら true（呼び出し側は破壊を通す）
    */
   public boolean handleBannerBreak(Player breaker, Block block) {
      if (this.activeFlags.isEmpty() || !Tag.BANNERS.isTagged(block.getType())) {
         return false;
      }

      WarFlag flag = this.findActiveFlagAt(block);
      if (flag == null) {
         return false;
      }

      War war = this.flagWars.get(flag.getWarId());
      if (war == null) {
         return false;
      }

      int nid = this.plugin.getNationManager().getPlayerNationId(breaker.getUniqueId());
      boolean participant = nid > 0
         && (nid == war.getAttackerId()
            || nid == war.getDefenderId()
            || war.getAttackerHelpers().contains(nid)
            || war.getDefenderHelpers().contains(nid));
      if (!participant) {
         return false;
      }

      if (!this.markFlagEnded(flag, WarFlag.FlagStatus.BROKEN)) {
         return false;
      }

      this.logEvent(
         flag.getWarId(), "FLAG_BREAK", breaker.getUniqueId(), this.chunkJson(flag.getWorld(), flag.getChunkX(), flag.getChunkZ(), null), false
      );
      Bukkit.broadcast(
         Component.text("【占領】 ", NamedTextColor.RED)
            .append(
               Component.text(
                  "チャンク (" + flag.getChunkX() + ", " + flag.getChunkZ() + ") の旗が折られました。（" + this.nationName(nid) + "）",
                  NamedTextColor.WHITE
               )
            )
      );
      return true;
   }

   /** ブロック位置（位置が不明なら同チャンク）に一致する進行中の旗。無ければ null。 */
   private WarFlag findActiveFlagAt(Block block) {
      String world = block.getWorld().getName();
      int cx = block.getX() >> 4;
      int cz = block.getZ() >> 4;

      for (WarFlag flag : this.activeFlags.values()) {
         if (!flag.getWorld().equals(world) || flag.getChunkX() != cx || flag.getChunkZ() != cz) {
            continue;
         }

         Location loc = flag.getBlockLocation();
         if (loc == null) {
            // 再起動直後で位置が分からない。1チャンク1本なので、このチャンクのバナー破壊を旗とみなす
            return flag;
         }

         if (loc.getBlockX() == block.getX() && loc.getBlockY() == block.getY() && loc.getBlockZ() == block.getZ()) {
            return flag;
         }
      }

      return null;
   }

   // ==================================================================
   // 進行（1秒周期。進行中の旗がある時だけ回す）
   // ==================================================================

   /**
    * 周期タスクを起こす（無ければ）。
    *
    * <p>タイマーは<b>常に1本</b>を保証する。生成はメインスレッド限定（別スレッドから
    * 呼ばれたらメインへ回送）＋ synchronized で守り、停止は tick() が「自分自身」を
    * cancel する（{@link BukkitRunnable#cancel}）。フィールド経由の cancel だと、
    * 万一フィールドが差し替わっていた場合に古いタイマーを誰も止められなくなるため。
    */
   private synchronized void startTaskIfNeeded() {
      if (this.task != null || this.activeFlags.isEmpty()) {
         return;
      }

      if (!Bukkit.isPrimaryThread()) {
         Bukkit.getScheduler().runTask(this.plugin, this::startTaskIfNeeded);
         return;
      }

      BukkitRunnable runnable = new BukkitRunnable() {
         @Override
         public void run() {
            OccupationManager.this.tick(this);
         }
      };
      this.task = runnable;
      runnable.runTaskTimer(this.plugin, 20L, 20L);
   }

   private void tick(BukkitRunnable self) {
      if (this.activeFlags.isEmpty()) {
         // 自分自身を止める。フィールドが自分なら空にして、次の設置で作り直させる
         self.cancel();
         synchronized (this) {
            if (this.task == self) {
               this.task = null;
            }
         }

         return;
      }

      WarGuardManager guard = this.plugin.getWarGuardManager();
      if (guard != null && guard.isFrozen()) {
         return; // 緊急停止中は旗を進めない（逆戻りもしない。タスクは維持して解除後に再開）
      }

      int radiusSq = this.presenceRadius() * this.presenceRadius();

      for (WarFlag flag : new ArrayList<>(this.activeFlags.values())) {
         War war = this.flagWars.get(flag.getWarId());
         if (war == null || war.getStatus() != War.WarStatus.ACTIVE) {
            // 終戦の後始末はフック側でやる。ここでは進めないだけ
            continue;
         }

         // 占有時間は戦争ごとのルール（1.6）なので、旗の属する戦争から引く
         int cap = this.captureSeconds(war);

         World world = Bukkit.getWorld(flag.getWorld());
         if (world == null || !world.isChunkLoaded(flag.getChunkX(), flag.getChunkZ())) {
            // 在圏者ゼロならチャンクは読み込まれない＝進行も逆戻りもしない（攻側在圏時のみ進行の仕様どおり）
            continue;
         }

         if (!this.ensureFlagBlock(flag, world)) {
            continue;
         }

         this.ensureMarkerAlive(flag);
         Location flagLoc = flag.getBlockLocation();
         boolean attackerPresent = false;
         boolean defenderPresent = false;

         for (Player p : world.getPlayers()) {
            if (p.isDead() || p.getGameMode() == GameMode.SPECTATOR) {
               continue;
            }

            if (p.getLocation().distanceSquared(flagLoc) > radiusSq) {
               continue;
            }

            int nid = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
            if (nid <= 0) {
               continue;
            }

            if (nid == war.getAttackerId() || war.getAttackerHelpers().contains(nid)) {
               attackerPresent = true;
            } else if (nid == war.getDefenderId() || war.getDefenderHelpers().contains(nid)) {
               defenderPresent = true;
            }
         }

         boolean raiserPresent = flag.isRecapture() ? defenderPresent : attackerPresent;
         boolean opponentPresent = flag.isRecapture() ? attackerPresent : defenderPresent;
         this.sendProgressBar(flag, world, cap);
         this.advanceFlag(flag, war, cap, raiserPresent, opponentPresent);
      }
   }

   /**
    * 旗のバナーブロックの位置を確定させる。
    *
    * <p>再起動後は位置がメモリに無いので、チャンクのタイルエンティティからバナーを探す
    * （バナーはブロックエンティティ）。見つからない＝旗が消えている（爆発・水流など
    * イベントで拾えない破壊）ので BROKEN にする。
    *
    * @return 進行を続けてよければ true
    */
   private boolean ensureFlagBlock(WarFlag flag, World world) {
      Location loc = flag.getBlockLocation();
      if (loc != null) {
         if (!Tag.BANNERS.isTagged(loc.getBlock().getType())) {
            this.breakSilently(flag, "旗ブロックの消失");
            return false;
         }

         return true;
      }

      for (BlockState state : world.getChunkAt(flag.getChunkX(), flag.getChunkZ()).getTileEntities()) {
         if (Tag.BANNERS.isTagged(state.getType())) {
            flag.setBlockLocation(state.getLocation());
            return true;
         }
      }

      this.breakSilently(flag, "再起動後に旗ブロックを発見できず");
      return false;
   }

   /** イベントで拾えない消え方をした旗の後始末。 */
   private void breakSilently(WarFlag flag, String reason) {
      if (this.markFlagEnded(flag, WarFlag.FlagStatus.BROKEN)) {
         this.logEvent(flag.getWarId(), "FLAG_BREAK", null, this.chunkJson(flag.getWorld(), flag.getChunkX(), flag.getChunkZ(), reason), false);
      }
   }

   /** 旗のチャンク在圏者へ進行状況をアクションバーで出す。 */
   private void sendProgressBar(WarFlag flag, World world, int cap) {
      String label = flag.isRecapture() ? "奪還中" : "占領中";
      Component bar = Component.text(
         label + " " + Math.min(flag.getProgressSeconds(), cap) + "/" + cap + "秒",
         flag.isRecapture() ? NamedTextColor.AQUA : NamedTextColor.RED
      );

      for (Player p : world.getPlayers()) {
         Location at = p.getLocation();
         if ((at.getBlockX() >> 4) == flag.getChunkX() && (at.getBlockZ() >> 4) == flag.getChunkZ()) {
            p.sendActionBar(bar);
         }
      }
   }

   /**
    * 進行の相対 UPDATE を1旗ぶん投げる（非同期）。同じ旗へは同時に1本だけ。
    *
    * <p>加算（+1）も逆戻り（decay）も<b>実時間で毎秒1回まで</b>。タイマーは tick 基準なので、
    * {@code /tick rate} で tick が加速しても進行速度が変わらないよう、ここで実時間を見て絞る。
    */
   private void advanceFlag(WarFlag flag, War war, int cap, boolean raiserPresent, boolean opponentPresent) {
      if (!raiserPresent && (!opponentPresent || flag.getProgressSeconds() <= 0)) {
         return;
      }

      final int flagId = flag.getId();
      final long now = System.nanoTime();
      Long last = this.lastAdvanceNanos.get(flagId);
      if (last != null && now - last < ADVANCE_MIN_INTERVAL_NANOS) {
         return;
      }

      if (!this.flagOpInFlight.add(flagId)) {
         return;
      }

      this.lastAdvanceNanos.put(flagId, now);

      final int decay = this.decayPerSecond();
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            if (raiserPresent) {
               this.executeUpdate(
                  "UPDATE {war_flags} SET progress_seconds = progress_seconds + 1 WHERE id = ? AND raising_lock = 1 AND progress_seconds < ?",
                  flagId, cap
               );
            } else {
               // 攻側不在＋防側在圏は 2倍速で逆戻り。0 未満にはしない
               this.executeUpdate(
                  "UPDATE {war_flags} SET progress_seconds = CASE WHEN progress_seconds > ? THEN progress_seconds - ? ELSE 0 END"
                     + " WHERE id = ? AND raising_lock = 1",
                  decay, decay, flagId
               );
            }

            final int progress = this.queryProgress(flagId);
            Bukkit.getScheduler().runTask(this.plugin, () -> flag.setProgressSeconds(progress));
            if (raiserPresent && progress >= cap) {
               this.attemptCapture(flag, war, cap);
            }
         } finally {
            this.flagOpInFlight.remove(flagId);
         }
      });
   }

   /**
    * 満了遷移（非同期スレッドから呼ばれる）。条件付き UPDATE を勝ち取ったサーバーだけが
    * 後続の演出・判定へ進む。
    */
   private void attemptCapture(WarFlag flag, War war, int cap) {
      String toStatus = flag.isRecapture() ? "RECAPTURED" : "CAPTURED";
      int rows = this.executeUpdate(
         "UPDATE {war_flags} SET status = '" + toStatus + "', raising_lock = NULL, ended_at = ? WHERE id = ? AND raising_lock = 1 AND progress_seconds >= ?",
         LocalDateTime.now().toString(), flag.getId(), cap
      );
      if (rows != 1) {
         return;
      }

      if (flag.isRecapture()) {
         // 奪還完了。元の CAPTURED 行を BROKEN へ戻す（占領数から外れる）
         this.executeUpdate(
            "UPDATE {war_flags} SET status = 'BROKEN', ended_at = ? WHERE war_id = ? AND world = ? AND chunk_x = ? AND chunk_z = ? AND status = 'CAPTURED'",
            LocalDateTime.now().toString(), flag.getWarId(), flag.getWorld(), flag.getChunkX(), flag.getChunkZ()
         );
      }

      final int capturedNow = flag.isRecapture() ? -1 : this.countCapturedChunks(flag.getWarId());
      Bukkit.getScheduler().runTask(this.plugin, () -> {
         flag.setStatus(flag.isRecapture() ? WarFlag.FlagStatus.RECAPTURED : WarFlag.FlagStatus.CAPTURED);
         this.activeFlags.remove(flag.getId());
         this.lastAdvanceNanos.remove(flag.getId());
         this.removeMarker(flag.getId());
         this.logEvent(
            flag.getWarId(),
            flag.isRecapture() ? "FLAG_RECAPTURE" : "FLAG_CAPTURE",
            flag.getPlacedBy(),
            this.chunkJson(flag.getWorld(), flag.getChunkX(), flag.getChunkZ(), null),
            false
         );

         if (flag.isRecapture()) {
            Bukkit.broadcast(
               Component.text("【奪還】 ", NamedTextColor.AQUA)
                  .append(
                     Component.text(
                        this.nationName(war.getDefenderId()) + " がチャンク (" + flag.getChunkX() + ", " + flag.getChunkZ() + ") を奪還しました！",
                        NamedTextColor.WHITE
                     )
                  )
            );
            return;
         }

         int required = this.requiredCaptures(war);
         Bukkit.broadcast(
            Component.text("【占領】 ", NamedTextColor.RED)
               .append(
                  Component.text(
                     this.nationName(war.getAttackerId()) + " がチャンク (" + flag.getChunkX() + ", " + flag.getChunkZ() + ") を占領しました！（"
                        + capturedNow + " / " + required + "）",
                     NamedTextColor.WHITE
                  )
               )
         );

         if (capturedNow >= required && this.completeAnnounced.add(war.getId())) {
            // {wars} の勝利遷移は WarManager の管轄。ここでは到達の記録と放送を行い、
            // 終戦遷移そのものは endByOccupation（内部は条件付き UPDATE で排他）へ渡す
            this.logEvent(war.getId(), "OCCUPATION_COMPLETE", null, "{\"captured\":" + capturedNow + ",\"required\":" + required + "}", true);
            Bukkit.broadcast(
               Component.text("【占領】 ", NamedTextColor.GOLD)
                  .append(Component.text(this.nationName(war.getAttackerId()) + " が占領目標（" + required + " チャンク）に到達しました！", NamedTextColor.WHITE))
            );
            this.plugin.getWarManager().endByOccupation(war, flag.getPlacedBy());
         }
      });
   }

   // ==================================================================
   // 判定（WarManager との接続点）
   // ==================================================================

   /** その戦争で CAPTURED になっているチャンク数（DB を直接数える）。 */
   public int countCapturedChunks(int warId) {
      return this.queryCount("SELECT COUNT(*) FROM {war_flags} WHERE war_id = ? AND status = 'CAPTURED'", warId);
   }

   /**
    * 占領勝利に必要なチャンク数。
    *
    * <p>戦争ごとのルール（1.6・必要占有量）から計算する。割合モード（RATIO）は
    * {@code ceil(防衛領土数 × value/100)}、定数モード（CONSTANT）は {@code value}。
    * どちらも従来どおり {@code [war.occupation.required-min, required-max]} と
    * 防衛側領土数でクランプする。ルールを持たない古い戦争は従来式
    * {@code ceil(防衛領土数 × war.occupation.required-ratio)} のまま。
    *
    * <p>{@code {wars}} に開戦時の領土数の列は無いので、この戦争を初めて評価した時点の
    * 防衛側領土数（CLAIM+SPOILS）で確定し、以後は固定する。旗の進行はワールドを持つ
    * 1台だけが行うため、サーバー間で必要数がぶれることはない。
    */
   public int requiredCaptures(War war) {
      return this.requiredByWar.computeIfAbsent(war.getId(), id -> {
         int defCount = this.plugin.getTerritoryManager().getTotalChunkCount(war.getDefenderId());
         WarRules rules = war.getRules();
         WarRules.OccupationRequirement occ = rules != null ? rules.occupation() : null;
         int required;
         if (occ == null || occ.mode() == null || occ.value() <= 0) {
            required = (int)Math.ceil(defCount * this.requiredRatio());
         } else if (occ.mode() == WarRules.OccupationRequirement.Mode.CONSTANT) {
            required = occ.value();
         } else {
            required = (int)Math.ceil(defCount * (occ.value() / 100.0));
         }

         required = Math.max(this.requiredMin(), Math.min(this.requiredMax(), required));
         if (defCount > 0) {
            // 定数モードで防衛側の全領土数を超える要求になっても、達成不能にはしない
            required = Math.min(required, defCount);
         }

         return required;
      });
   }

   /** 占領数が必要数に達しているか。終戦遷移を持つ側（WarManager）から呼ぶための判定。 */
   public boolean isOccupationComplete(War war) {
      WarRules rules = war.getRules();
      if (rules == null || rules.victory() != WarRules.VictoryCondition.OCCUPATION) {
         return false;
      }

      return this.countCapturedChunks(war.getId()) >= this.requiredCaptures(war);
   }

   // ==================================================================
   // 終戦フック（全終戦経路・各サーバーで発火する）
   // ==================================================================

   private void onWarEnd(War war, Integer winnerId) {
      if (!war.isDbBacked()) {
         return;
      }

      final int warId = war.getId();
      this.flagWars.remove(warId);
      this.requiredByWar.remove(warId);
      this.completeAnnounced.remove(warId);

      // マーカーはこの一括クローズで畳む旗の分も先に消す（孤児を残さない）
      for (WarFlag flag : this.activeFlags.values()) {
         if (flag.getWarId() == warId) {
            this.removeMarker(flag.getId());
            this.lastAdvanceNanos.remove(flag.getId());
         }
      }

      this.activeFlags.values().removeIf(flag -> flag.getWarId() == warId);

      // 進行中の旗を畳む。全サーバーが同じ UPDATE を打つが冪等なので問題ない
      this.executeUpdate(
         "UPDATE {war_flags} SET status = 'BROKEN', raising_lock = NULL, ended_at = ? WHERE war_id = ? AND raising_lock = 1",
         LocalDateTime.now().toString(), warId
      );

      // 戦利移転: 攻撃側が勝った場合だけ、CAPTURED チャンクを勝者へ移す。
      // 防衛側勝利・引き分け・流会は領土を動かさない。演習モードも動かさない
      WarRules rules = war.getRules();
      if (winnerId == null || winnerId != war.getAttackerId() || rules == null || rules.practiceMode()) {
         return;
      }

      List<long[]> chunks = new ArrayList<>();
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT chunk_x, chunk_z FROM {war_flags} WHERE war_id = ? AND status = 'CAPTURED'")
         );
      ) {
         ps.setInt(1, warId);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            chunks.add(new long[]{rs.getInt("chunk_x"), rs.getInt("chunk_z")});
         }
      } catch (SQLException e) {
         this.plugin.getLogger().severe("占領チャンクの読み込みに失敗しました (war=" + warId + ")。戦利移転を中止します: " + e.getMessage());
         return;
      }

      if (chunks.isEmpty()) {
         return;
      }

      // TERRITORY_TRANSFER は同期遷移（確定版 §2）。移転を勝ち取れなかったサーバーは
      // transferAsSpoils の中でキャッシュだけ DB に合わせる
      int moved = this.plugin.getTerritoryManager().transferAsSpoils(warId, war.getDefenderId(), winnerId, chunks);
      if (moved > 0) {
         Bukkit.broadcast(
            Component.text("【戦利】 ", NamedTextColor.GOLD)
               .append(
                  Component.text(
                     this.nationName(winnerId) + " が " + this.nationName(war.getDefenderId()) + " から " + moved + " チャンクを獲得しました。",
                     NamedTextColor.WHITE
                  )
               )
         );
      }
   }

   // ==================================================================
   // 再起動リカバリ
   // ==================================================================

   /**
    * 進行中（raising_lock=1）の旗を DB から読み戻す。
    *
    * <p>このサーバーにワールドがあるものだけ対象。旗ブロックの位置は分からないので
    * null のまま持ち、tick がチャンクのタイルエンティティから探し直す。
    * 対応する戦争がもう ACTIVE でない旗は BROKEN に畳む。
    */
   private void loadActiveFlags() {
      List<WarFlag> loaded = new ArrayList<>();
      // 畳む旗。旗 ID → マーカー UUID（無ければ null）。マーカーの個体も一緒に片付ける
      Map<Integer, String> orphans = new LinkedHashMap<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "SELECT f.id, f.war_id, f.world, f.chunk_x, f.chunk_z, f.placed_by, f.progress_seconds, f.status, f.marker_uuid, w.attacker_id, w.status AS war_status"
                  + " FROM {war_flags} f JOIN {wars} w ON w.id = f.war_id WHERE f.raising_lock = 1"
            )
         );
      ) {
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            String worldName = rs.getString("world");
            if (Bukkit.getWorld(worldName) == null) {
               // 別サーバーのワールド。そちらの台が面倒を見る
               continue;
            }

            int flagId = rs.getInt("id");
            if (!"ACTIVE".equals(rs.getString("war_status"))) {
               orphans.put(flagId, rs.getString("marker_uuid"));
               continue;
            }

            War war = this.plugin.getWarManager().getWarAsMember(rs.getInt("attacker_id"));
            int warId = rs.getInt("war_id");
            if (war == null || war.getId() != warId) {
               orphans.put(flagId, rs.getString("marker_uuid"));
               continue;
            }

            String placedBy = rs.getString("placed_by");
            WarFlag flag = new WarFlag(
               flagId,
               warId,
               worldName,
               rs.getInt("chunk_x"),
               rs.getInt("chunk_z"),
               placedBy != null ? UUID.fromString(placedBy) : null,
               "RECAPTURING".equals(rs.getString("status"))
            );
            flag.setProgressSeconds(rs.getInt("progress_seconds"));
            loaded.add(flag);
            this.flagWars.put(warId, war);

            // 前プロセスのマーカー UUID。tick が旗ブロックを見つけ次第、古い個体を消して作り直す
            String markerText = rs.getString("marker_uuid");
            if (markerText != null) {
               try {
                  this.markerUuids.put(flagId, UUID.fromString(markerText));
               } catch (IllegalArgumentException ignored) {
                  // 壊れた値。作り直すだけなので無視してよい
               }
            }
         }
      } catch (SQLException e) {
         this.plugin.getLogger().severe("旗の読み込みに失敗しました。進行中の占領は再設置が必要になる場合があります: " + e.getMessage());
         return;
      }

      for (WarFlag flag : loaded) {
         this.activeFlags.put(flag.getId(), flag);
      }

      for (Map.Entry<Integer, String> orphan : orphans.entrySet()) {
         this.executeUpdate(
            "UPDATE {war_flags} SET status = 'BROKEN', raising_lock = NULL, marker_uuid = NULL, ended_at = ? WHERE id = ? AND raising_lock = 1",
            LocalDateTime.now().toString(), orphan.getKey()
         );

         // 死んだ旗のマーカーが読み込み済みチャンクに居れば消す（残りは sweepOrphanMarkers が拾う）
         if (orphan.getValue() != null) {
            try {
               Entity e = Bukkit.getEntity(UUID.fromString(orphan.getValue()));
               if (e != null) {
                  e.remove();
               }
            } catch (IllegalArgumentException ignored) {
               // 壊れた値。実体の掃除は sweepOrphanMarkers に任せる
            }
         }
      }

      if (!loaded.isEmpty()) {
         this.plugin.getLogger().info("進行中の旗を " + loaded.size() + " 本読み戻しました。");
      }
   }

   // ==================================================================
   // 発光マーカー（BlockDisplay）。壁越し・遠距離でも旗の位置が輪郭で分かる
   // ==================================================================

   /** マーカーの表示倍率。ブロックよりひと回り大きくして輪郭を見やすくする。 */
   private static final float MARKER_SCALE = 1.2F;

   /**
    * 旗のマーカーが生きているか確かめ、居なければ作り直す。
    *
    * <p>マーカーは {@code setPersistent(false)} なのでディスクに保存されず、
    * 再起動・チャンク破棄で勝手に消える（＝孤児が再起動をまたいで残らない）。
    * 消えた分はここで作り直す。旗ブロックの位置が確定している時
    * （設置直後と、tick の ensureFlagBlock 通過後）だけ呼ぶこと。
    */
   private void ensureMarkerAlive(WarFlag flag) {
      if (!this.glowMarkerEnabled()) {
         return;
      }

      UUID uuid = this.markerUuids.get(flag.getId());
      if (uuid != null) {
         Entity e = Bukkit.getEntity(uuid);
         if (e != null && e.isValid()) {
            return;
         }
      }

      this.spawnMarker(flag);
   }

   /**
    * マーカーをスポーンし、UUID を {@code {war_flags}.marker_uuid} へ書く。
    * 攻撃側の旗は赤、奪還の旗は青の輪郭。BlockDisplay なので当たり判定は無い。
    *
    * <p>バナーはブロックエンティティで、BlockDisplay に渡してもモデルが描画されない
    * （＝発光の輪郭も出ない）ため、表示ブロックは陣営色の色付きガラスにしている。
    */
   private void spawnMarker(WarFlag flag) {
      Location base = flag.getBlockLocation();
      if (base == null || base.getWorld() == null) {
         return;
      }

      // 古い個体（/reload 前の個体・再起動前の UUID）を先に消す
      UUID old = this.markerUuids.remove(flag.getId());
      if (old != null) {
         Entity e = Bukkit.getEntity(old);
         if (e != null) {
            e.remove();
         }
      }

      // 同チャンクに残ったタグ付きの迷子も掃除する。進行中の旗は1チャンク1本なので、
      // このチャンクのタグ付き個体はすべてこの旗の残骸（コア ArmorStand と同じ二段構え）
      for (Entity e : base.getChunk().getEntities()) {
         if (e instanceof BlockDisplay && e.getPersistentDataContainer().has(this.markerKey)) {
            e.remove();
         }
      }

      // ブロック原点に置き、拡大した分の半分だけ引き戻して中心を旗ブロックに合わせる
      final float offset = -(MARKER_SCALE - 1.0F) / 2.0F;
      final Material glass = flag.isRecapture() ? Material.BLUE_STAINED_GLASS : Material.RED_STAINED_GLASS;
      final Color outline = flag.isRecapture() ? Color.BLUE : Color.RED;
      BlockDisplay marker = base.getWorld().spawn(base.getBlock().getLocation(), BlockDisplay.class, d -> {
         d.setBlock(glass.createBlockData());
         d.setGlowing(true);
         d.setGlowColorOverride(outline);
         d.setTransformation(
            new Transformation(
               new Vector3f(offset, offset, offset), new Quaternionf(), new Vector3f(MARKER_SCALE, MARKER_SCALE, MARKER_SCALE), new Quaternionf()
            )
         );
         d.setBrightness(new Display.Brightness(15, 15)); // 夜・屋内でも見えるよう常時最大光量
         d.setViewRange(2.0F); // 既定（1.0 ≒ 64ブロック）の2倍まで描画
         d.setPersistent(false); // ディスクに保存しない。孤児対策の一段目
         d.getPersistentDataContainer().set(this.markerKey, PersistentDataType.INTEGER, flag.getId());
      });
      this.markerUuids.put(flag.getId(), marker.getUniqueId());

      final int flagId = flag.getId();
      final String uuidText = marker.getUniqueId().toString();
      Bukkit.getScheduler()
         .runTaskAsynchronously(this.plugin, () -> this.executeUpdate("UPDATE {war_flags} SET marker_uuid = ? WHERE id = ?", uuidText, flagId));
   }

   /** マーカーを消し、UUID 列を空へ戻す。旗の終端（BROKEN / CAPTURED / RECAPTURED / 終戦）で呼ぶ。 */
   private void removeMarker(int flagId) {
      UUID uuid = this.markerUuids.remove(flagId);
      if (uuid == null) {
         return;
      }

      Entity e = Bukkit.getEntity(uuid);
      if (e != null) {
         e.remove();
      }

      Bukkit.getScheduler()
         .runTaskAsynchronously(this.plugin, () -> this.executeUpdate("UPDATE {war_flags} SET marker_uuid = NULL WHERE id = ?", flagId));
   }

   /**
    * ワールドに残っているタグ付きマーカーを全部消す（起動・/reload 直後の掃除）。
    *
    * <p>マーカーは保存されないので通常は何も居ないが、/reload や plugman では
    * エンティティが生き残る。生きている旗の分は直後の tick が作り直すので、
    * 区別せずまとめて消してよい。
    */
   private void sweepOrphanMarkers() {
      int removed = 0;

      for (World world : Bukkit.getWorlds()) {
         for (BlockDisplay d : world.getEntitiesByClass(BlockDisplay.class)) {
            if (d.getPersistentDataContainer().has(this.markerKey)) {
               d.remove();
               removed++;
            }
         }
      }

      if (removed > 0) {
         this.plugin.getLogger().info("旗マーカーの残骸を " + removed + " 体掃除しました。");
      }
   }

   // ==================================================================
   // DB 小物
   // ==================================================================

   /** 旗を終端状態にする。影響行数=1 を勝ち取ったときだけキャッシュから外して true。 */
   private boolean markFlagEnded(WarFlag flag, WarFlag.FlagStatus status) {
      // 遷移を勝ち取れなくても、マーカーの実体はワールドを持つこのサーバーにしか居ないので必ず消す
      this.removeMarker(flag.getId());
      this.lastAdvanceNanos.remove(flag.getId());
      int rows = this.executeUpdate(
         "UPDATE {war_flags} SET status = '" + status.name() + "', raising_lock = NULL, ended_at = ? WHERE id = ? AND raising_lock = 1",
         LocalDateTime.now().toString(), flag.getId()
      );
      if (rows != 1) {
         this.activeFlags.remove(flag.getId());
         return false;
      }

      flag.setStatus(status);
      this.activeFlags.remove(flag.getId());
      return true;
   }

   private int insertFlag(int warId, String world, int cx, int cz, UUID placedBy, boolean recapture) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "INSERT INTO {war_flags} (war_id, world, chunk_x, chunk_z, placed_by, hits, progress_seconds, status, raising_lock, placed_at)"
                  + " VALUES (?,?,?,?,?,0,0,?,1,?)"
            ),
            Statement.RETURN_GENERATED_KEYS
         );
      ) {
         ps.setInt(1, warId);
         ps.setString(2, world);
         ps.setInt(3, cx);
         ps.setInt(4, cz);
         ps.setString(5, placedBy.toString());
         ps.setString(6, recapture ? "RECAPTURING" : "RAISING");
         ps.setString(7, LocalDateTime.now().toString());
         ps.executeUpdate();
         ResultSet keys = ps.getGeneratedKeys();
         return keys.next() ? keys.getInt(1) : -1;
      } catch (SQLException e) {
         // UNIQUE(war_id, world, chunk_x, chunk_z, raising_lock) 違反（同時設置の負け）もここへ来る。想定内
         this.plugin.getLogger().warning("旗の保存に失敗しました (war=" + warId + " " + world + "," + cx + "," + cz + "): " + e.getMessage());
         return -1;
      }
   }

   /** 直近に折られた旗からの再設置クールダウンの残り秒数。0 以下なら設置可。 */
   private long replaceCooldownLeft(War war, String world, int cx, int cz) {
      String endedAt = null;

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "SELECT ended_at FROM {war_flags} WHERE war_id = ? AND world = ? AND chunk_x = ? AND chunk_z = ? AND status = 'BROKEN'"
                  + " ORDER BY id DESC LIMIT 1"
            )
         );
      ) {
         ps.setInt(1, war.getId());
         ps.setString(2, world);
         ps.setInt(3, cx);
         ps.setInt(4, cz);
         ResultSet rs = ps.executeQuery();
         if (rs.next()) {
            endedAt = rs.getString("ended_at");
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("旗の再設置クールダウンの確認に失敗しました: " + e.getMessage());
         return 0L;
      }

      if (endedAt == null) {
         return 0L;
      }

      try {
         LocalDateTime ended = LocalDateTime.parse(endedAt);
         long elapsed = Duration.between(ended, LocalDateTime.now()).getSeconds();
         return this.replaceCooldownSeconds(war) - elapsed;
      } catch (DateTimeParseException e) {
         return 0L;
      }
   }

   private boolean isChunkCaptured(int warId, String world, int cx, int cz) {
      int count = 0;

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT COUNT(*) FROM {war_flags} WHERE war_id = ? AND world = ? AND chunk_x = ? AND chunk_z = ? AND status = 'CAPTURED'")
         );
      ) {
         ps.setInt(1, warId);
         ps.setString(2, world);
         ps.setInt(3, cx);
         ps.setInt(4, cz);
         ResultSet rs = ps.executeQuery();
         count = rs.next() ? rs.getInt(1) : 0;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("占領状態の確認に失敗しました: " + e.getMessage());
      }

      return count > 0;
   }

   private int countRaisingFlags(int warId) {
      return this.queryCount("SELECT COUNT(*) FROM {war_flags} WHERE war_id = ? AND status = 'RAISING' AND raising_lock = 1", warId);
   }

   private int queryProgress(int flagId) {
      return this.queryCount("SELECT progress_seconds FROM {war_flags} WHERE id = ?", flagId);
   }

   private int queryCount(String template, int param) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql(template));
      ) {
         ps.setInt(1, param);
         ResultSet rs = ps.executeQuery();
         return rs.next() ? rs.getInt(1) : 0;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("旗データの読み込みに失敗しました: " + e.getMessage());
         return 0;
      }
   }

   private int executeUpdate(String template, Object... params) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql(template));
      ) {
         for (int i = 0; i < params.length; i++) {
            ps.setObject(i + 1, params[i]);
         }

         return ps.executeUpdate();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("旗データの更新に失敗しました: " + e.getMessage());
         return -1;
      }
   }

   // ==================================================================
   // 小物
   // ==================================================================

   private OccupationManager.PlaceOutcome deny(Player player, String reason) {
      player.sendMessage(Component.text(reason, NamedTextColor.RED));
      return OccupationManager.PlaceOutcome.DENIED;
   }

   private void logEvent(int warId, String eventType, UUID actor, String detailJson, boolean sync) {
      if (this.plugin.getConfigManager().warLoggingEnabled) {
         this.plugin.getWarManager().getEventLog().record(warId, eventType, actor, detailJson, sync);
      }
   }

   private String chunkJson(String world, int cx, int cz, String note) {
      return "{\"world\":\"" + world + "\",\"chunk_x\":" + cx + ",\"chunk_z\":" + cz
         + (note != null ? ",\"note\":\"" + note + "\"" : "") + "}";
   }

   private String nationName(int nationId) {
      Nation n = this.plugin.getNationManager().getNation(nationId);
      return n != null ? n.getName() : "不明";
   }

   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }

   // ---- ゲーム数値。占有時間・同時本数・再設置クールダウンは 1.6 から戦争ごとのルール
   //      （宣戦GUIで設定・{wars} のスナップショット）。ルールを持たない古い戦争だけ
   //      従来の war.flag.* へ退避する。それ以外は従来どおり config 直読み ----

   private int captureSeconds(War war) {
      WarRules rules = war != null ? war.getRules() : null;
      if (rules != null && rules.flagCaptureSeconds() > 0) {
         return rules.flagCaptureSeconds();
      }

      return Math.max(1, this.plugin.getConfig().getInt("war.flag.capture-seconds", 300));
   }

   private int presenceRadius() {
      return Math.max(1, this.plugin.getConfig().getInt("war.flag.presence-radius", 20));
   }

   private int maxRaisingFlags(War war) {
      WarRules rules = war != null ? war.getRules() : null;
      if (rules != null && rules.flagMaxActive() > 0) {
         return rules.flagMaxActive();
      }

      return Math.max(1, this.plugin.getConfig().getInt("war.flag.max-active", 2));
   }

   private int replaceCooldownSeconds(War war) {
      WarRules rules = war != null ? war.getRules() : null;
      if (rules != null && rules.flagCooldownSeconds() >= 0) {
         return rules.flagCooldownSeconds();
      }

      return Math.max(0, this.plugin.getConfig().getInt("war.flag.replace-cooldown-seconds", 60));
   }

   private int surfaceRange() {
      return Math.max(0, this.plugin.getConfig().getInt("war.flag.surface-range", 10));
   }

   private int decayPerSecond() {
      return Math.max(1, this.plugin.getConfig().getInt("war.flag.decay-per-second", 2));
   }

   private boolean glowMarkerEnabled() {
      return this.plugin.getConfig().getBoolean("war.flag.glow", true);
   }

   private double requiredRatio() {
      return Math.max(0.0, this.plugin.getConfig().getDouble("war.occupation.required-ratio", 0.5));
   }

   private int requiredMin() {
      return Math.max(1, this.plugin.getConfig().getInt("war.occupation.required-min", 3));
   }

   private int requiredMax() {
      return Math.max(this.requiredMin(), this.plugin.getConfig().getInt("war.occupation.required-max", 8));
   }
}

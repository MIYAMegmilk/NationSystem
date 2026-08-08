package com.example.nationsystem.models;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.bossbar.BossBar;

/**
 * 戦争1件。
 *
 * <p>1.5 の再設計で「DB（{@code {wars}}）が正、このオブジェクトは表示用キャッシュ」になった。
 * {@link #isDbBacked()} が true のものは DB の行に対応し、状態遷移は
 * 「条件付き UPDATE の影響行数=1」を勝ち取ったサーバーだけが確定させる。
 * ここの setter は勝った後（または同期で追従するとき）にキャッシュを合わせるためのもので、
 * setter を呼んだだけでは何も確定しない。
 *
 * <p>旧フロー（features.war-rules-gui が false のとき）の戦争は従来どおり
 * メモリのみ（id=0）で動く。互換のため旧フィールド（coreHealth 系）も残している。
 *
 * <h2>started_at の意味</h2>
 * <p>PREPARING 中は「準備開始時刻」、ACTIVE 遷移で「戦闘開始時刻」に書き換わる。
 * 準備の残り時間・戦闘の時間切れはどちらも {@link #getStartedAt()} から計算する。
 */
public class War {
   private final int id;
   private final int attackerId;
   private final int defenderId;
   private War.WarStatus status;
   private double attackerCoreHealth;
   private double defenderCoreHealth;
   private final double maxHealth;
   private final long startTime;
   private final List<Integer> attackerHelpers = new ArrayList<>();
   private final List<Integer> defenderHelpers = new ArrayList<>();
   private BossBar prepBossBar;
   private BossBar attackerOwnBar;
   private BossBar attackerEnemyBar;
   private BossBar defenderOwnBar;
   private BossBar defenderEnemyBar;

   // ---- 1.5: DB 由来の戦争だけが使う ----
   /** 宣戦時に確定したルールのスナップショット。旧フローでは null。 */
   private final WarRules rules;
   /** コアが受けたヒット数。{@code core_max_hits} に達した側が敗北する。 */
   private int attackerCoreHits;
   private int defenderCoreHits;
   private final int coreMaxHits;
   /** コアの ArmorStand の UUID。これが正で、metadata 方式は補助（再起動で metadata は消える）。 */
   private UUID attackerCoreUuid;
   private UUID defenderCoreUuid;
   private LocalDateTime scheduledStart;
   private LocalDateTime declaredAt;
   private LocalDateTime startedAt;
   private LocalDateTime endedAt;
   /** この戦争の開戦時点で、防衛側が過去に何回流会（不在）させたか。1以上なら次の不在は不戦敗。 */
   private int noshowCount;
   /** 勝者の国 ID。未確定・引き分け・流会は -1。 */
   private int winnerId = -1;
   /** {@code {wars}.version}。3台がポーリングで差分を見つけるための番号。 */
   private long version;

   /** 旧フロー（メモリのみ）用。 */
   public War(int id, int attackerId, int defenderId, double initialHealth) {
      this.id = id;
      this.attackerId = attackerId;
      this.defenderId = defenderId;
      this.status = War.WarStatus.PREPARING;
      this.attackerCoreHealth = initialHealth;
      this.defenderCoreHealth = initialHealth;
      this.maxHealth = initialHealth;
      this.startTime = System.currentTimeMillis();
      this.rules = null;
      this.coreMaxHits = 0;
   }

   /** DB の {@code {wars}} 1行に対応する戦争。status などは呼び出し側が行の値を setter で入れる。 */
   public War(int id, int attackerId, int defenderId, WarRules rules, int coreMaxHits) {
      this.id = id;
      this.attackerId = attackerId;
      this.defenderId = defenderId;
      this.status = War.WarStatus.SCHEDULED;
      this.rules = rules;
      this.coreMaxHits = coreMaxHits;
      this.maxHealth = Math.max(1, coreMaxHits);
      this.attackerCoreHealth = this.maxHealth;
      this.defenderCoreHealth = this.maxHealth;
      this.startTime = System.currentTimeMillis();
   }

   /** DB（{@code {wars}}）の行に対応しているか。false は旧フローのメモリのみの戦争。 */
   public boolean isDbBacked() {
      return this.id > 0;
   }

   public int getId() {
      return this.id;
   }

   public int getAttackerId() {
      return this.attackerId;
   }

   public int getDefenderId() {
      return this.defenderId;
   }

   public War.WarStatus getStatus() {
      return this.status;
   }

   public void setStatus(War.WarStatus status) {
      this.status = status;
   }

   public long getStartTime() {
      return this.startTime;
   }

   public double getMaxHealth() {
      return this.maxHealth;
   }

   public double getAttackerCoreHealth() {
      return this.attackerCoreHealth;
   }

   public void setAttackerCoreHealth(double attackerCoreHealth) {
      this.attackerCoreHealth = attackerCoreHealth;
   }

   public double getDefenderCoreHealth() {
      return this.defenderCoreHealth;
   }

   public void setDefenderCoreHealth(double defenderCoreHealth) {
      this.defenderCoreHealth = defenderCoreHealth;
   }

   public List<Integer> getAttackerHelpers() {
      return this.attackerHelpers;
   }

   public List<Integer> getDefenderHelpers() {
      return this.defenderHelpers;
   }

   /** 宣戦時に確定したルール。旧フローの戦争では null。 */
   public WarRules getRules() {
      return this.rules;
   }

   public int getAttackerCoreHits() {
      return this.attackerCoreHits;
   }

   public void setAttackerCoreHits(int attackerCoreHits) {
      this.attackerCoreHits = attackerCoreHits;
   }

   public int getDefenderCoreHits() {
      return this.defenderCoreHits;
   }

   public void setDefenderCoreHits(int defenderCoreHits) {
      this.defenderCoreHits = defenderCoreHits;
   }

   public int getCoreMaxHits() {
      return this.coreMaxHits;
   }

   public UUID getAttackerCoreUuid() {
      return this.attackerCoreUuid;
   }

   public void setAttackerCoreUuid(UUID attackerCoreUuid) {
      this.attackerCoreUuid = attackerCoreUuid;
   }

   public UUID getDefenderCoreUuid() {
      return this.defenderCoreUuid;
   }

   public void setDefenderCoreUuid(UUID defenderCoreUuid) {
      this.defenderCoreUuid = defenderCoreUuid;
   }

   public LocalDateTime getScheduledStart() {
      return this.scheduledStart;
   }

   public void setScheduledStart(LocalDateTime scheduledStart) {
      this.scheduledStart = scheduledStart;
   }

   public LocalDateTime getDeclaredAt() {
      return this.declaredAt;
   }

   public void setDeclaredAt(LocalDateTime declaredAt) {
      this.declaredAt = declaredAt;
   }

   public LocalDateTime getStartedAt() {
      return this.startedAt;
   }

   public void setStartedAt(LocalDateTime startedAt) {
      this.startedAt = startedAt;
   }

   public LocalDateTime getEndedAt() {
      return this.endedAt;
   }

   public void setEndedAt(LocalDateTime endedAt) {
      this.endedAt = endedAt;
   }

   public int getNoshowCount() {
      return this.noshowCount;
   }

   public void setNoshowCount(int noshowCount) {
      this.noshowCount = noshowCount;
   }

   public int getWinnerId() {
      return this.winnerId;
   }

   public void setWinnerId(int winnerId) {
      this.winnerId = winnerId;
   }

   public long getVersion() {
      return this.version;
   }

   public void setVersion(long version) {
      this.version = version;
   }

   public BossBar getPrepBossBar() {
      return this.prepBossBar;
   }

   public void setPrepBossBar(BossBar p) {
      this.prepBossBar = p;
   }

   public BossBar getAttackerOwnBar() {
      return this.attackerOwnBar;
   }

   public void setAttackerOwnBar(BossBar b) {
      this.attackerOwnBar = b;
   }

   public BossBar getAttackerEnemyBar() {
      return this.attackerEnemyBar;
   }

   public void setAttackerEnemyBar(BossBar b) {
      this.attackerEnemyBar = b;
   }

   public BossBar getDefenderOwnBar() {
      return this.defenderOwnBar;
   }

   public void setDefenderOwnBar(BossBar b) {
      this.defenderOwnBar = b;
   }

   public BossBar getDefenderEnemyBar() {
      return this.defenderEnemyBar;
   }

   public void setDefenderEnemyBar(BossBar b) {
      this.defenderEnemyBar = b;
   }

   /**
    * 戦争の状態。遷移は必ず DB の条件付き UPDATE を勝ち取ってから行う。
    *
    * <pre>
    * SCHEDULED → PREPARING → ACTIVE → ENDED
    *     └────────────────────────→ CANCELLED（流会）/ ENDED（不戦敗・強制終了）
    * </pre>
    */
   public static enum WarStatus {
      /** 予約開戦の開戦時刻待ち。 */
      SCHEDULED,
      PREPARING,
      ACTIVE,
      ENDED,
      /** 流会（開戦時刻に防衛側不在・1回目）。勝敗なし・費用と事由は返還。 */
      CANCELLED;
   }
}

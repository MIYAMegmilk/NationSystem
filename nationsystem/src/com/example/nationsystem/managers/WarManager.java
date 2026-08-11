package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.Alliance;
import com.example.nationsystem.models.Nation;
import com.example.nationsystem.models.RolePermission;
import com.example.nationsystem.models.War;
import com.example.nationsystem.models.WarProposal;
import com.example.nationsystem.models.WarRules;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.bossbar.BossBar.Color;
import net.kyori.adventure.bossbar.BossBar.Overlay;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.title.Title.Times;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.FireworkEffect.Type;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Firework;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.metadata.FixedMetadataValue;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * 戦争の状態機械。
 *
 * <h2>1.5 再設計後の作り（確定版 2026-08-08 §2）</h2>
 * <ul>
 *   <li><b>状態の正は {@code {wars}}。</b>メモリ（{@link #activeWars} / {@link #dbWars}）は表示用キャッシュ。</li>
 *   <li>全遷移は「条件付き UPDATE の影響行数=1」（{@code applyBalanceDelta} と同じ作法）。
 *       権威サーバーは置かず、勝った1台だけが副作用（放送・講和・フック発火）を実行する。</li>
 *   <li>3台（main / sigen / hub）は {@link WarSyncManager} の version ポーリングで追従する。</li>
 *   <li>コアは<b>ヒットカウント制</b>。ダメージ量ではなく「殴った回数」を DB で数える。</li>
 * </ul>
 *
 * <p>旧フロー（{@code requestWar} / {@code acceptWar}）は {@code features.war-rules-gui} が
 * false のときのためにそのまま残している。全フラグ OFF なら 1.4 と同一挙動。
 *
 * <h2>状態遷移表</h2>
 * <pre>
 * SCHEDULED  → PREPARING  開戦時刻に達し、防衛側が1人以上オンライン
 * SCHEDULED  → CANCELLED  開戦時刻+猶予でも防衛側不在（1回目=流会。費用・事由を返還）
 * SCHEDULED  → ENDED      同上2回目（不戦敗。勝者=攻撃側、賠償のみ）
 * PREPARING  → ACTIVE     準備時間（war.prep-minutes）経過
 * ACTIVE     → ENDED      コアが core_max_hits 到達（コア側の負け）/ 時間切れ（防衛側勝利）
 * ＊         → ENDED      管理者の強制終了（勝敗なし）
 * </pre>
 */
public class WarManager {
   /** {@code {wars}} の全列。読み戻しは必ずこの列並びで行う（{@link #readWar}）。 */
   static final String WAR_SELECT = "SELECT id, attacker_id, defender_id, status, victory, protection_off, looting_allowed,"
      + " max_combatants, scheduled_start, reparation_cap, practice_mode, attacker_core_hits, defender_core_hits,"
      + " core_max_hits, attacker_core_uuid, defender_core_uuid, noshow_count, winner_id, declared_at, started_at, ended_at, version,"
      + " rule_flag_capture_seconds, rule_combat_minutes, rule_flag_max_active, rule_flag_cooldown_seconds,"
      + " rule_occupation_mode, rule_occupation_value, rule_keep_inventory"
      + " FROM {wars}";

   private static final String PROPOSAL_SELECT = "SELECT id, attacker_id, defender_id, victory, protection_off, looting_allowed,"
      + " max_combatants, scheduled_start, reparation_cap, practice_mode, casus_belli_id, status, created_at, expires_at,"
      + " rule_flag_capture_seconds, rule_combat_minutes, rule_flag_max_active, rule_flag_cooldown_seconds,"
      + " rule_occupation_mode, rule_occupation_value, rule_keep_inventory"
      + " FROM {war_proposals}";

   /**
    * 開戦時刻を過ぎてから流会・不戦敗の判定に入るまでの猶予（ミリ秒）。
    * 防衛側が別サーバーにいる場合、そちらの台が SCHEDULED→PREPARING を勝ち取るのを
    * ポーリング数回ぶん待ってから「全サーバーで不在」とみなす。
    */
   private static final long NOSHOW_GRACE_MILLIS = 90_000L;

   private static final DateTimeFormatter DISPLAY_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

   private final NationPlugin plugin;
   /** 国 ID → 参加中の戦争。援軍国も入る。表示用キャッシュで、正は DB。 */
   private final Map<Integer, War> activeWars = new ConcurrentHashMap<>();
   /** 戦争 ID → War。DB 由来（{@link War#isDbBacked()}）のものだけ。 */
   private final Map<Integer, War> dbWars = new ConcurrentHashMap<>();
   private final Map<UUID, Integer> coreEntities = new ConcurrentHashMap<>();
   /** 旧フロー（features.war-rules-gui=false）の宣戦申請。防衛国 ID → 攻撃国 ID。 */
   private final Map<Integer, Integer> pendingRequests = new ConcurrentHashMap<>();
   private final Map<Integer, Set<Integer>> pendingReinforcementRequests = new ConcurrentHashMap<>();
   /** 終戦フック。(war, 勝者の国 ID)。引き分け・強制終了・流会は -1。第2波（旗・復元・PvP連動）が登録する。 */
   private final List<BiConsumer<War, Integer>> warEndHooks = new CopyOnWriteArrayList<>();
   /** コアヒットのスロットル。プレイヤー UUID → 最後にヒットを数えたミリ秒。 */
   private final Map<UUID, Long> coreHitThrottle = new ConcurrentHashMap<>();
   /** 戦争 ID → そのコアが最後に被弾したミリ秒（回復判定用。コアのあるサーバーだけが持つ）。 */
   private final Map<Integer, Long> lastAttackerCoreHit = new ConcurrentHashMap<>();
   private final Map<Integer, Long> lastDefenderCoreHit = new ConcurrentHashMap<>();
   /** 遷移の UPDATE を投げている最中の戦争 ID。毎秒の tick から同じ遷移を重ねて投げないため。 */
   private final Set<Integer> transitionInFlight = ConcurrentHashMap.newKeySet();
   /** コアのヒット・回復の UPDATE を投げている最中のキー（"regen:戦争ID:側" など）。 */
   private final Set<String> coreOpInFlight = ConcurrentHashMap.newKeySet();
   private final WarEventLog eventLog;
   private final WarSyncManager syncManager;

   public WarManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.eventLog = new WarEventLog(plugin);
      // metadata 方式の掃除は補助（同一プロセス内の迷子用）。再起動後の正は UUID 列（ensureCore）。
      this.cleanupAllCores();
      this.loadDbWars();
      this.startWarTick();
      this.syncManager = new WarSyncManager(plugin, this);
      this.syncManager.start();
   }

   /** 戦争イベントの記録先。管理コマンドや第2波（旗・復元）も同じ台帳へ書く。 */
   public WarEventLog getEventLog() {
      return this.eventLog;
   }

   /**
    * 終戦フックを登録する。全終戦経路（通常・強制終了・不戦敗・流会）で発火する。
    * 勝敗の副作用（講和・免疫）を実行したサーバーだけでなく、同期で終戦を観測した
    * サーバーでも1回ずつ発火する（各サーバーでローカルな後始末ができるように）。
    */
   public void registerWarEndHook(BiConsumer<War, Integer> hook) {
      if (hook != null) {
         this.warEndHooks.add(hook);
      }
   }

   /**
    * このサーバーが緊急停止（freeze）中か（確定版 §6: freeze/revert）。
    * WarManager は WarGuardManager より先に生成されるので、起動途中の呼び出しに備えて null を見る。
    */
   private boolean isServerFrozen() {
      WarGuardManager guard = this.plugin.getWarGuardManager();
      return guard != null && guard.isFrozen();
   }

   /** freeze 中の拒否文（プレイヤー向け）。 */
   private static final String FROZEN_MESSAGE = "戦争システムは管理者により一時停止中です。しばらくお待ちください。";

   // ==================================================================
   // 新フロー: 宣戦提案（承諾制）と事由による一方的宣戦
   // ==================================================================

   /**
    * 承諾制の宣戦提案を出す（ルール込み）。相手代表が {@link #acceptProposal} するまで開戦しない。
    *
    * @return 問題点の一覧（日本語）。空なら提案成立
    */
   public List<String> proposeWar(Player declarer, String defenderName, WarRules rules) {
      if (this.isServerFrozen()) {
         return List.of(FROZEN_MESSAGE);
      }

      ConfigManager cfg = this.plugin.getConfigManager();
      if (!cfg.warRulesGuiEnabled) {
         return List.of("新しい宣戦フロー（features.war-rules-gui）は無効です。");
      }

      // 数値ルールは limits の範囲へ丸めてから使う（範囲外はエラーではなく丸める）
      rules = this.applyRuleLimits(rules, false);
      List<String> errors = WarRules.validate(rules);
      if (!errors.isEmpty()) {
         return errors;
      }

      NationManager nations = this.plugin.getNationManager();
      Nation att = nations.getNation(nations.getPlayerNationId(declarer.getUniqueId()));
      if (att == null) {
         return List.of("国家に所属していません。");
      }

      if (!this.plugin.getRoleManager().hasPermissionFresh(declarer.getUniqueId(), att.getId(), RolePermission.WAR_DECLARE)) {
         return List.of("宣戦布告の権限がありません。");
      }

      Optional<Nation> defOpt = nations.getNationByName(defenderName);
      if (defOpt.isEmpty()) {
         return List.of("国が見つかりません。");
      }

      Nation def = defOpt.get();
      errors = this.validateDeclaration(att, def, rules);
      if (!errors.isEmpty()) {
         return errors;
      }

      if (this.hasPendingProposalRow(def.getId())) {
         return List.of("相手国には処理待ちの宣戦提案が既にあります。");
      }

      String feeError = this.chargeDeclareCost(att, rules.practiceMode());
      if (feeError != null) {
         return List.of(feeError);
      }

      LocalDateTime now = LocalDateTime.now();
      int proposalId = this.insertProposal(att.getId(), def.getId(), rules, now, now.plusHours(cfg.warProposalExpireHours));
      if (proposalId <= 0) {
         this.refundDeclareCost(att.getId(), rules.practiceMode());
         return List.of("宣戦提案の登録に失敗しました。時間をおいて再度お試しください。");
      }

      this.logEvent(0, "PROPOSE", declarer.getUniqueId(), "{\"proposal\":" + proposalId + ",\"attacker\":" + att.getId() + ",\"defender\":" + def.getId() + "}", false);
      declarer.sendMessage(Component.text("[戦争] " + def.getName() + " へ宣戦布告を申請しました（相手代表の承諾待ち）。", NamedTextColor.GREEN));
      Player defL = Bukkit.getPlayer(def.getLeaderUUID());
      if (defL != null) {
         defL.sendMessage(
            Component.text("【警告】 " + att.getName() + " から宣戦布告が届きました！機密情報ファイルから回答してください。", NamedTextColor.RED)
               .decorate(TextDecoration.BOLD)
         );
         defL.playSound(defL.getLocation(), Sound.ENTITY_WITHER_SPAWN, 1.0F, 1.0F);
      }

      return List.of();
   }

   /**
    * 開戦事由（casus belli）による一方的な宣戦。相手は開戦もルールも拒否できない。
    *
    * <p>略奪あり（lootingAllowed=true）は承諾戦争のみ許されるため、ここでは拒否する（確定版 §1-8）。
    * 一方的なので即時開戦もできず、必ず予約開戦になる（即時は「双方の代表が同意」の場合のみ）。
    *
    * @return 問題点の一覧。空なら宣戦成立（{@code {wars}} に SCHEDULED で入る）
    */
   public List<String> declareWithCasus(Player declarer, String defenderName, WarRules rules) {
      if (this.isServerFrozen()) {
         return List.of(FROZEN_MESSAGE);
      }

      ConfigManager cfg = this.plugin.getConfigManager();
      if (!cfg.warRulesGuiEnabled || !cfg.warJustificationEnabled) {
         return List.of("開戦事由による宣戦（features.war-justification）は無効です。");
      }

      // 一方的宣戦では5つの数値ルールを変更できない。GUI 以外の経路から何が来ても
      // サーバー既定値（war.limits.* の default）で上書きする（略奪OFF固定と同じ扱い）
      rules = this.applyRuleLimits(rules, true);
      List<String> errors = new ArrayList<>(WarRules.validate(rules));
      if (rules != null && rules.lootingAllowed()) {
         errors.add("事由による宣戦では略奪（コンテナ保護の解除）は選べません。");
      }

      if (rules != null && rules.scheduledStart() == null) {
         errors.add("事由による宣戦は予約開戦のみです。開戦日時を指定してください。");
      }

      if (!errors.isEmpty()) {
         return errors;
      }

      NationManager nations = this.plugin.getNationManager();
      Nation att = nations.getNation(nations.getPlayerNationId(declarer.getUniqueId()));
      if (att == null) {
         return List.of("国家に所属していません。");
      }

      if (!this.plugin.getRoleManager().hasPermissionFresh(declarer.getUniqueId(), att.getId(), RolePermission.WAR_DECLARE)) {
         return List.of("宣戦布告の権限がありません。");
      }

      Optional<Nation> defOpt = nations.getNationByName(defenderName);
      if (defOpt.isEmpty()) {
         return List.of("国が見つかりません。");
      }

      Nation def = defOpt.get();
      errors = this.validateDeclaration(att, def, rules);
      if (!errors.isEmpty()) {
         return errors;
      }

      if (!this.plugin.getCasusBelliManager().hasUsable(att.getId(), def.getId())) {
         return List.of("この国に対して使用できる開戦事由がありません。");
      }

      String feeError = this.chargeDeclareCost(att, rules.practiceMode());
      if (feeError != null) {
         return List.of(feeError);
      }

      LocalDateTime now = LocalDateTime.now();
      War war = this.createWarRows(rules, att.getId(), def.getId(), "SCHEDULED", now, null, true, declarer.getUniqueId());
      if (war == null) {
         this.refundDeclareCost(att.getId(), rules.practiceMode());
         return List.of("宣戦に失敗しました。どちらかの国が既に戦争へ参加しているか、事由を消費できませんでした。");
      }

      this.registerDbWar(war, List.of(), List.of());
      this.logEvent(war.getId(), "DECLARE", declarer.getUniqueId(), "{\"casus\":true}", false);
      Bukkit.broadcast(
         Component.text("【宣戦布告】 ", NamedTextColor.RED)
            .append(Component.text(att.getName() + " が開戦事由により " + def.getName() + " へ宣戦！ 開戦: "
               + this.displayTime(war.getScheduledStart()), NamedTextColor.WHITE))
      );
      Player defL = Bukkit.getPlayer(def.getLeaderUUID());
      if (defL != null) {
         defL.playSound(defL.getLocation(), Sound.ENTITY_WITHER_SPAWN, 1.0F, 1.0F);
      }

      return List.of();
   }

   /**
    * 防衛国に届いている承諾待ちの宣戦提案（期限内・最古の1件）。無ければ null。
    * コマンド側はこれが null かどうかで新旧フローを振り分ける。
    */
   public WarProposal getPendingProposal(int defenderNationId) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(PROPOSAL_SELECT + " WHERE defender_id = ? AND status = 'PENDING' AND expires_at > ? ORDER BY id LIMIT 1")
         );
      ) {
         ps.setInt(1, defenderNationId);
         ps.setString(2, LocalDateTime.now().toString());
         ResultSet rs = ps.executeQuery();
         return rs.next() ? this.readProposal(rs) : null;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("宣戦提案の読み込みに失敗しました (defender=" + defenderNationId + "): " + e.getMessage());
         return null;
      }
   }

   /**
    * 宣戦提案を承諾して開戦する。PENDING→ACCEPTED の条件付き UPDATE を勝ち取った
    * サーバーだけが戦争を作る。
    *
    * @return 承諾して戦争を作れたら true
    */
   public boolean acceptProposal(Player defenderLeader) {
      if (this.isServerFrozen()) {
         defenderLeader.sendMessage(Component.text(FROZEN_MESSAGE, NamedTextColor.RED));
         return false;
      }

      NationManager nations = this.plugin.getNationManager();
      Nation def = nations.getNationByLeader(defenderLeader.getUniqueId());
      if (def == null) {
         defenderLeader.sendMessage(Component.text("国家の代表ではありません。", NamedTextColor.RED));
         return false;
      }

      WarProposal prop = this.getPendingProposal(def.getId());
      if (prop == null) {
         defenderLeader.sendMessage(Component.text("承諾待ちの宣戦提案はありません。", NamedTextColor.RED));
         return false;
      }

      if (!this.markProposal(prop.id(), WarProposal.STATUS_PENDING, WarProposal.STATUS_ACCEPTED)) {
         // 他サーバーが先に処理した（承諾・拒否・期限切れのどれか）
         defenderLeader.sendMessage(Component.text("この提案は既に処理されています。", NamedTextColor.RED));
         return false;
      }

      Nation att = nations.getNation(prop.attackerId());
      if (att == null) {
         this.markProposalUnconditional(prop.id(), WarProposal.STATUS_CANCELLED);
         defenderLeader.sendMessage(Component.text("宣戦した国が見つかりません（解散した可能性）。提案を取り消しました。", NamedTextColor.RED));
         return false;
      }

      WarRules rules = prop.rules();
      boolean immediate = rules.scheduledStart() == null;
      LocalDateTime now = LocalDateTime.now();
      War war = this.createWarRows(
         rules, att.getId(), def.getId(), immediate ? "PREPARING" : "SCHEDULED", now, immediate ? now : null, false, defenderLeader.getUniqueId()
      );
      if (war == null) {
         // 提案から承諾までの間に、どちらかが別の戦争へ入った。提案を流して費用を返す。
         this.markProposalUnconditional(prop.id(), WarProposal.STATUS_CANCELLED);
         this.refundDeclareCost(att.getId(), rules.practiceMode());
         defenderLeader.sendMessage(Component.text("どちらかの国が既に別の戦争に参加しているため、開戦できませんでした。提案は取り消されました。", NamedTextColor.RED));
         return false;
      }

      this.registerDbWar(war, List.of(), List.of());
      this.logEvent(0, "PROPOSAL_ACCEPT", defenderLeader.getUniqueId(), "{\"proposal\":" + prop.id() + ",\"war\":" + war.getId() + "}", false);
      this.logEvent(war.getId(), "DECLARE", defenderLeader.getUniqueId(), "{\"casus\":false}", false);
      if (immediate) {
         this.createPrepBar(war);
         Bukkit.broadcast(
            Component.text("【戦争確定】 ", NamedTextColor.RED)
               .append(Component.text(att.getName() + " vs " + def.getName(), NamedTextColor.WHITE))
         );
      } else {
         Bukkit.broadcast(
            Component.text("【戦争予告】 ", NamedTextColor.RED)
               .append(Component.text(att.getName() + " vs " + def.getName() + " — 開戦: " + this.displayTime(war.getScheduledStart()), NamedTextColor.WHITE))
         );
      }

      return true;
   }

   /**
    * 宣戦提案を拒否する。勝ち取った1台だけが布告費用を返金する。
    *
    * @return 拒否できたら true
    */
   public boolean refuseProposal(Player defenderLeader) {
      NationManager nations = this.plugin.getNationManager();
      Nation def = nations.getNationByLeader(defenderLeader.getUniqueId());
      if (def == null) {
         defenderLeader.sendMessage(Component.text("国家の代表ではありません。", NamedTextColor.RED));
         return false;
      }

      WarProposal prop = this.getPendingProposal(def.getId());
      if (prop == null) {
         defenderLeader.sendMessage(Component.text("承諾待ちの宣戦提案はありません。", NamedTextColor.RED));
         return false;
      }

      if (!this.markProposal(prop.id(), WarProposal.STATUS_PENDING, WarProposal.STATUS_REFUSED)) {
         defenderLeader.sendMessage(Component.text("この提案は既に処理されています。", NamedTextColor.RED));
         return false;
      }

      this.refundDeclareCost(prop.attackerId(), prop.rules().practiceMode());
      this.logEvent(0, "PROPOSAL_REFUSE", defenderLeader.getUniqueId(), "{\"proposal\":" + prop.id() + "}", false);
      defenderLeader.sendMessage(Component.text("宣戦提案を拒否しました。", NamedTextColor.YELLOW));
      Nation att = nations.getNation(prop.attackerId());
      if (att != null) {
         Player attL = Bukkit.getPlayer(att.getLeaderUUID());
         if (attL != null) {
            attL.sendMessage(Component.text("[戦争] " + def.getName() + " は宣戦提案を拒否しました。布告費用は返金されました。", NamedTextColor.RED));
         }
      }

      return true;
   }

   /**
    * 期限切れの PENDING 提案を EXPIRED にして費用を返す。
    * {@link WarSyncManager} が1分おきに非同期で呼ぶ。行ごとの条件付き UPDATE を
    * 勝ち取ったサーバーだけが返金するので、3台で同時に走っても二重返金しない。
    */
   void sweepExpiredProposals() {
      List<int[]> expired = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT id, attacker_id, practice_mode FROM {war_proposals} WHERE status = 'PENDING' AND expires_at <= ?")
         );
      ) {
         ps.setString(1, LocalDateTime.now().toString());
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            expired.add(new int[]{rs.getInt("id"), rs.getInt("attacker_id"), rs.getInt("practice_mode")});
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("期限切れ提案の走査に失敗しました: " + e.getMessage());
         return;
      }

      for (int[] row : expired) {
         if (!this.markProposal(row[0], WarProposal.STATUS_PENDING, WarProposal.STATUS_EXPIRED)) {
            continue;
         }

         this.refundDeclareCost(row[1], row[2] != 0);
         this.logEvent(0, "PROPOSAL_EXPIRE", null, "{\"proposal\":" + row[0] + "}", false);
         final int attackerId = row[1];
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            Nation att = this.plugin.getNationManager().getNation(attackerId);
            if (att != null) {
               Player attL = Bukkit.getPlayer(att.getLeaderUUID());
               if (attL != null) {
                  attL.sendMessage(Component.text("[戦争] 宣戦提案は期限切れになりました。布告費用は返金されました。", NamedTextColor.YELLOW));
               }
            }
         });
      }
   }

   // ==================================================================
   // 旧フロー（features.war-rules-gui=false のときだけコマンドから呼ばれる）
   // ==================================================================

   public void requestWar(Player attP, String defN) {
      NationManager nations = this.plugin.getNationManager();
      Nation att = nations.getNation(nations.getPlayerNationId(attP.getUniqueId()));
      if (att == null) {
         attP.sendMessage(Component.text("国家に所属していません。", NamedTextColor.RED));
      } else if (!this.plugin.getRoleManager().hasPermissionFresh(attP.getUniqueId(), att.getId(), RolePermission.WAR_DECLARE)) {
         // 機能フラグ OFF のときの「代表のみ」への切り戻しは判定関数の中で行われるので、ここでは分岐しない。
         attP.sendMessage(Component.text("宣戦布告の権限がありません。", NamedTextColor.RED));
      } else if (att.getParentNationId() == -1) {
         this.plugin
            .getNationManager()
            .getNationByName(defN)
            .ifPresentOrElse(
               def -> {
                  if (att.getId() != def.getId() && def.getParentNationId() == -1) {
                     if (def.getImmuneUntil() != null && LocalDateTime.now().isBefore(def.getImmuneUntil())) {
                        attP.sendMessage(Component.text("保護期間中です。", NamedTextColor.RED));
                     } else if (!this.activeWars.containsKey(att.getId()) && !this.activeWars.containsKey(def.getId())) {
                        double fee = this.plugin.getConfigManager().warDeclareCost;
                        // キャッシュの残高は他鯖の入出金で古いことがあるので、DB の最新値で判定する（lost update 対策）
                        Nation attNow = this.plugin.getNationManager().reloadNation(att.getId());
                        if (attNow == null) {
                           attP.sendMessage(Component.text("国が見つかりません。", NamedTextColor.RED));
                        } else if (attNow.getBalance() < fee) {
                           attP.sendMessage(Component.text("国庫資金不足！", NamedTextColor.RED));
                        } else if (!this.plugin.getNationManager().applyBalanceDelta(att.getId(), -fee)) {
                           // 引き落とせなかったら申請自体を成立させない（費用なしで宣戦だけ通さない）
                           attP.sendMessage(Component.text("布告費用の処理に失敗しました。時間をおいて再度お試しください。", NamedTextColor.RED));
                        } else {
                           this.pendingRequests.put(def.getId(), att.getId());
                           attP.sendMessage(Component.text("[戦争] " + def.getName() + " へ宣戦布告を申請しました。", NamedTextColor.GREEN));
                           Player defL = Bukkit.getPlayer(def.getLeaderUUID());
                           if (defL != null) {
                              defL.sendMessage(
                                 Component.text("【警告】 " + att.getName() + " から宣戦布告が届きました！機密情報ファイルから回答してください。", NamedTextColor.RED)
                                    .decorate(TextDecoration.BOLD)
                              );
                              defL.playSound(defL.getLocation(), Sound.ENTITY_WITHER_SPAWN, 1.0F, 1.0F);
                           }
                        }
                     }
                  }
               },
               () -> attP.sendMessage(Component.text("国が見つかりません。", NamedTextColor.RED))
            );
      } else {
         attP.sendMessage(Component.text("属領は宣戦布告できません。", NamedTextColor.RED));
      }
   }

   public void acceptWar(Player defL) {
      Nation def = this.plugin.getNationManager().getNationByLeader(defL.getUniqueId());
      if (def != null) {
         Integer attId = this.pendingRequests.remove(def.getId());
         if (attId != null) {
            War war = new War(0, attId, def.getId(), this.plugin.getConfigManager().warCoreHealth);
            war.setPrepBossBar(BossBar.bossBar((Component)Component.text("開戦準備中...", NamedTextColor.YELLOW), 1.0F, Color.YELLOW, Overlay.PROGRESS));
            this.activeWars.put(attId, war);
            this.activeWars.put(def.getId(), war);
            Bukkit.broadcast(
               Component.text("【戦争確定】 ", NamedTextColor.RED)
                  .append(Component.text(this.plugin.getNationManager().getNation(attId).getName() + " vs " + def.getName(), NamedTextColor.WHITE))
            );
         }
      }
   }

   public void refuseWar(Player defL) {
      Nation n = this.plugin.getNationManager().getNationByLeader(defL.getUniqueId());
      if (n != null) {
         this.pendingRequests.remove(n.getId());
      }
   }

   public void startIndependenceWar(Nation colony, Nation suzerain) {
      War war = new War(0, colony.getId(), suzerain.getId(), this.plugin.getConfigManager().warCoreHealth);
      war.setPrepBossBar(BossBar.bossBar(Component.text("独立戦争 準備中...", NamedTextColor.RED).decorate(TextDecoration.BOLD), 1.0F, Color.RED, Overlay.PROGRESS));
      this.activeWars.put(colony.getId(), war);
      this.activeWars.put(suzerain.getId(), war);
      Bukkit.broadcast(Component.text("【独立宣言】 ", NamedTextColor.RED).append(Component.text(colony.getName() + " が宗主国に反旗を翻しました！", NamedTextColor.WHITE)));
   }

   // ==================================================================
   // 援軍（新旧共通。DB 由来の戦争では参加行も書いて「1国1戦争」を DB に守らせる）
   // ==================================================================

   public void requestReinforcement(Player leader, String targetName) {
      Nation myNation = this.plugin.getNationManager().getNationByLeader(leader.getUniqueId());
      if (myNation != null) {
         War war = this.getWarAsMember(myNation.getId());
         if (war != null && war.getStatus() != War.WarStatus.ENDED) {
            Integer allianceId = this.plugin.getAllianceManager().getNationAllianceId(myNation.getId());
            if (allianceId == null) {
               leader.sendMessage(Component.text("連合に加入していないため、援軍要請はできません。", NamedTextColor.RED));
            } else {
               Alliance alliance = this.plugin.getAllianceManager().getAlliance(allianceId);
               this.plugin.getNationManager().getNationByName(targetName).ifPresentOrElse(target -> {
                  if (target.getId() != myNation.getId()) {
                     if (!alliance.getMemberNationIds().contains(target.getId())) {
                        leader.sendMessage(Component.text("同じ連合の加盟国ではありません。", NamedTextColor.RED));
                     } else if (this.getWarAsMember(target.getId()) != null) {
                        leader.sendMessage(Component.text("対象国は既に別の戦争に参加しています。", NamedTextColor.RED));
                     } else {
                        this.pendingReinforcementRequests.computeIfAbsent(target.getId(), k -> ConcurrentHashMap.newKeySet()).add(myNation.getId());
                        leader.sendMessage(Component.text("[援軍] " + target.getName() + " に援軍要請を送信しました。", NamedTextColor.GREEN));
                        Player targetL = Bukkit.getPlayer(target.getLeaderUUID());
                        if (targetL != null) {
                           targetL.sendMessage(Component.text("[援軍] 連合加盟国の " + myNation.getName() + " から援軍要請が届きました！機密情報ファイルから確認してください。", NamedTextColor.GOLD));
                        }
                     }
                  }
               }, () -> leader.sendMessage(Component.text("対象の国が見つかりません。", NamedTextColor.RED)));
            }
         } else {
            leader.sendMessage(Component.text("現在戦争中ではないため、援軍要請はできません。", NamedTextColor.RED));
         }
      }
   }

   public void acceptReinforcement(Player targetL, int requesterId) {
      Nation targetNation = this.plugin.getNationManager().getNationByLeader(targetL.getUniqueId());
      if (targetNation != null) {
         Set<Integer> requests = this.pendingReinforcementRequests.get(targetNation.getId());
         if (requests != null && requests.contains(requesterId)) {
            requests.remove(requesterId);
            Nation requester = this.plugin.getNationManager().getNation(requesterId);
            if (requester != null) {
               War war = this.getWarAsMember(requesterId);
               if (war != null && war.getStatus() != War.WarStatus.ENDED) {
                  if (this.getWarAsMember(targetNation.getId()) != null) {
                     targetL.sendMessage(Component.text("あなたは既に別の戦争に参加しています。", NamedTextColor.RED));
                  } else {
                     boolean attackerSide;
                     if (war.getAttackerId() == requesterId) {
                        attackerSide = true;
                     } else {
                        if (war.getDefenderId() != requesterId) {
                           return;
                        }

                        attackerSide = false;
                     }

                     if (war.isDbBacked()) {
                        // UNIQUE(active_lock) が「1国1戦争」を DB で保証する。弾かれたら他サーバーで参戦済み。
                        if (!this.insertHelperParticipant(war.getId(), targetNation.getId(), attackerSide ? "ATTACKER" : "DEFENDER")) {
                           targetL.sendMessage(Component.text("参戦できませんでした（既に別の戦争に参加している可能性があります）。", NamedTextColor.RED));
                           return;
                        }

                        // 他サーバーが helpers を読み直すきっかけとして version を進める
                        this.executeUpdate("UPDATE {wars} SET version = version + 1 WHERE id = ?", war.getId());
                        war.setVersion(war.getVersion() + 1L);
                     }

                     if (attackerSide) {
                        war.getAttackerHelpers().add(targetNation.getId());
                     } else {
                        war.getDefenderHelpers().add(targetNation.getId());
                     }

                     this.activeWars.put(targetNation.getId(), war);
                     Component reqMsg = Component.text("[援軍] " + targetNation.getName() + " が我々の援軍要請を承諾し、参戦しました！", NamedTextColor.GREEN);
                     Component targetMsg = Component.text("[援軍] 我々は " + requester.getName() + " の援軍要請を承諾し、参戦しました！", NamedTextColor.GREEN);

                     for (Player p : Bukkit.getOnlinePlayers()) {
                        if (this.plugin.getNationManager().isPlayerInNation(p, requesterId)) {
                           p.sendMessage(reqMsg);
                        } else if (this.plugin.getNationManager().isPlayerInNation(p, targetNation.getId())) {
                           p.sendMessage(targetMsg);
                        }
                     }
                  }
               } else {
                  targetL.sendMessage(Component.text("要請元の戦争は既に終了しているか存在しません。", NamedTextColor.RED));
               }
            }
         }
      }
   }

   public void refuseReinforcement(Player targetL, int requesterId) {
      Nation targetNation = this.plugin.getNationManager().getNationByLeader(targetL.getUniqueId());
      if (targetNation != null) {
         Set<Integer> requests = this.pendingReinforcementRequests.get(targetNation.getId());
         if (requests != null && requests.contains(requesterId)) {
            requests.remove(requesterId);
            targetL.sendMessage(Component.text("援軍要請を拒否しました。", NamedTextColor.YELLOW));
            Nation req = this.plugin.getNationManager().getNation(requesterId);
            if (req != null) {
               Player reqL = Bukkit.getPlayer(req.getLeaderUUID());
               if (reqL != null) {
                  reqL.sendMessage(Component.text("[援軍] " + targetNation.getName() + " は我々の援軍要請を拒否しました。", NamedTextColor.RED));
               }
            }
         }
      }
   }

   // ==================================================================
   // コアへの攻撃
   // ==================================================================

   /** 旧フロー（体力制）のコアダメージ。DB 由来の戦争は {@link #hitDbCore} を使う。 */
   public void damageCore(Player p, int id, double d) {
      War war = this.activeWars.get(id);
      if (war != null && war.getStatus() == War.WarStatus.ACTIVE) {
         double cur;
         if (id == war.getDefenderId()) {
            war.setDefenderCoreHealth(war.getDefenderCoreHealth() - d);
            cur = war.getDefenderCoreHealth();
         } else {
            war.setAttackerCoreHealth(war.getAttackerCoreHealth() - d);
            cur = war.getAttackerCoreHealth();
         }

         this.updateAllBars(war);
         p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_LAND, 0.5F, 1.5F);
         if (cur <= 0.0) {
            this.endWar(war, id);
         }
      }
   }

   /**
    * ヒットカウント制のコア攻撃（1.5）。ダメージ量は見ず「殴った回数」を DB で数える。
    *
    * <p>加算は {@code UPDATE ... SET hits = hits + 1 WHERE status='ACTIVE' AND hits < max} の
    * 条件付き UPDATE なので、3台のどこから殴っても取りこぼし・二重加算がない。
    * 同一プレイヤーは {@code war.core-hit-throttle-millis}（既定500ms）に1回だけ数える。
    *
    * @param attacker     殴ったプレイヤー（チーム判定は呼び出し側=WarListener 済み）
    * @param war          対象の戦争（DB 由来であること）
    * @param coreNationId 殴られたコアの国 ID
    */
   public void hitDbCore(Player attacker, War war, int coreNationId) {
      if (!war.isDbBacked() || war.getStatus() != War.WarStatus.ACTIVE) {
         return;
      }

      if (this.isServerFrozen()) {
         // 殴るたびにチャットへ流すとうるさいので、スロットルと同じ間隔でアクションバーに出す
         attacker.sendActionBar(Component.text(FROZEN_MESSAGE, NamedTextColor.RED));
         return;
      }

      long nowMs = System.currentTimeMillis();
      Long last = this.coreHitThrottle.get(attacker.getUniqueId());
      if (last != null && nowMs - last < this.plugin.getConfigManager().warCoreHitThrottleMillis) {
         return;
      }

      this.coreHitThrottle.put(attacker.getUniqueId(), nowMs);
      final boolean defenderCore = coreNationId == war.getDefenderId();
      if (defenderCore) {
         this.lastDefenderCoreHit.put(war.getId(), nowMs);
      } else {
         this.lastAttackerCoreHit.put(war.getId(), nowMs);
      }

      final int warId = war.getId();
      final int winnerIfDestroyed = defenderCore ? war.getAttackerId() : war.getDefenderId();
      final UUID attackerUuid = attacker.getUniqueId();
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         String update = defenderCore
            ? "UPDATE {wars} SET defender_core_hits = defender_core_hits + 1, version = version + 1 WHERE id = ? AND status = 'ACTIVE' AND defender_core_hits < core_max_hits"
            : "UPDATE {wars} SET attacker_core_hits = attacker_core_hits + 1, version = version + 1 WHERE id = ? AND status = 'ACTIVE' AND attacker_core_hits < core_max_hits";
         if (this.executeUpdate(update, warId) != 1) {
            return;
         }

         int hits = this.queryCoreHits(warId, defenderCore);
         Bukkit.getScheduler().runTask(this.plugin, () -> {
            if (defenderCore) {
               war.setDefenderCoreHits(hits);
            } else {
               war.setAttackerCoreHits(hits);
            }

            war.setVersion(war.getVersion() + 1L);
            this.updateAllBars(war);
            if (attacker.isOnline()) {
               attacker.playSound(attacker.getLocation(), Sound.BLOCK_ANVIL_LAND, 0.5F, 1.5F);
            }
         });

         if (hits >= war.getCoreMaxHits()) {
            this.attemptEndActive(war, winnerIfDestroyed, "CORE_DESTROYED", attackerUuid, null);
         }
      });
   }

   // ==================================================================
   // ボスバー
   // ==================================================================

   public void updateAllBars(War war) {
      float attP;
      float defP;
      if (war.isDbBacked() && war.getCoreMaxHits() > 0) {
         attP = 1.0F - (float)war.getAttackerCoreHits() / (float)war.getCoreMaxHits();
         defP = 1.0F - (float)war.getDefenderCoreHits() / (float)war.getCoreMaxHits();
      } else {
         attP = (float)(war.getAttackerCoreHealth() / war.getMaxHealth());
         defP = (float)(war.getDefenderCoreHealth() / war.getMaxHealth());
      }

      if (war.getAttackerOwnBar() != null) {
         war.getAttackerOwnBar().progress(Math.max(0.0F, attP));
      }

      if (war.getAttackerEnemyBar() != null) {
         war.getAttackerEnemyBar().progress(Math.max(0.0F, defP));
      }

      if (war.getDefenderOwnBar() != null) {
         war.getDefenderOwnBar().progress(Math.max(0.0F, defP));
      }

      if (war.getDefenderEnemyBar() != null) {
         war.getDefenderEnemyBar().progress(Math.max(0.0F, attP));
      }
   }

   // ==================================================================
   // 旧フローの終戦（メモリのみ）
   // ==================================================================

   public void endWar(War war, int loserId) {
      int winnerId = war.getAttackerId() == loserId ? war.getDefenderId() : war.getAttackerId();
      Nation winner = this.plugin.getNationManager().getNation(winnerId);
      Nation loser = this.plugin.getNationManager().getNation(loserId);
      this.spawnVictoryEffects(winner, loser);
      this.plugin.getNationManager().addWarWin(winnerId);
      this.cleanupAllCores();
      this.hideBars(war);
      List<Integer> loserHelpers = loserId == war.getAttackerId() ? war.getAttackerHelpers() : war.getDefenderHelpers();
      this.activeWars.remove(war.getAttackerId());
      this.activeWars.remove(war.getDefenderId());

      for (int helperId : war.getAttackerHelpers()) {
         this.activeWars.remove(helperId);
      }

      for (int helperId : war.getDefenderHelpers()) {
         this.activeWars.remove(helperId);
      }

      if (winner.getParentNationId() == loser.getId()) {
         // 独立の後始末は非金銭フィールド（parent_nation_id / colonized_at / immune_until）だけなので saveNationState で書く
         winner.setParentNationId(-1);
         winner.setColonizedAt(null);
         winner.setImmuneUntil(LocalDateTime.now().plusMinutes(this.plugin.getConfigManager().indepProtectionMinutes));
         this.plugin.getNationManager().saveNationState(winner);
         Bukkit.broadcast(Component.text("【独立達成】 ", NamedTextColor.GOLD).append(Component.text(winner.getName() + " は独立を勝ち取りました！", NamedTextColor.WHITE)));
      } else if (loser.getParentNationId() == winner.getId()) {
         Bukkit.broadcast(Component.text("【独立失敗】 ", NamedTextColor.RED).append(Component.text(loser.getName() + " の反乱は鎮圧されました。", NamedTextColor.WHITE)));
      } else {
         this.plugin.getTreatyManager().addPendingWin(winnerId, loserId, loserHelpers);
      }

      // 旧フローの終戦にもフックを流す。第2波の後始末（PvP 連動の解除など）を漏らさないため。
      this.fireWarEndHooks(war, winnerId);
   }

   private void spawnVictoryEffects(Nation winner, Nation loser) {
      if (winner == null || loser == null) {
         return;
      }

      Title winT = Title.title(
         Component.text("★ VICTORY ★", NamedTextColor.GOLD).decorate(TextDecoration.BOLD),
         Component.text("勝利しました！", NamedTextColor.WHITE),
         Times.times(Duration.ofMillis(500L), Duration.ofMillis(5000L), Duration.ofMillis(1000L))
      );
      Title loseT = Title.title(
         Component.text("☠ DEFEAT ☠", NamedTextColor.DARK_RED).decorate(TextDecoration.BOLD),
         Component.text("国家が陥落しました...", NamedTextColor.WHITE),
         Times.times(Duration.ofMillis(500L), Duration.ofMillis(5000L), Duration.ofMillis(1000L))
      );

      for (Player p : Bukkit.getOnlinePlayers()) {
         if (this.plugin.getNationManager().isPlayerInNation(p, winner.getId())) {
            p.showTitle(winT);
            p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 1.0F, 1.0F);
         } else if (this.plugin.getNationManager().isPlayerInNation(p, loser.getId())) {
            p.showTitle(loseT);
            p.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 100, 1));
         }
      }

      this.spawnFireworks(loser.getCoreLocation());
   }

   private void spawnFireworks(Location loc) {
      // 敗戦国のコアが別サーバーのワールドにあると World が null になる。演出なので黙って省く。
      if (loc == null || loc.getWorld() == null) {
         return;
      }

      Firework fw = (Firework)loc.getWorld().spawnEntity(loc.clone().add(0.5, 1.0, 0.5), EntityType.FIREWORK_ROCKET);
      FireworkMeta m = fw.getFireworkMeta();
      m.addEffect(FireworkEffect.builder().withColor(org.bukkit.Color.YELLOW, org.bukkit.Color.RED).with(Type.BALL_LARGE).build());
      fw.setFireworkMeta(m);
   }

   // ==================================================================
   // 毎秒 tick
   // ==================================================================

   private void startWarTick() {
      Bukkit.getScheduler().runTaskTimer(this.plugin, () -> {
         for (War war : this.activeWars.values()) {
            if (war.isDbBacked()) {
               continue; // 新フローは tickDbWars で見る（activeWars には国ごとの重複キーで入っている）
            }

            this.updateBossBarVisibility(war);
            if (war.getStatus() == War.WarStatus.PREPARING) {
               long elap = System.currentTimeMillis() - war.getStartTime();
               long tot = this.plugin.getConfigManager().warPrepMinutes * 60000L;
               if (elap >= tot) {
                  this.startActiveWar(war);
               } else if (war.getPrepBossBar() != null) {
                  war.getPrepBossBar().progress(Math.max(0.0F, (float)(tot - elap) / (float)tot));
               }
            }
         }

         this.tickDbWars();
      }, 20L, 20L);
   }

   private void tickDbWars() {
      LocalDateTime now = LocalDateTime.now();
      // 開戦予約だけは war.schedule-timezone の壁時計で比べる。scheduled_start が
      // その時計で保存されているため。**他の時刻に流用しないこと** —
      // started_at などはサーバー時刻で書かれているので、混ぜると9時間ずれる。
      LocalDateTime scheduleNow = LocalDateTime.now(this.plugin.getConfigManager().warScheduleZone);
      long nowMs = System.currentTimeMillis();

      for (War war : this.dbWars.values()) {
         this.updateBossBarVisibility(war);
         switch (war.getStatus()) {
            case SCHEDULED -> this.tickScheduled(war, scheduleNow);
            case PREPARING -> this.tickPreparing(war, now);
            case ACTIVE -> this.tickActive(war, now, nowMs);
            default -> {
            }
         }
      }
   }

   private void tickScheduled(War war, LocalDateTime now) {
      LocalDateTime start = war.getScheduledStart();
      if (start == null) {
         // 即時開戦の戦争は PREPARING で作られるので通常ここへは来ない。保険として即座に準備へ。
         this.attemptStartPreparing(war);
         return;
      }

      if (now.isBefore(start)) {
         return;
      }

      // 防衛側（本体＋援軍）がこのサーバーに1人でもいれば開戦。いなければ、他サーバーが
      // 開戦を勝ち取るのを猶予まで待ってから「全サーバーで不在」= 流会/不戦敗を取りにいく。
      boolean defenderOnline = this.anyNationMemberOnline(war.getDefenderId());
      if (!defenderOnline) {
         for (int helperId : war.getDefenderHelpers()) {
            if (this.anyNationMemberOnline(helperId)) {
               defenderOnline = true;
               break;
            }
         }
      }

      if (defenderOnline) {
         this.attemptStartPreparing(war);
      } else if (Duration.between(start, now).toMillis() >= NOSHOW_GRACE_MILLIS) {
         this.attemptNoshow(war);
      }
   }

   private void tickPreparing(War war, LocalDateTime now) {
      LocalDateTime prepStart = war.getStartedAt() != null ? war.getStartedAt() : war.getDeclaredAt();
      if (prepStart == null) {
         return;
      }

      long tot = this.plugin.getConfigManager().warPrepMinutes * 60000L;
      long elap = Duration.between(prepStart, now).toMillis();
      if (elap >= tot) {
         this.attemptStartActive(war);
      } else if (war.getPrepBossBar() != null) {
         war.getPrepBossBar().progress(Math.max(0.0F, (float)(tot - elap) / (float)tot));
      }
   }

   private void tickActive(War war, LocalDateTime now, long nowMs) {
      LocalDateTime startedAt = war.getStartedAt();
      WarRules rules = war.getRules();
      // 戦闘時間の上限は戦争ごとのルール（1.6）。ルールを持たない行（理論上ない）だけ config へ退避
      int combatMinutes = rules != null && rules.combatMinutes() > 0 ? rules.combatMinutes() : this.plugin.getConfigManager().warCombatMinutes;
      if (startedAt != null && Duration.between(startedAt, now).toMinutes() >= combatMinutes) {
         // 時間切れは防衛側の勝利（確定版 §4）
         this.attemptEndActive(
            war,
            war.getDefenderId(),
            "TIMEOUT",
            null,
            Component.text("【終戦】 ", NamedTextColor.GOLD)
               .append(Component.text("時間切れ。" + this.nationName(war.getDefenderId()) + " が防衛に成功！", NamedTextColor.WHITE))
         );
         return;
      }

      if (rules != null && rules.victory() == WarRules.VictoryCondition.CORE) {
         this.tickCoreRegen(war, true, nowMs);
         this.tickCoreRegen(war, false, nowMs);
      }
   }

   /**
    * 無被弾が {@code war.core-regen-idle-seconds} 続いたコアを毎秒1ヒットずつ回復する。
    * 被弾はコアのあるワールドでしか起きないので、回復もコアのあるサーバーだけが書く。
    */
   private void tickCoreRegen(War war, boolean attackerSide, long nowMs) {
      int hits = attackerSide ? war.getAttackerCoreHits() : war.getDefenderCoreHits();
      if (hits <= 0) {
         return;
      }

      int nationId = attackerSide ? war.getAttackerId() : war.getDefenderId();
      Nation n = this.plugin.getNationManager().getNation(nationId);
      if (n == null) {
         return;
      }

      Location loc = n.getCoreLocation();
      if (loc == null || loc.getWorld() == null) {
         return; // コアのワールドはこのサーバーに無い
      }

      Map<Integer, Long> lastMap = attackerSide ? this.lastAttackerCoreHit : this.lastDefenderCoreHit;
      Long last = lastMap.get(war.getId());
      if (last == null) {
         // 再起動直後などで最終被弾が分からないときは、いまを起点にして様子を見る
         lastMap.put(war.getId(), nowMs);
         return;
      }

      if (nowMs - last < this.plugin.getConfigManager().warCoreRegenIdleSeconds * 1000L) {
         return;
      }

      final String key = "regen:" + war.getId() + ":" + (attackerSide ? "A" : "D");
      if (!this.coreOpInFlight.add(key)) {
         return;
      }

      final int warId = war.getId();
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            String update = attackerSide
               ? "UPDATE {wars} SET attacker_core_hits = attacker_core_hits - 1, version = version + 1 WHERE id = ? AND status = 'ACTIVE' AND attacker_core_hits > 0"
               : "UPDATE {wars} SET defender_core_hits = defender_core_hits - 1, version = version + 1 WHERE id = ? AND status = 'ACTIVE' AND defender_core_hits > 0";
            if (this.executeUpdate(update, warId) == 1) {
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  if (attackerSide) {
                     war.setAttackerCoreHits(Math.max(0, war.getAttackerCoreHits() - 1));
                  } else {
                     war.setDefenderCoreHits(Math.max(0, war.getDefenderCoreHits() - 1));
                  }

                  war.setVersion(war.getVersion() + 1L);
                  this.updateAllBars(war);
               });
            }
         } finally {
            this.coreOpInFlight.remove(key);
         }
      });
   }

   // ==================================================================
   // 状態遷移（条件付き UPDATE を勝ち取った1台だけが副作用を実行する）
   // ==================================================================

   private void attemptStartPreparing(War war) {
      final int warId = war.getId();
      if (!this.transitionInFlight.add(warId)) {
         return;
      }

      final LocalDateTime prepStart = LocalDateTime.now();
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            int rows = this.executeUpdate(
               "UPDATE {wars} SET status = 'PREPARING', started_at = ?, version = version + 1 WHERE id = ? AND status = 'SCHEDULED'",
               prepStart.toString(), warId
            );
            if (rows == 1) {
               this.logEvent(warId, "PREP_START", null, null, false);
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  war.setStatus(War.WarStatus.PREPARING);
                  war.setStartedAt(prepStart);
                  war.setVersion(war.getVersion() + 1L);
                  this.createPrepBar(war);
                  Bukkit.broadcast(
                     Component.text("【開戦準備】 ", NamedTextColor.RED)
                        .append(Component.text(
                           this.nationName(war.getAttackerId()) + " vs " + this.nationName(war.getDefenderId()) + " — "
                              + this.plugin.getConfigManager().warPrepMinutes + "分後に開戦！",
                           NamedTextColor.WHITE
                        ))
                  );
               });
            }
         } finally {
            this.transitionInFlight.remove(warId);
         }
      });
   }

   private void attemptStartActive(War war) {
      final int warId = war.getId();
      if (!this.transitionInFlight.add(warId)) {
         return;
      }

      final LocalDateTime battleStart = LocalDateTime.now();
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            int rows = this.executeUpdate(
               "UPDATE {wars} SET status = 'ACTIVE', started_at = ?, version = version + 1 WHERE id = ? AND status = 'PREPARING'",
               battleStart.toString(), warId
            );
            if (rows == 1) {
               this.logEvent(warId, "ACTIVE_START", null, null, false);
               Bukkit.getScheduler().runTask(this.plugin, () -> {
                  war.setStatus(War.WarStatus.ACTIVE);
                  war.setStartedAt(battleStart);
                  war.setVersion(war.getVersion() + 1L);
                  this.presentActive(war);
               });
            }
         } finally {
            this.transitionInFlight.remove(warId);
         }
      });
   }

   /** 開戦時刻に防衛側が全サーバーで不在。1回目は流会（CANCELLED）、2回目は不戦敗（ENDED・勝者=攻撃側）。 */
   private void attemptNoshow(War war) {
      final int warId = war.getId();
      if (!this.transitionInFlight.add(warId)) {
         return;
      }

      final boolean walkover = war.getNoshowCount() >= 1;
      final boolean practice = war.getRules() != null && war.getRules().practiceMode();
      final String endedAt = LocalDateTime.now().toString();
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
         try {
            if (!walkover) {
               int rows = this.executeUpdate(
                  "UPDATE {wars} SET status = 'CANCELLED', ended_at = ?, version = version + 1 WHERE id = ? AND status = 'SCHEDULED'",
                  endedAt, warId
               );
               if (rows == 1) {
                  this.releaseParticipantLocks(warId);
                  this.unconsumeCasus(warId);
                  this.refundDeclareCost(war.getAttackerId(), practice);
                  this.logEvent(warId, "NOSHOW_CANCEL", null, "{\"noshow\":1}", true);
                  Bukkit.getScheduler().runTask(this.plugin, () -> this.applyDbWarCancel(
                     war,
                     Component.text("【流会】 ", NamedTextColor.YELLOW)
                        .append(Component.text(
                           this.nationName(war.getDefenderId()) + " が開戦時刻に不在のため流会。費用と開戦事由は返還されました。"
                              + "同じ相手への再宣戦で再び不在の場合は不戦敗となります。",
                           NamedTextColor.WHITE
                        ))
                  ));
               }
            } else {
               int rows = this.executeUpdate(
                  "UPDATE {wars} SET status = 'ENDED', winner_id = ?, ended_at = ?, version = version + 1 WHERE id = ? AND status = 'SCHEDULED'",
                  war.getAttackerId(), endedAt, warId
               );
               if (rows == 1) {
                  this.releaseParticipantLocks(warId);
                  this.logEvent(warId, "WALKOVER", null, "{\"noshow\":2}", true);
                  Bukkit.getScheduler().runTask(this.plugin, () -> this.applyDbWarEnd(
                     war,
                     war.getAttackerId(),
                     false,
                     Component.text("【不戦敗】 ", NamedTextColor.RED)
                        .append(Component.text(
                           this.nationName(war.getDefenderId()) + " は2度目の不在により不戦敗。" + this.nationName(war.getAttackerId())
                              + " の勝利（賠償のみ・領土は動きません）。",
                           NamedTextColor.WHITE
                        ))
                  ));
               }
            }
         } finally {
            this.transitionInFlight.remove(warId);
         }
      });
   }

   /**
    * 占領勝利による終戦（OccupationManager から呼ばれる。確定版 §1-4）。
    * 勝者は攻撃側で固定（旗を立てて占領するのは攻撃側だけ）。
    *
    * <p>ACTIVE→ENDED の遷移は {@link #attemptEndActive} の条件付き UPDATE で排他されるので、
    * 複数サーバー・複数回呼ばれても決着は1回しか起きない。
    *
    * @param actor 最後の旗を立てたプレイヤー（監査用。不明なら null）
    */
   public void endByOccupation(War war, UUID actor) {
      if (!war.isDbBacked() || war.getStatus() != War.WarStatus.ACTIVE) {
         return;
      }

      this.attemptEndActive(war, war.getAttackerId(), "OCCUPATION_VICTORY", actor, null);
   }

   /**
    * ACTIVE → ENDED を取りにいく。勝ち取った1台だけが副作用（講和・免疫・戦績・フック）を実行する。
    *
    * @param announcement 放送する文。null なら汎用の終戦文
    */
   private void attemptEndActive(War war, int winnerId, String eventType, UUID actor, Component announcement) {
      final int warId = war.getId();
      if (!this.transitionInFlight.add(warId)) {
         return;
      }

      final String endedAt = LocalDateTime.now().toString();
      Runnable work = () -> {
         try {
            int rows = this.executeUpdate(
               "UPDATE {wars} SET status = 'ENDED', winner_id = ?, ended_at = ?, version = version + 1 WHERE id = ? AND status = 'ACTIVE'",
               winnerId, endedAt, warId
            );
            if (rows == 1) {
               this.releaseParticipantLocks(warId);
               // 勝敗の確定は監査の要なので同期で書き切る（確定版 §2）
               this.logEvent(warId, eventType, actor, "{\"winner\":" + winnerId + "}", true);
               Bukkit.getScheduler().runTask(this.plugin, () -> this.applyDbWarEnd(war, winnerId, true, announcement));
            }
         } finally {
            this.transitionInFlight.remove(warId);
         }
      };

      if (Bukkit.isPrimaryThread()) {
         Bukkit.getScheduler().runTaskAsynchronously(this.plugin, work);
      } else {
         work.run();
      }
   }

   /** 終戦の副作用（メインスレッド）。遷移を勝ち取ったサーバーだけが呼ぶ。 */
   private void applyDbWarEnd(War war, int winnerId, boolean effects, Component announcement) {
      war.setStatus(War.WarStatus.ENDED);
      war.setWinnerId(winnerId);
      war.setEndedAt(LocalDateTime.now());
      this.hideBars(war);
      this.removeCoreEntities(war);
      this.unregisterDbWar(war);
      WarRules rules = war.getRules();
      boolean practice = rules != null && rules.practiceMode();
      if (winnerId > 0 && !practice) {
         int loserId = winnerId == war.getAttackerId() ? war.getDefenderId() : war.getAttackerId();
         Nation winner = this.plugin.getNationManager().getNation(winnerId);
         Nation loser = this.plugin.getNationManager().getNation(loserId);
         this.plugin.getNationManager().addWarWin(winnerId);
         Nation loserFresh = this.plugin.getNationManager().reloadNation(loserId);
         if (loserFresh != null) {
            // 敗戦国は一定期間宣戦されない（確定版 §4: 敗戦免疫）
            loserFresh.setImmuneUntil(LocalDateTime.now().plusDays(this.plugin.getConfigManager().warDefeatImmuneDays));
            this.plugin.getNationManager().saveNationState(loserFresh);
         }

         List<Integer> loserHelpers = loserId == war.getAttackerId() ? war.getAttackerHelpers() : war.getDefenderHelpers();
         this.plugin.getTreatyManager().addPendingWin(winnerId, loserId, new ArrayList<>(loserHelpers));
         if (effects) {
            this.spawnVictoryEffects(winner, loser);
         }
      }

      if (announcement != null) {
         Bukkit.broadcast(announcement);
      } else if (winnerId > 0) {
         int loserId = winnerId == war.getAttackerId() ? war.getDefenderId() : war.getAttackerId();
         Bukkit.broadcast(
            Component.text(practice ? "【演習終了】 " : "【終戦】 ", NamedTextColor.GOLD)
               .append(Component.text(this.nationName(winnerId) + " が " + this.nationName(loserId) + " に勝利！", NamedTextColor.WHITE))
         );
      } else {
         Bukkit.broadcast(Component.text("【戦争終了】 ", NamedTextColor.YELLOW).append(Component.text("勝敗はつきませんでした。", NamedTextColor.WHITE)));
      }

      this.lastAttackerCoreHit.remove(war.getId());
      this.lastDefenderCoreHit.remove(war.getId());
      this.fireWarEndHooks(war, winnerId);
   }

   /** 流会（CANCELLED）の後始末（メインスレッド）。フックには -1 を渡す。 */
   private void applyDbWarCancel(War war, Component announcement) {
      war.setStatus(War.WarStatus.CANCELLED);
      war.setEndedAt(LocalDateTime.now());
      this.hideBars(war);
      this.removeCoreEntities(war);
      this.unregisterDbWar(war);
      if (announcement != null) {
         Bukkit.broadcast(announcement);
      }

      this.lastAttackerCoreHit.remove(war.getId());
      this.lastDefenderCoreHit.remove(war.getId());
      this.fireWarEndHooks(war, -1);
   }

   // ==================================================================
   // ボスバーの表示制御
   // ==================================================================

   private void updateBossBarVisibility(War war) {
      for (Player p : Bukkit.getOnlinePlayers()) {
         boolean isAtt = this.plugin.getNationManager().isPlayerInNation(p, war.getAttackerId());
         boolean isDef = this.plugin.getNationManager().isPlayerInNation(p, war.getDefenderId());
         int playerNationId = this.plugin.getNationManager().getPlayerNationId(p.getUniqueId());
         boolean isAttHelper = war.getAttackerHelpers().contains(playerNationId);
         boolean isDefHelper = war.getDefenderHelpers().contains(playerNationId);
         if (war.getStatus() == War.WarStatus.PREPARING) {
            if (war.getPrepBossBar() == null) {
               continue;
            }

            if (!isAtt && !isDef && !isAttHelper && !isDefHelper) {
               p.hideBossBar(war.getPrepBossBar());
            } else {
               p.showBossBar(war.getPrepBossBar());
            }
         } else if (war.getStatus() == War.WarStatus.ACTIVE) {
            if (war.getPrepBossBar() != null) {
               p.hideBossBar(war.getPrepBossBar());
            }

            // 占領戦（OCCUPATION）はコアのバーを作らないので null を見てから出す
            if (isAtt || isAttHelper) {
               if (war.getAttackerOwnBar() != null) {
                  p.showBossBar(war.getAttackerOwnBar());
               }

               if (war.getAttackerEnemyBar() != null) {
                  p.showBossBar(war.getAttackerEnemyBar());
               }
            } else if (isDef || isDefHelper) {
               if (war.getDefenderOwnBar() != null) {
                  p.showBossBar(war.getDefenderOwnBar());
               }

               if (war.getDefenderEnemyBar() != null) {
                  p.showBossBar(war.getDefenderEnemyBar());
               }
            }
         }
      }
   }

   /** 旧フロー: 準備時間が切れたら開戦する。 */
   private void startActiveWar(War war) {
      if (war.getStatus() == War.WarStatus.PREPARING) {
         war.setStatus(War.WarStatus.ACTIVE);
         Nation att = this.plugin.getNationManager().getNation(war.getAttackerId());
         Nation def = this.plugin.getNationManager().getNation(war.getDefenderId());
         this.createBattleBars(war);
         this.spawnCoreEntity(att);
         this.spawnCoreEntity(def);
         Bukkit.broadcast(Component.text("【戦争開始】 拠点コアを攻撃せよ！", NamedTextColor.GOLD).decorate(TextDecoration.BOLD));
      }
   }

   private void createPrepBar(War war) {
      if (war.getPrepBossBar() == null) {
         war.setPrepBossBar(BossBar.bossBar(Component.text("開戦準備中...", NamedTextColor.YELLOW), 1.0F, Color.YELLOW, Overlay.PROGRESS));
      }
   }

   private void createBattleBars(War war) {
      Nation att = this.plugin.getNationManager().getNation(war.getAttackerId());
      Nation def = this.plugin.getNationManager().getNation(war.getDefenderId());
      String attName = att != null ? att.getName() : "不明";
      String defName = def != null ? def.getName() : "不明";
      war.setAttackerOwnBar(BossBar.bossBar(Component.text("自軍コア", NamedTextColor.BLUE).decorate(TextDecoration.BOLD), 1.0F, Color.BLUE, Overlay.PROGRESS));
      war.setAttackerEnemyBar(
         BossBar.bossBar(Component.text("敵軍「" + defName + "」", NamedTextColor.RED).decorate(TextDecoration.BOLD), 1.0F, Color.RED, Overlay.NOTCHED_10)
      );
      war.setDefenderOwnBar(BossBar.bossBar(Component.text("自軍コア", NamedTextColor.BLUE).decorate(TextDecoration.BOLD), 1.0F, Color.BLUE, Overlay.PROGRESS));
      war.setDefenderEnemyBar(
         BossBar.bossBar(Component.text("敵軍「" + attName + "」", NamedTextColor.RED).decorate(TextDecoration.BOLD), 1.0F, Color.RED, Overlay.NOTCHED_10)
      );
      this.updateAllBars(war);
   }

   /** ACTIVE になったときの見た目（バー・コア・放送）。遷移勝者と、同期で観測したサーバーの両方が通る。 */
   private void presentActive(War war) {
      WarRules rules = war.getRules();
      if (rules == null || rules.victory() == WarRules.VictoryCondition.CORE) {
         this.createBattleBars(war);
         this.ensureCores(war);
         Bukkit.broadcast(Component.text("【戦争開始】 拠点コアを攻撃せよ！", NamedTextColor.GOLD).decorate(TextDecoration.BOLD));
      } else {
         // 占領戦の旗・進捗バーは第2波（ユニットD）が担当。ここでは開始の放送だけ行う
         Bukkit.broadcast(Component.text("【戦争開始】 旗を立てて領土を占領せよ！", NamedTextColor.GOLD).decorate(TextDecoration.BOLD));
      }

      long now = System.currentTimeMillis();
      this.lastAttackerCoreHit.put(war.getId(), now);
      this.lastDefenderCoreHit.put(war.getId(), now);
   }

   // ==================================================================
   // コアの実体（ArmorStand）。UUID 列が正、metadata は補助
   // ==================================================================

   /** 旧フロー用。 */
   private void spawnCoreEntity(Nation n) {
      this.spawnCoreEntityTracked(n);
   }

   private UUID spawnCoreEntityTracked(Nation n) {
      if (n == null) {
         return null;
      }

      Location base = n.getCoreLocation();
      if (base == null || base.getWorld() == null) {
         return null;
      }

      Location loc = base.clone().add(0.5, 0.0, 0.5);
      ArmorStand c = (ArmorStand)loc.getWorld().spawnEntity(loc, EntityType.ARMOR_STAND);
      c.setGravity(false);
      c.setPersistent(true);
      c.setArms(true);

      for (EquipmentSlot s : EquipmentSlot.values()) {
         c.addDisabledSlots(s);
      }

      c.setCustomNameVisible(true);
      c.customName(Component.text(n.getName() + " のコア", NamedTextColor.GOLD).decorate(TextDecoration.BOLD));
      c.getEquipment().setHelmet(new ItemStack(this.plugin.getConfigManager().coreBlockType));
      c.setMetadata("WarCore", new FixedMetadataValue(this.plugin, n.getId()));
      this.coreEntities.put(c.getUniqueId(), n.getId());
      return c.getUniqueId();
   }

   /** ACTIVE のコア戦で、コアのあるワールドを持つサーバーがコアの実体を保証する。 */
   private void ensureCores(War war) {
      if (!war.isDbBacked() || war.getStatus() != War.WarStatus.ACTIVE) {
         return;
      }

      WarRules rules = war.getRules();
      if (rules != null && rules.victory() != WarRules.VictoryCondition.CORE) {
         return;
      }

      this.ensureCore(war, true);
      this.ensureCore(war, false);
   }

   /**
    * 片側のコアを保証する。UUID 列（attacker/defender_core_uuid）が正。
    * 再起動すると metadata（FixedMetadataValue）は消えるので、記録された UUID の個体を
    * 消してからスポーンし直し、新しい UUID を DB に書く（確定版 §2）。
    */
   private void ensureCore(War war, boolean attackerSide) {
      int nationId = attackerSide ? war.getAttackerId() : war.getDefenderId();
      Nation n = this.plugin.getNationManager().getNation(nationId);
      if (n == null) {
         return;
      }

      Location loc = n.getCoreLocation();
      if (loc == null || loc.getWorld() == null) {
         return; // このサーバーはコアのワールドを持っていない
      }

      Chunk chunk = loc.getWorld().getChunkAt(loc);
      if (!chunk.isLoaded()) {
         chunk.load();
      }

      UUID recorded = attackerSide ? war.getAttackerCoreUuid() : war.getDefenderCoreUuid();
      if (recorded != null) {
         Entity e = Bukkit.getEntity(recorded);
         if (e != null && e.isValid() && e.hasMetadata("WarCore")) {
            this.coreEntities.putIfAbsent(recorded, nationId);
            return;
         }

         if (e != null) {
            // 再起動で metadata が消えた古い個体。UUID 列を正として作り直す
            e.remove();
         }

         this.coreEntities.remove(recorded);
      }

      // 同じチャンクに残っている迷子のコア（前プロセスの個体など）も先に片付ける
      String coreName = n.getName() + " のコア";
      for (Entity e : chunk.getEntities()) {
         if (e instanceof ArmorStand stand
            && (stand.hasMetadata("WarCore")
               || (stand.customName() != null
                  && coreName.equals(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(stand.customName()))))) {
            e.remove();
            this.coreEntities.remove(e.getUniqueId());
         }
      }

      UUID fresh = this.spawnCoreEntityTracked(n);
      if (fresh == null) {
         return;
      }

      if (attackerSide) {
         war.setAttackerCoreUuid(fresh);
      } else {
         war.setDefenderCoreUuid(fresh);
      }

      war.setVersion(war.getVersion() + 1L);
      final String update = attackerSide
         ? "UPDATE {wars} SET attacker_core_uuid = ?, version = version + 1 WHERE id = ? AND status = 'ACTIVE'"
         : "UPDATE {wars} SET defender_core_uuid = ?, version = version + 1 WHERE id = ? AND status = 'ACTIVE'";
      final int warId = war.getId();
      final String uuidText = fresh.toString();
      Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> this.executeUpdate(update, uuidText, warId));
   }

   private void removeCoreEntities(War war) {
      this.removeCoreEntity(war.getAttackerId(), war.getAttackerCoreUuid());
      this.removeCoreEntity(war.getDefenderId(), war.getDefenderCoreUuid());
   }

   private void removeCoreEntity(int nationId, UUID uuid) {
      if (uuid == null) {
         return;
      }

      Nation n = this.plugin.getNationManager().getNation(nationId);
      if (n != null) {
         Location loc = n.getCoreLocation();
         if (loc != null && loc.getWorld() != null) {
            Chunk chunk = loc.getWorld().getChunkAt(loc);
            if (!chunk.isLoaded()) {
               chunk.load();
            }
         }
      }

      Entity e = Bukkit.getEntity(uuid);
      if (e != null) {
         e.remove();
      }

      this.coreEntities.remove(uuid);
   }

   private void hideBars(War war) {
      for (Player p : Bukkit.getOnlinePlayers()) {
         if (war.getPrepBossBar() != null) {
            p.hideBossBar(war.getPrepBossBar());
         }

         if (war.getAttackerOwnBar() != null) {
            p.hideBossBar(war.getAttackerOwnBar());
         }

         if (war.getAttackerEnemyBar() != null) {
            p.hideBossBar(war.getAttackerEnemyBar());
         }

         if (war.getDefenderOwnBar() != null) {
            p.hideBossBar(war.getDefenderOwnBar());
         }

         if (war.getDefenderEnemyBar() != null) {
            p.hideBossBar(war.getDefenderEnemyBar());
         }
      }
   }

   public void cleanupAllCores() {
      for (World w : Bukkit.getWorlds()) {
         for (Entity e : w.getEntities()) {
            if (e.hasMetadata("WarCore")) {
               e.remove();
            }
         }
      }

      this.coreEntities.clear();
   }

   // ==================================================================
   // 強制終了
   // ==================================================================

   public void forceEndWar(Player admin, String name) {
      this.forceEndWar((CommandSender)admin, name);
   }

   /**
    * 戦争を管理者権限で強制終了する。勝敗を付けず、講和にも進めない。
    * コンソールからも叩けるように {@link CommandSender} で受ける。
    */
   public void forceEndWar(CommandSender sender, String name) {
      this.plugin.getNationManager().getNationByName(name).ifPresentOrElse(n -> {
         War war = this.activeWars.get(n.getId());
         if (war == null) {
            sender.sendMessage(Component.text("その国は現在戦争していません。", NamedTextColor.RED));
            return;
         }

         if (war.isDbBacked()) {
            // DB 由来の戦争は遷移を勝ち取ってから片付ける（他サーバーと二重に処理しない）
            final int warId = war.getId();
            final UUID actor = sender instanceof Player p ? p.getUniqueId() : null;
            final String endedAt = LocalDateTime.now().toString();
            Bukkit.getScheduler().runTaskAsynchronously(this.plugin, () -> {
               int rows = this.executeUpdate(
                  "UPDATE {wars} SET status = 'ENDED', ended_at = ?, version = version + 1 WHERE id = ? AND status IN ('SCHEDULED','PREPARING','ACTIVE')",
                  endedAt, warId
               );
               if (rows == 1) {
                  this.releaseParticipantLocks(warId);
                  this.logEvent(warId, "FORCEEND", actor, null, true);
                  Bukkit.getScheduler().runTask(this.plugin, () -> {
                     this.applyDbWarEnd(
                        war, -1, false,
                        Component.text("【戦争終了】 ", NamedTextColor.YELLOW)
                           .append(Component.text("管理者により強制終了されました（勝敗なし）。", NamedTextColor.WHITE))
                     );
                     sender.sendMessage(Component.text("[戦争] " + n.getName() + " が参加していた戦争を強制終了しました。", NamedTextColor.YELLOW));
                  });
               } else {
                  Bukkit.getScheduler().runTask(this.plugin, () -> sender.sendMessage(
                     Component.text("その戦争は既に終了しています（別サーバーで処理された可能性があります）。", NamedTextColor.RED)
                  ));
               }
            });
            return;
         }

         // 旧フロー: endWar と同じ後始末をたどる。以前は helpers の除去と ENDED 化が漏れていて、
         // 援軍国が activeWars に残ったまま（幽霊参戦）、war 参照側の進行も止まらなかった。
         war.setStatus(War.WarStatus.ENDED);
         this.cleanupAllCores();
         this.hideBars(war);
         this.activeWars.remove(war.getAttackerId());
         this.activeWars.remove(war.getDefenderId());

         for (int helperId : war.getAttackerHelpers()) {
            this.activeWars.remove(helperId);
         }

         for (int helperId : war.getDefenderHelpers()) {
            this.activeWars.remove(helperId);
         }

         this.fireWarEndHooks(war, -1);
         sender.sendMessage(Component.text("[戦争] " + n.getName() + " が参加していた戦争を強制終了しました。", NamedTextColor.YELLOW));
      }, () -> sender.sendMessage(Component.text("国が見つかりません。", NamedTextColor.RED)));
   }

   // ==================================================================
   // 参照
   // ==================================================================

   public War getWarAsMember(int id) {
      return this.activeWars.get(id);
   }

   public Integer getPendingAttackerId(int defId) {
      return this.pendingRequests.get(defId);
   }

   public Map<Integer, Set<Integer>> getPendingReinforcementRequests() {
      return this.pendingReinforcementRequests;
   }

   // ==================================================================
   // 同期（WarSyncManager から呼ばれる）
   // ==================================================================

   /** 追従中の DB 戦争の id → version スナップショット。非同期スレッドから呼んでよい。 */
   Map<Integer, Long> dbWarVersions() {
      Map<Integer, Long> versions = new java.util.HashMap<>();

      for (War war : this.dbWars.values()) {
         versions.put(war.getId(), war.getVersion());
      }

      return versions;
   }

   /** 援軍国の一覧を DB から読む。非同期スレッドから呼んでよい。 */
   List<Integer> loadHelperIds(int warId, String side) {
      List<Integer> ids = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT nation_id FROM {war_participants} WHERE war_id = ? AND side = ? AND is_helper = 1")
         );
      ) {
         ps.setInt(1, warId);
         ps.setString(2, side);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            ids.add(rs.getInt("nation_id"));
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("参戦国の読み込みに失敗しました (war=" + warId + "): " + e.getMessage());
      }

      return ids;
   }

   /** ポーリングで見つかった差分をキャッシュへ反映する（メインスレッド）。 */
   void applySynced(List<WarSyncManager.SyncedWar> changed, List<War> terminal) {
      for (WarSyncManager.SyncedWar synced : changed) {
         this.applySyncedRow(synced);
      }

      for (War row : terminal) {
         this.applySyncedTerminal(row);
      }
   }

   private void applySyncedRow(WarSyncManager.SyncedWar synced) {
      War fresh = synced.war();
      War cached = this.dbWars.get(fresh.getId());
      if (cached == null) {
         // 他サーバーで宣戦された新しい戦争
         this.registerDbWar(fresh, synced.attackerHelpers(), synced.defenderHelpers());
         switch (fresh.getStatus()) {
            case SCHEDULED -> Bukkit.broadcast(
               Component.text("【宣戦布告】 ", NamedTextColor.RED)
                  .append(Component.text(
                     this.nationName(fresh.getAttackerId()) + " が " + this.nationName(fresh.getDefenderId()) + " へ宣戦！ 開戦: "
                        + this.displayTime(fresh.getScheduledStart()),
                     NamedTextColor.WHITE
                  ))
            );
            case PREPARING -> {
               this.createPrepBar(fresh);
               Bukkit.broadcast(
                  Component.text("【戦争確定】 ", NamedTextColor.RED)
                     .append(Component.text(this.nationName(fresh.getAttackerId()) + " vs " + this.nationName(fresh.getDefenderId()), NamedTextColor.WHITE))
               );
            }
            case ACTIVE -> this.presentActive(fresh);
            default -> {
            }
         }

         return;
      }

      if (cached.getVersion() >= fresh.getVersion()) {
         return; // 自分の書き込み（または既に反映済み）
      }

      War.WarStatus oldStatus = cached.getStatus();
      this.copyDynamicState(cached, fresh);
      this.syncHelpers(cached, synced.attackerHelpers(), synced.defenderHelpers());
      if (oldStatus != cached.getStatus()) {
         switch (cached.getStatus()) {
            case PREPARING -> {
               this.createPrepBar(cached);
               Bukkit.broadcast(
                  Component.text("【開戦準備】 ", NamedTextColor.RED)
                     .append(Component.text(
                        this.nationName(cached.getAttackerId()) + " vs " + this.nationName(cached.getDefenderId()) + " — まもなく開戦！",
                        NamedTextColor.WHITE
                     ))
               );
            }
            case ACTIVE -> this.presentActive(cached);
            default -> {
            }
         }
      } else if (cached.getStatus() == War.WarStatus.ACTIVE) {
         this.ensureCores(cached);
      }

      this.updateAllBars(cached);
   }

   /** 他サーバーで終端（ENDED / CANCELLED）まで進んだ戦争のローカル後始末。副作用はせず、表示とフックだけ。 */
   private void applySyncedTerminal(War row) {
      War cached = this.dbWars.get(row.getId());
      if (cached == null) {
         return;
      }

      if (row.getStatus() != War.WarStatus.ENDED && row.getStatus() != War.WarStatus.CANCELLED) {
         return; // 競合の読み違い。次のポーリングで拾い直す
      }

      this.copyDynamicState(cached, row);
      this.hideBars(cached);
      this.removeCoreEntities(cached);
      this.unregisterDbWar(cached);
      this.lastAttackerCoreHit.remove(cached.getId());
      this.lastDefenderCoreHit.remove(cached.getId());
      if (cached.getStatus() == War.WarStatus.CANCELLED) {
         Bukkit.broadcast(
            Component.text("【流会】 ", NamedTextColor.YELLOW)
               .append(Component.text(
                  this.nationName(cached.getAttackerId()) + " vs " + this.nationName(cached.getDefenderId()) + " は防衛側不在のため流会となりました。",
                  NamedTextColor.WHITE
               ))
         );
         this.fireWarEndHooks(cached, -1);
      } else {
         int winnerId = cached.getWinnerId();
         if (winnerId > 0) {
            int loserId = winnerId == cached.getAttackerId() ? cached.getDefenderId() : cached.getAttackerId();
            Bukkit.broadcast(
               Component.text("【終戦】 ", NamedTextColor.GOLD)
                  .append(Component.text(this.nationName(winnerId) + " が " + this.nationName(loserId) + " に勝利！", NamedTextColor.WHITE))
            );
         } else {
            Bukkit.broadcast(Component.text("【戦争終了】 ", NamedTextColor.YELLOW).append(Component.text("勝敗はつきませんでした。", NamedTextColor.WHITE)));
         }

         this.fireWarEndHooks(cached, winnerId);
      }
   }

   private void copyDynamicState(War cached, War fresh) {
      cached.setStatus(fresh.getStatus());
      cached.setAttackerCoreHits(fresh.getAttackerCoreHits());
      cached.setDefenderCoreHits(fresh.getDefenderCoreHits());
      cached.setAttackerCoreUuid(fresh.getAttackerCoreUuid());
      cached.setDefenderCoreUuid(fresh.getDefenderCoreUuid());
      cached.setStartedAt(fresh.getStartedAt());
      cached.setEndedAt(fresh.getEndedAt());
      cached.setWinnerId(fresh.getWinnerId());
      cached.setNoshowCount(fresh.getNoshowCount());
      cached.setVersion(fresh.getVersion());
   }

   private void syncHelpers(War cached, List<Integer> attHelpers, List<Integer> defHelpers) {
      for (int old : cached.getAttackerHelpers()) {
         if (!attHelpers.contains(old)) {
            this.activeWars.remove(old, cached);
         }
      }

      for (int old : cached.getDefenderHelpers()) {
         if (!defHelpers.contains(old)) {
            this.activeWars.remove(old, cached);
         }
      }

      cached.getAttackerHelpers().clear();
      cached.getAttackerHelpers().addAll(attHelpers);
      cached.getDefenderHelpers().clear();
      cached.getDefenderHelpers().addAll(defHelpers);

      for (int helperId : attHelpers) {
         this.activeWars.put(helperId, cached);
      }

      for (int helperId : defHelpers) {
         this.activeWars.put(helperId, cached);
      }
   }

   // ==================================================================
   // 起動時の復帰
   // ==================================================================

   /** 再起動をまたいだ戦争を DB から読み戻す。コアの実体は ensureCores が UUID 列を正として作り直す。 */
   private void loadDbWars() {
      List<War> loaded = new ArrayList<>();

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql(WAR_SELECT + " WHERE status IN ('SCHEDULED','PREPARING','ACTIVE')"));
      ) {
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            loaded.add(readWar(rs, this.plugin.getConfigManager()));
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("進行中の戦争の読み込みに失敗しました: " + e.getMessage());
         return;
      }

      for (War war : loaded) {
         this.registerDbWar(war, this.loadHelperIds(war.getId(), "ATTACKER"), this.loadHelperIds(war.getId(), "DEFENDER"));
         if (war.getStatus() == War.WarStatus.PREPARING) {
            this.createPrepBar(war);
         } else if (war.getStatus() == War.WarStatus.ACTIVE) {
            WarRules rules = war.getRules();
            if (rules == null || rules.victory() == WarRules.VictoryCondition.CORE) {
               this.createBattleBars(war);
               this.ensureCores(war);
            }

            long now = System.currentTimeMillis();
            this.lastAttackerCoreHit.put(war.getId(), now);
            this.lastDefenderCoreHit.put(war.getId(), now);
         }
      }

      if (!loaded.isEmpty()) {
         this.plugin.getLogger().info("進行中の戦争 " + loaded.size() + " 件を読み戻しました。");
      }
   }

   private void registerDbWar(War war, List<Integer> attHelpers, List<Integer> defHelpers) {
      war.getAttackerHelpers().clear();
      war.getAttackerHelpers().addAll(attHelpers);
      war.getDefenderHelpers().clear();
      war.getDefenderHelpers().addAll(defHelpers);
      this.dbWars.put(war.getId(), war);
      this.activeWars.put(war.getAttackerId(), war);
      this.activeWars.put(war.getDefenderId(), war);

      for (int helperId : attHelpers) {
         this.activeWars.put(helperId, war);
      }

      for (int helperId : defHelpers) {
         this.activeWars.put(helperId, war);
      }
   }

   private void unregisterDbWar(War war) {
      this.dbWars.remove(war.getId());
      this.activeWars.remove(war.getAttackerId(), war);
      this.activeWars.remove(war.getDefenderId(), war);

      for (int helperId : war.getAttackerHelpers()) {
         this.activeWars.remove(helperId, war);
      }

      for (int helperId : war.getDefenderHelpers()) {
         this.activeWars.remove(helperId, war);
      }
   }

   // ==================================================================
   // DB ヘルパー
   // ==================================================================

   /**
    * ルールのスナップショット列を読む。{@code {wars}} と {@code {war_proposals}} で列名が同じなので共用。
    *
    * <p>数値ルール（1.6）の列は 1.5 以前の既存行では NULL。NULL は「当時の既定で戦っていた」
    * 扱いにするため、config（{@code war.limits.*} の default）で補完する。
    */
   private static WarRules readRules(ResultSet rs, ConfigManager cfg) throws SQLException {
      WarRules.VictoryCondition victory = WarRules.VictoryCondition.CORE;
      String victoryText = rs.getString("victory");
      if (victoryText != null) {
         try {
            victory = WarRules.VictoryCondition.valueOf(victoryText);
         } catch (IllegalArgumentException ignored) {
            // 不明値は CORE として扱う（落とすより安全側）
         }
      }

      int flagCaptureSeconds = rs.getInt("rule_flag_capture_seconds");
      if (rs.wasNull() || flagCaptureSeconds <= 0) {
         flagCaptureSeconds = cfg.warLimitFlagCaptureSeconds.def;
      }

      int combatMinutes = rs.getInt("rule_combat_minutes");
      if (rs.wasNull() || combatMinutes <= 0) {
         combatMinutes = cfg.warLimitCombatMinutes.def;
      }

      int flagMaxActive = rs.getInt("rule_flag_max_active");
      if (rs.wasNull() || flagMaxActive <= 0) {
         flagMaxActive = cfg.warLimitFlagMaxActive.def;
      }

      int flagCooldownSeconds = rs.getInt("rule_flag_cooldown_seconds");
      if (rs.wasNull() || flagCooldownSeconds < 0) {
         flagCooldownSeconds = cfg.warLimitFlagCooldownSeconds.def;
      }

      WarRules.OccupationRequirement.Mode mode = WarRules.OccupationRequirement.Mode.RATIO;
      String modeText = rs.getString("rule_occupation_mode");
      if (modeText != null) {
         try {
            mode = WarRules.OccupationRequirement.Mode.valueOf(modeText);
         } catch (IllegalArgumentException ignored) {
            // 不明値は RATIO として扱う
         }
      }

      int occupationValue = rs.getInt("rule_occupation_value");
      if (rs.wasNull() || occupationValue <= 0) {
         occupationValue = mode == WarRules.OccupationRequirement.Mode.CONSTANT
            ? cfg.warLimitOccupationConstant.def
            : cfg.warLimitOccupationRatioPercent.def;
      }

      int keepInventoryRaw = rs.getInt("rule_keep_inventory");
      boolean keepInventory = rs.wasNull() ? cfg.warKeepInventoryDefault : keepInventoryRaw != 0;

      return new WarRules(
         victory,
         rs.getInt("protection_off") != 0,
         rs.getInt("looting_allowed") != 0,
         rs.getInt("max_combatants"),
         rs.getString("scheduled_start"),
         rs.getLong("reparation_cap"),
         rs.getInt("practice_mode") != 0,
         flagCaptureSeconds,
         combatMinutes,
         flagMaxActive,
         flagCooldownSeconds,
         new WarRules.OccupationRequirement(mode, occupationValue),
         keepInventory
      );
   }

   /** {@link #WAR_SELECT} の列並びで {@code {wars}} の1行を読む。WarSyncManager / WarRestoreManager と共用。 */
   static War readWar(ResultSet rs, ConfigManager cfg) throws SQLException {
      WarRules rules = readRules(rs, cfg);
      War war = new War(rs.getInt("id"), rs.getInt("attacker_id"), rs.getInt("defender_id"), rules, rs.getInt("core_max_hits"));
      String statusText = rs.getString("status");
      if (statusText != null) {
         try {
            war.setStatus(War.WarStatus.valueOf(statusText));
         } catch (IllegalArgumentException ignored) {
            war.setStatus(War.WarStatus.ENDED);
         }
      }

      war.setAttackerCoreHits(rs.getInt("attacker_core_hits"));
      war.setDefenderCoreHits(rs.getInt("defender_core_hits"));
      war.setAttackerCoreUuid(parseUuid(rs.getString("attacker_core_uuid")));
      war.setDefenderCoreUuid(parseUuid(rs.getString("defender_core_uuid")));
      war.setScheduledStart(parseDateTime(rs.getString("scheduled_start")));
      war.setDeclaredAt(parseDateTime(rs.getString("declared_at")));
      war.setStartedAt(parseDateTime(rs.getString("started_at")));
      war.setEndedAt(parseDateTime(rs.getString("ended_at")));
      war.setNoshowCount(rs.getInt("noshow_count"));
      int winnerId = rs.getInt("winner_id");
      war.setWinnerId(rs.wasNull() ? -1 : winnerId);
      war.setVersion(rs.getLong("version"));
      return war;
   }

   private static UUID parseUuid(String text) {
      if (text == null || text.isBlank()) {
         return null;
      }

      try {
         return UUID.fromString(text);
      } catch (IllegalArgumentException e) {
         return null;
      }
   }

   private static LocalDateTime parseDateTime(String text) {
      if (text == null || text.isBlank()) {
         return null;
      }

      try {
         return LocalDateTime.parse(text);
      } catch (DateTimeParseException e) {
         return null;
      }
   }

   private WarProposal readProposal(ResultSet rs) throws SQLException {
      WarRules rules = readRules(rs, this.plugin.getConfigManager());
      int casusId = rs.getInt("casus_belli_id");
      Integer casus = rs.wasNull() ? null : casusId;
      return new WarProposal(
         rs.getInt("id"),
         rs.getInt("attacker_id"),
         rs.getInt("defender_id"),
         rules,
         casus,
         rs.getString("status"),
         rs.getString("created_at"),
         rs.getString("expires_at")
      );
   }

   /**
    * {@code {wars}} 1行と参加者2行（active_lock=国ID）をひとまとまりで作る。
    * {@code UNIQUE(active_lock)} が「1国が同時に参加できる戦争は1つ」を DB で保証するので、
    * どちらかが参戦中なら INSERT が弾かれて全体がロールバックされる。
    *
    * @param consumeCasus true なら同じまとまりの中で開戦事由を消費する（null なら全体を取り消す）
    * @return 作れた War。失敗は null
    */
   private War createWarRows(
      WarRules rules, int attackerId, int defenderId, String status, LocalDateTime declaredAt, LocalDateTime prepStartedAt, boolean consumeCasus, UUID actor
   ) {
      int coreMaxHits = this.plugin.getConfigManager().warCoreMaxHits;
      int noshowCount = this.countNoshowCancels(attackerId, defenderId);
      final int[] warIdOut = new int[1];
      boolean ok = this.plugin.getDatabaseManager().inTransaction("宣戦の登録", conn -> {
         try (
            PreparedStatement ps = conn.prepareStatement(
               this.sql(
                  "INSERT INTO {wars} (attacker_id, defender_id, status, victory, protection_off, looting_allowed, max_combatants,"
                     + " scheduled_start, reparation_cap, practice_mode, attacker_core_hits, defender_core_hits, core_max_hits,"
                     + " noshow_count, declared_at, started_at, rule_flag_capture_seconds, rule_combat_minutes, rule_flag_max_active,"
                     + " rule_flag_cooldown_seconds, rule_occupation_mode, rule_occupation_value, rule_keep_inventory, version)"
                     + " VALUES (?,?,?,?,?,?,?,?,?,?,0,0,?,?,?,?,?,?,?,?,?,?,?,0)"
               ),
               Statement.RETURN_GENERATED_KEYS
            );
         ) {
            ps.setInt(1, attackerId);
            ps.setInt(2, defenderId);
            ps.setString(3, status);
            ps.setString(4, rules.victory().name());
            ps.setInt(5, rules.protectionOff() ? 1 : 0);
            ps.setInt(6, rules.lootingAllowed() ? 1 : 0);
            ps.setInt(7, rules.maxCombatants());
            ps.setString(8, rules.scheduledStart());
            ps.setLong(9, rules.reparationCap());
            ps.setInt(10, rules.practiceMode() ? 1 : 0);
            ps.setInt(11, coreMaxHits);
            ps.setInt(12, noshowCount);
            ps.setString(13, declaredAt.toString());
            ps.setString(14, prepStartedAt != null ? prepStartedAt.toString() : null);
            ps.setInt(15, rules.flagCaptureSeconds());
            ps.setInt(16, rules.combatMinutes());
            ps.setInt(17, rules.flagMaxActive());
            ps.setInt(18, rules.flagCooldownSeconds());
            ps.setString(19, rules.occupation().mode().name());
            ps.setInt(20, rules.occupation().value());
            ps.setInt(21, rules.keepInventory() ? 1 : 0);
            ps.executeUpdate();

            try (ResultSet rs = ps.getGeneratedKeys()) {
               if (!rs.next()) {
                  throw new SQLException("戦争 ID を取得できませんでした");
               }

               warIdOut[0] = rs.getInt(1);
            }
         }

         this.insertParticipant(conn, warIdOut[0], attackerId, "ATTACKER");
         this.insertParticipant(conn, warIdOut[0], defenderId, "DEFENDER");
         if (consumeCasus) {
            // consume は CasusBelliManager 側の接続で条件付き UPDATE を行う。null は「使える事由が無い」なので
            // ここで例外を投げて wars / participants のぶんを取り消す
            Integer casusId = this.plugin.getCasusBelliManager().consume(attackerId, defenderId, warIdOut[0]);
            if (casusId == null) {
               throw new SQLException("使用できる開戦事由がありません");
            }
         }
      });
      if (!ok) {
         return null;
      }

      War war = new War(warIdOut[0], attackerId, defenderId, rules, coreMaxHits);
      try {
         war.setStatus(War.WarStatus.valueOf(status));
      } catch (IllegalArgumentException ignored) {
      }

      war.setScheduledStart(parseDateTime(rules.scheduledStart()));
      war.setDeclaredAt(declaredAt);
      war.setStartedAt(prepStartedAt);
      war.setNoshowCount(noshowCount);
      return war;
   }

   private void insertParticipant(Connection conn, int warId, int nationId, String side) throws SQLException {
      try (
         PreparedStatement ps = conn.prepareStatement(
            this.sql("INSERT INTO {war_participants} (war_id, nation_id, side, is_helper, active_lock) VALUES (?,?,?,0,?)")
         );
      ) {
         ps.setInt(1, warId);
         ps.setInt(2, nationId);
         ps.setString(3, side);
         ps.setInt(4, nationId);
         ps.executeUpdate();
      }
   }

   private boolean insertHelperParticipant(int warId, int nationId, String side) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("INSERT INTO {war_participants} (war_id, nation_id, side, is_helper, active_lock) VALUES (?,?,?,1,?)")
         );
      ) {
         ps.setInt(1, warId);
         ps.setInt(2, nationId);
         ps.setString(3, side);
         ps.setInt(4, nationId);
         ps.executeUpdate();
         return true;
      } catch (SQLException e) {
         // UNIQUE(active_lock) 違反 = 既に別の戦争へ参加している。想定内なので握り潰して false
         return false;
      }
   }

   /** 終戦・流会で参加国の active_lock を外す。外すまで参加国は次の戦争に入れない。 */
   private void releaseParticipantLocks(int warId) {
      this.executeUpdate("UPDATE {war_participants} SET active_lock = NULL WHERE war_id = ?", warId);
   }

   /**
    * 流会で開戦事由を未消費に戻す。consumed_war_id の解除は本来 CasusBelliManager の管轄だが、
    * 「CANCELLED 遷移を勝ち取った1台だけが1回実行する」必要があるため、遷移と同じ場所で直接書く。
    */
   private void unconsumeCasus(int warId) {
      this.executeUpdate("UPDATE {casus_belli} SET consumed_war_id = NULL WHERE consumed_war_id = ?", warId);
   }

   private int insertProposal(int attackerId, int defenderId, WarRules rules, LocalDateTime createdAt, LocalDateTime expiresAt) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "INSERT INTO {war_proposals} (attacker_id, defender_id, victory, protection_off, looting_allowed, max_combatants,"
                  + " scheduled_start, reparation_cap, practice_mode, casus_belli_id, status, created_at, expires_at,"
                  + " rule_flag_capture_seconds, rule_combat_minutes, rule_flag_max_active, rule_flag_cooldown_seconds,"
                  + " rule_occupation_mode, rule_occupation_value, rule_keep_inventory)"
                  + " VALUES (?,?,?,?,?,?,?,?,?,NULL,'PENDING',?,?,?,?,?,?,?,?,?)"
            ),
            Statement.RETURN_GENERATED_KEYS
         );
      ) {
         ps.setInt(1, attackerId);
         ps.setInt(2, defenderId);
         ps.setString(3, rules.victory().name());
         ps.setInt(4, rules.protectionOff() ? 1 : 0);
         ps.setInt(5, rules.lootingAllowed() ? 1 : 0);
         ps.setInt(6, rules.maxCombatants());
         ps.setString(7, rules.scheduledStart());
         ps.setLong(8, rules.reparationCap());
         ps.setInt(9, rules.practiceMode() ? 1 : 0);
         ps.setString(10, createdAt.toString());
         ps.setString(11, expiresAt.toString());
         ps.setInt(12, rules.flagCaptureSeconds());
         ps.setInt(13, rules.combatMinutes());
         ps.setInt(14, rules.flagMaxActive());
         ps.setInt(15, rules.flagCooldownSeconds());
         ps.setString(16, rules.occupation().mode().name());
         ps.setInt(17, rules.occupation().value());
         ps.setInt(18, rules.keepInventory() ? 1 : 0);
         ps.executeUpdate();

         try (ResultSet rs = ps.getGeneratedKeys()) {
            return rs.next() ? rs.getInt(1) : -1;
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("宣戦提案の登録に失敗しました: " + e.getMessage());
         return -1;
      }
   }

   /** 提案の状態を条件付きで進める。勝ち取れたら true（そのサーバーだけが副作用を実行してよい）。 */
   private boolean markProposal(int proposalId, String fromStatus, String toStatus) {
      return this.executeUpdate("UPDATE {war_proposals} SET status = ? WHERE id = ? AND status = ?", toStatus, proposalId, fromStatus) == 1;
   }

   /** 承諾後に開戦できなかったときの取り消し用。既に PENDING ではないので条件は付けない。 */
   private void markProposalUnconditional(int proposalId, String toStatus) {
      this.executeUpdate("UPDATE {war_proposals} SET status = ? WHERE id = ?", toStatus, proposalId);
   }

   private boolean hasPendingProposalRow(int defenderNationId) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT id FROM {war_proposals} WHERE defender_id = ? AND status = 'PENDING' AND expires_at > ? LIMIT 1")
         );
      ) {
         ps.setInt(1, defenderNationId);
         ps.setString(2, LocalDateTime.now().toString());
         return ps.executeQuery().next();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("宣戦提案の確認に失敗しました: " + e.getMessage());
         // 読めないときは安全側（提案あり扱い）に倒して二重提案を防ぐ
         return true;
      }
   }

   /** 参戦中（active_lock が入ったまま）かどうか。DB が正。 */
   private boolean hasActiveLock(int nationId) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT id FROM {war_participants} WHERE active_lock = ? LIMIT 1"));
      ) {
         ps.setInt(1, nationId);
         return ps.executeQuery().next();
      } catch (SQLException e) {
         this.plugin.getLogger().warning("参戦状態の確認に失敗しました: " + e.getMessage());
         return true; // 読めないときは安全側（参戦中扱い）
      }
   }

   /** この組み合わせ（攻→防）の過去の流会回数。不戦敗判定（2回目）の元になる。 */
   private int countNoshowCancels(int attackerId, int defenderId) {
      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql("SELECT COUNT(*) FROM {wars} WHERE attacker_id = ? AND defender_id = ? AND status = 'CANCELLED'")
         );
      ) {
         ps.setInt(1, attackerId);
         ps.setInt(2, defenderId);
         ResultSet rs = ps.executeQuery();
         return rs.next() ? rs.getInt(1) : 0;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("流会回数の確認に失敗しました: " + e.getMessage());
         return 0;
      }
   }

   /** 同一カードの再戦制限（既定14日）。演習は数えない。 */
   private boolean isRematchBlocked(int nationA, int nationB) {
      int days = this.plugin.getConfigManager().warRematchCooldownDays;
      if (days <= 0) {
         return false;
      }

      LocalDateTime cutoff = LocalDateTime.now().minusDays(days);

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(
            this.sql(
               "SELECT ended_at FROM {wars} WHERE status = 'ENDED' AND practice_mode = 0"
                  + " AND ((attacker_id = ? AND defender_id = ?) OR (attacker_id = ? AND defender_id = ?))"
            )
         );
      ) {
         ps.setInt(1, nationA);
         ps.setInt(2, nationB);
         ps.setInt(3, nationB);
         ps.setInt(4, nationA);
         ResultSet rs = ps.executeQuery();

         while (rs.next()) {
            LocalDateTime endedAt = parseDateTime(rs.getString("ended_at"));
            if (endedAt != null && endedAt.isAfter(cutoff)) {
               return true;
            }
         }
      } catch (SQLException e) {
         this.plugin.getLogger().warning("再戦制限の確認に失敗しました: " + e.getMessage());
         return true; // 読めないときは安全側（制限中扱い）
      }

      return false;
   }

   /** 新フロー共通の宣戦チェック。値域は WarRules.validate 済みの前提で、関係と状態だけを見る。 */
   private List<String> validateDeclaration(Nation att, Nation def, WarRules rules) {
      List<String> errors = new ArrayList<>();
      if (att.getId() == def.getId()) {
         errors.add("自国には宣戦できません。");
         return errors;
      }

      if (att.getParentNationId() != -1) {
         errors.add("属領は宣戦布告できません。");
      }

      if (def.getParentNationId() != -1) {
         errors.add("属領には宣戦布告できません。");
      }

      if (def.getImmuneUntil() != null && LocalDateTime.now().isBefore(def.getImmuneUntil())) {
         errors.add("相手国は保護期間中です。");
      }

      if (this.isRematchBlocked(att.getId(), def.getId())) {
         errors.add("同じ相手との再戦は終戦から " + this.plugin.getConfigManager().warRematchCooldownDays + " 日間できません。");
      }

      if (this.hasActiveLock(att.getId())) {
         errors.add("自国は既に戦争へ参加しています。");
      }

      if (this.hasActiveLock(def.getId())) {
         errors.add("相手国は既に戦争へ参加しています。");
      }

      if (rules.victory() == WarRules.VictoryCondition.OCCUPATION && !this.plugin.getConfigManager().warOccupationEnabled) {
         errors.add("領土占領（features.war-occupation）は現在無効です。");
      }

      if (rules.scheduledStart() != null) {
         errors.addAll(this.validateScheduleWindow(rules.scheduledStart()));
      }

      return errors;
   }

   /**
    * 宣戦GUIで選ばれた「N時間後」から、実際の開戦日時の文字列を作る。
    *
    * <p>時計は {@code war.schedule-timezone}（既定 JST）。**サーバー時刻を使ってはいけない。**
    * 本番コンテナは UTC なので、UTC で計算すると 19〜23時 の枠が日本時間の午前4〜8時になる。
    *
    * <p>出た時刻が時間帯の枠から外れていたら、{@link #snapIntoWindow} で枠の中へ送る。
    * GUI は以前から「実際の時刻は 19〜23時の枠に調整されます」と表示していたが、
    * <b>その調整は実装されていなかった</b>（検証して弾くだけだった）。表示どおりに動かす。
    *
    * @param hoursFromNow 何時間後か。null ならこの戦争は即時開戦（予約しない）
    * @return {@code 2026-08-10T21:00} 形式の文字列。{@code hoursFromNow} が null なら null
    */
   public String computeScheduledStart(Integer hoursFromNow) {
      if (hoursFromNow == null) {
         return null;
      }

      ConfigManager cfg = this.plugin.getConfigManager();
      LocalDateTime base = LocalDateTime.now(cfg.warScheduleZone)
         .plusHours(hoursFromNow)
         .withSecond(0)
         .withNano(0);
      return this.snapIntoWindow(base).toString();
   }

   /**
    * 開戦できる時間帯（既定 19〜23時）の中へ送る。枠の中ならそのまま返す。
    *
    * <p>枠より前なら同じ日の開始時、枠より後なら翌日の開始時。
    * 終了時ちょうど（既定 23:00）は枠内として扱う（{@link #validateScheduleWindow} と同じ判定）。
    */
   private LocalDateTime snapIntoWindow(LocalDateTime t) {
      ConfigManager cfg = this.plugin.getConfigManager();
      int start = cfg.warScheduleWindowStartHour;
      int end = cfg.warScheduleWindowEndHour;

      int hour = t.getHour();
      boolean inWindow = hour >= start && (hour < end || (hour == end && t.getMinute() == 0));
      if (inWindow) {
         return t;
      }

      LocalDateTime sameDay = t.withHour(start).withMinute(0);
      return t.isBefore(sameDay) ? sameDay : sameDay.plusDays(1);
   }

   /** 予約開戦の時刻制約（既定: 6〜48時間後・19〜23時）。書式は WarRules.validate 済み。 */
   private List<String> validateScheduleWindow(String scheduledStart) {
      List<String> errors = new ArrayList<>();
      LocalDateTime t = parseDateTime(scheduledStart);
      if (t == null) {
         errors.add("開戦予定日時の書式が不正です（例: 2026-08-08T21:00）。");
         return errors;
      }

      ConfigManager cfg = this.plugin.getConfigManager();
      // 開戦時刻は war.schedule-timezone（既定 JST）の壁時計で扱う。
      // サーバー時刻（UTC）で見ると 19〜23時 の枠が日本時間の午前4〜8時になる
      LocalDateTime now = LocalDateTime.now(cfg.warScheduleZone);
      if (t.isBefore(now.plusHours(cfg.warScheduleMinHours))) {
         errors.add("開戦日時は " + cfg.warScheduleMinHours + " 時間以上先を指定してください。");
      }

      // 上限に1日ぶん余裕を持たせるのは、時間帯の枠へ送る（snapIntoWindow）と
      // 最大で翌日の開始時まで繰り下がるため。ここを厳密にすると、
      // プレイヤーが選べる最長の「N時間後」が枠へ送られた瞬間に弾かれて詰む。
      if (t.isAfter(now.plusHours(cfg.warScheduleMaxHours).plusDays(1))) {
         errors.add("開戦日時は " + cfg.warScheduleMaxHours + " 時間以内を指定してください。");
      }

      int hour = t.getHour();
      boolean inWindow = hour >= cfg.warScheduleWindowStartHour
         && (hour < cfg.warScheduleWindowEndHour || (hour == cfg.warScheduleWindowEndHour && t.getMinute() == 0));
      if (!inWindow) {
         errors.add("開戦時刻は " + cfg.warScheduleWindowStartHour + "時〜" + cfg.warScheduleWindowEndHour + "時の間で指定してください。");
      }

      return errors;
   }

   /**
    * 5つの数値ルール（1.6）を config の limits（{@code war.limits.*}）へそろえる。
    *
    * <p>GUI 以外の経路（将来の API 呼び出し）から範囲外の値が来ても、エラーにせず
    * [min, max] へ丸める。事由による一方的宣戦（{@code forceDefaults=true}）では
    * プレイヤーが変更できない項目なので、丸めではなくサーバー既定値で上書きする。
    * 占有量の指定が無い（null）ときは割合モードの既定値を入れる。
    * KeepInventory（boolean）も他の数値ルールと同様、事由戦では config 既定
    * （{@code war.limits.keep-inventory-default}）で固定する。
    *
    * @param rules null なら null のまま返す（null の拒否は {@link WarRules#validate} の役目）
    */
   private WarRules applyRuleLimits(WarRules rules, boolean forceDefaults) {
      if (rules == null) {
         return null;
      }

      ConfigManager cfg = this.plugin.getConfigManager();
      int flagCaptureSeconds;
      int combatMinutes;
      int flagMaxActive;
      int flagCooldownSeconds;
      WarRules.OccupationRequirement occupation;
      boolean keepInventory;
      if (forceDefaults) {
         flagCaptureSeconds = cfg.warLimitFlagCaptureSeconds.def;
         combatMinutes = cfg.warLimitCombatMinutes.def;
         flagMaxActive = cfg.warLimitFlagMaxActive.def;
         flagCooldownSeconds = cfg.warLimitFlagCooldownSeconds.def;
         occupation = new WarRules.OccupationRequirement(
            WarRules.OccupationRequirement.Mode.RATIO, cfg.warLimitOccupationRatioPercent.def
         );
         keepInventory = cfg.warKeepInventoryDefault;
      } else {
         flagCaptureSeconds = cfg.warLimitFlagCaptureSeconds.clamp(rules.flagCaptureSeconds());
         combatMinutes = cfg.warLimitCombatMinutes.clamp(rules.combatMinutes());
         flagMaxActive = cfg.warLimitFlagMaxActive.clamp(rules.flagMaxActive());
         flagCooldownSeconds = cfg.warLimitFlagCooldownSeconds.clamp(rules.flagCooldownSeconds());
         WarRules.OccupationRequirement given = rules.occupation();
         if (given == null || given.mode() == null) {
            occupation = new WarRules.OccupationRequirement(
               WarRules.OccupationRequirement.Mode.RATIO, cfg.warLimitOccupationRatioPercent.def
            );
         } else {
            ConfigManager.RuleLimit limit = given.mode() == WarRules.OccupationRequirement.Mode.CONSTANT
               ? cfg.warLimitOccupationConstant
               : cfg.warLimitOccupationRatioPercent;
            occupation = new WarRules.OccupationRequirement(given.mode(), limit.clamp(given.value()));
         }

         keepInventory = rules.keepInventory();
      }

      return new WarRules(
         rules.victory(),
         rules.protectionOff(),
         rules.lootingAllowed(),
         rules.maxCombatants(),
         rules.scheduledStart(),
         rules.reparationCap(),
         // 演習モードは 2026-08-08 に撤去（ユーザー決定）。どの経路から来ても常に通常戦争にする
         false,
         flagCaptureSeconds,
         combatMinutes,
         flagMaxActive,
         flagCooldownSeconds,
         occupation,
         keepInventory
      );
   }

   /** 布告費用を DB の最新残高で引き落とす。旧フロー requestWar と同じ手順。 */
   private String chargeDeclareCost(Nation att, boolean practice) {
      if (practice) {
         return null; // 演習モードは費用0（確定版 §4）
      }

      double fee = this.plugin.getConfigManager().warDeclareCost;
      Nation attNow = this.plugin.getNationManager().reloadNation(att.getId());
      if (attNow == null) {
         return "国が見つかりません。";
      }

      if (attNow.getBalance() < fee) {
         return "国庫資金不足！";
      }

      if (!this.plugin.getNationManager().applyBalanceDelta(att.getId(), -fee)) {
         return "布告費用の処理に失敗しました。時間をおいて再度お試しください。";
      }

      return null;
   }

   /**
    * 布告費用を返す。拒否・期限切れ・流会で使う。
    * 返す額は現在の config 値（{@code war.declare-cost}）。提案時と config が変わっていると
    * ずれるが、{@code {war_proposals}} に支払額の列が無いため許容している（設計メモ参照）。
    */
   private void refundDeclareCost(int attackerId, boolean practice) {
      if (practice) {
         return;
      }

      if (!this.plugin.getNationManager().applyBalanceDelta(attackerId, this.plugin.getConfigManager().warDeclareCost)) {
         this.plugin.getLogger().warning("布告費用の返金に失敗しました (nation=" + attackerId + ")");
      }
   }

   /** 任意の UPDATE / DELETE。影響行数を返す（失敗は -1）。遷移の「影響行数=1」判定に使う。 */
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
         this.plugin.getLogger().warning("戦争データの更新に失敗しました: " + e.getMessage());
         return -1;
      }
   }

   private int queryCoreHits(int warId, boolean defenderCore) {
      String column = defenderCore ? "defender_core_hits" : "attacker_core_hits";

      try (
         Connection conn = this.plugin.getDatabaseManager().getConnection();
         PreparedStatement ps = conn.prepareStatement(this.sql("SELECT " + column + " FROM {wars} WHERE id = ?"));
      ) {
         ps.setInt(1, warId);
         ResultSet rs = ps.executeQuery();
         return rs.next() ? rs.getInt(1) : 0;
      } catch (SQLException e) {
         this.plugin.getLogger().warning("コアヒット数の読み込みに失敗しました (war=" + warId + "): " + e.getMessage());
         return 0;
      }
   }

   // ==================================================================
   // 小物
   // ==================================================================

   private void fireWarEndHooks(War war, int winnerId) {
      for (BiConsumer<War, Integer> hook : this.warEndHooks) {
         try {
            hook.accept(war, winnerId);
         } catch (RuntimeException e) {
            this.plugin.getLogger().warning("終戦フックの実行に失敗しました (war=" + war.getId() + "): " + e.getMessage());
         }
      }
   }

   private void logEvent(int warId, String eventType, UUID actor, String detailJson, boolean sync) {
      if (this.plugin.getConfigManager().warLoggingEnabled) {
         this.eventLog.record(warId, eventType, actor, detailJson, sync);
      }
   }

   private boolean anyNationMemberOnline(int nationId) {
      for (Player p : Bukkit.getOnlinePlayers()) {
         if (this.plugin.getNationManager().isPlayerInNation(p, nationId)) {
            return true;
         }
      }

      return false;
   }

   private String nationName(int nationId) {
      Nation n = this.plugin.getNationManager().getNation(nationId);
      return n != null ? n.getName() : "不明";
   }

   private String displayTime(LocalDateTime t) {
      return t != null ? t.format(DISPLAY_FORMAT) : "即時";
   }

   private String sql(String template) {
      return this.plugin.getDatabaseManager().sql(template);
   }
}

package com.example.nationsystem.managers;

import com.example.nationsystem.NationPlugin;
import com.example.nationsystem.models.War;
import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * 戦争の緊急停止（freeze）と、参戦タグによるサーバー間転送の拒否（確定版 §5-9）。
 *
 * <h2>freeze（緊急停止）</h2>
 * <ul>
 *   <li>{@code /n admin war freeze on|off <理由>} で切り替える。状態は
 *       {@code plugins/NationSystem/war-freeze.yml} に永続化され、再起動をまたいで残る。</li>
 *   <li><b>効くのはこのサーバーだけ。</b>{@code {wars}} とは別のファイルローカルな状態で、
 *       3台（main / hub / sigen）一括で止めたいときは各サーバーで同じコマンドを打つ運用。</li>
 *   <li>frozen 中に何を拒否するか（新規宣戦・提案受諾・コアヒット・旗進行）は
 *       {@link WarManager} 側が {@link #isFrozen()} を見て判断する。このクラスは状態を持つだけ。</li>
 * </ul>
 *
 * <h2>参戦タグ（転送拒否）</h2>
 * <ul>
 *   <li>ACTIVE な DB 戦争の当事国（本体＋援軍）の領土チャンクに入ったプレイヤーへ5分のタグを付け、
 *       タグ中は {@code /hub} などサーバー転送系コマンド（{@code war.transfer-block-commands}）を拒否する。
 *       戦闘（戦争 PvP）でタグは延長される（{@link com.example.nationsystem.listeners.PvpListener} が呼ぶ）。</li>
 *   <li>タグはメモリのみ。<b>回線落ち→再ログインでタグは消える</b>（既知の制限。
 *       Velocity 側の再接続先制御まではこの仕組みでは行わない）。</li>
 *   <li>{@code features.war-pvp-override} が false の間は移動監視もコマンド拒否も行わない
 *       （全フラグ OFF なら現行 1.4 と同一挙動）。</li>
 * </ul>
 */
public class WarGuardManager implements Listener {
   /** freeze 状態の永続化先（プラグインデータフォルダ直下）。 */
   private static final String FREEZE_FILE = "war-freeze.yml";
   /** 参戦タグの持続時間（ミリ秒）。戦域チャンク進入・戦争 PvP のたびに残り時間がここへ戻る。 */
   private static final long ENGAGE_TAG_MILLIS = 5L * 60L * 1000L;
   /** {@code war.transfer-block-commands} が config に無いときの既定リスト。 */
   private static final List<String> DEFAULT_TRANSFER_COMMANDS = List.of("/hub", "/main", "/sigen", "/server", "/xserver");

   private final NationPlugin plugin;
   /** freeze 状態。読みはメインスレッド以外からも来うるので volatile。 */
   private volatile boolean frozen;
   private volatile String freezeReason = "";
   /** 参戦タグ。プレイヤー UUID → タグが切れるミリ秒（epoch）。 */
   private final Map<UUID, Long> engagedUntil = new ConcurrentHashMap<>();

   public WarGuardManager(NationPlugin plugin) {
      this.plugin = plugin;
      this.loadFreezeState();
   }

   // ==================================================================
   // freeze
   // ==================================================================

   /** このサーバーで戦争の進行が緊急停止中か。WarManager が新規宣戦・受諾・コアヒット・旗進行の前に見る。 */
   public boolean isFrozen() {
      return this.frozen;
   }

   /** 直近の freeze on の理由。frozen でないときは直近の値のまま（表示用）。 */
   public String getFreezeReason() {
      return this.freezeReason;
   }

   /**
    * freeze 状態を切り替えて war-freeze.yml に永続化する。
    *
    * <p>効くのはこのサーバーだけ。3台一括で止めるときは各サーバーで実行する
    * （呼び出し側の AdminCommand がその旨を案内する）。切り替えは {@code {war_events}} にも
    * FREEZE_ON / FREEZE_OFF として記録し、どのサーバーがいつ止めたかを DB 側からも追えるようにする。
    *
    * @param actor  実行者（コンソール可）
    * @param on     true で停止、false で解除
    * @param reason 理由（監査用）。null は空文字として扱う
    * @return 失敗理由。成功なら null
    */
   public synchronized String setFrozen(CommandSender actor, boolean on, String reason) {
      String cleanReason = reason == null ? "" : reason.trim();
      File file = new File(this.plugin.getDataFolder(), FREEZE_FILE);
      YamlConfiguration yml = new YamlConfiguration();
      yml.set("frozen", on);
      yml.set("reason", cleanReason);
      yml.set("by", actor.getName());
      yml.set("at", LocalDateTime.now().toString());

      try {
         yml.save(file);
      } catch (IOException e) {
         // 永続化できないまま状態だけ変えると、再起動で黙って解除される。切り替え自体を失敗にする。
         return FREEZE_FILE + " の保存に失敗しました: " + e.getMessage();
      }

      this.frozen = on;
      this.freezeReason = cleanReason;
      UUID actorUuid = actor instanceof Player p ? p.getUniqueId() : null;
      // detail に " を含めない（JSON 文字列を手組みしているため）
      String detail = "{\"by\":\"" + actor.getName() + "\",\"reason\":\"" + cleanReason.replace('"', '\'') + "\"}";
      this.plugin.getWarManager().getEventLog().record(0, on ? "FREEZE_ON" : "FREEZE_OFF", actorUuid, detail, false);
      return null;
   }

   /** war-freeze.yml から freeze 状態を読み戻す。ファイルが無ければ解除状態のまま。 */
   private void loadFreezeState() {
      File file = new File(this.plugin.getDataFolder(), FREEZE_FILE);
      if (!file.isFile()) {
         return;
      }

      YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
      this.frozen = yml.getBoolean("frozen", false);
      String reason = yml.getString("reason", "");
      this.freezeReason = reason == null ? "" : reason;
      if (this.frozen) {
         this.plugin.getLogger().warning("戦争システムは緊急停止中です（war-freeze.yml）。解除: /n admin war freeze off <理由>");
      }
   }

   // ==================================================================
   // 参戦タグ（転送拒否）
   // ==================================================================

   /**
    * 参戦タグを付け直す（残り5分に戻す）。戦域チャンク進入時はこのクラス自身が、
    * 戦争 PvP の発生時は PvpListener が呼ぶ。
    */
   public void markEngaged(Player player) {
      this.engagedUntil.put(player.getUniqueId(), System.currentTimeMillis() + ENGAGE_TAG_MILLIS);
   }

   /** 参戦タグが生きているか。切れていたら掃除して false。 */
   public boolean isEngaged(UUID uuid) {
      Long until = this.engagedUntil.get(uuid);
      if (until == null) {
         return false;
      }

      if (System.currentTimeMillis() >= until) {
         this.engagedUntil.remove(uuid);
         return false;
      }

      return true;
   }

   /**
    * 戦域チャンク（ACTIVE な DB 戦争の当事国領土）に入ったプレイヤーへ参戦タグを付ける。
    *
    * <p>チャンクが変わったときだけ判定する（毎 move で領土を引かない）。
    */
   @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
   public void onMove(PlayerMoveEvent event) {
      if (!this.plugin.getConfigManager().warPvpOverrideEnabled) {
         return;
      }

      Location from = event.getFrom();
      Location to = event.getTo();
      if (from.getBlockX() >> 4 == to.getBlockX() >> 4
         && from.getBlockZ() >> 4 == to.getBlockZ() >> 4
         && from.getWorld() == to.getWorld()) {
         return;
      }

      Integer owner = this.plugin.getTerritoryManager().getNationAt(to.getWorld().getName(), to.getBlockX() >> 4, to.getBlockZ() >> 4);
      if (owner == null) {
         return;
      }

      War war = this.plugin.getWarManager().getWarAsMember(owner);
      if (war != null && war.isDbBacked() && war.getStatus() == War.WarStatus.ACTIVE) {
         this.markEngaged(event.getPlayer());
      }
   }

   /**
    * 参戦タグ中はサーバー転送系コマンドを拒否する（戦闘からのコマンド離脱防止）。
    *
    * <p>対象コマンドは config の {@code war.transfer-block-commands}（無ければ既定リスト）。
    * {@code /velocity:server} のような名前空間付きも、コロン以降で突き合わせて拾う。
    */
   @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
   public void onCommand(PlayerCommandPreprocessEvent event) {
      if (!this.plugin.getConfigManager().warPvpOverrideEnabled) {
         return;
      }

      if (!this.isEngaged(event.getPlayer().getUniqueId())) {
         return;
      }

      String first = event.getMessage().split(" ", 2)[0].toLowerCase(Locale.ROOT);
      // "/velocity:server" → "/server" にも直して両方で比較する
      String stripped = first;
      int colon = first.indexOf(':');
      if (colon >= 0) {
         stripped = "/" + first.substring(colon + 1);
      }

      for (String blocked : this.transferBlockCommands()) {
         if (first.equals(blocked) || stripped.equals(blocked)) {
            event.setCancelled(true);
            Long until = this.engagedUntil.get(event.getPlayer().getUniqueId());
            long leftSec = until == null ? 0L : Math.max(0L, (until - System.currentTimeMillis()) / 1000L);
            event.getPlayer()
               .sendMessage(Component.text("[戦争] 交戦中はサーバー移動できません（あと約" + leftSec + "秒）。", NamedTextColor.RED));
            return;
         }
      }
   }

   /** ログアウトでタグを消す。再ログインで消えるのは仕様（クラス Javadoc の既知の制限）。 */
   @EventHandler
   public void onQuit(PlayerQuitEvent event) {
      this.engagedUntil.remove(event.getPlayer().getUniqueId());
   }

   /** {@code war.transfer-block-commands} を小文字・先頭スラッシュ付きに正規化して返す。 */
   private List<String> transferBlockCommands() {
      List<String> raw = this.plugin.getConfig().getStringList("war.transfer-block-commands");
      if (raw.isEmpty()) {
         return DEFAULT_TRANSFER_COMMANDS;
      }

      List<String> out = new ArrayList<>(raw.size());

      for (String entry : raw) {
         if (entry == null || entry.isBlank()) {
            continue;
         }

         String cmd = entry.trim().toLowerCase(Locale.ROOT);
         out.add(cmd.startsWith("/") ? cmd : "/" + cmd);
      }

      return out.isEmpty() ? DEFAULT_TRANSFER_COMMANDS : out;
   }
}

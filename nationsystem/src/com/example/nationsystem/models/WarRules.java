package com.example.nationsystem.models;

import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

/**
 * 戦争1件ぶんのルール。宣戦時に GUI で確定し、以後は変更しない。
 *
 * <p>DB では {@code {wars}} / {@code {war_proposals}} の同名列へスナップショットされる。
 * ルールをテーブル参照にせず値で持つのは、戦争の途中で config を変えても
 * 進行中の戦争の条件が動かないようにするため。
 *
 * <h2>日時の書式</h2>
 * <p>{@link #scheduledStart} は {@code LocalDateTime.toString()} と同じ ISO-8601
 * （例: {@code 2026-08-08T21:00}）。nations の created_at / immune_until と同じ流儀で、
 * DB の VARCHAR(32) に収まる。読み戻しは {@code LocalDateTime.parse} で行う。
 *
 * <h2>ここで検査しない組み合わせ</h2>
 * <p>「略奪あり（{@link #lootingAllowed}）は承諾戦争のみ」の制約は、宣戦が
 * 事由（casus belli）によるものかどうかを知っている呼び出し側が検査する。
 * この record は宣戦の種別を持たないため、{@link #validate} は値域だけを見る。
 *
 * <h2>数値ルール（1.6）の値域</h2>
 * <p>旗の占有時間などの数値5項目は、config の {@code war.limits.*}（default / min / max / step）で
 * OP が範囲を管理する。この record は config を知らないので、{@link #validate} では
 * 「明らかに不正（0 以下・null）」だけを見る。limits への丸め（範囲外はエラーではなく丸める）と
 * 事由戦での既定値固定は WarManager 側（applyRuleLimits）の責務。
 *
 * @param victory            勝利条件（コア破壊 / 領土占領）
 * @param protectionOff      戦争中にブロック保護を解除するか
 * @param lootingAllowed     コンテナ保護も解除するか（略奪あり）。承諾戦争のみ true にできる
 * @param maxCombatants      参戦人数の上限。0 は無制限
 * @param scheduledStart     開戦予定日時（ISO-8601）。null は即時開戦（双方の代表が同意した場合のみ）
 * @param reparationCap      賠償金の上限（実額）。国庫割合からの換算は呼び出し側で行う
 * @param practiceMode       演習モード（費用0・領土移転なし・全復元・戦績外）
 * @param flagCaptureSeconds 旗を立て切るまでの秒数（占領戦のみ使用）
 * @param combatMinutes      戦闘時間の上限（分）。時間切れは防衛側の勝利
 * @param flagMaxActive      攻撃側が同時に立てられる旗の本数（占領戦のみ使用）
 * @param flagCooldownSeconds 旗が折られたチャンクへ再設置できるまでの秒数（占領戦のみ使用）
 * @param occupation         必要占有量（占領戦のみ使用）。割合モードか定数モードかを持つ
 * @param keepInventory      戦争中の死亡で持ち物・経験値を落とさないか。
 *                           対象は交戦者（両国＋援軍国の国民）で、戦争が ACTIVE の間だけ。
 *                           事由による一方的宣戦では config 既定
 *                           （{@code war.limits.keep-inventory-default}）で固定される
 */
public record WarRules(
      WarRules.VictoryCondition victory,
      boolean protectionOff,
      boolean lootingAllowed,
      int maxCombatants,
      String scheduledStart,
      long reparationCap,
      boolean practiceMode,
      int flagCaptureSeconds,
      int combatMinutes,
      int flagMaxActive,
      int flagCooldownSeconds,
      WarRules.OccupationRequirement occupation,
      boolean keepInventory
) {
   /**
    * 値域だけを検査する。
    *
    * @param rules 検査対象。null も不正として扱う
    * @return 不正な点の説明（日本語）。空なら問題なし
    */
   public static List<String> validate(WarRules rules) {
      List<String> errors = new ArrayList<>();
      if (rules == null) {
         errors.add("ルールが指定されていません。");
         return errors;
      }

      if (rules.victory() == null) {
         errors.add("勝利条件が指定されていません。");
      }

      if (rules.maxCombatants() < 0) {
         errors.add("参戦人数の上限は 0（無制限）以上で指定してください。");
      }

      if (rules.reparationCap() < 0L) {
         errors.add("賠償金の上限は 0 以上で指定してください。");
      }

      if (rules.scheduledStart() != null) {
         try {
            LocalDateTime.parse(rules.scheduledStart());
         } catch (DateTimeParseException e) {
            errors.add("開戦予定日時の書式が不正です（例: 2026-08-08T21:00）。");
         }
      }

      // 数値ルール（1.6）。limits への丸めは WarManager 側で済んでいる前提で、0 以下だけを弾く
      if (rules.flagCaptureSeconds() < 1) {
         errors.add("旗の占有時間は 1 秒以上で指定してください。");
      }

      if (rules.combatMinutes() < 1) {
         errors.add("戦闘時間の上限は 1 分以上で指定してください。");
      }

      if (rules.flagMaxActive() < 1) {
         errors.add("旗の同時本数は 1 本以上で指定してください。");
      }

      if (rules.flagCooldownSeconds() < 0) {
         errors.add("旗の再設置クールダウンは 0 秒以上で指定してください。");
      }

      if (rules.occupation() == null || rules.occupation().mode() == null) {
         errors.add("必要占有量が指定されていません。");
      } else if (rules.occupation().value() < 1) {
         errors.add("必要占有量は 1 以上で指定してください。");
      }

      return errors;
   }

   /** 勝利条件。 */
   public enum VictoryCondition {
      /** 相手国のコアを破壊する。 */
      CORE,
      /** 規定数のチャンクに旗を立てて守り切る。 */
      OCCUPATION;
   }

   /**
    * 必要占有量。占領勝利に必要なチャンク数の決め方。
    *
    * <p>DB では {@code rule_occupation_mode}（RATIO / CONSTANT）と
    * {@code rule_occupation_value} の2列にスナップショットされる。
    * 最終的な必要数の計算（防衛側領土数との突き合わせ・従来クランプ）は
    * OccupationManager.requiredCaptures が行う。
    *
    * @param mode  割合（RATIO）か定数（CONSTANT）か
    * @param value RATIO なら % （防衛側領土数 × value/100 を切り上げ）、CONSTANT ならチャンク数
    */
   public record OccupationRequirement(WarRules.OccupationRequirement.Mode mode, int value) {
      /** 必要占有量の決め方。 */
      public enum Mode {
         /** 防衛側領土数に対する割合（%）。 */
         RATIO,
         /** 固定のチャンク数。 */
         CONSTANT;
      }
   }
}

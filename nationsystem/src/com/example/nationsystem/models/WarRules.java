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
 * @param victory        勝利条件（コア破壊 / 領土占領）
 * @param protectionOff  戦争中にブロック保護を解除するか
 * @param lootingAllowed コンテナ保護も解除するか（略奪あり）。承諾戦争のみ true にできる
 * @param maxCombatants  参戦人数の上限。0 は無制限
 * @param scheduledStart 開戦予定日時（ISO-8601）。null は即時開戦（双方の代表が同意した場合のみ）
 * @param reparationCap  賠償金の上限（実額）。国庫割合からの換算は呼び出し側で行う
 * @param practiceMode   演習モード（費用0・領土移転なし・全復元・戦績外）
 */
public record WarRules(
      WarRules.VictoryCondition victory,
      boolean protectionOff,
      boolean lootingAllowed,
      int maxCombatants,
      String scheduledStart,
      long reparationCap,
      boolean practiceMode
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

      return errors;
   }

   /** 勝利条件。 */
   public enum VictoryCondition {
      /** 相手国のコアを破壊する。 */
      CORE,
      /** 規定数のチャンクに旗を立てて守り切る。 */
      OCCUPATION;
   }
}

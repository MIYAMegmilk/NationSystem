package com.example.nationsystem.models;

/**
 * 国家ロール。{@code nation_roles} テーブルの1行に対応する。
 *
 * <p>{@link Nation} と違い可変な状態を持たないので、既存モデルの class 様式ではなく
 * record にしてある。名前や優先度の変更は DB を更新して読み直す（RoleManager は
 * ロール自体をキャッシュしない）。
 *
 * @param id       行 ID
 * @param nationId 所属する国家の ID。ロールは自国の国民にしか効かない
 * @param name     ロール名（国内で一意。1〜16文字・空白禁止）
 * @param priority 優先度。0〜999 で大きいほど上位
 * @param perms    権限のビットマスク（{@link RolePermission} の OR）
 */
public record NationRole(int id, int nationId, String name, int priority, long perms) {
   /** このロールが指定の権限を持つか。 */
   public boolean has(RolePermission p) {
      return (this.perms & p.mask()) != 0L;
   }
}

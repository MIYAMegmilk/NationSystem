package com.example.nationsystem.models;

/**
 * 国家ロールに付与できる権限。1権限 = 1ビットで、ロールの perms 列に OR で保持する。
 *
 * <p><b>ビット値は永久固定。並べ替え・削除・値の再利用を絶対にしないこと。</b>
 * perms は DB にビットマスクの数値として保存されており、値を変えると
 * 既存の全ロールの権限が別物として解釈される。権限を増やすときは
 * 末尾に新しいビットを足すだけにする。廃止するときも値は欠番として残す。
 */
public enum RolePermission {
   /** 国庫からの引き出し。 */
   TREASURY_WITHDRAW(1L, "引き出し"),
   /** 国への招待。 */
   INVITE(1L << 1, "招待"),
   /** 国民の除名。 */
   KICK(1L << 2, "除名"),
   /** 領土の取得。 */
   CLAIM(1L << 3, "領土取得"),
   /** 領土の放棄。 */
   UNCLAIM(1L << 4, "領土放棄"),
   /** 領土内のチェスト類の使用。 */
   CONTAINER_ACCESS(1L << 5, "コンテナ"),
   /** 宣戦布告。 */
   WAR_DECLARE(1L << 6, "宣戦");

   private final long mask;
   private final String jp;

   /** 全権限の OR。removePerm のビット反転（ALL_MASK ^ mask）にも使う。 */
   public static final long ALL_MASK;
   /**
    * 無役国民（role_id = -1）の既定権限。CONTAINER_ACCESS のみ。
    *
    * <p>v1.2 までは「国民ならコンテナを開ける」だけだったので、
    * ロール機能OFF時・無役時はこのマスクで判定すると v1.2 と同じ挙動になる。
    */
   public static final long DEFAULT_MEMBER_MASK;

   static {
      long all = 0L;

      for (RolePermission p : values()) {
         all |= p.mask;
      }

      ALL_MASK = all;
      DEFAULT_MEMBER_MASK = CONTAINER_ACCESS.mask;
   }

   private RolePermission(long mask, String jp) {
      this.mask = mask;
      this.jp = jp;
   }

   /** この権限のビット値。 */
   public long mask() {
      return this.mask;
   }

   /** 日本語名。コマンドの表示とタブ補完に使う。 */
   public String jp() {
      return this.jp;
   }

   /**
    * 入力文字列から権限を引く。enum 名（大小無視）と日本語名の両方を受け付ける。
    *
    * @return 該当する権限。無ければ null
    */
   public static RolePermission fromInput(String s) {
      if (s == null || s.isEmpty()) {
         return null;
      }

      for (RolePermission p : values()) {
         if (p.name().equalsIgnoreCase(s) || p.jp.equals(s)) {
            return p;
         }
      }

      return null;
   }
}

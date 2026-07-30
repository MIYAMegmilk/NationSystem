# NationSystem

Minecraft（Paper 1.21.8）用の国家システムプラグイン。
建国・領土（チャンク領有）・戦争（コア破壊）・講和・連合・犯罪／懸賞金を扱う。

**このリポジトリのソースは、配布 jar しか残っていなかったものをデコンパイルして復元したもの。**
元の開発者による仕様書・設計書は存在しない。復元の経緯と正しさの検証結果は下記「復元について」を参照。

## ビルド

```bash
bash build.sh
# → dist/NationSystem-<version>.jar
```

必要なもの:

| | 内容 |
|---|---|
| JDK | 21 以上（`javac` / `jar`）。`JAVA_HOME` か PATH から解決する |
| paper-api | `PAPER_API` / `PAPER_SERVER` / `libs/` のいずれかで渡す |
| VaultAPI | `VAULT_API` か `libs/` に置く。`net.milkbowl.vault.economy.Economy` を直接参照するため必須 |
| `embed/` | リポジトリに同梱済み。触らなくてよい |

```bash
# 例: Paper サーバーの libraries/ を使う場合（サーバーを一度起動して展開済みであること）
export PAPER_SERVER=/path/to/paper-server
export VAULT_API=/path/to/VaultAPI-1.7.1.jar
bash build.sh
```

paper-api の取得先は
`https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/1.21.8-R0.1-SNAPSHOT/`。

### embed/ について

このプラグインは HikariCP と SLF4J を `com.yourserver.nationsystem.libs.*` へ
**リロケートした状態で同梱**している。リロケート済みのバイナリは Maven から取り直せないため、
配布 jar から抽出したものを `embed/`（134 クラス＋`META-INF`）に置き、
コンパイル時のクラスパス兼、パッケージング時の同梱物として使い回している。

配布 jar にあった `META-INF/versions/9/module-info.class` は**意図的に除いている**。
JDK の `jar` コマンドがこれを multi-release のモジュール記述子として検証しようとして失敗するため。
元の jar の `MANIFEST` に `Multi-Release: true` が無く、この entry は元から読まれていないので影響しない。

## ドキュメント

| ファイル | 内容 |
|---|---|
| `要求仕様書.md` | 何ができるか。機能要求・設定項目・未実装機能・仕様上の疑問点 |
| `設計書.md` | 内部構造。アーキテクチャ・DB 設計・GUI 遷移・**改修時に踏む地雷**・拡張ポイント |

**どちらも実装から逆算して起こしたもので、記述は復元直後（このリポジトリの最初のコミット）の
状態に対応する。** 以降のコミットでコードを変更した場合、ドキュメントとの差は各自で確認すること。
改修に入る前に `設計書.md` の「改修時に踏む地雷」に目を通しておくとよい。

## 構成

```
.
├── build.sh                  ビルドスクリプト
├── embed/                    配布 jar 由来の同梱ライブラリ（HikariCP / SLF4J、リロケート済み）
├── nationsystem/
│   ├── src/                  ソース（com.example.nationsystem）
│   └── resources/            plugin.yml / config.yml
├── 要求仕様書.md
└── 設計書.md
```

- エントリポイント: `com.example.nationsystem.NationPlugin`
- データは **SQLite**（`plugins/NationSystem/database.db`、HikariCP 経由）
- `depend: [Vault]` — Vault が無い場合はプラグインが自分を無効化する
- `softdepend: [PlaceholderAPI]` — 宣言のみで、参照するコードは無い

## 復元について

デコンパイラは **Vineflower 1.11.1**。復元したソースを再ビルドした jar と配布 jar を比較し、
次を確認している（最初のコミットの時点）。

| 確認 | 結果 |
|---|---|
| `javac` | エラー 0 |
| jar のエントリ一覧 | 一致（上記 `module-info.class` の 1 件を除く） |
| 全 36 クラスのメンバシグネチャ（`javap -p`） | **完全一致**（差分 0 行） |

再デコンパイルする場合は、**paper-api / VaultAPI / 配布 jar 自身をすべて `-e=` で渡すこと**。
型解決が効かないと壊れた出力になる。CFR 0.152 も試したが、`(Object)` キャストの混入等で
そのままではコンパイルできなかった。

## 注意

- パッケージ名 `com.example.nationsystem` とシェード先 `com.yourserver.*` は、
  復元元の jar のまま。テンプレート由来の名前が残っている
- `config.yml` に「【テスト用】」と書かれた短い時間設定が含まれる。運用前に見直すこと

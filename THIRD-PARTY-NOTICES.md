# 第三者ソフトウェアの告知

このリポジトリの `embed/` には、依存ライブラリをコンパイル済みクラスの形で同梱している。
NationSystem 本体（`LICENSE`、MIT）とは**別のライセンスが適用される**。

## 同梱物

| ライブラリ | バージョン | ライセンス | ライセンス全文 |
|---|---|---|---|
| HikariCP (`com.zaxxer:HikariCP`) | 5.1.0 | Apache License 2.0 | [`LICENSE-APACHE-2.0.txt`](LICENSE-APACHE-2.0.txt) |
| SLF4J API (`org.slf4j:slf4j-api`) | 2.0.9 | MIT License | [`embed/META-INF/LICENSE.txt`](embed/META-INF/LICENSE.txt) |
| SLF4J Simple (`org.slf4j:slf4j-simple`) | 2.0.9 | MIT License | [`embed/META-INF/LICENSE.txt`](embed/META-INF/LICENSE.txt) |

HikariCP: Copyright (C) 2013 Brett Wooldridge
SLF4J: Copyright (c) 2004-2022 QOS.ch Sarl (Switzerland)

## 加えた変更（Apache License 2.0 第4条(b)に基づく告知）

上記ライブラリのクラスは**パッケージ名を再配置している**。他プラグインが読み込む同名クラスとの
衝突を避けるためで、コードそのものには手を入れていない。

```
com.zaxxer.hikari.*  →  com.yourserver.nationsystem.libs.hikari.*
org.slf4j.*          →  com.yourserver.nationsystem.libs.slf4j.*
```

これに伴い `embed/META-INF/services/` のサービス定義ファイル名も再配置後の名前に合わせてある。
上記以外の改変は行っていない。

## 元の配布元

- HikariCP — https://github.com/brettwooldridge/HikariCP
- SLF4J — https://www.slf4j.org/

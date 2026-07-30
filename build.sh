#!/usr/bin/env bash
# NationSystem のビルド（Gradle 不使用。Paper API に対して直接コンパイルする）
#
# 使い方:
#   bash build.sh
#
# 出力:
#   dist/NationSystem-<version>.jar   （version は plugin.yml から読む）
#
# 必要なもの:
#   - JDK 21 以上（javac / jar）
#   - paper-api の jar
#   - VaultAPI の jar（このプラグインは Vault の Economy を直接参照する）
#   - embed/  … 同梱ライブラリ（リポジトリに入っている。下記「embed について」参照）
#
# paper-api の場所は次の順で探す。どれか1つ用意すればよい:
#   1. 環境変数 PAPER_API に jar のフルパスを指定
#   2. 環境変数 PAPER_SERVER に Paper サーバーのディレクトリを指定
#      （その中の libraries/ 以下から探す。一度サーバーを起動して展開済みであること）
#   3. このリポジトリ直下に libs/ を作り、jar を置く
#
# VaultAPI の場所は次の順で探す:
#   1. 環境変数 VAULT_API に jar のフルパスを指定
#   2. libs/ に置く（PAPER_SERVER 方式でも libs/ は常にクラスパスへ追加される）
#
# jar の入手先:
#   paper-api  https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/1.21.8-R0.1-SNAPSHOT/
#   VaultAPI   https://github.com/MilkBowl/VaultAPI  （jitpack もしくは自前ビルド）
#
# --- embed について -----------------------------------------------------------
# このプラグインは HikariCP と SLF4J を com.yourserver.nationsystem.libs.* へ
# リロケートした状態で同梱している。リロケート済みバイナリは Maven から取り直せないため、
# embed/ をコンパイル時のクラスパス兼、パッケージング時の同梱物として使う。
# embed/ の中身を書き換える必要は無い。
# -----------------------------------------------------------------------------
set -e

MODULE="nationsystem"
API_VERSION="1.21.8-R0.1-SNAPSHOT"

cd "$(dirname "$0")"
ROOT="$(pwd)"
OUT="$ROOT/$MODULE/out"
DIST="$ROOT/dist"
EMBED="$ROOT/embed"

# --- クラスパス区切り文字とパス形式 ---
# Git Bash / MSYS では javac.exe が Windows ネイティブのため、`/c/...` 形式のパスを解決できない。
# cygpath で `C:/...` 形式へ変換してから渡す。
case "$(uname -s 2>/dev/null)" in
    CYGWIN*|MINGW*|MSYS*)
        SEP=';'
        winpath() { cygpath -m "$1" 2>/dev/null || printf '%s' "$1"; }
        ;;
    *)
        SEP=':'
        winpath() { printf '%s' "$1"; }
        ;;
esac

ROOT="$(winpath "$ROOT")"
OUT="$ROOT/$MODULE/out"
DIST="$ROOT/dist"
EMBED="$ROOT/embed"
[ -n "$PAPER_API" ]    && PAPER_API="$(winpath "$PAPER_API")"
[ -n "$PAPER_SERVER" ] && PAPER_SERVER="$(winpath "$PAPER_SERVER")"
[ -n "$VAULT_API" ]    && VAULT_API="$(winpath "$VAULT_API")"
true

# --- JDK の解決 ---
if [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
    JAVAC="$JAVA_HOME/bin/javac"; JARCMD="$JAVA_HOME/bin/jar"
elif [ -n "$JAVA_HOME" ] && [ -x "$JAVA_HOME/bin/javac.exe" ]; then
    JAVAC="$JAVA_HOME/bin/javac.exe"; JARCMD="$JAVA_HOME/bin/jar.exe"
elif command -v javac >/dev/null 2>&1; then
    JAVAC="javac"; JARCMD="jar"
else
    echo "ERROR: javac が見つからない。JDK 21 以上を入れるか JAVA_HOME を設定すること" >&2
    exit 1
fi

JAVAC_VER=$("$JAVAC" -version 2>&1 | grep -oE '[0-9]+' | head -1)
if [ -n "$JAVAC_VER" ] && [ "$JAVAC_VER" -lt 21 ]; then
    echo "ERROR: javac が Java $JAVAC_VER。21 以上が必要（Paper 1.21.8 の要件）" >&2
    exit 1
fi

# --- embed の確認 ---
[ -d "$EMBED/com/yourserver" ] || {
    echo "ERROR: embed/ が壊れている（com/yourserver が無い）。リポジトリを clone し直すこと" >&2
    exit 1
}

# --- paper-api の解決 ---
CP=""
if [ -n "$PAPER_API" ]; then
    [ -f "$PAPER_API" ] || { echo "ERROR: PAPER_API のファイルが無い: $PAPER_API" >&2; exit 1; }
    CP="$PAPER_API$SEP"
    echo "== paper-api: \$PAPER_API"
elif [ -n "$PAPER_SERVER" ] && [ -d "$PAPER_SERVER/libraries" ]; then
    # サーバー同梱ライブラリ全部をクラスパスに入れる（paper-api とその依存を一括で解決できる）
    CP=$(find "$PAPER_SERVER/libraries" -name '*.jar' | tr '\n' "$SEP")
    [ -n "$CP" ] || { echo "ERROR: \$PAPER_SERVER/libraries に jar が無い（サーバーを一度起動して展開すること）" >&2; exit 1; }
    echo "== paper-api: \$PAPER_SERVER/libraries"
elif [ -d "$ROOT/libs" ] && [ -n "$(find "$ROOT/libs" -name '*.jar' 2>/dev/null)" ]; then
    echo "== paper-api: ./libs"
else
    cat >&2 <<MSG
ERROR: paper-api が見つからない。次のいずれかを用意すること:

  1) export PAPER_API=/path/to/paper-api-$API_VERSION.jar
  2) export PAPER_SERVER=/path/to/paper-server      # libraries/ を展開済みのサーバー
  3) mkdir libs && cp paper-api-$API_VERSION.jar libs/

取得先: https://repo.papermc.io/repository/maven-public/io/papermc/paper/paper-api/$API_VERSION/
MSG
    exit 1
fi

# --- VaultAPI と libs/ の追加（compileOnly 相当。jar には含めない）---
[ -n "$VAULT_API" ] && CP="$CP$VAULT_API$SEP"
if [ -d "$ROOT/libs" ] && [ -n "$(find "$ROOT/libs" -name '*.jar' 2>/dev/null)" ]; then
    CP="$CP$(find "$ROOT/libs" -name '*.jar' | tr '\n' "$SEP")"
fi

# --- embed をクラスパスへ ---
CP="$CP$EMBED$SEP"

# --- コンパイル ---
[ -d "$ROOT/$MODULE/src" ] || { echo "ERROR: $MODULE/src が無い" >&2; exit 1; }
rm -rf "$OUT"
mkdir -p "$OUT" "$DIST"

echo "== compile: $MODULE/src"
if ! "$JAVAC" -encoding UTF-8 --release 21 -nowarn -cp "$CP" -d "$OUT" \
        $(find "$ROOT/$MODULE/src" -name '*.java'); then
    cat >&2 <<'MSG'

ヒント: net.milkbowl.vault.economy.Economy が解決できない場合は VaultAPI が足りていない。
  export VAULT_API=/path/to/VaultAPI-1.7.1.jar   もしくは   cp VaultAPI-1.7.1.jar libs/
MSG
    exit 1
fi

# --- resources を同梱 ---
cp -r "$ROOT/$MODULE/resources/." "$OUT/"

# --- jar 化（名前は plugin.yml の name/version から）---
PLUGIN_YML="$ROOT/$MODULE/resources/plugin.yml"
NAME=$(grep -E '^name:'    "$PLUGIN_YML" | head -1 | awk '{print $2}' | tr -d "'\"\r")
VER=$( grep -E '^version:' "$PLUGIN_YML" | head -1 | awk '{print $2}' | tr -d "'\"\r")
JARFILE="$DIST/$NAME-$VER.jar"

rm -f "$JARFILE"
"$JARCMD" cf "$JARFILE" -C "$OUT" . -C "$EMBED" .
echo "== built: $JARFILE"
echo "OK"

<img src="extension/public/icon/128.png" width="72" alt="">

# Futaba

書くまで0秒。整理はあとで、しなくてもいい。

Futaba（双葉）は、思いついたことをすぐ書き留めるためのアイデア帳です。Android アプリと Chrome 拡張があり、同じ Google アカウントでメモが同期されます。

個人で使うために作っているアプリで、ストアでは配布していません。使うには、自分の Firebase プロジェクトを用意してビルドします。

## できること

**書く**

- アプリを開くとすぐ入力欄。下書きは自動で保存
- ホーム画面ウィジェット、クイック設定タイル、他のアプリの共有メニューからも追加
- Chrome 拡張のポップアップで書く。右クリックの「Futabaに追加」で、選択した文字とページの URL を保存
- オフラインでも書けて、つながったときに同期（Android）

**整理する**

- 本文に `#ラベル` と書くか、入力中にラベルを選んで分類。1 件に複数付けられる
- ピン留め、複数選択でのラベル付けと削除
- 削除したメモは 30 日間、元に戻せる

**見返す**

- 全文検索とラベル別の表示
- 30 日より前のメモを 1 件表示するウィジェット「むかしのメモ」
- メモに含まれる https リンクのページタイトルを表示
- Markdown での書き出し

**AI とつなぐ**

- Claude Code や Codex からメモを検索・閲覧できる、読み取り専用の [MCP サーバー](mcp/README.md)

これまでの変更は [CHANGELOG.md](CHANGELOG.md) にあります。

## 自分の環境で動かす

### 必要なもの

- Android 8.0 以降の端末と Android SDK（アプリを使う場合）
- Chrome（拡張を使う場合）
- [mise](https://mise.jdx.dev/)（Node.js・pnpm・Java・Firebase CLI を入れるため）
- Firebase プロジェクト

### 1. ツールと依存パッケージを入れる

```sh
git clone https://github.com/caffelatte23/futaba.git
cd futaba
mise trust ./mise.toml
mise install
mise exec -- pnpm install
```

### 2. Firebase を用意する

1. [Firebase コンソール](https://console.firebase.google.com/)でプロジェクトを作ります。
2. Authentication で Google ログインを有効にします。
3. Firestore を本番環境モードで作ります。
4. セキュリティルールを反映します。メモは本人だけが読み書きできます。

```sh
mise exec -- firebase login
mise exec -- firebase deploy --only firestore --config firebase/firebase.json --project <プロジェクトID>
```

### 3. Android アプリを入れる

1. Firebase に Android アプリ `io.github.caffelatte23.futaba` を追加し、ビルドに使う署名鍵の SHA-1 を登録します。
2. `google-services.json` をダウンロードして `android/app/` に置きます。
3. 端末をつないで、デバッグ版をインストールします。

```sh
mise exec -- node scripts/gradlew.mjs installDebug
```

リリース版を作る場合は、`android/keystore.properties.example` をもとに `android/keystore.properties` を作り、`installDebug` の代わりに `assembleRelease` を実行します。APK は `android/app/build/outputs/apk/release/` にできます。

### 4. Chrome 拡張を入れる

1. Firebase にウェブアプリを追加します。
2. `extension/.env.example` をもとに `extension/.env` を作り、ウェブアプリの設定値と、ウェブ用 OAuth クライアントの ID を入れます。
3. Google Cloud コンソールで、その OAuth クライアントの承認済みのリダイレクト URI に `https://cngnbcfpgboejngepilblodgccopmahc.chromiumapp.org/` を追加します。
4. ビルドします。

```sh
mise exec -- pnpm --filter extension build
```

5. `chrome://extensions` でデベロッパーモードをオンにし、「パッケージ化されていない拡張機能を読み込む」から `extension/.output/chrome-mv3` を選びます。

## 構成

| ディレクトリ | 内容 |
|---|---|
| `android/` | Android アプリ（Kotlin・Jetpack Compose・Material 3・Hilt・Glance） |
| `extension/` | Chrome 拡張（Manifest V3・WXT・TypeScript） |
| `mcp/` | 読み取り専用の MCP サーバー（Node.js・TypeScript） |
| `firebase/` | Firestore のセキュリティルールとテスト |
| `spec/` | Android と拡張で共有する `#ラベル` 判定のテストケース |
| `scripts/` | 検査とビルドの補助スクリプト |

データは Firebase（Authentication・Firestore）に保存します。Android アプリのオフライン対応には、Firestore の端末内キャッシュを使っています。

`mise exec -- pnpm check` で、静的解析と単体テスト、セキュリティルールのテストをまとめて実行できます。

## ライセンス

[MIT License](LICENSE)

Android アプリのアイコンの一部は Google の [Material Icons](https://github.com/google/material-design-icons)、`android/gradle/wrapper/` と `android/gradlew*` は [Gradle](https://github.com/gradle/gradle) のもので、どちらも [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) です。
